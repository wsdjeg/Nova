package net.wsdjeg.nova.core;

/**
 * core 模块的日志入口（替代 android.util.Log）
 *
 * API 层原本直接调用 android.util.Log，迁到 core 后改为调用这里，
 * 由 {@link Platform#log} 落到各端：
 * - Android：NovaLog（App 内日志查看器 + logcat）
 * - 桌面端：stderr / 文件
 *
 * 方法签名与 android.util.Log 一致，所以调用点只需要替换 import。
 */
public final class Log {

    private Log() {
    }

    public static void v(String tag, String msg) {
        Platforms.get().log(Platform.VERBOSE, tag, msg, null);
    }

    public static void v(String tag, String msg, Throwable t) {
        Platforms.get().log(Platform.VERBOSE, tag, msg, t);
    }

    public static void d(String tag, String msg) {
        Platforms.get().log(Platform.DEBUG, tag, msg, null);
    }

    public static void d(String tag, String msg, Throwable t) {
        Platforms.get().log(Platform.DEBUG, tag, msg, t);
    }

    public static void i(String tag, String msg) {
        Platforms.get().log(Platform.INFO, tag, msg, null);
    }

    public static void i(String tag, String msg, Throwable t) {
        Platforms.get().log(Platform.INFO, tag, msg, t);
    }

    public static void w(String tag, String msg) {
        Platforms.get().log(Platform.WARN, tag, msg, null);
    }

    public static void w(String tag, String msg, Throwable t) {
        Platforms.get().log(Platform.WARN, tag, msg, t);
    }

    public static void e(String tag, String msg) {
        Platforms.get().log(Platform.ERROR, tag, msg, null);
    }

    public static void e(String tag, String msg, Throwable t) {
        Platforms.get().log(Platform.ERROR, tag, msg, t);
    }
}

