package net.wsdjeg.nova;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import net.wsdjeg.nova.api.StreamSubscription;
import net.wsdjeg.nova.core.Cancelable;
import net.wsdjeg.nova.core.Log;
import net.wsdjeg.nova.core.Platform;
import net.wsdjeg.nova.core.Platforms;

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
 *   交给各端 UI 作为「尾部临时项」渲染
 * - 每次 publish 都新建 Message 对象：DiffUtil 保存的是对象引用，
 *   原地修改会让新旧列表看到同一内容而检测不到变化
 * - 高频 delta 以 PUBLISH_THROTTLE_MS 合并，避免每个分片都重算 diff
 * - SSE 与 3 秒轮询并存：SSE 失败（503 / 401 / 断线）时静默退回轮询，
 *   不会影响既有的消息刷新链路
 *
 * done 之后的「冻结」（解决回复闪一下消失）：
 * done {complete:true} 只说明服务端**已经落库**，Nova 侧还差两次网络往返
 * （GET /sessions/{id} -> GET /messages?since=N）才能把正式消息拉进列表。
 * 若收到 done 就立刻丢掉尾部项，这两次往返之间列表里既没有尾部项、
 * 也没有历史消息 —— 整条回复会消失一瞬间再回来（「闪一下」）。
 * 因此 persisted=true 时这里不丢尾部项，而是把它**冻结**成最终文本继续渲染：
 * - 冻结期间缓冲区保留（buildMessage 能复现同一份内容），
 *   Message 标记 streamSettled=true，思考卡片标题回落为「思考过程」
 * - 稳定 key 不变（仍是 stream:<session>:content），DiffUtil 只做内容更新，
 *   视觉上没有删除 / 插入跳动
 * - 历史消息真的到达时由 {@link #clearBuffer()} 收尾（各端在
 *   「新消息已追加且流式仍在」时调用），这是唯一的正常释放路径
 * - 若下一次刷新没带回这条消息（网络抖动 / 指纹判定已存在），
 *   PERSIST_GRACE_MS 后兜底丢弃，绝不与历史消息长期并存
 * - 冻结期间收到新的 delta / snapshot 内容，说明服务端已开始新一轮
 *   （如工具轮次结束后的续写），立即释放冻结，由新内容接管同一个尾部项
 *
 * 线程模型：
 * 本类不含任何平台 API —— 定时器与回调投递都走 {@link Platform}（core 的平台
 * 接缝）。Android 端注册的是 Handler(Looper.getMainLooper())，桌面端注册各自的
 * UI 线程调度器，因此「所有方法只在主线程调用」这一前提在两端都成立。
 * postDelayed 返回的 {@link Cancelable} 对应原来的 Handler#removeCallbacks：
 * 节流 publish 与 PERSIST_GRACE_MS 兜底超时都必须在状态变化时撤销。
 *
 * 日志：
 * - 统一写入 core 的 {@link Log}（tag = "SSE"）；Android 端经 NovaLog 透传
 *   logcat，可在 App 内日志查看器按 "SSE" 过滤，验证订阅是否建立、
 *   事件是否到达、本轮是否正常落库
 */
public class ChatStreamHelper {
    private static final String TAG = "SSE";

    /** 流式 UI 更新合并间隔（毫秒） */
    private static final long PUBLISH_THROTTLE_MS = 80L;
    /** 每累计这么多 delta 记录一次进度（避免高频帧刷满日志缓冲） */
    private static final int DELTA_LOG_INTERVAL = 50;
    /**
     * done(complete=true) 之后等待历史消息落地的兜底超时（毫秒）
     *
     * 正常路径由 clearBuffer() 收尾（历史消息已追加），这里只防「刷新没带回
     * 这条消息」的极端情况，避免冻结的尾部项与历史消息长期并存。
     */
    private static final long PERSIST_GRACE_MS = 10000L;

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
    private final Platform mainThread = Platforms.get();

    private StreamSubscription subscription;
    private boolean running;
    private boolean publishScheduled;
    /** 节流 publish 的定时器句柄（等价于 Handler#removeCallbacks 的目标） */
    private Cancelable publishTimer;
    /** PERSIST_GRACE_MS 兜底超时的定时器句柄 */
    private Cancelable frozenTimer;

    // 未完成内容缓冲
    private final StringBuilder content = new StringBuilder();
    private final StringBuilder reasoning = new StringBuilder();
    private final Map<Integer, String> toolNames = new TreeMap<>();
    private final Map<Integer, StringBuilder> toolArgs = new TreeMap<>();
    private long createdAt = System.currentTimeMillis() / 1000;
    private boolean hasBuffer;

    // done(complete=true) 已到达、但历史消息还没拉到时，尾部项处于「冻结」状态
    private boolean frozen;

    // 诊断计数（仅主线程访问）
    private int eventCount;
    private int deltaCount;
    private int publishCount;

    private final Runnable publishRunnable = () -> {
        publishScheduled = false;
        publishTimer = null;
        publish();
    };

    // 必须在构造函数里创建：它要读 final 字段 callback，
    // 而字段初始化器早于构造函数体执行，Java 会判定 callback "可能未初始化"
    private final Runnable frozenTimeoutRunnable;

    public ChatStreamHelper(ApiClient apiClient, String sessionId, Callback callback) {
        this.apiClient = apiClient;
        this.sessionId = sessionId;
        this.callback = callback;
        this.frozenTimeoutRunnable = () -> {
            if (!frozen) {
                return;
            }
            frozenTimer = null;
            Log.w(TAG, "persist grace timeout, drop frozen tail");
            frozen = false;
            clearLocalBuffer();
            if (this.callback != null) {
                this.callback.onStreamingMessage(null);
            }
        };
    }

    /**
     * 启动订阅（幂等）
     */
    public void start() {
        if (running) {
            return;
        }
        if (apiClient == null || sessionId == null || sessionId.isEmpty()) {
            Log.w(TAG, "cannot start: session or api client unavailable");
            callback.onStreamUnavailable("session or api client unavailable");
            return;
        }
        running = true;
        eventCount = 0;
        deltaCount = 0;
        publishCount = 0;
        cancelFrozen();
        clearLocalBuffer();
        Log.i(TAG, "start streaming, session=" + sessionId);
        subscription = apiClient.createStreamSubscription(sessionId, new StreamSubscription.Listener() {
            @Override
            public void onOpen() {
                Log.i(TAG, "connected, waiting for events, session=" + sessionId);
            }

            @Override
            public void onEvent(StreamEvent event) {
                if (!running) {
                    return;
                }
                eventCount++;
                if (eventCount == 1) {
                    Log.i(TAG, "first event arrived: " + event.type);
                }
                handleEvent(event);
            }

            @Override
            public void onError(int httpCode, String error) {
                Log.w(TAG, "error " + httpCode + ": " + error);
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
            Log.d(TAG, "stop streaming, session=" + sessionId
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
     *
     * 这是冻结尾部项唯一的正常释放路径：历史消息落地后由上层调用。
     */
    public void clearBuffer() {
        cancelFrozen();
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
                Log.i(TAG, "partial response, keep buffer, length=" + event.contentLength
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
            // 断线重连拿到的这份空快照就是权威状态，必须清掉本地残留缓冲。
            // 但尾部项若正处于「已落库待落地」的冻结状态，这份空快照只是确认
            // 该轮确实结束了 —— 此时清掉会重现「回复闪一下消失」，所以保留冻结。
            if (frozen) {
                Log.d(TAG, "empty snapshot while frozen, keep frozen tail");
                return;
            }
            Log.d(TAG, "empty snapshot, clear buffer");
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
            Log.d(TAG, "snapshot without matching session, ignored");
            return;
        }

        String newContent = snapshot.content != null ? snapshot.content : "";
        String newReasoning = snapshot.reasoningContent != null
            ? snapshot.reasoningContent : "";
        boolean empty = newContent.isEmpty() && newReasoning.isEmpty();

        if (empty && !snapshot.inProgress) {
            // 会话已不在生成中且没有任何未完成文本：上一轮已结束。
            // 冻结中同样保留（历史消息是否到达由 clearBuffer / 超时决定）
            if (frozen) {
                Log.d(TAG, "settled empty snapshot while frozen, keep frozen tail");
                return;
            }
            Log.d(TAG, "empty snapshot, clear buffer");
            clearBuffer();
            return;
        }

        // 服务端又有了新的未完成内容（新一轮开始，或断线重连补齐）：
        // 冻结的旧尾部项作废，由新内容接管同一个尾部项
        releaseFrozen();

        content.setLength(0);
        reasoning.setLength(0);
        // snapshot 是订阅时刻的权威状态，但协议里不含已流式产生的 tool_call，
        // 因此清空工具缓冲，避免断线重连后把上一轮的参数残留下来
        toolNames.clear();
        toolArgs.clear();
        content.append(newContent);
        reasoning.append(newReasoning);

        hasBuffer = !empty;

        Log.i(TAG, "snapshot applied: inProgress=" + snapshot.inProgress
                + ", contentLen=" + content.length()
                + ", reasoningLen=" + reasoning.length());

        schedulePublish();
    }

    /**
     * delta：追加正文或思考过程增量
     */
    private void applyDelta(StreamEvent event) {
        if (event.content != null && !event.content.isEmpty()) {
            releaseFrozen();
            content.append(event.content);
            hasBuffer = true;
        } else if (event.reasoningContent != null && !event.reasoningContent.isEmpty()) {
            releaseFrozen();
            reasoning.append(event.reasoningContent);
            hasBuffer = true;
        } else {
            return;
        }
        deltaCount++;
        if (deltaCount == 1) {
            Log.d(TAG, "first delta appended, contentLen=" + content.length());
        } else if (deltaCount % DELTA_LOG_INTERVAL == 0) {
            Log.v(TAG, "delta progress: count=" + deltaCount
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
        boolean named = event.name != null && !event.name.isEmpty();
        if (!named && event.argumentsDelta == null) {
            return;
        }
        // 先释放冻结再累积：releaseFrozen() 会清掉上一轮（已落库）的缓冲，
        // 若反过来先累积就会被自己清掉，新一轮的工具调用凭空丢失
        releaseFrozen();
        if (named) {
            toolNames.put(index, event.name);
            Log.d(TAG, "tool_call started: index=" + index + ", name=" + event.name);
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
     * - complete=true 且未 aborted：内容已落库。**不丢尾部项**，而是冻结成
     *   最终文本继续渲染，等下一次刷新把正式消息拉进历史后再由
     *   {@link #clearBuffer()} 收尾（否则两次网络往返之间回复会闪一下消失）
     * - 否则：被停止 / 连接失败，部分文本作废，立即清除尾部项
     */
    private void finishRound(StreamEvent event) {
        boolean persisted = event.complete && !event.aborted;
        Log.i(TAG, "done: persisted=" + persisted + ", complete=" + event.complete
            + ", aborted=" + event.aborted + ", finish=" + event.finishReason
            + ", toolCalls=" + event.toolCalls + ", events=" + eventCount
            + ", publishes=" + publishCount);
        if (persisted && applyDonePayload(event)) {
            freezeTail();
        } else {
            cancelFrozen();
            clearLocalBuffer();
            if (callback != null) {
                callback.onStreamingMessage(null);
            }
        }
        if (callback != null) {
            callback.onStreamCompleted(persisted);
        }
    }

    /**
     * 用 done 帧携带的全文校正缓冲
     *
     * done 的 content / reasoning_content 是服务端最终落库的全文，
     * 比本地累积的 delta 更权威（中途订阅、丢帧、max_tokens 续写都可能
     * 让本地缓冲缺内容）。字段缺省时保持本地缓冲不变。
     *
     * @return true 表示有可渲染的内容可以冻结尾部项
     */
    private boolean applyDonePayload(StreamEvent event) {
        if (event.content != null && !event.content.isEmpty()) {
            content.setLength(0);
            content.append(event.content);
            hasBuffer = true;
        }
        if (event.reasoningContent != null && !event.reasoningContent.isEmpty()) {
            reasoning.setLength(0);
            reasoning.append(event.reasoningContent);
            hasBuffer = true;
        }
        return hasBuffer;
    }

    /**
     * 冻结尾部项：保留缓冲，派发一份「已定稿」的流式快照
     *
     * 与增量 publish 的区别只有两点：Message 标记 streamSettled=true
     * （思考卡片标题回落为「思考过程」），并启动 PERSIST_GRACE_MS 兜底超时。
     * 同时取消尚未执行的 publish，避免它用未定稿快照覆盖定稿视图。
     */
    private void freezeTail() {
        frozen = true;
        cancelPublish();
        cancelFrozenTimer();
        frozenTimer = mainThread.postDelayed(frozenTimeoutRunnable, PERSIST_GRACE_MS);

        Message message = buildMessage();
        if (message != null) {
            message.setStreamSettled(true);
        }
        Log.d(TAG, "freeze tail until history arrives, contentLen=" + content.length()
                + ", reasoningLen=" + reasoning.length());
        if (callback != null) {
            callback.onStreamingMessage(message);
        }
    }

    /**
     * 释放冻结状态：服务端又开始推新内容（新一轮 / 工具轮次后的续写）
     *
     * 冻结的那一轮**已经落库**，因此这里必须连缓冲一起清掉 —— 否则新一轮的
     * delta 会累加到上一轮全文的末尾，尾部项变成「上一轮 + 新一轮」的拼接文本，
     * 而上一轮同时也在历史消息里，重复显示。
     *
     * 不派发 null：尾部项的清除由随后的 publish / clearBuffer 负责，
     * 避免中间态导致列表项被删除再插入（稳定 key 始终是 stream:<session>:content）。
     */
    private void releaseFrozen() {
        if (!frozen) {
            return;
        }
        Log.d(TAG, "release frozen tail: new stream content arrived");
        cancelFrozen();
        clearLocalBuffer();
    }

    private void cancelFrozen() {
        frozen = false;
        cancelFrozenTimer();
    }

    private void cancelFrozenTimer() {
        if (frozenTimer != null) {
            frozenTimer.cancel();
            frozenTimer = null;
        }
    }

    /**
     * SSE 永久不可用：停止订阅，交由上层继续轮询
     */
    private void markUnavailable(String reason) {
        Log.w(TAG, "unavailable, fallback to polling: " + reason);
        running = false;
        if (subscription != null) {
            subscription.stop();
            subscription = null;
        }
        cancelFrozen();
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
        publishTimer = mainThread.postDelayed(publishRunnable, PUBLISH_THROTTLE_MS);
    }

    /** 撤销尚未执行的 publish（冻结 / 清空缓冲时必须调用） */
    private void cancelPublish() {
        if (publishTimer != null) {
            publishTimer.cancel();
            publishTimer = null;
        }
        publishScheduled = false;
    }

    private void publish() {
        if (!running || frozen) {
            // 冻结期间不覆盖定稿快照（streamSettled 必须保持为 true）
            return;
        }
        Message message = buildMessage();
        if (message != null) {
            publishCount++;
            if (publishCount == 1) {
                Log.d(TAG, "first streaming render, contentLen=" + content.length());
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
        cancelPublish();
    }
}

