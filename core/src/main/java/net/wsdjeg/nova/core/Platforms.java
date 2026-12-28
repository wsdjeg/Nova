package net.wsdjeg.nova.core;

import java.io.PrintStream;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Platform 的注册表
 *
 * Android 端在 NovaApplication#onCreate 里注册 AndroidPlatform（Handler + NovaLog），
 * 桌面端在 main() 里注册 JavaFX 实现。没有注册时使用 {@link FallbackPlatform}：
 * post 直接在当前线程执行、日志写 stderr，仅用于单元测试或无 UI 的批处理场景——
 * 它不保证「主线程单线程」语义，所以正式运行的端必须注册自己的实现。
 */
public final class Platforms {

    private static volatile Platform instance;

    private Platforms() {
    }

    /** 当前生效的平台实现（永远不会返回 null） */
    public static Platform get() {
        Platform p = instance;
        return p != null ? p : FallbackPlatform.INSTANCE;
    }

    /** 注册平台实现；传 null 表示恢复默认实现（测试用） */
    public static void set(Platform platform) {
        instance = platform;
    }

    /** 兜底实现：无 UI 环境使用 */
    private static final class FallbackPlatform implements Platform {

        static final FallbackPlatform INSTANCE = new FallbackPlatform();

        private static volatile ScheduledExecutorService scheduler;

        private static ScheduledExecutorService scheduler() {
            if (scheduler == null) {
                synchronized (FallbackPlatform.class) {
                    if (scheduler == null) {
                        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                            Thread t = new Thread(r, "nova-platform-timer");
                            t.setDaemon(true);
                            return t;
                        });
                    }
                }
            }
            return scheduler;
        }

        @Override
        public void post(Runnable action) {
            if (action != null) {
                action.run();
            }
        }

        @Override
        public Cancelable postDelayed(Runnable action, long delayMs) {
            if (action == null) {
                return Cancelable.NONE;
            }
            if (delayMs <= 0) {
                action.run();
                return Cancelable.NONE;
            }
            final ScheduledFuture<?> future =
                scheduler().schedule(action, delayMs, TimeUnit.MILLISECONDS);
            return () -> future.cancel(false);
        }

        @Override
        public void log(int level, String tag, String msg, Throwable t) {
            try {
                PrintStream out = level >= WARN ? System.err : System.out;
                StringBuilder sb = new StringBuilder();
                sb.append('[').append(levelName(level)).append("] [").append(tag).append("] ").append(msg);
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
}

