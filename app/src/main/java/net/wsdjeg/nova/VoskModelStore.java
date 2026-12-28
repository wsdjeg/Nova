package net.wsdjeg.nova;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Vosk 离线语音模型目录的状态与校验
 *
 * 模型不再随 APK 分发（42 MB 的 zip 会一直占着安装包体积，而多数用户根本
 * 用不到本地识别 —— 默认的 VOICE_AUTO 优先走服务端 POST /asr）。首次真正
 * 用到本地识别时由 {@link VoskModelDownloader} 按需下载到下面的目录：
 *
 *   /sdcard/Android/data/net.wsdjeg.nova/files/vosk-model/
 *
 * 这个路径与旧版「从 assets 复制」时代完全一致，所以升级时已经存在的模型
 * 不需要重新下载：{@link #isReady(Context)} 只认「必需文件是否齐全」，
 * marker 文件缺失（旧版复制的目录）也照样算就绪。
 *
 * 本类只负责「这个目录是否可用 / 版本 / 占用 / 删除 / 摘要计算」，不联网、
 * 不下载 —— 下载与解压在 {@link VoskModelDownloader}。
 */
public class VoskModelStore {

    /** 模型 ID（与官方模型表一致） */
    public static final String MODEL_ID = "vosk-model-small-cn-0.22";

    /** 模型版本：marker 里记的就是它，与当前期望不一致视为需要重新下载 */
    public static final String MODEL_VERSION = "0.22";

    /** 官方下载地址（唯一来源，不接受任何运行时指定的 URL） */
    public static final String MODEL_URL =
            "https://alphacephei.com/vosk/models/vosk-model-small-cn-0.22.zip";

    /** zip 的精确字节数：下载完成后必须严格相等，防止截断包被当成完整包 */
    public static final long MODEL_ZIP_BYTES = 43_898_754L;

    /** zip 的 SHA-256（小写十六进制）：校验通过才解压安装 */
    public static final String MODEL_SHA256 =
            "3af8b0e7e0f835ae9d414ce5df580237a3cfb08d586c9fbbb0f7ff29ad5b14ba";

    /**
     * 解压后必须存在的相对路径
     *
     * 缺任何一个都说明目录不完整（解压中断 / 被清理工具删过 / 旧版复制失败），
     * 此时算「未就绪」，由下载流程重新安装。
     */
    private static final String[] REQUIRED_FILES = {
            "am/final.mdl",
            "conf/mfcc.conf",
            "conf/model.conf",
            "graph/HCLr.fst",
            "graph/Gr.fst"
    };

    /** 模型目录名（放在应用外部存储下，与旧版 assets 复制路径保持一致） */
    private static final String MODEL_DIR_NAME = "vosk-model";

    /** 解压临时目录名（与模型目录同级，保证 rename 是同一卷内的原子操作） */
    private static final String TMP_DIR_NAME = "vosk-model.tmp";

    /** 下载中的断点续传文件（放 cacheDir，应用被清理时自动回收） */
    private static final String PART_FILE_NAME = "vosk-model.zip.part";

    /** 就绪标记文件：写入模型版本与文件数，避免解压到一半的目录被当成可用 */
    private static final String MARKER_NAME = ".nova-model";

    /**
     * 解压后的预估体积（zip 42 MB → 展开约 70 MB）
     *
     * 下载前用它 + zip 大小做可用空间检查，留足余量。
     */
    public static final long EXPECTED_INSTALLED_BYTES = 140L * 1024 * 1024;

    private VoskModelStore() {
    }

    // ==================== 路径 ====================

    /**
     * 模型目录：优先应用专属外部存储（无需存储权限），不可用时降级到内部存储
     */
    public static File getModelDir(Context context) {
        File base = context.getExternalFilesDir(null);
        if (base == null) {
            base = context.getFilesDir();
        }
        return new File(base, MODEL_DIR_NAME);
    }

    /** 解压临时目录（与模型目录同级，rename 才能原子落位） */
    public static File getTmpDir(Context context) {
        File modelDir = getModelDir(context);
        File parent = modelDir.getParentFile();
        return parent != null
                ? new File(parent, TMP_DIR_NAME)
                : new File(context.getFilesDir(), TMP_DIR_NAME);
    }

    /** 断点续传的 zip 文件（cacheDir 下） */
    public static File getPartFile(Context context) {
        return new File(context.getCacheDir(), PART_FILE_NAME);
    }

    // ==================== 状态判定 ====================

    /**
     * 模型是否就绪（可直接 new Model(path)）
     *
     * 判定条件：目录存在 + 必需文件齐全 + （marker 存在时版本与当前一致）。
     * marker 缺失不阻塞：那正是旧版从 assets 复制出来的目录，不需要重下。
     */
    public static boolean isReady(Context context) {
        File modelDir = getModelDir(context);
        if (!modelDir.isDirectory()) {
            return false;
        }
        String marker = readMarker(modelDir);
        if (marker != null && !marker.startsWith(MODEL_VERSION)) {
            // 版本不符（模型升级过）→ 需要重新下载
            return false;
        }
        return hasRequiredFiles(modelDir);
    }

    /** 目录里必需的文件是否齐全 */
    public static boolean hasRequiredFiles(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return false;
        }
        for (String rel : REQUIRED_FILES) {
            File f = new File(dir, rel);
            if (!f.isFile() || f.length() == 0) {
                return false;
            }
        }
        return true;
    }

    // ==================== marker ====================

    /** 写 marker：版本 + 文件总数（文件数只是诊断信息，判定就绪只看版本） */
    public static void writeMarker(File dir) {
        if (dir == null) {
            return;
        }
        String content = MODEL_VERSION + "\nfiles=" + countFiles(dir) + "\n";
        java.io.FileOutputStream fos = null;
        try {
            fos = new java.io.FileOutputStream(new File(dir, MARKER_NAME));
            fos.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            fos.flush();
        } catch (IOException e) {
            // marker 只是加速与诊断用的，写失败不影响「模型可用」
            android.util.Log.w("VoskModelStore", "Failed to write marker", e);
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    /** 读 marker（不存在返回 null） */
    public static String readMarker(File dir) {
        File marker = new File(dir, MARKER_NAME);
        if (!marker.isFile()) {
            return null;
        }
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(marker);
            byte[] buf = new byte[128];
            int read = fis.read(buf);
            if (read <= 0) {
                return null;
            }
            return new String(buf, 0, read, java.nio.charset.StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return null;
        } finally {
            if (fis != null) {
                try {
                    fis.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    // ==================== 占用 / 删除 ====================

    /** 模型目录当前占用的字节数（目录不存在时返回 0） */
    public static long getDiskUsage(Context context) {
        return sizeOf(getModelDir(context));
    }

    /** 递归统计目录大小 */
    public static long sizeOf(File file) {
        if (file == null || !file.exists()) {
            return 0L;
        }
        if (file.isFile()) {
            return file.length();
        }
        File[] children = file.listFiles();
        if (children == null) {
            return 0L;
        }
        long total = 0L;
        for (File child : children) {
            total += sizeOf(child);
        }
        return total;
    }

    /**
     * 删除模型（含临时目录与未完成的下载文件）
     *
     * 设置页「删除」按钮调用；下载器的 cancel 不会删模型，只删 .part 由下载器管。
     */
    public static void delete(Context context) {
        deleteRecursive(getModelDir(context));
        deleteRecursive(getTmpDir(context));
        File part = getPartFile(context);
        if (part.exists()) {
            part.delete();
        }
    }

    /** 递归删除（文件 / 目录 / 不存在都安全） */
    public static void deleteRecursive(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        file.delete();
    }

    private static int countFiles(File dir) {
        int count = 0;
        File[] children = dir.listFiles();
        if (children == null) {
            return 0;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                count += countFiles(child);
            } else {
                count++;
            }
        }
        return count;
    }

    // ==================== 摘要 / 格式化 ====================

    /** 计算文件的 SHA-256（小写十六进制；失败返回 null） */
    public static String sha256Hex(File file) {
        InputStream in = null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            in = new FileInputStream(file);
            byte[] buf = new byte[32 * 1024];
            int read;
            while ((read = in.read(buf)) != -1) {
                md.update(buf, 0, read);
            }
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format(Locale.US, "%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    /** 文件大小的人类可读形式（42.0 MB / 512.0 KB / 128 B） */
    public static String formatSize(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        if (bytes >= 1024L) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return bytes + " B";
    }
}

