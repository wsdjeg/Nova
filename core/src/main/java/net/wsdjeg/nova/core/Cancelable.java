package net.wsdjeg.nova.core;

/**
 * 延迟任务的取消句柄
 *
 * 对应 android.os.Handler#removeCallbacks：ChatStreamHelper 的两处定时器
 * （节流 publish、done 之后的 PERSIST_GRACE_MS 兜底超时）都必须在状态变化时
 * 撤销，否则旧的定时任务会在新状态上再跑一次。
 *
 * Android 端实现 = Handler#removeCallbacks，
 * 桌面端实现 = ScheduledExecutorService 的 ScheduledFuture#cancel。
 */
public interface Cancelable {

    /** 无需取消（立即执行 / 空任务）时返回的占位实现 */
    Cancelable NONE = () -> { };

    void cancel();
}

