package net.wsdjeg.nova.core;

/**
 * 平台接缝（Platform seam）
 *
 * 纯 Java 的 core 模块不能引用 android.os.Handler / android.util.Log，
 * 但 API 层需要两件平台能力：
 *
 *   1. 把回调投递到「主线程」—— Android 是 Handler(Looper.getMainLooper())，
 *      桌面端是 Platform.runLater，二者都是单线程，语义一致
 *   2. 写日志 —— Android 走 NovaLog（内部透传 logcat），桌面端走 stderr / 文件
 *
 * 实现由各端提供（Android 见 :app 的 AndroidPlatform，注册在 NovaApplication#onCreate），
 * 也可以直接注入到 ApiConfig，便于测试替换。
 */
public interface Platform {

    // 与 android.util.Log / NovaLog 保持一致的级别数值
    int VERBOSE = 2;
    int DEBUG = 3;
    int INFO = 4;
    int WARN = 5;
    int ERROR = 6;

    /** 投递到主线程执行（等价于 Handler(Looper.getMainLooper()).post） */
    void post(Runnable action);

    /**
     * 延迟投递到主线程执行（等价于 Handler.postDelayed）
     *
     * @return 可取消句柄（等价于 Handler.removeCallbacks(action)）
     */
    Cancelable postDelayed(Runnable action, long delayMs);

    /** 写一条日志，任何实现都不应向外抛出异常 */
    void log(int level, String tag, String msg, Throwable t);
}

