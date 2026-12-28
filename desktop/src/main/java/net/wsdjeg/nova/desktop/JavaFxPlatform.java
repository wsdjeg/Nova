package net.wsdjeg.nova.desktop;

import java.io.PrintStream;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import javafx.application.Platform;

import net.wsdjeg.nova.core.Cancelable;

/**
 * 桌面端的 Platform 实现（JavaFX）
 *
 * 与 AndroidPlatform 语义一致：
 * - post -> Platform.runLater（JavaFX 主线程，同样是单线程）
 * - postDelayed -> 定时器到点后再 runLater（对应 Handler#postDelayed），
 *   返回的 Cancelable 取消底层 ScheduledFuture（对应 Handler#removeCallbacks）
 * - log -> stderr（桌面端没有 logcat）
 *
 * 注册点：DesktopApp#start（必须在任何 ApiClient 调用之前，且此时 Toolkit 已就绪，
 * 否则 Platform.runLater 会抛 IllegalStateException）。
 *
 * 注意：core 的平台接缝也叫 Platform，而 JavaFX 的主线程调度器同样叫 Platform，
 * 两个名字冲突，所以这里**只 import javafx 那个**，core 的接口用全限定名写在
 * 类声明上（实现接口后它的 VERBOSE/DEBUG/INFO/WARN/ERROR 常量按继承可直接使用）。
 */
public final class JavaFxPlatform implements net.wsdjeg.nova.core.Platform {

    private static final ScheduledExecutorService TIMER =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "nova-desktop-timer");
                t.setDaemon(true);
                return t;
            });

    @Override
    public void post(Runnable action) {
        if (action == null) {
            return;
        }
        if (Platform.isFxApplicationThread()) {
            action.run();
        } else {
            Platform.runLater(action);
        }
    }

    @Override
    public Cancelable postDelayed(Runnable action, long delayMs) {
        if (action == null) {
            return Cancelable.NONE;
        }
        if (delayMs <= 0) {
            post(action);
            return Cancelable.NONE;
        }
        final ScheduledFuture<?> future = TIMER.schedule(() -> post(action),
                delayMs, TimeUnit.MILLISECONDS);
        return () -> future.cancel(false);
    }

    @Override
    public void log(int level, String tag, String msg, Throwable t) {
        try {
            PrintStream out = level >= WARN ? System.err : System.out;
            StringBuilder sb = new StringBuilder();
            sb.append('[').append(levelName(level)).append("] [").append(tag).append("] ")
                    .append(msg);
            if (t != null) {
                sb.append(" : ").append(t);
            }
            out.println(sb);
        } catch (Throwable ignored) {
            // 日志失败不得影响调用方
        }
    }

    private static String levelName(int level) {
        switch (level) {
            case VERBOSE:
                return "Verbose";
            case DEBUG:
                return "Debug";
            case INFO:
                return "Info";
            case WARN:
                return "Warn";
            case ERROR:
                return "Error";
            default:
                return "Log";
        }
    }
}

