package net.wsdjeg.nova;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;

import net.wsdjeg.nova.api.FileApi;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 会话图片加载器（消息气泡里的图片缩略图 / 大图）
 *
 * 服务端只保存路径引用（{path, media_type}），没有内联字节，
 * 所以气泡要显示图片必须走 GET /session/:id/file?path=... 拿原始字节。
 *
 * 数据来源有两条，优先级从上到下：
 * 1. **本地 Uri**：刚选完图 / 刚发出的消息（pending 气泡）。
 *    图片此刻还在手机上（ContentResolver 的 Uri），直接本地降采样解码，
 *    不需要等服务端 / 网络 —— 这是"刚发的图片立刻能预览"的唯一路径。
 * 2. **服务端文件端点**：历史消息、重启 App 之后都走这条。
 *
 * 缓存分三层：
 * - 内存 LruCache<key, Bitmap>：滑动时零延迟（key 含 maxPx，缩略图与大图分开）
 * - 磁盘 cacheDir/img_cache/<sha256>.bin + .etag：重启后仍能命中；
 *   etag 用于 If-None-Match 条件请求，文件没变时服务端回 304，
 *   不重复下载同一张图（文件被替换时 ETag 自动变化）
 * - 失败记忆（60s）：404 / 403 / 网络错误短时间内不再重试，
 *   避免 RecyclerView 反复 bind 时把同一个失败请求打个不停
 *
 * 线程模型：
 * - 2 线程固定池做 IO / 解码
 * - 回调统一切回主线程（ImageView 操作必须在主线程）
 * - 同一 path + 同一尺寸的并发请求合并成一次加载（inFlight）
 *
 * 所有解码都按 maxPx 做 inSampleSize 降采样：原图可能是几 MB 的 4K 照片，
 * 气泡缩略图用不到那个分辨率，直接整张解码会 OOM。
 */
public class SessionImageLoader {
    private static final String TAG = "SessionImageLoader";

    /** 气泡缩略图的最大边长（dp）：气泡最大宽度 320dp，160dp 足够清晰 */
    public static final int THUMB_MAX_DP = 160;

    /** 失败记忆窗口：这段时间内同一 path 直接失败，不再发请求 */
    private static final long FAILURE_RETRY_MS = 60_000L;

    private static final long DISK_CACHE_MAX_BYTES = 64L * 1024 * 1024;

    /**
     * 加载结果回调（主线程）
     *
     * onFailure 的 httpCode 语义来自 FileApi：
     * 404 会话/文件不存在（端点未上线或文件被删）、403 越权、
     * 0 网络异常或解码失败 —— 调用方据此回退到文件名标签。
     */
    public interface Callback {
        void onSuccess(Bitmap bitmap);
        void onFailure(int httpCode);
    }

    private final Context appContext;
    private final FileApi fileApi;
    private final String sessionId;
    private final String cacheKeyPrefix;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newFixedThreadPool(2);

    private final LruCache<String, Bitmap> memoryCache;
    private final File diskDir;

    /** 本地 Uri 覆盖：path -> content:// 或 file:// Uri（pending 气泡即时预览用） */
    private final Map<String, String> localUris = new HashMap<>();

    /** 并发请求合并：requestKey -> 等待中的回调列表 */
    private final Map<String, List<Callback>> inFlight = new HashMap<>();

    /** 失败记忆：path -> 失败时间（ms） */
    private final Map<String, Long> failedAt = new HashMap<>();

    public SessionImageLoader(Context context, FileApi fileApi, String sessionId, String baseUrl) {
        this.appContext = context.getApplicationContext();
        this.fileApi = fileApi;
        this.sessionId = sessionId;
        // 磁盘缓存跨账号 / 跨会话共享，键里必须带账号与会话：
        // 只用 path 的话，两个账号里的 images/a.png 会互相覆盖
        this.cacheKeyPrefix = (baseUrl == null ? "" : baseUrl) + "|"
                + (sessionId == null ? "" : sessionId) + "|";

        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024);
        int cacheSize = Math.min(maxKb / 8, 16 * 1024); // 最多 16MB
        this.memoryCache = new LruCache<String, Bitmap>(cacheSize) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value != null ? value.getByteCount() / 1024 : 0;
            }
        };

        this.diskDir = new File(appContext.getCacheDir(), "img_cache");
    }

    /**
     * 登记本地 Uri：同一 path 优先用本地图片渲染
     *
     * 刚上传完成的图片 path 已经能在服务端读到，但走网络要等一次往返；
     * 手上有 Uri 就先本地解码，pending 气泡零延迟出图。
     */
    public void putLocalUri(String path, String uriString) {
        if (path == null || path.isEmpty()) return;
        if (uriString == null || uriString.isEmpty()) return;
        synchronized (localUris) {
            localUris.put(path, uriString);
        }
    }

    /** 气泡缩略图边长（px） */
    public int thumbMaxPx() {
        return (int) (THUMB_MAX_DP * appContext.getResources().getDisplayMetrics().density);
    }

    /** 大图（点击查看）边长（px）：屏幕宽度 */
    public int largeMaxPx() {
        return appContext.getResources().getDisplayMetrics().widthPixels;
    }

    /**
     * 加载一张缩略图（异步，回调在主线程）
     *
     * 命中内存缓存时回调同步触发（bind 期间直接设上，不出占位图）。
     */
    public void load(String path, Callback callback) {
        load(path, thumbMaxPx(), callback);
    }

    /**
     * 按指定最大边长加载（缩略图 / 大图共用，内存缓存按键分开）
     */
    public void load(final String path, final int maxPx, final Callback callback) {
        if (path == null || path.isEmpty() || callback == null) return;

        final String memKey = cacheKeyPrefix + path + "@" + maxPx;
        Bitmap cached = memoryCache.get(memKey);
        if (cached != null) {
            callback.onSuccess(cached);
            return;
        }

        synchronized (failedAt) {
            Long at = failedAt.get(path);
            if (at != null && System.currentTimeMillis() - at < FAILURE_RETRY_MS) {
                callback.onFailure(404);
                return;
            }
        }

        final String localUri;
        synchronized (localUris) {
            localUri = localUris.get(path);
        }

        synchronized (inFlight) {
            List<Callback> waiting = inFlight.get(memKey);
            if (waiting != null) {
                // 同一个 path 的并发请求合并：只在第一次真正发起加载
                waiting.add(callback);
                return;
            }
            waiting = new ArrayList<>();
            waiting.add(callback);
            inFlight.put(memKey, waiting);
        }

        executor.execute(() -> {
            Bitmap bmp = null;
            int httpCode = 0;
            try {
                int decodePx = Math.max(256, maxPx);
                if (localUri != null && !localUri.isEmpty()) {
                    bmp = decodeFromUri(localUri, decodePx);
                }
                if (bmp == null) {
                    LoadResult res = loadFromServer(path, decodePx);
                    bmp = res.bitmap;
                    httpCode = res.httpCode;
                }
            } catch (Exception e) {
                Log.w(TAG, "load failed: " + path, e);
                httpCode = -1;
            }

            final Bitmap result = bmp;
            final int resultCode = httpCode;
            if (result != null) {
                memoryCache.put(memKey, result);
                synchronized (failedAt) {
                    failedAt.remove(path);
                }
            } else {
                synchronized (failedAt) {
                    failedAt.put(path, System.currentTimeMillis());
                }
            }

            List<Callback> waiting;
            synchronized (inFlight) {
                waiting = inFlight.remove(memKey);
            }
            if (waiting == null) return;
            mainHandler.post(() -> {
                for (Callback cb : waiting) {
                    if (result != null) {
                        cb.onSuccess(result);
                    } else {
                        cb.onFailure(resultCode);
                    }
                }
            });
        });
    }

    /** 一次加载的结果：位图 + 失败时的状态码 */
    private static class LoadResult {
        final Bitmap bitmap;
        final int httpCode;

        LoadResult(Bitmap bitmap, int httpCode) {
            this.bitmap = bitmap;
            this.httpCode = httpCode;
        }
    }

    /**
     * 磁盘缓存 + 服务端端点（阻塞，调用方已在工作线程）
     *
     * 顺序：带 If-None-Match 条件请求 →
     *   304 用磁盘旧数据 / 200 写磁盘后解码 /
     *   失败时若磁盘有旧副本仍可用（老服务器没有该端点也能看缓存过的图）。
     */
    private LoadResult loadFromServer(String path, int maxPx) {
        File binFile = diskFile(path, ".bin");
        File etagFile = diskFile(path, ".etag");

        String etag = readText(etagFile);

        FileApi.FileResult res = fileApi.download(sessionId, path, etag);
        if (res.notModified) {
            // 304：文件没变，用磁盘上的副本
            byte[] data = readBytes(binFile);
            if (data != null && data.length > 0) {
                Bitmap bmp = decodeBytes(data, maxPx);
                if (bmp != null) return new LoadResult(bmp, 304);
            }
            // 磁盘副本丢了：重发一次不带 ETag 的请求
            res = fileApi.download(sessionId, path, null);
        }

        if (res.httpCode != 200 || res.data == null || res.data.length == 0) {
            Log.d(TAG, "file fetch failed: " + path + " code=" + res.httpCode);
            // 端点不存在（404）时本地磁盘副本仍可用：老服务器也能看到缓存过的图
            byte[] data = readBytes(binFile);
            if (data != null && data.length > 0) {
                Bitmap bmp = decodeBytes(data, maxPx);
                if (bmp != null) return new LoadResult(bmp, res.httpCode);
            }
            return new LoadResult(null, res.httpCode == 0 ? 404 : res.httpCode);
        }

        if (res.etag != null && !res.etag.isEmpty()) {
            writeText(etagFile, res.etag);
        }
        writeBytes(binFile, res.data);
        trimDiskCache();
        return new LoadResult(decodeBytes(res.data, maxPx), 200);
    }

    private Bitmap decodeFromUri(String uriString, int maxPx) {
        try {
            Uri uri = Uri.parse(uriString);
            // 两遍解码：先读尺寸算 inSampleSize，再真正解码
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = appContext.getContentResolver().openInputStream(uri)) {
                if (in == null) return null;
                BitmapFactory.decodeStream(in, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxPx);
            try (InputStream in = appContext.getContentResolver().openInputStream(uri)) {
                if (in == null) return null;
                return BitmapFactory.decodeStream(in, null, opts);
            }
        } catch (Exception e) {
            Log.w(TAG, "decodeFromUri failed: " + uriString, e);
            return null;
        }
    }

    private Bitmap decodeBytes(byte[] data, int maxPx) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxPx);
        return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
    }

    private static int computeInSampleSize(int width, int height, int maxPx) {
        int sample = 1;
        int w = width;
        int h = height;
        while (w / 2 >= maxPx && h / 2 >= maxPx) {
            w /= 2;
            h /= 2;
            sample *= 2;
        }
        return sample;
    }

    // ── 磁盘缓存 ────────────────────────────────────────────────

    private File diskFile(String path, String suffix) {
        return new File(diskDir, sha256(cacheKeyPrefix + path) + suffix);
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            // 理论上不会发生（SHA-256 必然存在）；退化成 hashCode 也比崩强
            return Integer.toHexString(input.hashCode());
        }
    }

    private static byte[] readBytes(File file) {
        if (file == null || !file.exists() || file.length() <= 0) return null;
        if (file.length() > DISK_CACHE_MAX_BYTES) return null;
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeBytes(File file, byte[] data) {
        try {
            if (!file.getParentFile().exists()) {
                //noinspection ResultOfMethodCallIgnored
                file.getParentFile().mkdirs();
            }
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(data);
            }
        } catch (Exception e) {
            Log.w(TAG, "writeBytes failed: " + file, e);
        }
    }

    private static String readText(File file) {
        byte[] data = readBytes(file);
        if (data == null) return null;
        return new String(data, StandardCharsets.UTF_8);
    }

    private static void writeText(File file, String text) {
        writeBytes(file, text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 磁盘缓存总量超过上限时，删掉最旧的一部分（按 lastModified 排序）
     *
     * 图片缓存目录在 cacheDir 下，系统本身也会在存储紧张时清理，
     * 所以这里只做一个粗略的容量上限，不做 LRU 索引。
     */
    private void trimDiskCache() {
        File[] files = diskDir.listFiles();
        if (files == null || files.length == 0) return;
        long total = 0;
        for (File f : files) {
            total += f.length();
        }
        if (total <= DISK_CACHE_MAX_BYTES) return;

        java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        long target = total - DISK_CACHE_MAX_BYTES / 2;
        long freed = 0;
        for (File f : files) {
            if (freed >= target) break;
            long len = f.length();
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            freed += len;
        }
    }

    /**
     * 页面销毁时释放线程池并丢弃内存缓存
     *
     * 磁盘缓存保留（下次进入页面还能用）；内存缓存随 Adapter 一起回收。
     */
    public void shutdown() {
        executor.shutdownNow();
        memoryCache.evictAll();
        synchronized (inFlight) {
            inFlight.clear();
        }
    }
}

