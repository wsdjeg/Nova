package net.wsdjeg.nova;

import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import net.wsdjeg.nova.api.StreamSubscription;

/**
 * 当前会话 SSE 流式订阅辅助
 *
 * 背景：
 * chat.nvim 新增了 SSE 接口（GET /sessions/{id}/stream），
 * 推送 in_progress 会话尚未写入历史的 assistant 输出。Nova 订阅当前会话：
 * - snapshot：订阅瞬间的全量未完成文本（中途接入也能补齐已产出内容）
 * - delta：正文 / reasoning_content 文本增量
 * - tool_call：工具调用名称与参数增量（按 index 累积）
 * - partial：被 max_tokens 截断后自动续写（保留缓冲）
 * - done：本轮结束；complete=true 表示已落库，aborted=true 表示被中止
 *
 * 设计要点：
 * - 只在一份缓冲区里累积，由 {@link #publish()} 生成快照 Message，
 *   交给 MessageAdapter#setStreamingMessage 作为"尾部临时项"渲染
 * - 每次 publish 都新建 Message 对象：DiffUtil 保存的是对象引用，
 *   原地修改会让新旧列表看到同一内容而检测不到变化
 * - 高频 delta 以 PUBLISH_THROTTLE_MS 合并，避免每个分片都重算 diff
 * - SSE 与 3 秒轮询并存：SSE 失败（503 / 401 / 断线）时静默退回轮询，
 *   不会影响既有的消息刷新链路
 *
 * 日志：
 * - 统一写入 NovaLog（tag = "SSE"），可在 App 内日志查看器按 "SSE" 过滤，
 *   验证订阅是否建立、事件是否到达、本轮是否正常落库
 */
public class ChatStreamHelper {
    private static final String TAG = "SSE";

    /** 流式 UI 更新合并间隔（毫秒） */
    private static final long PUBLISH_THROTTLE_MS = 80L;
    /** 每累计这么多 delta 记录一次进度（避免高频帧刷满日志缓冲） */
    private static final int DELTA_LOG_INTERVAL = 50;

    /**
     * 流式状态回调，均在主线程触发
     */
    public interface Callback {
        /**
         * 流式内容更新
         *
         * @param message 最新的未完成内容快照；null 表示清空（已落库 / 已中止）
         */
        void onStreamingMessage(Message message);

        /**
         * 本轮生成结束
         *
         * @param persisted true 表示内容已写入会话历史，false 表示被停止或连接失败
         */
        void onStreamCompleted(boolean persisted);

        /**
         * SSE 不可用（服务端关闭流式、超出订阅上限、密钥错误、会话不存在等）
         * 此时应继续保持轮询，不再重试订阅
         */
        void onStreamUnavailable(String reason);
    }

    private final ApiClient apiClient;
    private final String sessionId;
    private final Callback callback;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private StreamSubscription subscription;
    private boolean running;
    private boolean publishScheduled;

    // 未完成内容缓冲
    private final StringBuilder content = new StringBuilder();
    private final StringBuilder reasoning = new StringBuilder();
    private final Map<Integer, String> toolNames = new TreeMap<>();
    private final Map<Integer, StringBuilder> toolArgs = new TreeMap<>();
    private long createdAt = System.currentTimeMillis() / 1000;
    private boolean hasBuffer;

    // 诊断计数（仅主线程访问）
    private int eventCount;
    private int deltaCount;
    private int publishCount;

    private final Runnable publishRunnable = () -> {
        publishScheduled = false;
        publish();
    };

    public ChatStreamHelper(ApiClient apiClient, String sessionId, Callback callback) {
        this.apiClient = apiClient;
        this.sessionId = sessionId;
        this.callback = callback;
    }

    /**
     * 启动订阅（幂等）
     */
    public void start() {
        if (running) {
            return;
        }
        if (apiClient == null || sessionId == null || sessionId.isEmpty()) {
            NovaLog.w(TAG, "cannot start: session or api client unavailable");
            callback.onStreamUnavailable("session or api client unavailable");
            return;
        }
        running = true;
        eventCount = 0;
        deltaCount = 0;
        publishCount = 0;
        clearLocalBuffer();
        NovaLog.i(TAG, "start streaming, session=" + sessionId);
        subscription = apiClient.createStreamSubscription(sessionId, new StreamSubscription.Listener() {
            @Override
            public void onOpen() {
                NovaLog.i(TAG, "connected, waiting for events, session=" + sessionId);
            }

            @Override
            public void onEvent(StreamEvent event) {
                if (!running) {
                    return;
                }
                eventCount++;
                if (eventCount == 1) {
                    NovaLog.i(TAG, "first event arrived: " + event.type);
                }
                handleEvent(event);
            }

            @Override
            public void onError(int httpCode, String error) {
                NovaLog.w(TAG, "error " + httpCode + ": " + error);
                if (httpCode == 400 || httpCode == 401 || httpCode == 403
                        || httpCode == 404 || httpCode == 503) {
                    markUnavailable(error);
                }
            }
        });
        subscription.start();
    }

    /**
     * 停止订阅并清空未完成内容（页面不可见 / 销毁时调用）
     */
    public void stop() {
        if (running) {
            NovaLog.d(TAG, "stop streaming, session=" + sessionId
                    + " (events=" + eventCount + ", publishes=" + publishCount + ")");
        }
        running = false;
        if (subscription != null) {
            subscription.stop();
            subscription = null;
        }
        clearBuffer();
    }

    /**
     * 丢弃当前流式缓冲（历史已追加新消息 / 会话被清空 / 重载时调用）
     */
    public void clearBuffer() {
        clearLocalBuffer();
        if (callback != null) {
            callback.onStreamingMessage(null);
        }
    }

    /**
     * 处理单个 SSE 事件（主线程）
     */
    private void handleEvent(StreamEvent event) {
        if (event == null) {
            return;
        }
        switch (event.type) {
            case StreamEvent.TYPE_SNAPSHOT:
                applySnapshot(event);
                break;
            case StreamEvent.TYPE_DELTA:
                applyDelta(event);
                break;
            case StreamEvent.TYPE_TOOL_CALL:
                applyToolCall(event);
                break;
            case StreamEvent.TYPE_PARTIAL:
                // 被 max_tokens 截断后自动续写：保留缓冲，后续 delta 继续追加
                NovaLog.i(TAG, "partial response, keep buffer, length=" + event.contentLength
                    + ", reason=" + event.finishReason);
                break;
            case StreamEvent.TYPE_DONE:
                finishRound(event);
                break;
            default:
                break;
        }
    }

    /**
     * snapshot：用服务端给出的全量未完成文本覆盖本地缓冲
     */
    private void applySnapshot(StreamEvent event) {
        if (event.snapshots == null || event.snapshots.isEmpty()) {
            // 订阅时刻没有任何未完成内容：说明上一轮已结束（落库或被中止），
            // 断线重连拿到的这份空快照就是权威状态，必须清掉本地残留缓冲
            NovaLog.d(TAG, "empty snapshot, clear buffer");
            clearBuffer();
            return;
        }
        StreamSnapshot snapshot = null;
        for (StreamSnapshot item : event.snapshots) {
            if (item.session == null || item.session.isEmpty()
                    || sessionId.equals(item.session)) {
                snapshot = item;
                break;
            }
        }
        if (snapshot == null) {
            NovaLog.d(TAG, "snapshot without matching session, ignored");
            return;
        }

        content.setLength(0);
        reasoning.setLength(0);
        // snapshot 是订阅时刻的权威状态，但协议里不含已流式产生的 tool_call，
        // 因此清空工具缓冲，避免断线重连后把上一轮的参数残留下来
        toolNames.clear();
        toolArgs.clear();
        content.append(snapshot.content != null ? snapshot.content : "");
        reasoning.append(snapshot.reasoningContent != null ? snapshot.reasoningContent : "");

        boolean empty = content.length() == 0 && reasoning.length() == 0;
        hasBuffer = !empty;

        NovaLog.i(TAG, "snapshot applied: inProgress=" + snapshot.inProgress
                + ", contentLen=" + content.length()
                + ", reasoningLen=" + reasoning.length());

        if (!snapshot.inProgress && empty) {
            // 会话已不在生成中且没有任何未完成文本：清空尾部项
            clearBuffer();
            return;
        }
        schedulePublish();
    }

    /**
     * delta：追加正文或思考过程增量
     */
    private void applyDelta(StreamEvent event) {
        if (event.content != null && !event.content.isEmpty()) {
            content.append(event.content);
            hasBuffer = true;
        } else if (event.reasoningContent != null && !event.reasoningContent.isEmpty()) {
            reasoning.append(event.reasoningContent);
            hasBuffer = true;
        } else {
            return;
        }
        deltaCount++;
        if (deltaCount == 1) {
            NovaLog.d(TAG, "first delta appended, contentLen=" + content.length());
        } else if (deltaCount % DELTA_LOG_INTERVAL == 0) {
            NovaLog.v(TAG, "delta progress: count=" + deltaCount
                    + ", contentLen=" + content.length()
                    + ", reasoningLen=" + reasoning.length());
        }
        schedulePublish();
    }

    /**
     * tool_call：按 index 累积工具名称与参数
     */
    private void applyToolCall(StreamEvent event) {
        int index = event.index;
        if (event.name != null && !event.name.isEmpty()) {
            toolNames.put(index, event.name);
            NovaLog.d(TAG, "tool_call started: index=" + index + ", name=" + event.name);
        }
        if (event.argumentsDelta != null) {
            StringBuilder args = toolArgs.get(index);
            if (args == null) {
                args = new StringBuilder();
                toolArgs.put(index, args);
            }
            args.append(event.argumentsDelta);
        }
        if (toolNames.containsKey(index) || toolArgs.containsKey(index)) {
            hasBuffer = true;
            schedulePublish();
        }
    }

    /**
     * done：本轮结束
     *
     * - complete=true 且未 aborted：内容已落库，清除尾部项并通知刷新历史
     * - 否则：被停止 / 连接失败，部分文本作废，同样清除尾部项
     */
    private void finishRound(StreamEvent event) {
        boolean persisted = event.complete && !event.aborted;
        NovaLog.i(TAG, "done: persisted=" + persisted + ", complete=" + event.complete
            + ", aborted=" + event.aborted + ", finish=" + event.finishReason
            + ", toolCalls=" + event.toolCalls + ", events=" + eventCount
            + ", publishes=" + publishCount);
        clearLocalBuffer();
        if (callback != null) {
            callback.onStreamingMessage(null);
            callback.onStreamCompleted(persisted);
        }
    }

    /**
     * SSE 永久不可用：停止订阅，交由上层继续轮询
     */
    private void markUnavailable(String reason) {
        NovaLog.w(TAG, "unavailable, fallback to polling: " + reason);
        running = false;
        if (subscription != null) {
            subscription.stop();
            subscription = null;
        }
        clearLocalBuffer();
        if (callback != null) {
            callback.onStreamingMessage(null);
            callback.onStreamUnavailable(reason);
        }
    }

    /**
     * 合并高频更新后生成并派发流式快照
     */
    private void schedulePublish() {
        if (publishScheduled) {
            return;
        }
        publishScheduled = true;
        mainHandler.postDelayed(publishRunnable, PUBLISH_THROTTLE_MS);
    }

    private void publish() {
        if (!running) {
            return;
        }
        Message message = buildMessage();
        if (message != null) {
            publishCount++;
            if (publishCount == 1) {
                NovaLog.d(TAG, "first streaming render, contentLen=" + content.length());
            }
        }
        if (callback != null) {
            callback.onStreamingMessage(message);
        }
    }

    /**
     * 用当前缓冲构造流式 Message 快照
     */
    private Message buildMessage() {
        if (!hasBuffer) {
            return null;
        }

        Message message = new Message(content.toString(), "assistant", createdAt);
        if (reasoning.length() > 0) {
            message.setReasoningContent(reasoning.toString());
        }

        List<ToolCall> toolCalls = new ArrayList<>();
        TreeSet<Integer> indices = new TreeSet<>();
        indices.addAll(toolNames.keySet());
        indices.addAll(toolArgs.keySet());
        for (Integer index : indices) {
            String name = toolNames.get(index);
            StringBuilder args = toolArgs.get(index);
            toolCalls.add(new ToolCall(
                "",
                "function",
                new ToolCallFunction(name != null ? name : "",
                    args != null ? args.toString() : "")));
        }
        if (!toolCalls.isEmpty()) {
            message.setToolCalls(toolCalls);
        }

        message.setStreaming(true);
        message.setStreamKey(sessionId);
        return message;
    }

    private void clearLocalBuffer() {
        content.setLength(0);
        reasoning.setLength(0);
        toolNames.clear();
        toolArgs.clear();
        hasBuffer = false;
        createdAt = System.currentTimeMillis() / 1000;
        if (publishScheduled) {
            mainHandler.removeCallbacks(publishRunnable);
            publishScheduled = false;
        }
    }
}

