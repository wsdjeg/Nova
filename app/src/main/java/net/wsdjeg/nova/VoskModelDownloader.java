package net.wsdjeg.nova;

import android.content.Context;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Vosk 离线语音模型的按需下载器
 *
 * 流程（全部在后台线程，回调也在后台线程 —— 调用方负责切回主线程）：
 *
 *   1. 检查可用空间（zip 42 MB + 解压后约 140 MB 余量），不够直接失败
 *   2. 下载到 cacheDir/vosk-model.zip.part，带 Range 续传
 *      （服务端回 200 就整包重下；416 删掉 .part，下一轮整包重下）
 *   3. 校验：字节数必须等于 {@link VoskModelStore#MODEL_ZIP_BYTES}，
 *      SHA-256 必须等于 {@link VoskModelStore#MODEL_SHA256}
 *   4. 解压到 vosk-model.tmp/（防 zip slip：逐条检查 entry 路径不逃出目标目录，
 *      限制 entry 数量与解压总字节），成功后删旧目录、rename 原子落位，写 marker
 *   5. 任何一步失败：删临时目录 + 删 .part，状态回 FAILED，可重试
 *
 * 下载客户端是独立的 OkHttpClient，不走 ApiClient：模型地址是公网静态资源，
 * 与账号 / X-API-Key / 服务端地址都无关。URL 也只有 {@link VoskModelStore#MODEL_URL}
 * 一个来源，不接受任何运行时指定的地址。
 *
 * 同一时刻只允许一个下载在跑（进程级 RUNNING 标志 + 单线程池）；监听器是列表，
 * 设置页和聊天页可以同时绑定，互不覆盖。页面重建（旋转屏 / 语言切换）后在
 * onDestroy 里 {@link #removeListener} 解绑、新页面再 {@link #addListener}，
 * 进行中的下载不受影响。
 */
public class VoskModelDownloader {

    private static final String TAG = "VoskModelDownloader";

    public static final int STATE_IDLE = 0;
    public static final int STATE_DOWNLOADING = 1;
    public static final int STATE_VERIFYING = 2;
    public static final int STATE_EXTRACTING = 3;
    public static final int STATE_READY = 4;
    public static final int STATE_FAILED = 5;
    public static final int STATE_CANCELLED = 6;

    /** 解压 zip 的防护上限（正常模型远低于此） */
    private static final int MAX_ARCHIVE_ENTRIES = 512;
    private static final long MAX_UNCOMPRESSED_BYTES = 256L * 1024L * 1024L;

    /** 进度回调的最小间隔：写出这么多字节才回调一次，避免拖慢下载线程 */
    private static final long PROGRESS_REPORT_BYTES = 256L * 1024L;

    private static final long TOTAL = VoskModelStore.MODEL_ZIP_BYTES;

    public interface Listener {
        /**
         * 下载进度（后台线程）
         *
         * @param downloaded 已下载字节数
         * @param total      期望的总字节数（恒为 {@link VoskModelStore#MODEL_ZIP_BYTES}）
         */
        void onProgress(long downloaded, long total);

        /**
         * 状态变化（后台线程）
         *
         * @param state 状态常量
         * @param error 仅 STATE_FAILED 时非空，是原始的失败原因（不本地化）
         */
        void onStateChanged(int state, String error);
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread t = new Thread(runnable, "vosk-model-download");
        t.setDaemon(true);
        return t;
    });

    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();

    private static volatile boolean cancelled = false;
    private static volatile Call activeCall;

    private static volatile int currentState = STATE_IDLE;
    private static volatile String lastError = null;
    private static volatile long lastDownloaded = 0L;

    private VoskModelDownloader() {
    }

    // ==================== 对外接口 ====================

    /** 是否正在下载（或校验 / 解压）中 */
    public static boolean isRunning() {
        return RUNNING.get();
    }

    /** 当前状态（STATE_*）；只是本进程内的进度快照，「模型是否就绪」请查 VoskModelStore */
    public static int getCurrentState() {
        return currentState;
    }

    /** 最近一次失败原因（无失败为 null） */
    public static String getLastError() {
        return lastError;
    }

    /** 已下载字节数（下载中才有意义） */
    public static long getDownloadedBytes() {
        return lastDownloaded;
    }

    /**
     * 绑定监听器（只观察，不启动下载）
     *
     * 设置页 onStart 时绑定，就能看到正在跑的下载进度。
     */
    public static void addListener(Listener listener) {
        if (listener != null && !LISTENERS.contains(listener)) {
            LISTENERS.add(listener);
        }
    }

    /** 解绑监听器（页面销毁时调用） */
    public static void removeListener(Listener listener) {
        if (listener != null) {
            LISTENERS.remove(listener);
        }
    }

    /**
     * 在监听器中显示「模型已被删除」后的状态归零
     *
     * 模型被删除（设置页「删除」按钮）后调用：状态回到 IDLE，避免界面继续显示
     * 上一次的 READY / FAILED。下载进行中时不生效。
     */
    public static void resetState() {
        if (RUNNING.get()) {
            return;
        }
        currentState = STATE_IDLE;
        lastError = null;
        lastDownloaded = 0L;
    }

    /**
     * 开始下载（或绑定到已经在跑的下载）
     *
     * 模型已就绪时不发任何请求，直接把 STATE_READY 通知出去。
     *
     * @param listener 状态回调（后台线程调用，调用方自行切主线程；可为 null，仅开始下载）
     */
    public static void download(Context context, Listener listener) {
        final Context app = context.getApplicationContext();
        if (listener != null) {
            addListener(listener);
        }

        if (VoskModelStore.isReady(app)) {
            currentState = STATE_READY;
            lastError = null;
            notifyState(STATE_READY, null);
            return;
        }

        if (!RUNNING.compareAndSet(false, true)) {
            // 已有下载在跑：监听器已经绑上了，等进度回调即可
            return;
        }

        cancelled = false;
        lastError = null;
        lastDownloaded = 0L;

        EXECUTOR.execute(() -> {
            try {
                runDownload(app);
            } finally {
                activeCall = null;
                RUNNING.set(false);
            }
        });
    }

    /** 取消正在进行的下载（保留已下载的 .part，下次可续传） */
    public static void cancel() {
        cancelled = true;
        Call call = activeCall;
        if (call != null) {
            try {
                call.cancel();
            } catch (Exception ignored) {
            }
        }
    }

    // ==================== 下载主流程 ====================

    private static void runDownload(Context context) {
        File part = VoskModelStore.getPartFile(context);
        File tmpDir = VoskModelStore.getTmpDir(context);
        File modelDir = VoskModelStore.getModelDir(context);

        try {
            // 1. 空间检查
            String spaceError = checkSpace(part, modelDir);
            if (spaceError != null) {
                fail(spaceError);
                return;
            }

            // 2. 下载（最多两次：续传失败 / 416 时删掉 .part 整包重下一次）
            setState(STATE_DOWNLOADING, null);
            boolean ok = false;
            String lastFailure = null;
            for (int attempt = 0; attempt < 2 && !ok; attempt++) {
                if (cancelled) {
                    setState(STATE_CANCELLED, null);
                    return;
                }
                lastFailure = downloadToPart(part);
                ok = lastFailure == null;
            }
            if (!ok) {
                fail(lastFailure != null ? lastFailure : "download failed");
                return;
            }

            if (cancelled) {
                setState(STATE_CANCELLED, null);
                return;
            }

            // 3. 校验：长度 + SHA-256
            setState(STATE_VERIFYING, null);
            if (part.length() != VoskModelStore.MODEL_ZIP_BYTES) {
                part.delete();
                fail(String.format(Locale.US,
                        "size mismatch: expected %d but got %d",
                        VoskModelStore.MODEL_ZIP_BYTES, part.length()));
                return;
            }
            String digest = VoskModelStore.sha256Hex(part);
            if (digest == null || !digest.equalsIgnoreCase(VoskModelStore.MODEL_SHA256)) {
                part.delete();
                fail("checksum mismatch");
                return;
            }

            if (cancelled) {
                setState(STATE_CANCELLED, null);
                return;
            }

            // 4. 解压到临时目录
            setState(STATE_EXTRACTING, null);
            VoskModelStore.deleteRecursive(tmpDir);
            if (!tmpDir.mkdirs() && !tmpDir.isDirectory()) {
                fail("cannot create temp directory");
                return;
            }
            extract(part, tmpDir);

            if (cancelled) {
                VoskModelStore.deleteRecursive(tmpDir);
                setState(STATE_CANCELLED, null);
                return;
            }

            if (!VoskModelStore.hasRequiredFiles(tmpDir)) {
                VoskModelStore.deleteRecursive(tmpDir);
                fail("extracted model is incomplete");
                return;
            }

            // 5. 原子落位：删旧目录 -> rename -> marker
            VoskModelStore.deleteRecursive(modelDir);
            if (!tmpDir.renameTo(modelDir)) {
                VoskModelStore.deleteRecursive(tmpDir);
                fail("cannot install model directory");
                return;
            }
            VoskModelStore.writeMarker(modelDir);
            part.delete();

            setState(STATE_READY, null);
            Log.i(TAG, "Vosk model installed: " + modelDir.getAbsolutePath());

        } catch (CancelledException e) {
            VoskModelStore.deleteRecursive(tmpDir);
            setState(STATE_CANCELLED, null);
        } catch (Exception e) {
            Log.e(TAG, "Model download failed", e);
            VoskModelStore.deleteRecursive(tmpDir);
            fail(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
    }

    /**
     * 可用空间检查
     *
     * .part 在 cacheDir（通常是内部存储），模型目录在外部应用目录，分开检查。
     *
     * @return 空间不足时返回原因，足够返回 null
     */
    private static String checkSpace(File part, File modelDir) {
        File partDir = part.getParentFile();
        long partFree = partDir != null ? partDir.getUsableSpace() : Long.MAX_VALUE;
        long needPart = Math.max(0L,
                VoskModelStore.MODEL_ZIP_BYTES - (part.exists() ? part.length() : 0L));
        if (partFree < needPart) {
            return String.format(Locale.US,
                    "not enough space for the model archive: need %s, free %s",
                    VoskModelStore.formatSize(needPart), VoskModelStore.formatSize(partFree));
        }

        File modelParent = modelDir.getParentFile();
        long modelFree = modelParent != null ? modelParent.getUsableSpace() : Long.MAX_VALUE;
        if (modelFree < VoskModelStore.EXPECTED_INSTALLED_BYTES) {
            return String.format(Locale.US,
                    "not enough space to unpack the model: need %s, free %s",
                    VoskModelStore.formatSize(VoskModelStore.EXPECTED_INSTALLED_BYTES),
                    VoskModelStore.formatSize(modelFree));
        }
        return null;
    }

    /**
     * 下载到 .part 文件（支持 Range 续传）
     *
     * @return 成功返回 null，失败返回原因字符串（失败时已删除 .part）
     */
    private static String downloadToPart(File part) throws IOException {
        long existing = part.exists() ? part.length() : 0L;
        if (existing > VoskModelStore.MODEL_ZIP_BYTES) {
            // 残留文件比期望还大，不可信：删掉整包重来
            part.delete();
            existing = 0L;
        }

        Request.Builder builder = new Request.Builder().url(VoskModelStore.MODEL_URL);
        if (existing > 0) {
            builder.header("Range", "bytes=" + existing + "-");
        }

        OkHttpClient client = new OkHttpClient.Builder()
                .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build();

        Call call = client.newCall(builder.build());
        activeCall = call;

        try (Response response = call.execute()) {
            int code = response.code();

            if (code == 416) {
                // Range 不满足（残留文件已失效）：删掉 .part 由下一轮整包重下
                part.delete();
                return "server rejected resume range";
            }
            if (code != 200 && code != 206) {
                part.delete();
                return "http " + code;
            }

            boolean resumed = code == 206 && existing > 0;
            long written = resumed ? existing : 0L;

            ResponseBody body = response.body();
            if (body == null) {
                part.delete();
                return "empty response body";
            }

            InputStream in = new BufferedInputStream(body.byteStream());
            FileOutputStream out = new FileOutputStream(part, resumed);

            try {
                byte[] buffer = new byte[64 * 1024];
                int read;
                long sinceReport = 0L;
                while ((read = in.read(buffer)) != -1) {
                    if (cancelled) {
                        throw new CancelledException();
                    }
                    out.write(buffer, 0, read);
                    written += read;
                    sinceReport += read;

                    // 超出期望长度：说明不是我们要的那个文件，立刻失败
                    if (written > VoskModelStore.MODEL_ZIP_BYTES) {
                        out.flush();
                        out.close();
                        out = null;
                        part.delete();
                        return "server sent more bytes than expected";
                    }

                    if (sinceReport >= PROGRESS_REPORT_BYTES) {
                        sinceReport = 0L;
                        lastDownloaded = written;
                        notifyProgress(written, TOTAL);
                    }
                }
                out.flush();
            } finally {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
                if (out != null) {
                    try {
                        out.close();
                    } catch (IOException ignored) {
                    }
                }
            }

            lastDownloaded = written;
            notifyProgress(written, TOTAL);

            if (written != VoskModelStore.MODEL_ZIP_BYTES) {
                part.delete();
                return String.format(Locale.US,
                        "incomplete download: %d of %d bytes",
                        written, VoskModelStore.MODEL_ZIP_BYTES);
            }
            return null;
        }
    }

    /**
     * 解压 zip 到临时目录
     *
     * zip 的顶层目录（vosk-model-small-cn-0.22/）会被剥掉，内容直接落在 tmpDir
     * （am/、conf/、graph/ ...），因为安装后的模型目录路径就是 vosk-model/。
     *
     * 防护：entry 数量上限、解压总字节上限、逐条 canonical path 检查（zip slip）。
     */
    private static void extract(File zipFile, File tmpDir) throws IOException {
        String tmpCanonical = tmpDir.getCanonicalPath();
        String prefix = tmpCanonical.endsWith(File.separator)
                ? tmpCanonical
                : tmpCanonical + File.separator;

        int entries = 0;
        long totalBytes = 0L;

        try (ZipInputStream zis = new ZipInputStream(
                new BufferedInputStream(new java.io.FileInputStream(zipFile)))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (cancelled) {
                    throw new CancelledException();
                }
                entries++;
                if (entries > MAX_ARCHIVE_ENTRIES) {
                    throw new IOException("too many archive entries");
                }

                String name = entry.getName();
                // 剥掉 zip 顶层目录
                int slash = name.indexOf('/');
                if (slash < 0) {
                    // 顶层文件（没有目录前缀）：模型里不该有，跳过
                    zis.closeEntry();
                    continue;
                }
                String rel = name.substring(slash + 1);
                if (rel.isEmpty()) {
                    zis.closeEntry();
                    continue;
                }
                if (rel.startsWith("/") || rel.contains("\\") || hasDotDotSegment(rel)) {
                    throw new IOException("unsafe archive entry: " + name);
                }

                File outFile = new File(tmpDir, rel);
                String outCanonical = outFile.getCanonicalPath();
                if (!outCanonical.startsWith(prefix)) {
                    throw new IOException("archive entry escapes target: " + name);
                }

                if (entry.isDirectory()) {
                    if (!outFile.isDirectory() && !outFile.mkdirs()) {
                        throw new IOException("cannot create directory: " + rel);
                    }
                    zis.closeEntry();
                    continue;
                }

                File parent = outFile.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException("cannot create directory: " + parent.getName());
                }

                byte[] buffer = new byte[8192];
                int read;
                try (OutputStream os = new FileOutputStream(outFile)) {
                    while ((read = zis.read(buffer)) != -1) {
                        if (cancelled) {
                            throw new CancelledException();
                        }
                        totalBytes += read;
                        if (totalBytes > MAX_UNCOMPRESSED_BYTES) {
                            throw new IOException("archive expands beyond limit");
                        }
                        os.write(buffer, 0, read);
                    }
                }
                zis.closeEntry();
            }
        }
    }

    private static boolean hasDotDotSegment(String path) {
        int start = 0;
        while (start <= path.length()) {
            int end = path.indexOf('/', start);
            if (end < 0) {
                end = path.length();
            }
            String segment = path.substring(start, end);
            if ("..".equals(segment)) {
                return true;
            }
            if (end == path.length()) {
                break;
            }
            start = end + 1;
        }
        return false;
    }

    // ==================== 状态通知 ====================

    private static void setState(int state, String error) {
        currentState = state;
        lastError = error;
        notifyState(state, error);
    }

    private static void notifyState(int state, String error) {
        for (Listener l : LISTENERS) {
            try {
                l.onStateChanged(state, error);
            } catch (Exception ignored) {
            }
        }
    }

    private static void notifyProgress(long downloaded, long total) {
        for (Listener l : LISTENERS) {
            try {
                l.onProgress(downloaded, total);
            } catch (Exception ignored) {
            }
        }
    }

    private static void fail(String error) {
        currentState = STATE_FAILED;
        lastError = error;
        notifyState(STATE_FAILED, error);
    }

    /** 内部取消信号 */
    private static class CancelledException extends RuntimeException {
    }
}

