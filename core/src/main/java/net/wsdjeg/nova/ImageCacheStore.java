package net.wsdjeg.nova;

import net.wsdjeg.nova.core.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * 会话图片缓存账本（纯 Java，磁盘缓存 / 失败记忆 / ETag）
 *
 * 气泡图片只有 {path, media_type} 的路径引用，像素必须走
 * GET /session/:id/file?path= 取回来。这套「路径 → 缓存」的规则与平台无关，
 * 只有解码那一环不同（Android 是 BitmapFactory，桌面是 ImageIO），所以：
 *
 * - 键的组成、磁盘目录布局、ETag 账本、失败记忆放在这里，两端共用
 * - 内存里的 LruCache、线程池、解码器留在各平台侧
 *
 * 磁盘布局（与 Android 端历史实现完全一致，升级后旧缓存仍能命中）：
 *
 *    cacheDir/img_cache/<sha256(baseUrl|sessionId|path)>.bin    原始字节
 *    cacheDir/img_cache/<sha256(...)>.etag                    上次响应的 ETag
 *
 * 键里必须带 baseUrl + sessionId：两个账号里的 images/a.png 不能互相覆盖。
 *
 * 失败记忆（{@link #FAILURE_RETRY_MS}）按 path 记，不按 maxPx 记：
 * 判断「这个文件取不到」与缩略图/大图无关，一次 404 之后 60 秒内
 * 同一 path 直接失败，避免列表反复 bind 时把同一个失败请求打个不停。
 */
public final class ImageCacheStore {

    private static final String TAG = "ImageCacheStore";

    /** 失败记忆窗口：这段时间内同一 path 直接失败，不再发请求 */
    public static final long FAILURE_RETRY_MS = 60_000L;

    /** 磁盘缓存上限 */
    public static final long DISK_MAX_BYTES = 64L * 1024 * 1024;

    private final File diskDir;
    private final String cacheKeyPrefix;

    /** 失败记忆：path -> 失败时间（ms） */
    private final Map<String, Long> failedAt = new HashMap<>();

    /**
     * @param diskDir   磁盘缓存目录（Android: context.getCacheDir()/img_cache）
     * @param baseUrl   账号的服务端地址，参与键的组成
     * @param sessionId 会话 ID，参与键的组成
     */
    public ImageCacheStore(File diskDir, String baseUrl, String sessionId) {
        this.diskDir = diskDir;
        this.cacheKeyPrefix = (baseUrl == null ? "" : baseUrl) + "|"
                + (sessionId == null ? "" : sessionId) + "|";
    }

    public String cacheKeyPrefix() {
        return cacheKeyPrefix;
    }

    /** 磁盘缓存目录 */
    public File diskDir() {
        return diskDir;
    }

    /**
     * 内存缓存键：前缀 + path + "@" + maxPx
     *
     * maxPx 必须参与：缩略图（160dp）与大图（屏幕宽度）不能互相驱逐。
     */
    public String memoryKey(String path, int maxPx) {
        return cacheKeyPrefix + path + "@" + maxPx;
    }

    /** 磁盘缓存文件（suffix 为 ".bin" / ".etag"） */
    public File diskFile(String path, String suffix) {
        return new File(diskDir, sha256(cacheKeyPrefix + path) + suffix);
    }

    // ── 失败记忆 ────────────────────────────────────────────────

    /** 这个 path 是否刚失败过（60 秒内） */
    public boolean isRecentlyFailed(String path) {
        synchronized (failedAt) {
            Long at = failedAt.get(path);
            return at != null && System.currentTimeMillis() - at < FAILURE_RETRY_MS;
        }
    }

    /** 记一次失败（40x / 网络错误 / 解码失败都算） */
    public void rememberFailure(String path) {
        synchronized (failedAt) {
            failedAt.put(path, System.currentTimeMillis());
        }
    }

    /** 取图成功：清掉失败记忆 */
    public void clearFailure(String path) {
        synchronized (failedAt) {
            failedAt.remove(path);
        }
    }

    // ── 磁盘缓存 ────────────────────────────────────────────────

    /** 读磁盘上的原始字节；不存在 / 空文件 / 超过上限时返回 null */
    public byte[] readBytes(String path) {
        File file = diskFile(path, ".bin");
        if (file == null || !file.exists() || file.length() <= 0) return null;
        if (file.length() > DISK_MAX_BYTES) return null;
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

    /** 读上次响应留下的 ETag；没有时返回 null（调用方据此不做条件请求） */
    public String readEtag(String path) {
        byte[] data = readFile(diskFile(path, ".etag"));
        if (data == null) return null;
        return new String(data, StandardCharsets.UTF_8);
    }

    /**
     * 写入一份新下载的字节（顺带写 ETag 并裁剪缓存总量）
     *
     * etag 为空时不覆盖旧的 .etag：服务端没给新值，旧值仍然可用作条件请求。
     */
    public void writeEntry(String path, byte[] data, String etag) {
        if (data == null || data.length == 0) return;
        if (etag != null && !etag.isEmpty()) {
            writeFile(diskFile(path, ".etag"), etag.getBytes(StandardCharsets.UTF_8));
        }
        writeFile(diskFile(path, ".bin"), data);
        trimDiskCache();
    }

    /**
     * 磁盘缓存总量超过上限时，删掉最旧的一部分（按 lastModified 排序）
     *
     * 图片缓存目录在 cacheDir 下，系统本身也会在存储紧张时清理，
     * 所以这里只做一个粗略的容量上限，不做 LRU 索引。
     *
     * @return 删掉的文件数
     */
    public int trimDiskCache() {
        File[] files = diskDir.listFiles();
        if (files == null || files.length == 0) return 0;
        long total = 0;
        for (File f : files) {
            total += f.length();
        }
        if (total <= DISK_MAX_BYTES) return 0;

        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        long target = total - DISK_MAX_BYTES / 2;
        long freed = 0;
        int deleted = 0;
        for (File f : files) {
            if (freed >= target) break;
            long len = f.length();
            //noinspection ResultOfMethodCallIgnored
            if (f.delete()) {
                freed += len;
                deleted++;
            }
        }
        return deleted;
    }

    // ── 文件小工具 ──────────────────────────────────────────────

    private static byte[] readFile(File file) {
        if (file == null || !file.exists() || file.length() <= 0) return null;
        if (file.length() > DISK_MAX_BYTES) return null;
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

    private static void writeFile(File file, byte[] data) {
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(data);
            }
        } catch (Exception e) {
            Log.w(TAG, "writeFile failed: " + file, e);
        }
    }

    /**
     * 缓存文件名的哈希
     *
     * 用的是「baseUrl|sessionId|path」，与原 SessionImageLoader 的实现逐字节一致，
     * 所以升级后磁盘里已有的 .bin / .etag 仍然命中，不需要重新下载。
     */
    public static String sha256(String input) {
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
}

