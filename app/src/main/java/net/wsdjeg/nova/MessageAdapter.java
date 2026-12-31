package net.wsdjeg.nova;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.StaticLayout;
import android.text.method.ArrowKeyMovementMethod;
import android.text.method.LinkMovementMethod;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import androidx.cardview.widget.CardView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;
import io.noties.markwon.AbstractMarkwonPlugin;
import io.noties.markwon.Markwon;
import io.noties.markwon.ext.tasklist.TaskListPlugin;
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin;
import io.noties.markwon.html.HtmlPlugin;
import io.noties.markwon.core.MarkwonTheme;
import io.noties.markwon.MarkwonConfiguration;
import io.noties.markwon.MarkwonSpansFactory;
import org.commonmark.node.Code;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 消息列表适配器
 *
 * 消息类型：
 * - TYPE_USER: 用户消息（蓝色背景，右侧）
 * - TYPE_BOT: AI 消息（灰色背景，左侧）
 * - TYPE_ERROR: 错误消息（浅红色背景，居中，红色文字）
 * - TYPE_NOTICE: UI-only 通知消息（灰色背景，居中，中性文字，如 API key 轮换提示）
 * - TYPE_TOOL_CALL: 工具调用请求（assistant 消息中的 tool_calls）
 * - TYPE_TOOL_RESULT: 工具执行结果（role=tool 的消息，简洁显示）
 * - TYPE_TIME_SEPARATOR: 时间轴节点（独立分隔项，不属于任何消息）
 * - TYPE_ROUND_USAGE: 单次 LLM 请求 token 用量徽标（assistant 消息带 tool_calls 时，
 *   显示在该消息 tool_call 列表之后，保证每一轮请求的 ↑输入 ↓输出 ⚡缓存命中率都可见）
 * - TYPE_REASONING: 思考过程卡片（thinking 模型的 reasoning_content，
 *   作为独立可见项排在正文之前，与正文同样按 Markdown 渲染，
 *   默认折叠 2 行，点击标题行切换展开/收起）
 *
 * 时间轴规则：
 * - 时间是消息流中的独立节点，不在每条消息下方显示时间
 * - 第一条消息之前始终显示一个时间节点
 * - 相邻可见项间隔超过 TIME_SEPARATOR_GAP_MS（约 5 分钟）时，
 *   在两条消息之间插入居中的时间节点
 * - 时间节点根据消息时间自动格式化（今天/昨天/本周/更早/跨年）
 *
 * 稳定标识 (StableKey):
 * 每个 visibleItem 有一个全局唯一稳定的字符串 key，用于：
 * 1. 在刷新后定位同一项（保持滚动位置）
 * 2. 配合 setHasStableIds(true) 让 RecyclerView 识别同一 ViewHolder
 * 3. 作为 DiffUtil.areItemsTheSame 的依据
 *
 * 增量更新（DiffUtil）:
 * - 调用 notifyDataSetChangedWithUpdate() 时不再 notifyDataSetChanged()，
 *   而是计算新旧 visibleItems 的差异，只对变化的位置发出更新事件，
 *   屏幕中部不动的 item 完全不会重新 bind，杜绝闪烁。
 */
public class MessageAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    private static final String TAG = "MessageAdapter";
    private static final int COLLAPSED_LINES = 1;   // 折叠时显示行数
    private static final int EXPANDED_LINES = 10;   // 展开时显示行数
    private static final int COLLAPSED_REASONING_LINES = 2;  // 思考过程折叠时显示行数
    private static final float BASE_LINE_HEIGHT_SP = 18f;   // 基础每行高度(sp)：11sp文字+行距+内边距
    private static final float HEIGHT_SCALE_FACTOR = 1.0f; // 固定高度放大系数（不放大，每行按基础高度计算）

    /** 相邻消息间隔超过该值（5 分钟）时插入时间节点 */
    private static final long TIME_SEPARATOR_GAP_MS = 5L * 60 * 1000;

    private List<Message> messages;
    private List<Object> visibleItems;  // 可以是 Message / ToolCallItem / TimeSeparatorItem / RoundUsageItem / ReasoningItem
    private List<String> visibleKeys;   // 与 visibleItems 一一对应的 stableKey
    private Map<String, Integer> keyToPosition;  // O(1) 查找位置
    private Markwon markwon;
    private Markwon userMarkwon;
    private Context context;
    private int linkColor;

    // 长按弹窗：记录最近一次触摸坐标（屏幕绝对坐标）
    private float lastTouchX;
    private float lastTouchY;

    // 记录展开状态的项 - 改用 stableKey 避免 position 变化时状态错乱
    private Set<String> expandedToolCalls = new HashSet<>();
    private Set<String> expandedToolResults = new HashSet<>();
    private Set<String> expandedReasoning = new HashSet<>();

    // SSE 未完成内容（尚未写入会话历史），作为尾部临时项渲染，
    // 不进入 messages 列表，因此不会影响 ChatActivity 的服务端索引推进逻辑
    private Message streamingMessage;

    // 气泡图片的缩略图加载器（null = 尚未注入，此时气泡只显示文件名标签）
    private SessionImageLoader imageLoader;

    private static final int TYPE_USER = 1;
    private static final int TYPE_BOT = 2;
    private static final int TYPE_ERROR = 3;
    private static final int TYPE_TOOL_CALL = 4;
    private static final int TYPE_TOOL_RESULT = 5;
    private static final int TYPE_TIME_SEPARATOR = 6;
    private static final int TYPE_NOTICE = 7;
    private static final int TYPE_ROUND_USAGE = 8;
    private static final int TYPE_REASONING = 9;

    /**
     * 时间轴节点
     * 独立于用户/assistant/tool 消息的分隔项，不属于任何一条消息
     */
    public static class TimeSeparatorItem {
        public final long timestamp; // 毫秒

        public TimeSeparatorItem(long timestamp) {
            this.timestamp = timestamp;
        }

        public String getDisplayText() {
            return TimeUtils.formatTimelineTime(timestamp);
        }
    }

    /**
     * 单次 LLM 请求的 token 用量徽标显示项
     *
     * assistant 消息携带 tool_calls 时会被拆分为 content / 多个 tool_call
     * 可见项；该次请求的 usage 徽标固定显示在整个 tool_call 列表之后，
     * 标记该轮请求的 token 消耗（↑输入 ↓输出 ⚡缓存命中率）。
     * usage 由 on_complete 标记延迟归属，归属前不生成该显示项。
     */
    public static class RoundUsageItem {
        public final Message parentMessage;

        public RoundUsageItem(Message parentMessage) {
            this.parentMessage = parentMessage;
        }

        public MessageUsage getUsage() {
            return parentMessage.getUsage();
        }
    }

    /**
     * 工具调用的显示项
     * 用于拆分 assistant 消息中的多个 tool_calls
     */
    public static class ToolCallItem {
        public Message parentMessage;
        public ToolCall toolCall;
        public int index;

        public ToolCallItem(Message parentMessage, ToolCall toolCall, int index) {
            this.parentMessage = parentMessage;
            this.toolCall = toolCall;
            this.index = index;
        }

        public long getCreated() {
            return parentMessage.getCreated();
        }

        public String getToolName() {
            return toolCall.function.name;
        }

        public String getArguments() {
            return toolCall.function.arguments;
        }
    }

    /**
     * 思考过程显示项（thinking 模型的 reasoning_content）
     *
     * 与 tool_call / usage 徽标同构：assistant 消息的思考过程被拆分为
     * 独立可见项，排在正文 content 之前，默认折叠若干行，
     * 点击标题行或展开提示可切换折叠状态。
     *
     * 之所以拆成独立项而不塞进消息气泡：
     * - 复用现有 stableKey / DiffUtil / 滚动锚点机制，无额外适配成本
     * - 正文流式增长时不会让思考区块高度反复抖动
     * - 会话内搜索命中思考内容时能精确定位到该区块
     */
    public static class ReasoningItem {
        public final Message parentMessage;

        public ReasoningItem(Message parentMessage) {
            this.parentMessage = parentMessage;
        }

        public String getReasoning() {
            return parentMessage.getReasoningContent();
        }

        public long getCreated() {
            return parentMessage.getCreated();
        }
    }

    /**
     * 该思考项是否仍处于“模型正在思考”的状态
     *
     * 判定条件：SSE 流式推送中，尚无正文 content，且内容尚未定稿。
     * 纯思考阶段 content 为空、只有 reasoning_content，
     * 一旦正文开始输出或消息落库（isStreaming=false），即视为思考结束。
     *
     * 定稿（isStreamSettled）同样算思考结束：done(complete=true) 已到达，
     * 服务端落库完成，只是 Nova 还在等历史消息落地——此时保留尾部项是为了
     * 避免回复闪一下消失，但"思考中…"的标题必须回落，否则会一直停在
     * 思考状态直到历史消息到达（最多 PERSIST_GRACE_MS）。
     *
     * 标题文案与 DiffUtil 内容比较共用这一判定，避免两处逻辑漂移。
     */
    private static boolean isThinking(ReasoningItem item) {
        if (item == null) return false;
        Message parent = item.parentMessage;
        if (parent == null || !parent.isStreaming()) return false;
        if (parent.isStreamSettled()) return false;
        String content = parent.getContent();
        return content == null || content.trim().isEmpty();
    }

    /**
     * 消息长按操作监听器
     * 用于处理复制和删除操作
     */
    public interface OnMessageActionListener {
        /**
         * 复制消息内容
         * @param text 要复制的文本
         */
        void onCopyMessage(String text);

        /**
         * 删除消息
         * @param message 要删除的 Message 对象
         */
        void onDeleteMessage(Message message);
    }

    private OnMessageActionListener actionListener;

    public void setOnMessageActionListener(OnMessageActionListener listener) {
        this.actionListener = listener;
    }

    /**
     * 气泡图片点击监听器（点击缩略图查看大图）
     */
    public interface OnImageClickListener {
        void onImageClick(ImageRef ref);
    }

    private OnImageClickListener imageClickListener;

    public void setOnImageClickListener(OnImageClickListener listener) {
        this.imageClickListener = listener;
    }

    public MessageAdapter(List<Message> messages, Context context) {
        this.messages = messages;
        this.visibleItems = new ArrayList<>();
        this.visibleKeys = new ArrayList<>();
        this.keyToPosition = new HashMap<>();
        this.context = context;
        this.linkColor = ContextCompat.getColor(context, R.color.primary);

        // 启用 stableIds，配合 getItemId() 减少不必要的 ViewHolder 重建
        setHasStableIds(true);

        // 配置 Markdown 标题大小：通过 AbstractMarkwonPlugin 配置主题
        int codeBlockBg = ContextCompat.getColor(context, R.color.code_block_bg);
        int userCodeBlockBg = ContextCompat.getColor(context, R.color.user_code_block_bg);

        // AI 消息的 Markwon（灰色代码块背景，适配浅/深色气泡）
        this.markwon = Markwon.builder(context)
            .usePlugin(new AbstractMarkwonPlugin() {
                @Override
                public void configureTheme(@NonNull MarkwonTheme.Builder builder) {
                    builder.headingTextSizeMultipliers(new float[]{
                        1.14f, // H1 -> 16sp (不超过会话标题)
                        1.07f, // H2 -> 15sp
                        1.00f, // H3 -> 14sp
                        0.93f, // H4 -> 13sp
                        0.86f, // H5 -> 12sp
                        0.79f  // H6 -> 11sp
                    });
                    // 代码块/内联代码背景与工具卡片内容背景保持一致
                    builder.codeBlockBackgroundColor(codeBlockBg);
                    builder.codeBackgroundColor(codeBlockBg);
                    // 缩小无序列表圆点大小（默认 ~12dp 太大）
                    builder.bulletWidth((int) (4 * context.getResources().getDisplayMetrics().density + 0.5f));
                }
                @Override
                public void configureSpansFactory(@NonNull MarkwonSpansFactory.Builder builder) {
                    builder.setFactory(Code.class, (configuration, renderProps) ->
                        new InlineCodeSpan(codeBlockBg, context.getResources().getDisplayMetrics().density));
                }

                @Override
                public void configureConfiguration(@NonNull MarkwonConfiguration.Builder builder) {
                    // 代码块语法高亮：info 里没写语言或语言未登记时原样输出
                    builder.syntaxHighlight(NovaSyntaxHighlight.create(context, false));
                }
            })
            // 必须排在 TablePlugin 之前：预排版时行 span 还没挂 invalidator，
            // 才不会多出一次 view.setText(view.getText()) 的整表重排
            .usePlugin(new TablePremeasurePlugin())
            .usePlugin(NovaTableTheme.createPlugin(context))
            .usePlugin(TaskListPlugin.create(context))
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(HtmlPlugin.create())
            .build();

        // 用户消息的 Markwon（深蓝代码块背景，适配蓝色气泡）
        this.userMarkwon = Markwon.builder(context)
            .usePlugin(new AbstractMarkwonPlugin() {
                @Override
                public void configureTheme(@NonNull MarkwonTheme.Builder builder) {
                    builder.headingTextSizeMultipliers(new float[]{
                        1.14f, 1.07f, 1.00f, 0.93f, 0.86f, 0.79f
                    });
                    builder.codeBlockBackgroundColor(userCodeBlockBg);
                    builder.codeBackgroundColor(userCodeBlockBg);
                    // 缩小无序列表圆点大小（默认 ~12dp 太大）
                    builder.bulletWidth((int) (4 * context.getResources().getDisplayMetrics().density + 0.5f));
                }
                @Override
                public void configureSpansFactory(@NonNull MarkwonSpansFactory.Builder builder) {
                    builder.setFactory(Code.class, (configuration, renderProps) ->
                        new InlineCodeSpan(userCodeBlockBg, context.getResources().getDisplayMetrics().density));
                }

                @Override
                public void configureConfiguration(@NonNull MarkwonConfiguration.Builder builder) {
                    // 蓝底上的代码块用浅色调色板（见 colors.xml 的 syntax_user_*）
                    builder.syntaxHighlight(NovaSyntaxHighlight.create(context, true));
                }
            })
            // 与 AI 消息同样：表格预排版，避免首帧按"零宽 + 单行高"测量造成塌陷
            .usePlugin(new TablePremeasurePlugin())
            .usePlugin(NovaTableTheme.createPlugin(context))
            .usePlugin(TaskListPlugin.create(context))
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(HtmlPlugin.create())
            .build();
        rebuildVisible();
    }

    /**
     * 计算 visibleItem 的稳定唯一 key
     */
    private String computeStableKey(Object item) {
        if (item instanceof TimeSeparatorItem) {
            return "ts:" + ((TimeSeparatorItem) item).timestamp;
        }

        if (item instanceof RoundUsageItem) {
            Message parent = ((RoundUsageItem) item).parentMessage;
            if (parent.getServerIndex() > 0) {
                return "msg:" + parent.getServerIndex() + ":usage";
            }
            // 兜底：服务端索引缺失时用 created + 内容 hash
            int hash = parent.getContent() != null ? parent.getContent().hashCode() : 0;
            return "usage:" + parent.getCreated() + ":" + hash;
        }

        if (item instanceof ReasoningItem) {
            Message parent = ((ReasoningItem) item).parentMessage;
            if (parent.isStreaming()) {
                return "stream:" + streamKeyOf(parent) + ":reasoning";
            }
            if (parent.getServerIndex() > 0) {
                return "msg:" + parent.getServerIndex() + ":reasoning";
            }
            // 兜底：服务端索引缺失时用 created + 内容 hash
            int hash = parent.getReasoningContent() != null
                ? parent.getReasoningContent().hashCode() : 0;
            return "reasoning:" + parent.getCreated() + ":" + hash;
        }

        if (item instanceof ToolCallItem) {
            ToolCallItem tc = (ToolCallItem) item;
            // SSE 流式工具调用没有服务端 ID（id 为空），必须按会话 + 序号生成 key，
            // 否则会退化为 tc_idx:-1:N 这类不稳定 key
            if (tc.parentMessage != null && tc.parentMessage.isStreaming()) {
                return "stream:" + streamKeyOf(tc.parentMessage) + ":tc:" + tc.index;
            }
            String tcId = tc.toolCall != null ? tc.toolCall.id : null;
            if (tcId != null && !tcId.isEmpty()) {
                return "tc:" + tcId;
            }
            // 兜底：用父消息的 serverIndex + 子序号
            int parentIdx = tc.parentMessage.getServerIndex();
            return "tc_idx:" + parentIdx + ":" + tc.index;
        }

        Message msg = (Message) item;

        // SSE 未完成内容：整个会话只占一组固定 key，
        // 内容持续增长时 DiffUtil 只报告内容变化，不会重建视图项
        if (msg.isStreaming()) {
            // 固定使用 :content 后缀：流式过程中 tool_calls 可能中途出现，
            // 若此时才切换 key 会让 DiffUtil 判定为"删除 + 新增"，造成视觉跳动
            return "stream:" + streamKeyOf(msg) + ":content";
        }

        if (msg.isPending()) {
            int hash = msg.getContent() != null ? msg.getContent().hashCode() : 0;
            // 纯图片消息 content 为空，必须把图片引用计入 key，
            // 否则两条纯图 pending 会撞到同一个 stableKey（DiffUtil 认为同一项）
            String imagesPart = msg.hasImages() ? ImageRef.joinPaths(msg.getImages()) : "";
            return "pending:" + msg.getCreated() + ":" + hash + ":" + imagesPart.hashCode();
        }

        if (msg.isNotice()) {
            return "notice:" + msg.getServerIndex() + ":" + msg.getCreated();
        }

        if (msg.isError()) {
            return "err:" + msg.getServerIndex() + ":" + msg.getCreated();
        }

        if (msg.isToolMessage()) {
            String tcId = msg.getToolCallId();
            if (tcId != null && !tcId.isEmpty()) {
                return "tr:" + tcId;
            }
            return "tr_idx:" + msg.getServerIndex();
        }

        // 普通消息（user / assistant content / system）
        // 如果是 assistant 且有 tool_calls，content 部分加 :content 后缀区分
        if (msg.isAssistant() && msg.hasToolCalls()) {
            return "msg:" + msg.getServerIndex() + ":content";
        }
        return "msg:" + msg.getServerIndex();
    }

    /**
     * 流式内容的稳定标识：默认用会话 ID，缺失时退化为固定值
     */
    private static String streamKeyOf(Message msg) {
        String key = msg.getStreamKey();
        return (key == null || key.isEmpty()) ? "default" : key;
    }

    /**
     * 设置 / 清除 SSE 未完成内容（列表尾部临时项）
     *
     * 传入 null 表示清除。调用后需再调用 {@link #notifyDataSetChangedWithUpdate()}
     * 才会刷新界面；该方法本身只更新内部状态。
     */
    public void setStreamingMessage(Message message) {
        if (message != null && !message.isStreaming()) {
            message.setStreaming(true);
        }
        if (this.streamingMessage == message) {
            return;
        }
        this.streamingMessage = message;
    }

    /**
     * 当前是否有 SSE 未完成内容
     */
    public boolean hasStreamingMessage() {
        return streamingMessage != null;
    }

    /**
     * 注入气泡图片的缩略图加载器
     *
     * 为 null 时气泡只显示文件名标签（端点未上线 / 加载器不可用），
     * 保证"没有缩略图能力"时降级而不是留下空白。
     */
    public void setImageLoader(SessionImageLoader loader) {
        this.imageLoader = loader;
    }

    /**
     * 获取 visibleItem 的时间戳（毫秒）
     * 无有效时间戳时返回 0
     */
    private static long getTimestampOf(Object item) {
        if (item instanceof TimeSeparatorItem) {
            return ((TimeSeparatorItem) item).timestamp;
        }
        if (item instanceof RoundUsageItem) {
            return ((RoundUsageItem) item).parentMessage.getTimestamp();
        }
        if (item instanceof ReasoningItem) {
            return ((ReasoningItem) item).parentMessage.getTimestamp();
        }
        if (item instanceof ToolCallItem) {
            return ((ToolCallItem) item).getCreated() * 1000;
        }
        if (item instanceof Message) {
            return ((Message) item).getTimestamp();
        }
        return 0;
    }

    /**
     * 构建 visibleItems 列表（不含 keyToPosition，由调用方决定是否填充）
     *
     * 时间节点插入规则：
     * - 第一条可见消息之前始终插入一个时间节点
     * - 当前项与上一项间隔超过 TIME_SEPARATOR_GAP_MS 时，先插入时间节点再添加当前项
     * - 同一 assistant 消息拆分出的 content / tool_calls / usage 徽标共享时间戳，不会互相插入节点
     */
    private void buildVisibleItemsInto(List<Object> outItems, List<String> outKeys) {
        outItems.clear();
        outKeys.clear();
        Set<String> usedKeys = new HashSet<>();
        long lastItemTs = Long.MIN_VALUE; // 上一个可见项的时间戳

        for (int msgIdx = 0; msgIdx < messages.size(); msgIdx++) {
            Message msg = messages.get(msgIdx);
            if (!msg.shouldDisplay()) continue;
            lastItemTs = appendMessageItems(outItems, outKeys, usedKeys, msg, lastItemTs);
        }

        // SSE 未完成内容：作为尾部临时项追加（不进入 messages 列表，
        // 因此不影响服务端消息索引与服务端消息计数）
        if (streamingMessage != null && streamingMessage.shouldDisplay()) {
            appendMessageItems(outItems, outKeys, usedKeys, streamingMessage, lastItemTs);
        }
    }

    /**
     * 把一条消息派生出的可见项追加到列表
     *
     * 一条 assistant 消息可能拆分为多个可见项：思考过程 / 正文 / 各 tool_call / 用量徽标。
     * 拆出独立方法后，历史消息与 SSE 未完成内容都能复用同一套拆分规则。
     *
     * @return 本消息最后一项的时间戳
     */
    private long appendMessageItems(List<Object> outItems, List<String> outKeys,
                                    Set<String> usedKeys, Message msg, long lastItemTs) {
        // tool 消息：直接添加
        if (msg.isToolMessage()) {
            lastItemTs = maybeInsertTimeSeparator(outItems, outKeys, usedKeys,
                msg.getTimestamp(), lastItemTs);
            addItemWithKey(outItems, outKeys, usedKeys, msg);
            return lastItemTs;
        }

        // assistant 消息：思考过程（reasoning_content）作为独立可见项，
        // 排在正文之前；与正文共享时间戳，不会额外插入时间节点
        if (msg.isAssistant() && msg.hasReasoning()) {
            lastItemTs = maybeInsertTimeSeparator(outItems, outKeys, usedKeys,
                msg.getTimestamp(), lastItemTs);
            addItemWithKey(outItems, outKeys, usedKeys, new ReasoningItem(msg));
        }

        // assistant 消息：检查是否有 tool_calls
        if (msg.isAssistant() && msg.hasToolCalls()) {
            if (msg.getContent() != null && !msg.getContent().trim().isEmpty()) {
                lastItemTs = maybeInsertTimeSeparator(outItems, outKeys, usedKeys,
                    msg.getTimestamp(), lastItemTs);
                addItemWithKey(outItems, outKeys, usedKeys, msg);
            }
            List<ToolCall> toolCalls = msg.getToolCalls();
            for (int i = 0; i < toolCalls.size(); i++) {
                ToolCallItem item = new ToolCallItem(msg, toolCalls.get(i), i);
                lastItemTs = maybeInsertTimeSeparator(outItems, outKeys, usedKeys,
                    item.getCreated() * 1000, lastItemTs);
                addItemWithKey(outItems, outKeys, usedKeys, item);
            }
            // 该轮请求的 token 用量徽标：固定显示在 tool_call 列表之后，
            // 保证带工具调用的请求轮次也能看到 ↑输入 ↓输出 ⚡缓存命中率
            if (msg.getUsage() != null) {
                lastItemTs = maybeInsertTimeSeparator(outItems, outKeys, usedKeys,
                    msg.getTimestamp(), lastItemTs);
                addItemWithKey(outItems, outKeys, usedKeys, new RoundUsageItem(msg));
            }
            return lastItemTs;
        }

        // assistant 消息正文为空时（纯思考阶段只有 reasoning_content），
        // 不生成空气泡；思考内容已由上面的 ReasoningItem 显示。
        // 但带 images 的消息必须保留：图片引用就是这条消息的全部可见内容。
        if (msg.isAssistant()
                && (msg.getContent() == null || msg.getContent().trim().isEmpty())
                && !msg.hasImages()) {
            return lastItemTs;
        }

        lastItemTs = maybeInsertTimeSeparator(outItems, outKeys, usedKeys,
            msg.getTimestamp(), lastItemTs);
        addItemWithKey(outItems, outKeys, usedKeys, msg);
        return lastItemTs;
    }

    /**
     * 按需在当前位置前插入时间节点
     *
     * @return 本项的时间戳（无有效时间戳时原样返回 lastItemTs）
     */
    private long maybeInsertTimeSeparator(List<Object> outItems, List<String> outKeys,
                                          Set<String> usedKeys, long ts, long lastItemTs) {
        if (ts <= 0) {
            return lastItemTs;
        }
        boolean isFirst = lastItemTs == Long.MIN_VALUE;
        if (isFirst || ts - lastItemTs > TIME_SEPARATOR_GAP_MS) {
            addItemWithKey(outItems, outKeys, usedKeys, new TimeSeparatorItem(ts));
        }
        return ts;
    }

    private void addItemWithKey(List<Object> outItems, List<String> outKeys,
                                Set<String> usedKeys, Object item) {
        String key = computeStableKey(item);
        if (usedKeys.contains(key)) {
            Log.w(TAG, "Duplicate stableKey detected: " + key + ", appending position");
            key = key + ":dup" + outItems.size();
        }
        outItems.add(item);
        outKeys.add(key);
        usedKeys.add(key);
    }

    /**
     * 全量重建（仅初始化和 reload 时使用）
     */
    private void rebuildVisible() {
        buildVisibleItemsInto(visibleItems, visibleKeys);
        keyToPosition.clear();
        for (int i = 0; i < visibleKeys.size(); i++) {
            keyToPosition.put(visibleKeys.get(i), i);
        }
        Log.d(TAG, "rebuildVisible: " + visibleItems.size() + " visible items");
    }

    /**
     * DiffUtil 的内容比较辅助：判断两个 visibleItem 内容是否相同
     */
    private boolean contentsEqual(Object a, Object b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a.getClass() != b.getClass()) return false;

        if (a instanceof TimeSeparatorItem) {
            TimeSeparatorItem ta = (TimeSeparatorItem) a;
            TimeSeparatorItem tb = (TimeSeparatorItem) b;
            // 同时比较时间戳和格式化文字（格式化结果依赖当前时间，如跨天后"今天"变"昨天"）
            return ta.timestamp == tb.timestamp
                && safeEq(ta.getDisplayText(), tb.getDisplayText());
        }

        if (a instanceof RoundUsageItem) {
            MessageUsage ua = ((RoundUsageItem) a).getUsage();
            MessageUsage ub = ((RoundUsageItem) b).getUsage();
            return ua == null ? ub == null : ua.sameAs(ub);
        }

        if (a instanceof ReasoningItem) {
            ReasoningItem ra = (ReasoningItem) a;
            ReasoningItem rb = (ReasoningItem) b;
            // 除了思考正文，还要比较“仍在思考”这一标题状态：
            // 正文开始输出后标题由“思考中…”回落为“思考过程”，
            // 若只比较 reasoning 文本，DiffUtil 会认为内容未变而不重新绑定，
            // 标题会一直停留在“思考中…”。
            return safeEq(ra.getReasoning(), rb.getReasoning())
                && isThinking(ra) == isThinking(rb);
        }

        if (a instanceof ToolCallItem) {
            ToolCallItem ta = (ToolCallItem) a;
            ToolCallItem tb = (ToolCallItem) b;
            return safeEq(ta.toolCall.function.name, tb.toolCall.function.name)
                && safeEq(ta.toolCall.function.arguments, tb.toolCall.function.arguments);
        }

        if (a instanceof Message) {
            Message ma = (Message) a;
            Message mb = (Message) b;
            // notice 消息：比较 notice 文本
            if (ma.isNotice() || mb.isNotice()) {
                return safeEq(ma.getNotice(), mb.getNotice());
            }
            // 错误消息：比较 error 内容
            if (ma.isError() || mb.isError()) {
                return safeEq(ma.getError(), mb.getError());
            }
            // tool 消息：比较 content + toolError
            if (ma.isToolMessage() || mb.isToolMessage()) {
                return safeEq(ma.getContent(), mb.getContent())
                    && safeEq(ma.getToolError(), mb.getToolError())
                    && safeEq(ma.getToolName(), mb.getToolName());
            }
            // pending 状态变化也算内容变化
            if (ma.isPending() != mb.isPending()) return false;
            // 图片引用变化（含"纯图消息到达"）也算内容变化，否则气泡不重绘
            if (!ImageRef.listEquals(ma.getImages(), mb.getImages())) return false;
            // token 用量变化（on_complete 标记延迟归属后替换对象）也算内容变化
            MessageUsage ua = ma.getUsage();
            MessageUsage ub = mb.getUsage();
            if (ua == null ? ub != null : !ua.sameAs(ub)) return false;
            // 普通消息：比较 content
            return safeEq(ma.getContent(), mb.getContent());
        }

        return false;
    }

    private static boolean safeEq(String a, String b) {
        if (a == null) return b == null;
        return a.equals(b);
    }

    @Override
    public int getItemViewType(int position) {
        Object item = visibleItems.get(position);

        if (item instanceof TimeSeparatorItem) {
            return TYPE_TIME_SEPARATOR;
        }

        if (item instanceof RoundUsageItem) {
            return TYPE_ROUND_USAGE;
        }

        if (item instanceof ReasoningItem) {
            return TYPE_REASONING;
        }

        if (item instanceof ToolCallItem) {
            return TYPE_TOOL_CALL;
        }

        if (item instanceof Message) {
            Message msg = (Message) item;
            if (msg.isNotice()) {
                return TYPE_NOTICE;
            }
            if (msg.isError()) {
                return TYPE_ERROR;
            }
            if (msg.isToolMessage()) {
                return TYPE_TOOL_RESULT;
            }
            return msg.isUser() ? TYPE_USER : TYPE_BOT;
        }

        return TYPE_BOT;
    }

    @Override
    public long getItemId(int position) {
        if (position < 0 || position >= visibleKeys.size()) {
            return RecyclerView.NO_ID;
        }
        // 用 stableKey 的 hashCode 作为稳定 ID（hashCode 对 String 是确定性的）
        return visibleKeys.get(position).hashCode();
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view;

        switch (viewType) {
            case TYPE_TIME_SEPARATOR:
                view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_time_separator, parent, false);
                return new TimeSeparatorViewHolder(view);

            case TYPE_ROUND_USAGE:
                view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_round_usage, parent, false);
                return new RoundUsageViewHolder(view);

            case TYPE_REASONING:
                view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_reasoning, parent, false);
                installAdaptiveShadow(view.findViewById(R.id.reasoningCard));
                return new ReasoningViewHolder(view);

            case TYPE_ERROR:
                view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_message_error, parent, false);
                return new MessageViewHolder(view);

            case TYPE_NOTICE:
                view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_message_notice, parent, false);
                return new MessageViewHolder(view);

            case TYPE_USER:
                view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_message_user, parent, false);
                // 用户气泡同样参与阴影高度自适应（长消息也会高过一屏）
                installAdaptiveShadow(view.findViewById(R.id.messageText));
                return new MessageViewHolder(view);

            case TYPE_TOOL_CALL:
                view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_tool_call, parent, false);
                installAdaptiveShadow(view.findViewById(R.id.toolCallCard));
                return new ToolCallViewHolder(view);

            case TYPE_TOOL_RESULT:
                view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_tool_result, parent, false);
                installAdaptiveShadow(view.findViewById(R.id.toolResultCard));
                return new ToolResultViewHolder(view);

            default: // TYPE_BOT
                view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_message_bot, parent, false);
                installAdaptiveShadow(view.findViewById(R.id.cardContent));
                return new MessageViewHolder(view);
        }
    }

    /**
     * 让卡片阴影高度随卡片高度自适应
     *
     * 平台的 spot 阴影不是固定偏移，而是把卡片轮廓按
     * `scale = lightZ / (lightZ - elevation)` 绕窗口原点放大，再沿远离光源的方向
     * 平移 `elevation / (lightZ - elevation) × (卡片中心 - 光源)`
     * （见 Skia SkDrawShadowInfo.h 的 GetSpotParams / GetSpotShadowTransform；
     * 光源 light_z = 600dp、light_radius = 800dp 来自 framework 的 dimens）。
     * 放大倍数本身很小（3dp → 0.5%），但它是乘在**绝对设备坐标**上的：
     * 气泡那么矮时 0.5% 只有零点几 dp，看不出来；卡片一旦高过一屏，
     * 下沿被推到几千 px 之外，缩放位移 + 平移 + 模糊叠加就是十几到二十几 dp
     * 的灰影，于是"卡片越高，下方阴影越多"。
     *
     * 位移与 elevation 成正比，所以按 `refHeight / height` 等比收缩，
     * 就能把这圈灰影钉回"一张一屏高卡片"的量级（≈ 3dp）：
     *
     *   height <= refHeight  ->  @dimen/message_card_elevation（3dp，维持原样）
     *   height >  refHeight  ->  3dp × refHeight / height
     *
     * 只调阴影高度：圆角 / 内边距 / 底色 / 无描边这些 token 一律不动。
     * 高度要等布局完成才知道（流式输出时 Markwon 会不断把卡片撑高），
     * 因此挂在 OnLayoutChangeListener 上；算出目标值与当前值相同时直接跳过，
     * setElevation 不触发布局，不会形成布局循环。
     */
    private void installAdaptiveShadow(View card) {
        if (card == null) return;
        final float maxElevation =
            context.getResources().getDimension(R.dimen.message_card_elevation);
        final float refHeight =
            context.getResources().getDimension(R.dimen.message_card_elevation_ref_height);
        if (maxElevation <= 0f || refHeight <= 0f) return;
        card.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int height = b - t;
            if (height <= 0) return;
            float target = height > refHeight
                ? maxElevation * refHeight / height
                : maxElevation;
            if (v instanceof CardView) {
                // CardView 的阴影走自己的 CardViewImpl，读和写都走 cardElevation，
                // 不与 View#getElevation 混用（两者在低版本实现上可能不同步）
                CardView cardView = (CardView) v;
                if (Math.abs(target - cardView.getCardElevation()) < 0.01f) return;
                cardView.setCardElevation(target);
            } else {
                if (Math.abs(target - v.getElevation()) < 0.01f) return;
                v.setElevation(target);
            }
        });
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        Object item = visibleItems.get(position);
        String key = visibleKeys.get(position);

        if (holder instanceof TimeSeparatorViewHolder) {
            bindTimeSeparatorViewHolder((TimeSeparatorViewHolder) holder, (TimeSeparatorItem) item);
        } else if (holder instanceof RoundUsageViewHolder) {
            bindRoundUsageViewHolder((RoundUsageViewHolder) holder, (RoundUsageItem) item);
        } else if (holder instanceof ReasoningViewHolder) {
            bindReasoningViewHolder((ReasoningViewHolder) holder, (ReasoningItem) item, key);
        } else if (holder instanceof ToolCallViewHolder) {
            ToolCallItem toolCallItem = (ToolCallItem) item;
            bindToolCallViewHolder((ToolCallViewHolder) holder, toolCallItem, key);
        } else if (holder instanceof ToolResultViewHolder) {
            Message msg = (Message) item;
            bindToolResultViewHolder((ToolResultViewHolder) holder, msg, key);
        } else if (holder instanceof MessageViewHolder) {
            Message message = (Message) item;
            bindMessageViewHolder((MessageViewHolder) holder, message, key);
        }
    }

    /**
     * 绑定时间轴节点
     * 时间是消息流中的独立分隔节点，不属于任何一条消息气泡
     */
    private void bindTimeSeparatorViewHolder(TimeSeparatorViewHolder holder, TimeSeparatorItem item) {
        holder.timeText.setText(item.getDisplayText());
    }

    /**
     * 绑定单次请求 token 用量徽标
     * 显示在 assistant 消息 tool_call 列表之后，标记该轮请求的 token 消耗
     */
    private void bindRoundUsageViewHolder(RoundUsageViewHolder holder, RoundUsageItem item) {
        MessageUsage usage = item.getUsage();
        if (usage != null) {
            holder.usageText.setText(formatUsageBadge(usage));
        }
    }

    /**
     * 绑定思考过程卡片（thinking 模型的 reasoning_content）
     *
     * 折叠策略：用 TextView 的 maxLines 切换，而不是复用工具卡片的
     * "固定高度 + 内部滚动"方案。理由：
     * - 思考内容是自然语言，不需要横向滚动
     * - maxLines 切换无需 post() 等待布局完成，首帧即可正确折叠
     * - 不引入嵌套滚动，RecyclerView 惯性滑动完全不受影响
     *
     * 折叠状态以 stableKey 为键保存在 expandedReasoning，
     * 流式刷新（notifyDataSetChangedWithUpdate）后不会丢失用户的展开操作。
     *
     * 内容渲染：与正文共用 AI 消息的 Markwon 实例（markwon），
     * 因此代码块底色、标题缩放、行内代码、表格等样式与正文完全一致。
     */
    private void bindReasoningViewHolder(ReasoningViewHolder holder, ReasoningItem item, String stableKey) {
        final String reasoning = item.getReasoning() == null ? "" : item.getReasoning();
        final boolean expanded = expandedReasoning.contains(stableKey);

        // 左上角状态文案：模型仍在思考（流式推送中且尚未产出正文）时显示"思考中…"，
        // 正文开始输出或消息已落库后回落到"思考过程"
        holder.reasoningTitle.setText(isThinking(item)
            ? context.getString(R.string.reasoning_in_progress)
            : context.getString(R.string.reasoning_title));

        // 思考内容同样按 Markdown 渲染：模型常用列表、编号步骤、代码块、
        // 引用块来组织推理过程，纯文本展示会把这些结构全变成一坨符号。
        // 与正文共用同一个 Markwon 实例，代码块底色、标题缩放、行内代码样式
        // 天然一致。
        //
        // 但流式刷新时同一项会被反复 bind，而 setMarkdown 是整段 O(n) 解析
        // + 重建 span，每帧跑一次会让长思考明显卡顿，所以按"原文 + key"做指纹，
        // 内容没变就直接跳过解析。折叠态切换不涉及解析，单独处理。
        final boolean contentChanged = !holder.hasBound
            || !reasoning.equals(holder.boundReasoning)
            || (stableKey != null && !stableKey.equals(holder.boundKey));

        if (contentChanged) {
            markwon.setMarkdown(holder.reasoningText,
                MarkdownUtils.preprocessMarkdown(reasoning));
            holder.reasoningText.setMovementMethod(LinkMovementMethod.getInstance());
            holder.reasoningText.setLinkTextColor(linkColor);

            // 行数必须在 setMarkdown 之后测量：此时 text 才是 Spanned，
            // StaticLayout 才会带上字体缩放等 span 属性，折行结果才准确
            holder.boundFoldable =
                measureVisualLineCount(holder.reasoningText) > COLLAPSED_REASONING_LINES;
            holder.boundKey = stableKey;
            holder.boundReasoning = reasoning;
            holder.hasBound = true;
        }

        // 折叠态只切换 maxLines / ellipsize，不触发重新解析
        holder.reasoningText.setMaxLines(expanded ? Integer.MAX_VALUE : COLLAPSED_REASONING_LINES);
        holder.reasoningText.setEllipsize(expanded ? null : android.text.TextUtils.TruncateAt.END);

        // 折叠按钮固定在卡片右下角；内容不足折叠行数时没有可折叠的内容，不显示按钮
        boolean foldable = holder.boundFoldable;
        holder.expandHint.setVisibility(foldable ? View.VISIBLE : View.GONE);
        holder.expandHint.setText(expanded ? context.getString(R.string.collapse)
                                           : context.getString(R.string.expand));

        View.OnClickListener toggleListener = v -> {
            if (expandedReasoning.contains(stableKey)) {
                expandedReasoning.remove(stableKey);
            } else {
                expandedReasoning.add(stableKey);
            }
            bindReasoningViewHolder(holder, item, stableKey);
        };
        holder.expandHint.setOnClickListener(toggleListener);
        // 整行可点，别只让几个字宽度的提示文字成为点击热区
        holder.headerRow.setOnClickListener(toggleListener);

        final String copyText = reasoning;
        setupLongPressMenu(holder.itemView, copyText, item.parentMessage, holder.reasoningText);
    }

    /**
     * 绑定普通消息 ViewHolder
     *
     * 防御性指纹去重:
     *   即使 DiffUtil 已经在 areContentsTheSame 层面跳过了不变的内容，
     *   仍然有少量场景会重新走 onBindViewHolder（如 ViewHolder 复用、
     *   notifyItemChanged 携带 payload=null 的情况）。
     *   这里再做一次"key + 内容"指纹比对，相同则完全跳过 setMarkdown，
     *   避免触发 Markwon 的异步测量重新跑一遍，从根上抑制流式刷新时
     *   的画面闪烁与高度抖动。
     */
    private void bindMessageViewHolder(MessageViewHolder holder, Message message, String stableKey) {
        final String content = message.isNotice() ? message.getNotice()
            : message.isError() ? message.getError() : message.getContent();
        final String contentSafe = content == null ? "" : content;

        // 纯图片消息（content 为空 + images 非空）不生成空气泡：
        // 服务端 POST / 允许空 content，若照常 setMarkdown("") 会留下一个空壳圆角块
        final boolean hasImages = message.hasImages();
        final boolean emptyBody = contentSafe.trim().isEmpty() && hasImages
            && !message.isError() && !message.isNotice();

        boolean keyMatch = stableKey != null && stableKey.equals(holder.lastKey);
        boolean contentMatch = contentSafe.equals(holder.lastContent);
        boolean errorMatch = message.isError() == holder.lastWasError;
        boolean shouldSkipText = keyMatch && contentMatch && errorMatch && holder.hasBound;

        if (!shouldSkipText) {
            if (emptyBody) {
                holder.messageText.setText("");
                holder.messageText.setVisibility(View.GONE);
            } else if (message.isError() || message.isNotice()) {
                holder.messageText.setVisibility(View.VISIBLE);
                holder.messageText.setText(content);
            } else {
                holder.messageText.setVisibility(View.VISIBLE);
                Markwon mk = message.isUser() ? userMarkwon : markwon;
                mk.setMarkdown(holder.messageText, MarkdownUtils.preprocessMarkdown(contentSafe));
                holder.messageText.setMovementMethod(LinkMovementMethod.getInstance());
                holder.messageText.setLinkTextColor(linkColor);
            }
            holder.lastKey = stableKey;
            holder.lastContent = contentSafe;
            holder.lastWasError = message.isError();
            holder.hasBound = true;
        }

        bindMessageImages(holder, message);

        // 绑定 token 用量徽标（仅 content 型 assistant 消息；
        // 带 tool_calls 的消息用量由 RoundUsageItem 显示在 tool_call 列表之后）
        if (holder.usageText != null) {
            MessageUsage usage = message.isAssistant() && !message.hasToolCalls()
                ? message.getUsage() : null;
            if (usage != null) {
                holder.usageText.setText(formatUsageBadge(usage));
                holder.usageText.setVisibility(View.VISIBLE);
            } else {
                holder.usageText.setVisibility(View.GONE);
            }
        }

        final String copyText = contentSafe;
        setupLongPressMenu(holder.messageText, copyText, message, holder.messageText);
        setupLongPressMenu(holder.itemView, copyText, message, holder.messageText);
    }

    /**
     * 绑定气泡内的图片（缩略图），拿不到像素时回退为文件名标签
     *
     * 服务端只保存路径引用（{path, media_type}），像素来自
     * GET /session/:id/file?path= —— 由注入的 {@link SessionImageLoader} 负责
     * （带 ETag 条件请求 + 磁盘/内存缓存；pending 气泡另有本地 Uri 可即时解码）。
     *
     * 加载失败（404 端点未上线 / 文件已删 / 网络异常）时保留文件名标签，
     * 所以"端点上线前"和"后端没升级"都能正常显示，不会留下空白块。
     *
     * 纯图片消息（content 为空）时这些图片就是气泡的全部内容，
     * 因此容器不能随正文一起被隐藏。
     */
    private void bindMessageImages(MessageViewHolder holder, Message message) {
        if (holder.imagesContainer == null) return;
        java.util.List<ImageRef> images = message.getImages();
        if (images == null || images.isEmpty()) {
            holder.imagesContainer.setVisibility(View.GONE);
            return;
        }

        // 复用性判断：同一份引用列表就不重建子 View（流式刷新时避免抖动）
        StringBuilder signature = new StringBuilder();
        for (ImageRef ref : images) {
            if (ref == null) continue;
            signature.append(ref.getPath()).append('|').append(ref.getMediaType()).append('\n');
        }
        String sig = signature.toString();
        if (sig.equals(holder.lastImagesSignature)) {
            holder.imagesContainer.setVisibility(View.VISIBLE);
            return;
        }

        holder.imagesContainer.removeAllViews();
        float density = context.getResources().getDisplayMetrics().density;
        int padH = (int) (8 * density + 0.5f);
        int padV = (int) (4 * density + 0.5f);
        int marginTop = (int) (4 * density + 0.5f);
        int bgRes = message.isUser() ? R.drawable.image_ref_user_bg : R.drawable.image_ref_bot_bg;
        int textColor = ContextCompat.getColor(context,
            message.isUser() ? R.color.user_message_text : R.color.ai_message_text);
        final int thumbPx = imageLoader != null ? imageLoader.thumbMaxPx() : 0;

        boolean first = true;
        for (ImageRef ref : images) {
            if (ref == null || ref.getPath() == null || ref.getPath().isEmpty()) continue;

            // 每一项 = 文件名标签（占位 / 失败兜底） + 缩略图（加载成功后显示）
            FrameLayout box = new FrameLayout(context);

            TextView tv = new TextView(context);
            String name = ref.getFileName();
            tv.setText(name.isEmpty() ? ref.getPath() : name);
            tv.setTextSize(11);
            tv.setTextColor(textColor);
            tv.setBackgroundResource(bgRes);
            tv.setPadding(padH, padV, padH, padV);
            tv.setSingleLine(true);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            // 完整路径留在 contentDescription，长按 / 复制时可查
            tv.setContentDescription(ref.getPath());
            box.addView(tv);

            if (imageLoader != null) {
                final ImageView thumb = new ImageView(context);
                thumb.setVisibility(View.GONE);
                thumb.setAdjustViewBounds(true);
                thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
                thumb.setMaxWidth(thumbPx);
                thumb.setMaxHeight(thumbPx);
                thumb.setContentDescription(ref.getPath());
                box.addView(thumb, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                // 缩略图加载成功：显示图片，隐藏文件名标签（失败则保持标签）
                // 每次重建 sub view 都是全新的 ImageView，不需要额外校验目标是否复用
                imageLoader.load(ref.getPath(), new SessionImageLoader.Callback() {
                    @Override
                    public void onSuccess(android.graphics.Bitmap bitmap) {
                        thumb.setImageBitmap(bitmap);
                        thumb.setVisibility(View.VISIBLE);
                        tv.setVisibility(View.GONE);
                    }

                    @Override
                    public void onFailure(int httpCode) {
                        // 端点未上线 / 文件不存在 / 越权：保留文件名标签
                    }
                });

                // 点击查看大图（仅在有加载能力时）
                box.setOnClickListener(v -> {
                    if (imageClickListener != null) {
                        imageClickListener.onImageClick(ref);
                    }
                });
            }

            android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            if (!first) {
                lp.topMargin = marginTop;
            }
            box.setLayoutParams(lp);
            holder.imagesContainer.addView(box);
            first = false;
        }

        holder.lastImagesSignature = sig;
        holder.imagesContainer.setVisibility(
            holder.imagesContainer.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }

    /**
     * 格式化 token 用量徽标
     * 紧凑符号格式：↑输入 ↓输出，有缓存命中时追加 ⚡命中率
     * 例："↑1.2k ↓356 ⚡45%"
     */
    private static String formatUsageBadge(MessageUsage usage) {
        StringBuilder sb = new StringBuilder("↑");
        sb.append(Session.formatTokens(usage.promptTokens));
        sb.append(" ↓").append(Session.formatTokens(usage.completionTokens));
        int cachePct = usage.cacheHitPercent();
        if (cachePct > 0) {
            sb.append(" ⚡").append(cachePct).append("%");
        }
        return sb.toString();
    }
    /**
     * 计算内容区域显示 lines 行所需的高度（像素）
     *
     * 用 TextView 实际字体行高 + 上下内边距计算，避免固定 18sp 估算
     * 与真实行高不一致导致折叠后那一行被裁切。
     */
    private int calculateHeightPx(TextView contentText, int lines) {
        int lineHeight;
        if (contentText != null) {
            android.graphics.Paint.FontMetricsInt fm = contentText.getPaint().getFontMetricsInt();
            lineHeight = fm.descent - fm.ascent;
            int padding = contentText.getCompoundPaddingTop() + contentText.getCompoundPaddingBottom();
            if (lineHeight > 0) {
                return lineHeight * lines + padding;
            }
        }
        // 兜底：按基础每行高度保守估算
        float density = context.getResources().getDisplayMetrics().density;
        return (int) (BASE_LINE_HEIGHT_SP * HEIGHT_SCALE_FACTOR * lines * density);
    }

    private void bindToolCallViewHolder(ToolCallViewHolder holder, ToolCallItem item, String stableKey) {
        // 状态图标
        holder.statusIcon.setText("🔧");

        // 工具名称 - 蓝色粗体
        holder.toolNameText.setText(item.getToolName());

        // 工具参数
        String args = item.getArguments();
        if (args != null && !args.isEmpty()) {
            try {
                org.json.JSONObject json = new org.json.JSONObject(args);
                String formatted = formatJson(json);
                holder.contentText.setText(formatted);
            } catch (Exception e) {
                holder.contentText.setText(args);
            }
            holder.contentText.setVisibility(View.VISIBLE);

            holder.contentText.post(() -> applyFoldState(holder.contentScrollV, holder.contentText,
                holder.expandHint, expandedToolCalls.contains(stableKey)));
        } else {
            holder.contentText.setVisibility(View.GONE);
            holder.expandHint.setVisibility(View.GONE);
        }

        View.OnClickListener toggleListener = v -> {
            if (expandedToolCalls.contains(stableKey)) {
                expandedToolCalls.remove(stableKey);
            } else {
                expandedToolCalls.add(stableKey);
            }
            applyFoldState(holder.contentScrollV, holder.contentText, holder.expandHint,
                expandedToolCalls.contains(stableKey));
        };
        holder.expandHint.setOnClickListener(toggleListener);

        final String toolCallCopyText = item.getToolName() + "\n" + (args != null ? args : "");
        setupLongPressMenu(holder.itemView, toolCallCopyText, item.parentMessage, null);
    }

    /**
     * 计算内容按卡片可用宽度折行后的真实可视行数。
     *
     * 内容 TextView 位于 HorizontalScrollView 内，横向测量为 UNSPECIFIED，
     * 此时 TextView 自身不做折行，getLineCount() 对一条超长单行永远返回 1，
     * 导致“单行超长内容不显示折叠按钮、卡片被撑得很大”。
     * 这里用 StaticLayout 在 maxWidth 约束下重新排版，得到折行后的真实行数，
     * 显式换行与自动折行都能正确计数。
     */
    private int measureVisualLineCount(TextView contentText) {
        CharSequence text = contentText.getText();
        if (text == null || text.length() == 0) {
            return 0;
        }
        int available = contentText.getMaxWidth();
        int horizontalPadding = contentText.getCompoundPaddingLeft()
            + contentText.getCompoundPaddingRight();
        if (available <= 0 || available >= Integer.MAX_VALUE / 2) {
            // 未设置 maxWidth：退化为当前布局宽度
            available = contentText.getWidth();
        }
        available -= horizontalPadding;
        if (available <= 0) {
            return Math.max(1, contentText.getLineCount());
        }
        StaticLayout layout = StaticLayout.Builder
            .obtain(text, 0, text.length(), contentText.getPaint(), available)
            .setIncludePad(false)
            .setLineSpacing(0f, 1f)
            .build();
        return Math.max(1, layout.getLineCount());
    }

    /**
     * 应用工具卡片（工具调用 / 工具结果）的折叠状态。
     *
     * - 行数超过 COLLAPSED_LINES（含折行产生的额外行）：显示折叠按钮
     * - 折叠：固定 COLLAPSED_LINES（1 行）高度，关闭内部滚动
     * - 展开且行数不超过 EXPANDED_LINES：高度自适应内容，避免卡片出现大片空白
     * - 展开且行数超过 EXPANDED_LINES：固定最大高度并启用内部滚动
     */
    private void applyFoldState(ToolContentScrollView scrollView, TextView contentText,
                                TextView expandHint, boolean isExpanded) {
        int lineCount = measureVisualLineCount(contentText);
        boolean foldable = lineCount > COLLAPSED_LINES;
        expandHint.setVisibility(foldable ? View.VISIBLE : View.GONE);
        expandHint.setText(isExpanded ? context.getString(R.string.collapse)
                                      : context.getString(R.string.expand));

        if (!foldable || (isExpanded && lineCount <= EXPANDED_LINES)) {
            setScrollViewHeight(scrollView, ViewGroup.LayoutParams.WRAP_CONTENT, false);
            return;
        }
        int heightPx = calculateHeightPx(contentText, isExpanded ? EXPANDED_LINES : COLLAPSED_LINES);
        setScrollViewHeight(scrollView, heightPx, isExpanded);
        if (!isExpanded) {
            // 折叠后必须回到首行，否则会停留在展开时的滚动位置
            scrollView.scrollTo(0, 0);
        }
    }

    private void setScrollViewHeight(ToolContentScrollView scrollView, int heightPx,
                                     boolean scrollEnabled) {
        scrollView.getLayoutParams().height = heightPx;
        scrollView.setScrollEnabled(scrollEnabled);
        scrollView.requestLayout();
    }

    private void bindToolResultViewHolder(ToolResultViewHolder holder, Message message, String stableKey) {
        String toolName = message.getToolName();

        if (message.hasToolError()) {
            holder.statusIcon.setText("❌");
            holder.toolNameText.setText(toolName + " (error)");
            holder.toolNameText.setTextColor(ContextCompat.getColor(context, R.color.error));
        } else {
            holder.statusIcon.setText("✅");
            holder.toolNameText.setText(toolName);
            holder.toolNameText.setTextColor(ContextCompat.getColor(context, R.color.tool_name_color));
        }

        String content = message.getContent();
        if (content != null && !content.isEmpty()) {
            holder.contentText.setText(content);
            holder.contentText.setVisibility(View.VISIBLE);

            holder.contentText.post(() -> applyFoldState(holder.contentScrollV, holder.contentText,
                holder.expandHint, expandedToolResults.contains(stableKey)));
        } else {
            holder.contentText.setVisibility(View.GONE);
            holder.expandHint.setVisibility(View.GONE);
        }

        View.OnClickListener toggleListener = v -> {
            if (expandedToolResults.contains(stableKey)) {
                expandedToolResults.remove(stableKey);
            } else {
                expandedToolResults.add(stableKey);
            }
            applyFoldState(holder.contentScrollV, holder.contentText, holder.expandHint,
                expandedToolResults.contains(stableKey));
        };
        holder.expandHint.setOnClickListener(toggleListener);

        final String toolResultCopyText = content != null ? content : "";
        setupLongPressMenu(holder.itemView, toolResultCopyText, message, null);
    }

    private String formatJson(org.json.JSONObject json) {
        StringBuilder sb = new StringBuilder();
        formatJsonRecursive(json, sb, 0);
        return sb.toString();
    }

    private void formatJsonRecursive(org.json.JSONObject json, StringBuilder sb, int indent) {
        String prefix = "";
        for (int i = 0; i < indent; i++) {
            prefix += "  ";
        }

        sb.append("{\n");
        java.util.Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            sb.append(prefix).append("  ").append(key).append(": ");
            try {
                Object value = json.get(key);
                if (value instanceof org.json.JSONObject) {
                    formatJsonRecursive((org.json.JSONObject) value, sb, indent + 1);
                } else if (value instanceof org.json.JSONArray) {
                    sb.append(formatJsonArray((org.json.JSONArray) value));
                } else if (value instanceof String) {
                    sb.append("\"").append(value).append("\"");
                } else {
                    sb.append(value.toString());
                }
            } catch (Exception e) {
                sb.append("?");
            }
            if (keys.hasNext()) {
                sb.append(",");
            }
            sb.append("\n");
        }
        sb.append(prefix).append("}");
    }

    private String formatJsonArray(org.json.JSONArray array) {
        StringBuilder sb = new StringBuilder();
        sb.append("[\n");
        for (int i = 0; i < array.length(); i++) {
            sb.append("  ");
            try {
                Object item = array.get(i);
                if (item instanceof org.json.JSONObject) {
                    formatJsonRecursive((org.json.JSONObject) item, sb, 1);
                } else if (item instanceof org.json.JSONArray) {
                    sb.append(formatJsonArray((org.json.JSONArray) item));
                } else {
                    sb.append(item.toString());
                }
            } catch (Exception e) {
                sb.append("?");
            }
            if (i < array.length() - 1) {
                sb.append(",");
            }
            sb.append("\n");
        }
        sb.append("]");
        return sb.toString();
    }

    @Override
    public int getItemCount() {
        return visibleItems.size();
    }

    public void updateMessages(List<Message> newMessages) {
        this.messages.clear();
        this.messages.addAll(newMessages);
        applyDiff();
    }

    /**
     * 增量更新视图（基于 DiffUtil）
     * 替代以前的 notifyDataSetChanged，只对真正变化的位置发出更新事件，
     * 屏幕中部不动的 item 不会重新 bind，避免闪烁。
     */
    public void notifyDataSetChangedWithUpdate() {
        applyDiff();
    }

    /**
     * 应用 DiffUtil 计算结果到 RecyclerView
     */
    private void applyDiff() {
        // 1. 快照旧数据
        final List<Object> oldItems = new ArrayList<>(visibleItems);
        final List<String> oldKeys = new ArrayList<>(visibleKeys);

        // 2. 构建新数据
        final List<Object> newItems = new ArrayList<>();
        final List<String> newKeys = new ArrayList<>();
        buildVisibleItemsInto(newItems, newKeys);

        // 3. 计算 diff（detectMoves=false 提速：消息列表很少有"移动"）
        DiffUtil.DiffResult result = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override
            public int getOldListSize() {
                return oldItems.size();
            }

            @Override
            public int getNewListSize() {
                return newItems.size();
            }

            @Override
            public boolean areItemsTheSame(int oldPos, int newPos) {
                return oldKeys.get(oldPos).equals(newKeys.get(newPos));
            }

            @Override
            public boolean areContentsTheSame(int oldPos, int newPos) {
                return contentsEqual(oldItems.get(oldPos), newItems.get(newPos));
            }
        }, false);

        // 4. 替换内部数据并应用差异
        visibleItems.clear();
        visibleItems.addAll(newItems);
        visibleKeys.clear();
        visibleKeys.addAll(newKeys);
        keyToPosition.clear();
        for (int i = 0; i < visibleKeys.size(); i++) {
            keyToPosition.put(visibleKeys.get(i), i);
        }

        result.dispatchUpdatesTo(this);
        Log.d(TAG, "applyDiff: old=" + oldItems.size() + ", new=" + newItems.size());
    }

    public Message getLastVisibleMessage() {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).shouldDisplay()) {
                return messages.get(i);
            }
        }
        return null;
    }

    public Object getVisibleItemAt(int position) {
        if (position >= 0 && position < visibleItems.size()) {
            return visibleItems.get(position);
        }
        return null;
    }

    /**
     * 获取指定位置的 stableKey
     */
    public String getStableKeyAt(int position) {
        if (position >= 0 && position < visibleKeys.size()) {
            return visibleKeys.get(position);
        }
        return null;
    }

    /**
     * 通过 stableKey 查找位置（O(1)）
     * @return position 或 -1 如果未找到
     */
    public int findVisiblePositionByKey(String stableKey) {
        if (stableKey == null) return -1;
        Integer pos = keyToPosition.get(stableKey);
        return pos != null ? pos : -1;
    }

    /**
     * 按服务端 1-based 消息索引查找可见项位置
     *
     * 优先精确匹配该消息派生的 visibleItem（assistant 消息可能拆分为
     * reasoning / content / 多个 tool_call / usage 徽标项，均能通过父消息索引命中）；
     * 目标消息不可见（如空消息）时，
     * 回退到服务端索引最接近的可见项。
     *
     * 用于会话内搜索跳转定位。
     *
     * @param serverIndex 服务端 1-based 消息索引
     * @return 可见项 position，找不到返回 -1
     */
    public int findVisiblePositionByServerIndex(int serverIndex) {
        if (serverIndex < 1 || visibleItems.isEmpty()) return -1;
        int nearest = -1;
        int nearestDist = Integer.MAX_VALUE;
        for (int i = 0; i < visibleItems.size(); i++) {
            int idx = getServerIndexFromItem(visibleItems.get(i));
            if (idx == serverIndex) {
                return i;
            }
            if (idx >= 1) {
                int dist = Math.abs(idx - serverIndex);
                if (dist < nearestDist) {
                    nearestDist = dist;
                    nearest = i;
                }
            }
        }
        return nearest;
    }

    /**
     * 查找指定位置之前（严格向上）最近的一条用户消息
     *
     * 用于“跳到上一条用户消息”按钮：assistant 消息会被拆成 reasoning /
     * content / tool_call / usage 等多个 visibleItem，因此必须逐个 visibleItem
     * 判断是不是 user 气泡，而不能只看 messages 列表。
     *
     * @param fromPosition 起点 position（通常取首个可见项位置），只往上找不包含它
     * @return 用户消息的 position，找不到返回 -1
     */
    public int findUserMessagePositionAbove(int fromPosition) {
        int start = Math.min(fromPosition, visibleItems.size()) - 1;
        for (int i = start; i >= 0; i--) {
            Object item = visibleItems.get(i);
            if (item instanceof Message) {
                Message msg = (Message) item;
                if (msg.isUser() && msg.shouldDisplay()) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * 获取 visibleItem 对应的服务端消息索引
     * 时间分隔节点不属于任何消息，返回 -1
     */
    private static int getServerIndexFromItem(Object item) {
        if (item instanceof Message) {
            return ((Message) item).getServerIndex();
        }
        if (item instanceof ToolCallItem) {
            return ((ToolCallItem) item).parentMessage.getServerIndex();
        }
        if (item instanceof RoundUsageItem) {
            return ((RoundUsageItem) item).parentMessage.getServerIndex();
        }
        if (item instanceof ReasoningItem) {
            return ((ReasoningItem) item).parentMessage.getServerIndex();
        }
        return -1;
    }

    /**
     * @deprecated 使用 findVisiblePositionByKey 代替。
     *             created 不唯一（同一 assistant 消息拆分为多个 visibleItem 共享一个 created）。
     */
    @Deprecated
    public int findVisiblePositionByCreated(long created) {
        for (int i = 0; i < visibleItems.size(); i++) {
            Object item = visibleItems.get(i);
            if (item instanceof Message) {
                if (((Message) item).getCreated() == created) {
                    return i;
                }
            } else if (item instanceof ToolCallItem) {
                if (((ToolCallItem) item).getCreated() == created) {
                    return i;
                }
            }
        }
        return -1;
    }

    private void copyToClipboard(String text) {
        ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            ClipData clip = ClipData.newPlainText(context.getString(R.string.message_content_label), text);
            clipboard.setPrimaryClip(clip);
            Toast.makeText(context, context.getString(R.string.copied_to_clipboard), Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 设置长按菜单（同时跟踪触摸坐标）
     *
     * 在 ACTION_DOWN 时记录屏幕绝对坐标，长按时用该坐标定位弹窗，
     * 使弹窗出现在用户手指触点旁边。
     *
     * @param view        要绑定长按的 View
     * @param copyText    要复制的文本
     * @param message     对应的 Message 对象
     * @param messageText 消息内容 TextView（用于"选择文本"功能，null 表示不支持）
     */
    private void setupLongPressMenu(View view, String copyText, Message message, TextView messageText) {
        view.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                lastTouchX = event.getRawX();
                lastTouchY = event.getRawY();
            }
            return false; // 不消费事件，让长按检测正常工作
        });
        view.setOnLongClickListener(v -> {
            showMessageActionPopup(v, copyText, message, messageText);
            return true;
        });
    }

    /**
     * 显示消息长按操作弹窗（复制 / 选择文本 / 删除）
     *
     * 使用 PopupHelper 在触点位置显示统一风格的弹窗。
     *
     * @param anchorView  长按的 View（用于 showAtLocation 锚定窗口）
     * @param copyText    要复制的文本内容
     * @param message     对应的 Message 对象（用于删除操作）
     * @param messageText 消息内容 TextView（用于"选择文本"功能，null 表示不支持）
     */
    private void showMessageActionPopup(View anchorView, String copyText, Message message, TextView messageText) {
        // 删除条件：非 pending、有服务端索引即可删除。
        // 错误消息（server-acked error）同样占用了服务端索引，
        // 属于会话历史的一部分，允许删除；pending 消息尚未落库不可删。
        boolean canDelete = message != null
            && !message.isPending()
            && message.getServerIndex() > 0;

        List<PopupHelper.PopupItem> items = new ArrayList<>();
        items.add(new PopupHelper.PopupItem(context.getString(R.string.copy), () -> {
            if (actionListener != null) {
                actionListener.onCopyMessage(copyText);
            } else {
                copyToClipboard(copyText);
            }
        }));

        // "选择文本"：仅对普通消息（有 TextView）可用
        if (messageText != null) {
            items.add(new PopupHelper.PopupItem(context.getString(R.string.select_text), () -> {
                showTextSelectionDialog(copyText, message);
            }));
        }

        if (canDelete) {
            items.add(new PopupHelper.PopupItem(context.getString(R.string.delete), true, () -> {
                if (actionListener != null) {
                    actionListener.onDeleteMessage(message);
                }
            }));
        }

        PopupHelper.show(context, anchorView, lastTouchX, lastTouchY, items);
    }

    /**
     * 弹出文本选择对话框
     *
     * 在独立对话框中显示消息内容，用户可以使用系统原生文本选择
     * 手柄进行选择和复制。对话框关闭后手柄自动消失，不会影响
     * 原消息 TextView 的状态，也不会干扰输入键盘。
     *
     * @param content 原始消息文本
     * @param message 对应的 Message 对象
     */
    private void showTextSelectionDialog(String content, Message message) {
        float density = context.getResources().getDisplayMetrics().density;

        TextView textView = new TextView(context);
        textView.setTextSize(15);
        textView.setLinkTextColor(linkColor);
        int padH = (int) (16 * density + 0.5f);
        int padV = (int) (12 * density + 0.5f);
        textView.setPadding(padH, padV, padH, padV);

        // 使用 Markwon 渲染 Markdown，保留格式
        Markwon mk = (message != null && message.isUser()) ? userMarkwon : markwon;
        mk.setMarkdown(textView, MarkdownUtils.preprocessMarkdown(content));

        // 渲染后设置 ArrowKeyMovementMethod 以启用文本选择
        // （必须在 setMarkdown 之后调用，否则会被 LinkMovementMethod 覆盖）
        textView.setMovementMethod(ArrowKeyMovementMethod.getInstance());
        textView.setTextIsSelectable(true);

        // 用 ScrollView 包裹以支持长消息滚动
        ScrollView scrollView = new ScrollView(context);
        scrollView.addView(textView);

        new AlertDialog.Builder(context)
                .setTitle(R.string.select_text)
                .setView(scrollView)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    /**
     * 时间轴节点 ViewHolder
     * 居中显示的弱化时间文字，不属于任何消息气泡
     */
    static class TimeSeparatorViewHolder extends RecyclerView.ViewHolder {
        TextView timeText;

        TimeSeparatorViewHolder(View itemView) {
            super(itemView);
            timeText = itemView.findViewById(R.id.timeSeparatorText);
        }
    }

    /**
     * 单次请求 token 用量徽标 ViewHolder
     * 显示在 assistant 消息 tool_call 列表之后
     */
    static class RoundUsageViewHolder extends RecyclerView.ViewHolder {
        TextView usageText;

        RoundUsageViewHolder(View itemView) {
            super(itemView);
            usageText = itemView.findViewById(R.id.usageText);
        }
    }

    /**
     * 思考过程卡片 ViewHolder
     *
     * 用 maxLines 切换折叠/展开，不套 ScrollView：
     * 思考内容是自然语言，无需横向滚动，也不做展开后限高内部滚动。
     */
    static class ReasoningViewHolder extends RecyclerView.ViewHolder {
        View headerRow;
        TextView reasoningTitle;
        TextView reasoningText;
        TextView expandHint;

        // 绑定指纹：思考内容按 Markdown 渲染后，每次 bind 都要跑一次
        // Markwon 解析 + span 构建（整段文本 O(n)），而流式刷新时同一项
        // 会被反复 bind。缓存上一次的 key / 原文，完全相同就跳过解析。
        // boundFoldable 只在首次解析后测量一次（内容变化才重测），
        // 折叠态切换不触发重新解析。
        String boundKey;
        String boundReasoning;
        boolean boundFoldable;
        boolean hasBound;

        ReasoningViewHolder(View itemView) {
            super(itemView);
            headerRow = itemView.findViewById(R.id.headerRow);
            reasoningTitle = itemView.findViewById(R.id.reasoningTitle);
            reasoningText = itemView.findViewById(R.id.reasoningText);
            expandHint = itemView.findViewById(R.id.expandHint);
        }
    }

    /**
     * 普通消息 ViewHolder
     *
     * 缓存字段用于防御性指纹去重:
     *   - lastKey: 上次绑定的 stableKey
     *   - lastContent: 上次设置的文本内容（已规范化为非 null）
     *   - lastWasError: 上次是错误消息还是普通 Markdown
     *   - hasBound: 是否完成过至少一次绑定
     * 当本次 bind 这四项与上次完全一致时，跳过 setMarkdown / setText，
     * 避免 Markwon 异步测量重复触发，从根上抑制画面闪烁。
     */
    static class MessageViewHolder extends RecyclerView.ViewHolder {
        TextView messageText;
        // 该次请求的 token 用量徽标（仅 item_message_bot 布局有此 id，其他布局为 null）
        TextView usageText;
        // 图片引用标签容器（仅 user / bot 气泡有；error / notice 布局为 null）
        LinearLayout imagesContainer;
        // 上次渲染的图片引用签名，相同则跳过重建子 View
        String lastImagesSignature;
        // 内容指纹（仅在 onBind 中读写，UI 线程，无需同步）
        String lastKey;
        String lastContent;
        boolean lastWasError;
        boolean hasBound;

        MessageViewHolder(View itemView) {
            super(itemView);
            messageText = itemView.findViewById(R.id.messageText);
            usageText = itemView.findViewById(R.id.usageText);
            imagesContainer = itemView.findViewById(R.id.ll_message_images);
        }
    }

    /**
     * 工具调用 ViewHolder
     */
    static class ToolCallViewHolder extends RecyclerView.ViewHolder {
        TextView statusIcon;
        TextView toolNameText;
        TextView contentText;
        TextView expandHint;
        HorizontalScrollView contentScrollH;
        ToolContentScrollView contentScrollV;

        ToolCallViewHolder(View itemView) {
            super(itemView);
            statusIcon = itemView.findViewById(R.id.statusIcon);
            toolNameText = itemView.findViewById(R.id.toolNameText);
            contentText = itemView.findViewById(R.id.argsText);
            expandHint = itemView.findViewById(R.id.expandHint);
            contentScrollH = itemView.findViewById(R.id.contentScrollH);
            contentScrollV = itemView.findViewById(R.id.contentScrollV);
        }
    }

    /**
     * 工具结果 ViewHolder - 支持折叠显示
     */
    static class ToolResultViewHolder extends RecyclerView.ViewHolder {
        TextView statusIcon;
        TextView toolNameText;
        TextView contentText;
        TextView expandHint;
        HorizontalScrollView contentScrollH;
        ToolContentScrollView contentScrollV;

        ToolResultViewHolder(View itemView) {
            super(itemView);
            statusIcon = itemView.findViewById(R.id.statusIcon);
            toolNameText = itemView.findViewById(R.id.toolNameText);
            contentText = itemView.findViewById(R.id.contentText);
            expandHint = itemView.findViewById(R.id.expandHint);
            contentScrollH = itemView.findViewById(R.id.contentScrollH);
            contentScrollV = itemView.findViewById(R.id.contentScrollV);
        }
    }
}

