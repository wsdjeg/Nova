package net.wsdjeg.nova;

import android.os.Handler;
import android.os.Looper;

import net.wsdjeg.nova.core.Platform;

/**
 * Android 端的 Platform 实现
 *
 * core 里的 API 层通过 {@link net.wsdjeg.nova.core.Platforms} 调用这里：
 * - post / postDelayed -> 主线程 Handler（与原实现完全一致）
 * - log -> NovaLog（App 内日志查看器 + logcat 透传）
 *
 * 注册点：NovaApplication#onCreate（必须在任何 API 调用之前）。
 */
public final class AndroidPlatform implements Platform {

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    public void post(Runnable action) {
        if (action != null) {
            mainHandler.post(action);
        }
    }

    @Override
    public void postDelayed(Runnable action, long delayMs) {
        if (action != null) {
            mainHandler.postDelayed(action, delayMs);
        }
    }

    @Override
    public void log(int level, String tag, String msg, Throwable t) {
        NovaLog.log(level, tag, msg, t);
    }
}

