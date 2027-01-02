package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.effect.BlurType;
import javafx.scene.effect.DropShadow;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.util.Duration;

import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.ChatMessage;
import net.wsdjeg.nova.ChatStreamHelper;
import net.wsdjeg.nova.ImageRef;
import net.wsdjeg.nova.Message;
import net.wsdjeg.nova.MessageUsage;
import net.wsdjeg.nova.Session;
import net.wsdjeg.nova.TimeUtils;
import net.wsdjeg.nova.ToolCall;
import net.wsdjeg.nova.VoiceTextNormalizer;

/**
 * 聊天面板（JavaFX）
 *
 * 复用 :core 的消息层：
 * - GET /messages?since= 分页拉历史 -> ChatMessageMapper 转 Message
 * - POST / 发送 -> SSE（ChatStreamHelper）渲染未落库的尾部内容
 *
 * 历史消息的分页规则与 Android ChatActivity 完全一致（不要再退回整份拉取）：
 *
 *   打开会话   GET /session/:id 取 message_count
 *              -> since = max(1, message_count - PAGE_SIZE + 1) 拉最后一页
 *   滚到顶部   递减 PAGE_SIZE 再补一页（triggerLoadOlder，300ms 节流）
 *   SSE done   since = processedServerMessageCount + 1 只拉增量
 *   删除消息   整体重载（服务端索引已整体位移，本地不能自己挪）
 *
 * done 之后的交接（与 Android 端 ChatActivity 同一条路径，见 AGENTS.md
 * 的 "SSE done Freeze"）：
 *
 *   done(complete=true) -> ChatStreamHelper#freezeTail：尾部项保留成最终文本
 *                          并标记 streamSettled，缓冲不丢
 *   onStreamCompleted   -> 只触发一次增量刷新，**不** clearBuffer
 *                          （否则两次网络往返之间整条回复会闪一下消失）
 *   历史真的落地      -> added > 0 && streamingActive -> clearBuffer() 收尾
 *   complete=false     -> ChatStreamHelper 自己已经把尾部项丢掉，这里只刷新
 *
 * 图片（见 AGENTS.md 的 "Image Attachments" / "Bubble Image Thumbnails"）：
 * 服务端只认路径引用，所以链路是「选图 -> POST /session/:id/upload -> 把返回的
 * path 累积成待发送附件 -> 发送时带 images: [{path}]」。
 * 气泡里的缩略图走 GET /session/:id/file（DesktopImageLoader，共用 core 的
 * ImageCacheStore 缓存规则），失败时保留文件名标签 —— 绝不出现空白框。
 *
 * 可见项拆分（与 Android 的 MessageAdapter#visibleItems 同构）：
 * 一条 assistant 消息会拆成「思考卡片 / 正文气泡 / 各 tool_call 卡片 / 每轮用量
 * 徽章」多个可见项；相邻可见项间隔超过 5 分钟时插入时间分隔条。
 * 折叠状态保存在本类字段里（按稳定 key），因此 SSE 刷新与历史重载都不会丢。
 */
final class ChatPane extends BorderPane {

    /** 相邻可见项间隔超过这个值就插入时间分隔条（与 Android 一致：5 分钟） */
    private static final long TIME_SEPARATOR_GAP_MS = 5L * 60 * 1000;

    /** 思考卡片折叠时显示的行数（与 Android 的 COLLAPSED_REASONING_LINES 一致） */
    private static final int COLLAPSED_REASONING_LINES = 2;

    /** 工具卡片（调用 / 结果）折叠时显示的行数（与 Android 的 COLLAPSED_LINES 一致） */
    private static final int COLLAPSED_TOOL_LINES = 1;

    /** 工具卡片展开后最多显示的行数，超出后内部滚动（与 Android 的 EXPANDED_LINES 一致） */
    private static final int EXPANDED_TOOL_LINES = 10;

    /** 工具卡片每行的像素高度（Android 是 18sp/line：11sp 文字 + 行距 + 内边距） */
    private static final double TOOL_LINE_HEIGHT = 17;

    /** 正文字号（与 Android 的 14sp 一致） */
    private static final double BODY_FONT_SIZE = 14;

    // ── 配色：逐项对应 Android colors.xml / drawable（两端必须看起来是同一个产品）──

    /** 用户气泡（user_message_bg / user_message_text） */
    private static final String USER_BUBBLE_BG = "#2196F3";
    private static final String USER_TEXT_COLOR = "#FFFFFF";

    /** AI 气泡（ai_message_bg / ai_message_text） */
    private static final String AI_BUBBLE_BG = "#E0E0E0";
    private static final String AI_TEXT_COLOR = "#000000";

    /** 错误气泡（error_bg / error / error_text_color） */
    private static final String ERROR_BG_COLOR = "#FFEBEE";
    private static final String ERROR_BORDER_COLOR = "#F44336";
    private static final String ERROR_TEXT_COLOR = "#D32F2F";

    /** 成功色（colors.xml 的 success）：工具执行成功图标的填充色 */
    private static final String SUCCESS_COLOR = "#4CAF50";

    /** 提示气泡（notice_bg / text_hint / notice_text_color） */
    private static final String NOTICE_BG_COLOR = "#F5F5F5";
    private static final String NOTICE_BORDER_COLOR = "#9E9E9E";
    private static final String NOTICE_TEXT_COLOR = "#616161";

    /** 工具名 / 工具内容底色 */
    private static final String TOOL_NAME_COLOR = "#2196F3";
    private static final String TOOL_CONTENT_BG = "#CCCCCC";

    /** 次级文字色（时间分隔条 / 用量徽标 / 思考内容 / 工具结果正文） */
    private static final String TEXT_SECONDARY = "#757575";
    private static final String TIME_TEXT_COLOR = "#999999";

    /** 会话忙碌标志（「生成中…」）：强调色，与工具名的蓝同色系 */
    private static final String BUSY_COLOR = "#2196F3";

    // ── 消息卡片阴影（用户气泡 / 思考卡片 / Content 卡片三种共用这一组参数）──
    // 对应 Android 侧的 message_shadow_color + elevation 3dp。
    // JavaFX 的 DropShadow 没有平台那层折扣，这里的 0.10 就是最终不透明度；
    // Android 那边颜色 alpha 只是权重（还会再乘主题的 0.039 / 0.19），所以它的
    // message_shadow_color 写的是 0x99（≈60%）而不是 10% —— 两端数值不同、
    // 观感对齐才是目标，不要直接把 0.10 抄回 Android 的 colors.xml。
    // JavaFX 没有 elevation，只能用 DropShadow；这里统一走 createCardShadow()，
    // 不要在各个 builder 里各写一份参数（两端必须看起来是同一个产品）。

    /** 阴影色：同族墨色，alpha 约 10%（对应 request 里的"透明度低"） */
    private static final String CARD_SHADOW_COLOR = "rgba(30, 60, 100, 0.10)";
    /** 模糊半径：适中，既能看出层次又不会糊成一片 */
    private static final double CARD_SHADOW_RADIUS = 6;
    /** 垂直偏移：以向下扩散为主，不要明显的黑色边缘 */
    private static final double CARD_SHADOW_OFFSET_Y = 2;

    /** 等宽字族（工具卡片正文 / 参数用） */
    private static final String MONO_FAMILY = "Monospaced";
    /** 正文字族（与 MarkdownRenderer 一致，折叠行数测量用） */
    private static final String BODY_FAMILY =
            javafx.scene.text.Font.getDefault().getFamily();

    // ── 自适应宽度（按滚动区可用宽度实时算，见 adaptiveWidth）──
    // 这几个上限以前是写死的像素常量：默认 1080 宽看着刚好，放大 / 全屏之后气泡
    // 仍停在 520，右边空出一大片，表格单元格更是死守 200 一列。现在上下限都来自
    // 视口宽度：下限就是从前那个固定值，所以窄窗口下的表现与以前完全一致，
    // 只有窗口更宽时才跟着变宽（上限防止超宽屏上一行拉得太长读不下去）。

    /** 气泡最大宽度：滚动区可用宽度的比例 + 下限 / 上限 */
    private static final double BUBBLE_WIDTH_RATIO = 0.78;
    private static final double BUBBLE_MIN_WIDTH = 520;
    private static final double BUBBLE_MAX_WIDTH = 1100;

    /** 错误 / 提示气泡：更窄一些（与原来的 460 : 520 同一个比例） */
    private static final double SYSTEM_BUBBLE_WIDTH_RATIO = 0.68;
    private static final double SYSTEM_BUBBLE_MIN_WIDTH = 460;
    private static final double SYSTEM_BUBBLE_MAX_WIDTH = 900;

    /** 工具卡片正文 / 思考卡片折行测量：同样按气泡宽度等比放大 */
    private static final double TOOL_CONTENT_WIDTH_RATIO = 0.80;
    private static final double TOOL_CONTENT_MIN_WIDTH = 420;
    private static final double TOOL_CONTENT_MAX_WIDTH = 880;
    private static final double REASONING_WIDTH_RATIO = 0.58;
    private static final double REASONING_MIN_WIDTH = 300;
    private static final double REASONING_MAX_WIDTH = 640;

    // ── 消息卡片表面参数（Android 侧 res/values/dimens.xml 的同名 token）──
    // 四类卡片（用户气泡 / Content / 思考 / 工具）共用同一组圆角 + 内边距 +
    // 阴影，只靠底色与对齐区分；以前工具卡片独独少了阴影和内边距，看着像
    // 「正文卡片去掉阴影的副本」。两端必须一一对应：改这里就同步改 dimens.xml。
    /** 卡片圆角（= dimens.xml message_card_radius） */
    private static final double CARD_RADIUS = 16;
    /** 卡片内边距（= dimens.xml message_card_padding） */
    private static final double CARD_PADDING = 12;
    /** 工具卡片内容块的同心圆角 = 卡片圆角 - 卡片内边距（= dimens.xml tool_content_radius） */
    private static final double TOOL_CONTENT_RADIUS = CARD_RADIUS - CARD_PADDING;
    /** 气泡内边距（正文可用宽度 = 气泡宽度 - 两侧内边距），与 CARD_PADDING 同一个值 */
    private static final double BUBBLE_PADDING = CARD_PADDING;
    /** messagesBox 两侧内边距之和（算可用宽度时要先扣掉） */
    private static final double MESSAGES_H_PADDING = 16;

    /** 宽度变化的重绘防抖：拖动窗口边框时 viewportBounds 每帧都在变 */
    private static final int RESIZE_DEBOUNCE_MS = 180;
    /** 底部判定的像素容差（内容 / 视口高度的取整误差，与 Android 的 16dp 同量级） */
    private static final double BOTTOM_SLOP_PX = 16;
    /** 显式回到底部后的贴底锁定时长（与 Android scrollToBottomSmooth 的 600ms watcher 一致） */
    private static final long EXPLICIT_SCROLL_PIN_MS = 600;
    /** 流式内容更新时贴底锁定的续期时长（与 Android 的 STREAM_BOTTOM_FOLLOW_MS 一致） */
    private static final long STREAM_BOTTOM_PIN_MS = 400;
    /** 宽度档位粒度：宽度按这个像素数取整，桶没变就不重建任何节点 */
    private static final int WIDTH_BUCKET_PX = 8;

    /**
     * 当前宽度档位（viewport 宽 / WIDTH_BUCKET_PX），-1 表示还没算过
     *
     * 档位进每个可见项的内容签名（见 itemSignature），所以它一变所有依赖宽度的
     * 节点就会重建；档位没变则一个节点都不动 —— 拖动窗口时不会每帧重画整棵树。
     */
    private int widthBucket = -1;
    /** 宽度变化防抖（见构造函数里的 viewportBoundsProperty 监听） */
    private final PauseTransition resizeDebounce =
            new PauseTransition(Duration.millis(RESIZE_DEBOUNCE_MS));

    private final DesktopApp app;

    private final VBox messagesBox = new VBox(8);
    private final ScrollPane scrollPane;
    private final TextArea input = new TextArea();
    private final Button sendButton = new Button(t("发送"));
    private final Button stopButton = new Button(t("停止"));
    private final Button attachButton = new Button(t("图片"));
    private final Button voiceButton = new Button(t("语音"));

    /**
     * 会话忙碌标志（「生成中…」）
     *
     * 会话忙 = 「服务端 in_progress」或「SSE 尾部项还在」，两个来源都汇到
     * {@link #refreshBusyState()}。它是停止按钮能用与否的唯一来源 —— 以前
     * stopButton 只在 send() 的 HTTP 回调之间那几毫秒里 enable（POST / 一返回
     * 就 disable），用户根本按不到停止按钮，界面也看不出当前会话在生成。
     * 标题行只承载标题（见 AGENTS.md 的 "Chat toolbar session info"），
     * 所以这个标志放在动作栏左侧，绝不塞回 sessionTitleRow。
     */
    private final Label busyLabel = new Label(t("生成中…"));

    /** 会话是否正在生成（stopButton / sendButton / busyLabel 的开关状态） */
    private boolean sessionBusy;

    /**
     * 服务端会话的 in_progress（GET /sessions/:id 的权威值）
     *
     * 与 {@link #streamingActive} 一起决定 {@link #sessionBusy}：两个来源都要，
     * - 只看 SSE 尾部项：刚发出去还没收到 delta 的那几秒是空的；
     * - 只看轮询 in_progress：轮询 3 秒一次，停止 / 结束后按钮会晚 3 秒才复位。
     */
    private boolean serverInProgress;

    /**
     * 发送请求还在飞（POST / 还没回）
     *
     * 与 Android send() 里的 `isInProgress = true` 同一个作用：请求在飞的那段
     * 时间发送按钮必须禁用、停止按钮可用（此时服务端会话通常还没标 in_progress），
     * 否则用户在这几百毫秒里能看到一个「什么都没发生」的按钮状态。
     */
    private boolean sendInFlight;

    /** 附件条：先于输入行单独一行，空时 GONE，保证输入区高度不变 */
    private final FlowPane attachmentsBox = new FlowPane(6, 6);

    /** 斜杠命令补全（浮在输入行上方，仅在输入 "/xxx" 时可见） */
    private final SkillCompleter skillCompleter =
            new SkillCompleter(command -> {
                input.setText(command);
                input.positionCaret(command.length());
                input.requestFocus();
            });

    private final List<Message> messages = new ArrayList<>();
    /** 待发送图片：value 来自上传接口返回的 path（绝不自己编） */
    private final List<ImageRef> pendingImages = new ArrayList<>();

    /** 当前会话（会话设置 / 重试 / 删除等操作要用到 cwd、标题） */
    private Session currentSession;

    // ── 可折叠的会话信息（对应 Android 聊天页 Toolbar 里的标题 + 详情块）──
    // 折叠态：标题 + 一行「model · 思考强度」摘要；详情块（provider·model / cwd /
    // token 用量）默认隐藏，点标题行展开，点别处收起。展开后摘要行隐藏（详情块
    // 第 2 行已经负载 model，不能显示两遍）。展开状态不持久化（每个界面一个字段）。

    /** 标题行（始终可见）：标题 + 折叠态的 model · 思考强度摘要行 */
    private final VBox sessionTitleRow = new VBox(2);
    private final Label tvSessionTitle = new Label();
    /** 折叠态附加行（model · 思考强度）；展开态隐藏，避免与详情块重复 */
    private final Label tvSessionSummaryMeta = new Label();
    /** 详情块（GONE by default） */
    private final VBox llSessionDetail = new VBox(2);
    private final HBox llSessionMeta = new HBox(4);
    private final Label tvSessionProvider = new Label();
    private final Label tvSessionMetaSep = new Label("·");
    private final Label tvSessionInfo = new Label();
    private final Label tvSessionPath = new Label();
    private final HBox llSessionUsage = new HBox(8);
    private final Label tvSessionUsageTokens = new Label();
    /** 缓存命中率：⚡ 图标 + 百分比（图标是 SVG，JavaFX 没有彩色 emoji 字体） */
    private final HBox hbSessionCacheHit = new HBox(2);
    private final Label tvSessionCacheHit = new Label();

    /** 详情块是否展开（not persisted：默认折叠就是设计） */
    private boolean sessionInfoExpanded;

    /**
     * 折叠状态（按稳定 key）。SSE 每 80ms 就会重建一次视图，
     * 折叠状态若放在节点上会随之丢失 —— 与 Android 的 expandedReasoning /
     * expandedToolCalls 同一个理由。
     */
    private final Set<String> expandedReasoning = new HashSet<>();
    private final Set<String> expandedToolCalls = new HashSet<>();
    /** 工具执行结果（role=tool）的展开状态，与 Android 的 expandedToolResults 同一个键空间 */
    private final Set<String> expandedToolResults = new HashSet<>();

    private String sessionId;
    private ApiClient apiClient;
    private ChatStreamHelper streamHelper;
    private DesktopUploadHelper uploadHelper;
    private DesktopImageLoader imageLoader;
    private DesktopVoiceHelper voiceHelper;

    /**
     * 每个会话的图片加载器（按 baseUrl + sessionId 复用，LRU 保留几个）
     *
     * 以前换会话就 shutdown() 再 new：内存缩略图缓存与线程池随会话一起丢掉，
     * 切回看过的会话所有图片都要重新下载 + 解码，是切换卡顿的一大来源。
     */
    private static final int IMAGE_LOADER_LIMIT = 4;
    private final Map<String, DesktopImageLoader> imageLoaders =
            new LinkedHashMap<String, DesktopImageLoader>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(
                        Map.Entry<String, DesktopImageLoader> eldest) {
                    if (size() <= IMAGE_LOADER_LIMIT) {
                        return false;
                    }
                    DesktopImageLoader evicted = eldest.getValue();
                    if (evicted != null) {
                        evicted.shutdown();
                    }
                    return true;
                }
            };

    /**
     * 会话已加载状态快照（切回看过的会话先画快照，再做一次增量刷新）
     *
     * 没有它每次切换都是「两次串行网络往返（GET /sessions/:id ->
     * GET /messages）期间界面空白」，会话越长体感越卡。
     */
    private static final int SNAPSHOT_LIMIT = 5;
    private final Map<String, SessionSnapshot> snapshots =
            new LinkedHashMap<String, SessionSnapshot>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(
                        Map.Entry<String, SessionSnapshot> eldest) {
                    return size() > SNAPSHOT_LIMIT;
                }
            };

    /**
     * 一个会话在某一刻的已加载状态（消息列表 + 分页游标 + 已渲染的控件树）
     *
     * 控件树也是快照的一部分：渲染 key 带会话作用域，切回来时旧 key 与新会话
     * 一个都对不上，光有消息列表的话 renderMessages() 仍会把整批节点重建一遍
     * （每条消息还要过 MarkdownRenderer）。存下节点直接挂回去 = 零重建。
     */
    private static final class SessionSnapshot {
        final List<Message> messages;
        final Set<Integer> loadedServerIndices;
        final int totalMessageCount;
        final int currentSince;
        final int processedServerMessageCount;
        /** 与 {@link #renderedNodes} 平行的 key 列表（切回来要一起还原） */
        final List<String> renderedKeys;
        /** 与 {@link #renderedNodes} 平行的内容签名列表 */
        final List<String> renderedSignatures;
        /** 上次渲染出的可见项节点（顺序与 messagesBox 的子节点一致） */
        final List<Node> renderedNodes;

        SessionSnapshot(List<Message> messages, Set<Integer> loadedServerIndices,
                        int totalMessageCount, int currentSince,
                        int processedServerMessageCount,
                        List<String> renderedKeys, List<String> renderedSignatures,
                        List<Node> renderedNodes) {
            this.messages = messages;
            this.loadedServerIndices = loadedServerIndices;
            this.totalMessageCount = totalMessageCount;
            this.currentSince = currentSince;
            this.processedServerMessageCount = processedServerMessageCount;
            this.renderedKeys = renderedKeys;
            this.renderedSignatures = renderedSignatures;
            this.renderedNodes = renderedNodes;
        }
    }

    /** 上一帧已渲染可见项的 key（判断「还是不是同一项」） */
    private final List<String> renderedKeys = new ArrayList<>();
    /** 上一帧已渲染可见项的内容签名（判断「内容有没有变」） */
    private final List<String> renderedSignatures = new ArrayList<>();
    /**
     * 上一帧里「属于历史消息」的项数（renderedKeys 的前缀长度）
     *
     * renderedKeys 的后缀是流式尾部项（对应 streamingMessage）。尾部项是
     * 「这一轮还没落地」的临时状态，切走即作废 —— 存进快照会在恢复时让同一条
     * 内容以「尾部气泡 + 历史气泡」出现两次（切走期间增量刷新已经把它拉进
     * 历史了）。所以快照只收前缀这 renderedHistoryCount 项。
     */
    private int renderedHistoryCount;

    /** 正在流式渲染的尾部消息（不进入 messages 列表） */
    private Message streamingMessage;
    /** 尾部项是否存在（对应 Android 的 streamingActive） */
    private boolean streamingActive;

    // ── 历史消息分页状态（与 Android ChatActivity 同一套规则）──
    // 打开会话只拉「最后一页」；向上滚到顶再补一页更早的；SSE done / 重试 /
    // 删除之后只做增量（since = processedServerMessageCount + 1）。
    // 以前这里是 getMessages() 整份历史，会话越长越慢，也和安卓不同。

    /** 每页消息数（与 Android ChatActivity#PAGE_SIZE 一致） */
    private static final int PAGE_SIZE = 50;
    /** 补页触发的最小间隔（与 Android MIN_LOAD_INTERVAL_MS 一致） */
    private static final long MIN_LOAD_INTERVAL_MS = 300;
    /**
     * 历史消息轮询间隔（与 Android ChatActivity#REFRESH_INTERVAL_MS 一致）
     *
     * SSE 只推 content / reasoning / tool_call / done，**不推**服务端写进会话
     * 历史的 error / notice 条目（例如限流重试提示），也不推别的客户端
     * （Neovim）产生的消息。所以必须有一个与 Android 同节奏的轮询去拉
     * 「processedServerMessageCount 之后有没有新条目」，否则那些条目在桌面端
     * 永远不出现（SSE 既不产生 delta 也不产生 done，连 onStreamCompleted 都
     * 不会触发）。
     */
    private static final long REFRESH_INTERVAL_MS = 3000;

    /** 服务端消息总数（GET /session/:id 的 message_count） */
    private int totalMessageCount;
    /** 已加载区间的最小服务端索引（1-based） */
    private int currentSince;
    /** 已处理到的服务端消息索引（增量拉取的游标） */
    private int processedServerMessageCount;
    /** 正在向上补拉更早的一页 */
    private boolean isLoadingOlder;
    /** 上一次补页触发时间（节流用） */
    private long lastLoadTriggerTime;
    /** 历史消息轮询定时器（openSession 启动，换会话 / 关闭时停） */
    private Timeline messagePollTimeline;
    /** 上一轮轮询请求是否还在飞（服务端慢的时候不往里堆请求） */
    private boolean messagePollInFlight;
    /**
     * 初始页（或快照）是否已经落地
     *
     * 轮询必须等它变 true：否则第一轮轮询会看到 processedServerMessageCount = 0
     * 而去拉 since=1 的**全量**历史，长会话上一次就是几千条。
     * 与 Android 的 isInitialLoadComplete 同一个守卫。
     */
    private boolean initialLoadComplete;
    /**
     * 增量结果落地后是否要滚到底部
     *
     * 在「请求发出时」取一次 isAtBottom()（对应 Android 的 wasAtBottom）：
     * 回调到达时用户可能已经往上翻了，那时再判断就会把人拽回底部。
     */
    private boolean scrollToBottomOnAppend;
    /**
     * 已入库消息的服务端索引集合，用于增量 / 补页去重
     *
     * 用索引而不是内容指纹：同一段文本在会话里可以合法地出现多次
     * （重复提问、重试），按内容去重会吞掉真正的新消息。
     */
    private final Set<Integer> loadedServerIndices = new HashSet<>();

    /**
     * 分页请求的序号（每发一次「整份替换」请求就自增）
     *
     * 冷切会话时最后一页是「先按列表里的 message_count 拉、再按详情回来后
     * 的真实数量重拉」两路并行发出的（见 loadInitialPage）。两路都带了
     * replace=true，谁晚到谁就会把列表覆盖成自己那个窗口 —— 只按 sessionId
     * 判断「是否过期」挡不住同会话内的先发后到。这里用序号认「哪一路是最新的」，
     * 非最新那一路的回包直接丢弃。
     */
    private int messagesRequestSeq;

    /**
     * 正在程序性滚动（scrollToBottom / scrollToPixels / renderMessages 恢复位置）
     *
     * 这些操作也会改 vvalue，若不屏蔽，「代码把视口滚到 0」会被当成用户滚到顶，
     * 于是每次渲染都触发一次补页请求。
     */
    private boolean programmaticScroll;

    /**
     * 贴底锁定：置位后内容每长高一次就再滚到底部一次，直到到期或被用户滚走
     *
     * 只 set 一次 vvalue **不足以** 贴住底部：ScrollPaneSkin 在内容高度变化后
     * 会按比例重算滚动条的值（boundsChangeListener 里的
     * newValueY = (oldPositionY / newPositionY) * vsb.getValue()），于是「加完消息
     * 设 vvalue = vmax」在一次布局之后又被拉回到小于 1 的位置 —— 用户看到的
     * 现象就是「发了消息并没有自动下滚」。所以必须锁定一段时间，
     * 在每次布局之后补一次（与 Android 的 bottomAlignWatcher 同一思路）。
     */
    private boolean pinBottomActive;
    /** 贴底锁定的到期时间（毫秒时间戳）；0 表示未锁定 */
    private long pinBottomDeadline;
    /** 贴底锁定期间监听 messagesBox 高度变化（内容长高一次就补滚一次） */
    private javafx.beans.value.ChangeListener<Number> bottomPinWatcher;
    /**
     * 贴底锁定到期自动解除
     *
     * 光靠「下次事件到达时发现已过期」不够：锁定到期后可能长时间没有任何
     * 高度 / vvalue 变化，pinBottomActive 就一直挂着，把之后的用户滚动也当成
     * 「锁定期的布局修正」再拽回底部。定时器负责准时摘掉它。
     */
    private final PauseTransition pinExpiry = new PauseTransition();

    ChatPane(DesktopApp app) {
        this.app = app;
        setPadding(new Insets(8));

        messagesBox.setPadding(new Insets(8));
        scrollPane = new ScrollPane(messagesBox);
        scrollPane.setFitToWidth(true);
        setCenter(scrollPane);

        // 窗口宽度变化 -> 重算自适应宽度档位（气泡 / 表格单元格跟着变）
        //
        // viewportBoundsProperty 在拖动窗口边框时每帧都在变，所以这里挂防抖：
        // 停顿 RESIZE_DEBOUNCE_MS 之后才比较档位，档位真变了才重绘（不是每帧）。
        scrollPane.viewportBoundsProperty().addListener((obs, old, bounds) -> {
            if (bounds == null || bounds.getWidth() <= 0) {
                return;
            }
            resizeDebounce.setOnFinished(e -> applyWidthIfChanged());
            resizeDebounce.playFromStart();
        });

        // 滚到顶部自动补拉更早的一页：对应 Android 的 onScrollStateChanged ->
        // triggerLoadOlder，同样带 300ms 节流（滚动事件很密，不节流会把同一页
        // 反复请求多次）。这里只在已经接近顶部（vvalue <= 0.001）时触发。
        //
        // 这个监听同时负责贴底锁定的第 2 条维护：
        // vvalue 被 ScrollPaneSkin 按比例拉回（内容长高时的默认行为，见
        // ScrollPaneSkin#boundsChangeListener）-> 立刻再贴一次。
        // 只 set 一次 vvalue = vmax 贴不住底，原因就是它。
        // 用户意图（滚轮 / 按下滚动条 / 鼠标按在消息区）由下面两处 filter 解除锁定。
        scrollPane.vvalueProperty().addListener((obs, old, now) -> {
            if (programmaticScroll) {
                return;
            }
            if (pinBottomActive) {
                if (System.currentTimeMillis() > pinBottomDeadline) {
                    uninstallBottomPinWatcher();
                } else if (now == null || now.doubleValue() < scrollPane.getVmax() - 1e-6) {
                    applyVvalue(scrollPane.getVmax());
                    return;
                }
            }
            if (now != null && now.doubleValue() <= 0.001) {
                triggerLoadOlder();
            }
        });

        // 用户主动操作就解除贴底锁定：
        //   滚轮（ScrollEvent）是用户意图最直接的信号，且早于 vvalue 变化到达
        //   鼠标按下覆盖拖滚动条 —— 按下时先解除，才不会和上面的贴底修正打架
        scrollPane.addEventFilter(javafx.scene.input.ScrollEvent.SCROLL, e -> {
            if (pinBottomActive) {
                uninstallBottomPinWatcher();
            }
        });
        scrollPane.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e -> {
            if (pinBottomActive) {
                uninstallBottomPinWatcher();
            }
        });

        setTop(buildHeader());

        // 点标题行以外的任何地方都收起详情块（不消费事件，
        // 所以「点输入框」在收起的同时还能聚焦输入 —— 与 Android 一致）
        addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e -> {
            if (sessionInfoExpanded && !isPointInsideView(sessionTitleRow, e)) {
                setSessionInfoExpanded(false);
            }
        });

        input.setPromptText(t("输入消息，Ctrl+Enter 发送；输入 / 触发 skill 补全"));
        input.setPrefRowCount(3);
        input.setOnKeyPressed(e -> {
            if (e.isControlDown() && e.getCode() == javafx.scene.input.KeyCode.ENTER) {
                send();
            }
        });
        // 斜杠命令补全：输入变化就交给 SkillCompleter 判断是否该弹窗
        input.textProperty().addListener((obs, old, now) -> skillCompleter.handleInput(now));

        sendButton.setOnAction(e -> send());
        stopButton.setOnAction(e -> stop());
        // 初始状态：没有会话在生成，停止按钮禁用 / 发送按钮可用 / 标志隐藏。
        // 三者的开关只有一个入口 refreshBusyState()，不再在别处各拨一次。
        refreshBusyState();

        attachButton.setOnAction(e -> pickImages());
        voiceButton.setOnAction(e -> voiceHelper.startVoiceInput());

        attachmentsBox.setPadding(new Insets(4, 0, 4, 0));
        hide(attachmentsBox);

        HBox.setHgrow(input, Priority.ALWAYS);
        HBox inputRow = new HBox(8, input,
                new VBox(4, attachButton, voiceButton, sendButton, stopButton));
        inputRow.setAlignment(Pos.CENTER_LEFT);
        inputRow.setPadding(new Insets(8, 0, 0, 0));

        // skills 弹窗浮在附件条与输入行之上（与 Android 的 rv_skills 位置一致）
        VBox bottom = new VBox(skillCompleter.node(), attachmentsBox, inputRow);
        setBottom(bottom);

        uploadHelper = new DesktopUploadHelper(null, app.settings());
        uploadHelper.setListener(uploadListener());
        voiceHelper = new DesktopVoiceHelper(new DesktopVoiceHelper.Callback() {
            @Override
            public void onTextRecognized(String text) {
                // 与 Vosk 同一条路径：先归一化再 join，中文之间不插空格
                String merged = VoiceTextNormalizer.join(input.getText(), text);
                input.setText(merged);
                input.positionCaret(merged.length());
                input.requestFocus();
            }

            @Override
            public void onStatus(String message) {
                app.setStatus(message);
            }

            @Override
            public void onVoiceStateChanged(int state) {
                applyVoiceButtonState(state);
            }
        }, app.settings());
        applyVoiceButtonState(DesktopVoiceHelper.STATE_IDLE);
    }

    /**
     * 语音按钮的三态外观（空闲 / 录音中 / 识别中）
     *
     * 状态机在 {@link DesktopVoiceHelper} 里，这里只负责把 state 画到按钮上：
     * - IDLE        -> 「语音」，可点
     * - RECORDING   -> 「停止录音」，可点（再点一次 = 结束并上传）
     * - RECOGNIZING -> 「识别中…」，**禁用**（这一段点下去什么都不该发生）
     *
     * 以前只有一个 boolean（listening），识别中也是「停止录音」且仍可点；
     * 再加上 helper 在成功后没回调，按钮就永远停在「停止录音」上 ——
     * 用户看到的现象正是「按了没反应 + 界面一直显示停止录音」。
     */
    private void applyVoiceButtonState(int state) {
        switch (state) {
            case DesktopVoiceHelper.STATE_RECORDING:
                voiceButton.setText(t("停止录音"));
                voiceButton.setDisable(false);
                break;
            case DesktopVoiceHelper.STATE_RECOGNIZING:
                voiceButton.setText(t("识别中…"));
                voiceButton.setDisable(true);
                break;
            default:
                voiceButton.setText(t("语音"));
                voiceButton.setDisable(false);
                break;
        }
    }

    // ==================== 自适应宽度 ====================

    /**
     * 滚动区可用宽度（视口宽度扣掉 messagesBox 两侧内边距）
     *
     * 还没布局（viewport 宽为 0）时返回 0 —— 所有调用方都把它当成
     * 「宽度未知」，退回各自的下限常量，绝不用屏幕尺寸去猜。
     */
    private double availableWidth() {
        if (scrollPane == null) {
            return 0;
        }
        javafx.geometry.Bounds bounds = scrollPane.getViewportBounds();
        if (bounds == null || bounds.getWidth() <= 0) {
            return 0;
        }
        return Math.max(0, bounds.getWidth() - MESSAGES_H_PADDING);
    }

    /**
     * 按当前可用宽度算一个区间内的宽度（比例 -> 夹在 [min, max]）
     *
     * 可用宽度未知（0）时返回 min —— 也就是自适应之前的那个固定值，
     * 所以窄窗口 / 第一帧的表现与从前完全一致。
     */
    private double adaptiveWidth(double ratio, double min, double max) {
        double avail = availableWidth();
        if (avail <= 0) {
            return min;
        }
        return Math.max(min, Math.min(max, avail * ratio));
    }

    /** 气泡最大宽度（正文气泡） */
    private double bubbleMaxWidth() {
        return adaptiveWidth(BUBBLE_WIDTH_RATIO, BUBBLE_MIN_WIDTH, BUBBLE_MAX_WIDTH);
    }

    /** 气泡内留给正文的宽度（表格单元格按它均分） */
    private double bubbleContentWidth() {
        return Math.max(0, bubbleMaxWidth() - BUBBLE_PADDING * 2);
    }

    /** 错误 / 提示气泡的最大宽度 */
    private double systemBubbleMaxWidth() {
        return adaptiveWidth(SYSTEM_BUBBLE_WIDTH_RATIO, SYSTEM_BUBBLE_MIN_WIDTH,
                SYSTEM_BUBBLE_MAX_WIDTH);
    }

    /** 工具卡片正文的宽度上限（折行测量与 Label 宽度共用同一个值） */
    private double toolContentWidth() {
        return adaptiveWidth(TOOL_CONTENT_WIDTH_RATIO, TOOL_CONTENT_MIN_WIDTH,
                TOOL_CONTENT_MAX_WIDTH);
    }

    /** 思考卡片正文的宽度上限（折行测量用） */
    private double reasoningWidth() {
        return adaptiveWidth(REASONING_WIDTH_RATIO, REASONING_MIN_WIDTH, REASONING_MAX_WIDTH);
    }

    /**
     * 宽度档位（8px 一档）
     *
     * 只有档位真的变了才重绘 —— 拖动窗口边框时 viewport 宽度每帧都在跳，
     * 每帧重建整棵控件树比渲染慢得多。
     */
    private int currentWidthBucket() {
        return (int) (availableWidth() / WIDTH_BUCKET_PX);
    }

    /**
     * 宽度档位变了就重绘一次（viewport 监听 + 防抖后调用）
     *
     * 重绘走 renderMessages()：档位进了每个可见项的签名，所以档位一变
     * 依赖宽度的节点（气泡 / 表格 / 工具卡片 / 思考卡片）自动重建，
     * 档位没变则一个节点都不动。
     */
    private void applyWidthIfChanged() {
        int bucket = currentWidthBucket();
        if (bucket == widthBucket) {
            return;
        }
        widthBucket = bucket;
        renderMessages();
    }

    /**
     * 头部：可折叠的会话信息 + 会话级动作栏
     *
     * 与 Android 聊天页的 Toolbar 结构一一对应（见 AGENTS.md 的
     * "Chat Toolbar Session Info (collapsible)"）：
     *
     *   ll_session_summary_row   标题 + 折叠态摘要行（model · 思考强度）
     *   ll_session_detail        默认折叠：
     *     ll_session_meta        provider · model
     *     tv_session_path        cwd
     *     ll_session_usage       token 用量 + ⚡缓存命中率
     *
     * 点标题行展开；点别处收起。没有展开箭头 —— 唯一反馈是详情块本身
     * 与标题字号（展开时 16sp 加粗）。展开后摘要行隐藏：详情块第 2 行
     * 已经负载 model，同一个值不该同时出现在两处。
     */
    private Node buildHeader() {
        tvSessionTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 16px;"
                + " -fx-text-fill: #222222;");
        tvSessionTitle.setMaxWidth(Double.MAX_VALUE);

        // 折叠态附加行：model · 思考强度（内容由 updateSessionMetaDisplay 拼装）
        tvSessionSummaryMeta.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");
        tvSessionSummaryMeta.setMaxWidth(Double.MAX_VALUE);

        // 标题行 = 标题 + 摘要行；不允许把用量 / 按钮 / 箭头塞进这一行
        sessionTitleRow.getChildren().addAll(tvSessionTitle, tvSessionSummaryMeta);
        sessionTitleRow.setAlignment(Pos.CENTER_LEFT);
        sessionTitleRow.setStyle("-fx-cursor: hand;");
        sessionTitleRow.setOnMouseClicked(e -> toggleSessionInfoExpanded());

        // ── 详情块 ──
        tvSessionProvider.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");
        tvSessionMetaSep.setStyle("-fx-text-fill: #999999; -fx-font-size: 11px;");
        tvSessionInfo.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");
        // provider 是 wrap_content（展示名短），model 吃掉剩余宽度并尾部省略
        tvSessionInfo.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(tvSessionInfo, Priority.ALWAYS);
        llSessionMeta.getChildren().addAll(tvSessionProvider, tvSessionMetaSep, tvSessionInfo);
        llSessionMeta.setAlignment(Pos.CENTER_LEFT);

        tvSessionPath.setStyle("-fx-text-fill: #888888; -fx-font-size: 11px;");
        tvSessionPath.setMaxWidth(Double.MAX_VALUE);

        tvSessionUsageTokens.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");
        tvSessionCacheHit.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");
        hbSessionCacheHit.setAlignment(Pos.CENTER_LEFT);
        hbSessionCacheHit.getChildren().addAll(
                NovaIcons.of(NovaIcons.BOLT, 10, NovaIcons.CACHE_BOLT_COLOR),
                tvSessionCacheHit);
        llSessionUsage.getChildren().addAll(tvSessionUsageTokens, hbSessionCacheHit);
        llSessionUsage.setAlignment(Pos.CENTER_LEFT);

        llSessionDetail.getChildren().addAll(llSessionMeta, tvSessionPath, llSessionUsage);
        llSessionDetail.setPadding(new Insets(0, 0, 6, 0));

        hide(llSessionDetail);
        hide(llSessionUsage);
        // 折叠态默认：0% 的缓存命中用 INVISIBLE 而不是 GONE，
        // 这样 token 位数变化时闪电那一列不会左右跳
        hbSessionCacheHit.setVisible(false);

        // 标题行在最上方（最重要的信息），详情块紧随其后，动作栏单独一行放在最后。
        // 动作栏绝不塞进标题行 —— 标题行只承载标题。
        VBox header = new VBox(sessionTitleRow, llSessionDetail, buildActionBar());
        // 初始即「折叠」状态：字号与可见性都走同一个入口，避免两处样式漂移
        applySessionInfoExpanded();
        return header;
    }

    /**
     * 会话级动作栏：重试 / 清空 / 预览 / 会话设置
     *
     * 对应 Android 聊天页右上角菜单里的同名项（chat_menu.xml）：
     * 重试是「让服务端重跑最后一轮」，清空只清消息不删会话，
     * 预览把 GET /session?id= 返回的 HTML 弹出来，会话设置打开设置窗口。
     */
    private Node buildActionBar() {
        Button retry = new Button(t("重试"));
        retry.setOnAction(e -> retrySession());

        Button clear = new Button(t("清空"));
        clear.setOnAction(e -> clearSession());

        Button preview = new Button(t("预览"));
        preview.setOnAction(e -> showPreview());

        Button settings = new Button(t("会话设置"));
        settings.setOnAction(e -> {
            if (currentSession != null) {
                app.openSessionSettingsFor(currentSession);
            } else {
                app.setStatus(t("请先选择一个会话"));
            }
        });

        busyLabel.setStyle("-fx-text-fill: " + BUSY_COLOR + "; -fx-font-size: 11px;");
        busyLabel.setVisible(false);
        busyLabel.setManaged(false);
        HBox.setMargin(busyLabel, new Insets(0, 0, 0, 2));

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox bar = new HBox(6, busyLabel, spacer, retry, clear, preview, settings);
        bar.setAlignment(Pos.CENTER_LEFT);
        // 动作按钮的点击不应该顺带展开/收起详情块
        bar.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_CLICKED,
                javafx.event.Event::consume);
        return bar;
    }

    // ==================== 可折叠的会话信息 ====================

    private void toggleSessionInfoExpanded() {
        setSessionInfoExpanded(!sessionInfoExpanded);
    }

    /** 展开 / 收起详情块（只切可见性，不重新拉数据） */
    private void setSessionInfoExpanded(boolean expanded) {
        this.sessionInfoExpanded = expanded;
        applySessionInfoExpanded();
    }

    private void applySessionInfoExpanded() {
        llSessionDetail.setVisible(sessionInfoExpanded);
        llSessionDetail.setManaged(sessionInfoExpanded);
        // 折叠态附加行（model · 思考强度）只在折叠态显示：展开后详情块第 2 行
        // 已经负载 model，同一个值显示两遍就是重复。
        boolean showSummary = !sessionInfoExpanded
                && tvSessionSummaryMeta.getText() != null
                && !tvSessionSummaryMeta.getText().isEmpty();
        tvSessionSummaryMeta.setVisible(showSummary);
        tvSessionSummaryMeta.setManaged(showSummary);
        applySessionTitleAppearance();
    }

    /**
     * 标题字号随展开状态变化
     *
     * 折叠（默认）时与 Android 其它页面 Toolbar 标题一致，展开时回到本页
     * 原来的 16sp 加粗 —— 这一对必须成对修改，不要单独改一个。
     */
    private void applySessionTitleAppearance() {
        if (sessionInfoExpanded) {
            tvSessionTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 16px;"
                    + " -fx-text-fill: #222222;");
        } else {
            tvSessionTitle.setStyle("-fx-font-weight: normal; -fx-font-size: 13px;"
                    + " -fx-text-fill: #333333;");
        }
    }

    /**
     * 刷新详情块内容（与展开状态无关，始终最新）
     *
     * provider 走 SettingsStore 的展示名缓存 —— 模块名仍是所有接口的主键，
     * 这里只改渲染文字。折叠态的摘要行（model · 思考强度）同样在这里填，
     * 因为它读的是同一份 Session。
     */
    private void updateSessionMetaDisplay() {
        Session s = currentSession;
        if (s == null) {
            tvSessionTitle.setText("");
            tvSessionSummaryMeta.setText("");
            hide(tvSessionSummaryMeta);
            hide(llSessionMeta);
            hide(tvSessionPath);
            hide(llSessionUsage);
            return;
        }
        tvSessionTitle.setText(s.getTitle());

        String provider = s.getProvider() != null ? s.getProvider() : "";
        String accountId = s.getAccountId() != null && !s.getAccountId().isEmpty()
                ? s.getAccountId()
                : (app.activeAccount() != null ? app.activeAccount().getId() : "");
        String providerLabel = provider.isEmpty()
                ? ""
                : app.settings().getProviderDisplayName(accountId, provider);
        String model = s.getModel() != null ? s.getModel() : "";

        boolean hasMeta = !providerLabel.isEmpty() || !model.isEmpty();
        tvSessionProvider.setText(providerLabel);
        tvSessionInfo.setText(model);
        tvSessionMetaSep.setVisible(!providerLabel.isEmpty() && !model.isEmpty());
        tvSessionMetaSep.setManaged(!providerLabel.isEmpty() && !model.isEmpty());
        llSessionMeta.setVisible(hasMeta);
        llSessionMeta.setManaged(hasMeta);

        // 折叠态附加行：model · 思考强度
        // model 为空（新会话 / 服务端还没选模型）时整行隐藏 —— 只挂着一个「默认」
        // 毫无信息量；有 model 时思考强度一定有一项（空值本身就是「默认」）。
        if (model.isEmpty()) {
            tvSessionSummaryMeta.setText("");
            hide(tvSessionSummaryMeta);
        } else {
            tvSessionSummaryMeta.setText(
                    model + " · " + formatReasoningEffortLabel(s.getReasoningEffort()));
            boolean showSummary = !sessionInfoExpanded;
            tvSessionSummaryMeta.setVisible(showSummary);
            tvSessionSummaryMeta.setManaged(showSummary);
        }

        String cwd = s.getCwd() != null ? s.getCwd() : "";
        tvSessionPath.setText(cwd);
        tvSessionPath.setVisible(!cwd.isEmpty());
        tvSessionPath.setManaged(!cwd.isEmpty());

        // 用量：总量为 0 时整块 GONE（新会话 / 服务端没回数据）；
        // 缓存命中率 0% 时保留占位的 INVISIBLE，避免数字位数变化时左右跳
        if (s.getUsageTotalTokens() <= 0) {
            llSessionUsage.setVisible(false);
            llSessionUsage.setManaged(false);
        } else {
            llSessionUsage.setVisible(true);
            llSessionUsage.setManaged(true);
            tvSessionUsageTokens.setText(Session.formatTokens(s.getUsageTotalTokens()) + " tok");
            int hit = s.getUsageCacheHitPercent();
            tvSessionCacheHit.setText(hit + "%");
            hbSessionCacheHit.setVisible(hit > 0);
        }
    }

    /**
     * 思考强度（reasoning_effort）的界面文案
     *
     * 空串（含未知取值）=「默认」（清除该会话设置，回落 provider 自身默认深度）。
     * 与 Android 的 formatReasoningEffortLabel 同一套映射，文案走 DesktopStrings。
     */
    private String formatReasoningEffortLabel(String effort) {
        String normalized = effort != null ? effort.trim().toLowerCase() : "";
        switch (normalized) {
            case "low":
                return t("低");
            case "medium":
                return t("中");
            case "high":
                return t("高");
            default:
                return t("默认");
        }
    }

    /**
     * 从服务端重取会话详情（token 累计值、provider·model、cwd 只有服务端知道）
     *
     * 只在「历史里出现了新消息」时调一次 —— 展开 / 收起详情块不触发任何请求
     * （展开只是 visibility 变化，见 AGENTS.md 的 "Chat toolbar session info"）。
     */
    private void refreshSessionDetail() {
        if (apiClient == null || sessionId == null) {
            return;
        }
        final String requestingSession = sessionId;
        apiClient.getSession(sessionId, accountId(), new ApiClient.SessionCallback() {
            @Override
            public void onSuccess(Session fresh) {
                if (fresh == null || !requestingSession.equals(sessionId)) {
                    return;
                }
                applySessionDetail(fresh);
            }

            @Override
            public void onError(String error) {
                // 详情块是辅助信息：拉不到就保留上一次的值，不打扰用户
            }
        });
    }

    /** 当前会话所属账号 ID（会话自带账号优先，退回当前默认账号） */
    private String accountId() {
        if (currentSession != null && currentSession.getAccountId() != null
                && !currentSession.getAccountId().isEmpty()) {
            return currentSession.getAccountId();
        }
        return app.activeAccount() != null ? app.activeAccount().getId() : null;
    }

    /**
     * 应用一份会话详情：刷新详情块，并写回本地缓存
     *
     * 会话列表的用量显示与详情块读的是同一份数字，写回缓存让列表也同步更新。
     *
     * 只有值真的变了才写：getSession + updateSession 都是「整表 JSON 解析 +
     * 整表序列化」，切会话时每切一次都要跑，数字没变就是白烧一遍 FX 线程。
     */
    private void applySessionDetail(Session fresh) {
        currentSession = fresh;
        // message_count 是分页的起点：每次拿到会话详情都同步一次游标基准
        // （与 Android refreshSessionStatus 里 totalMessageCount = serverSession.getMessageCount() 一致）
        totalMessageCount = fresh.getMessageCount();
        // 服务端的 in_progress 是「会话在生成」的权威值：3 秒轮询就会回来一次，
        // 停止按钮 / 生成中标志都由它跟着变（只靠 SSE 尾部项看不到刚发出的那几秒）
        if (serverInProgress != fresh.isInProgress()) {
            serverInProgress = fresh.isInProgress();
            refreshBusyState();
        }
        updateSessionMetaDisplay();
        if (app.sessionStore() == null) {
            return;
        }
        Session cached = app.sessionStore().getSession(fresh.getSessionId());
        if (cached == null) {
            return;
        }
        boolean changed = false;
        if (!equal(cached.getTitle(), fresh.getTitle())) {
            cached.setTitle(fresh.getTitle());
            changed = true;
        }
        if (!equal(cached.getProvider(), fresh.getProvider())) {
            cached.setProvider(fresh.getProvider());
            changed = true;
        }
        if (!equal(cached.getModel(), fresh.getModel())) {
            cached.setModel(fresh.getModel());
            changed = true;
        }
        if (!equal(cached.getCwd(), fresh.getCwd())) {
            cached.setCwd(fresh.getCwd());
            changed = true;
        }
        // 思考强度可能被 /reasoning 等命令从别的客户端改掉：
        // 折叠态摘要行（model · 思考强度）读的是这份值，不写回就一直显示旧值
        if (!equal(cached.getReasoningEffort(), fresh.getReasoningEffort())) {
            cached.setReasoningEffort(fresh.getReasoningEffort());
            changed = true;
        }
        if (cached.getMessageCount() != fresh.getMessageCount()) {
            cached.setMessageCount(fresh.getMessageCount());
            changed = true;
        }
        if (cached.getUsageTotalTokens() != fresh.getUsageTotalTokens()) {
            cached.setUsageTotalTokens(fresh.getUsageTotalTokens());
            changed = true;
        }
        if (cached.getUsagePromptTokens() != fresh.getUsagePromptTokens()) {
            cached.setUsagePromptTokens(fresh.getUsagePromptTokens());
            changed = true;
        }
        if (cached.getUsageCompletionTokens() != fresh.getUsageCompletionTokens()) {
            cached.setUsageCompletionTokens(fresh.getUsageCompletionTokens());
            changed = true;
        }
        if (cached.getUsageCachedTokens() != fresh.getUsageCachedTokens()) {
            cached.setUsageCachedTokens(fresh.getUsageCachedTokens());
            changed = true;
        }
        if (changed) {
            app.sessionStore().updateSession(cached);
        }
    }

    /**
     * 会话忙碌状态：{@link #serverInProgress} || {@link #sendInFlight} || 还在生成的 SSE 尾部项
     *
     * 与 Android 的 isInProgress 同一个语义（那边它同时驱动「发送按钮变停止按钮」
     * 这一件事，桌面端是两颗按钮 + 一个状态标签，但判据必须一致）：
     *
     * - 停止按钮只在忙碌时可点（以前它在 POST / 的回调之间才短暂 enable，
     *   用户根本按不到）
     * - 生成中禁止发送（Android 里那颗按钮已经被换成停止了，效果相同）
     * - 动作栏左侧显示「生成中…」，让用户看得出当前会话在跑
     *
     * 冻结中的尾部项（streamSettled=true）**不算**忙碌：服务端已经落库，
     * 只差两次往返把正式消息拉进历史，这时停止没有意义。
     */
    private void refreshBusyState() {
        boolean streaming = streamingMessage != null && !streamingMessage.isStreamSettled();
        boolean busy = serverInProgress || sendInFlight || streaming;
        sessionBusy = busy;
        stopButton.setDisable(!busy);
        sendButton.setDisable(busy);
        busyLabel.setVisible(busy);
        busyLabel.setManaged(busy);
    }

    private static boolean equal(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    /** 判断点击点是否落在某个节点内（用屏幕坐标，避免与局部坐标混用） */
    private static boolean isPointInsideView(Node node, javafx.scene.input.MouseEvent e) {
        if (node == null || node.getScene() == null) {
            return false;
        }
        javafx.geometry.Bounds bounds = node.localToScreen(node.getBoundsInLocal());
        if (bounds == null) {
            return false;
        }
        return bounds.contains(e.getScreenX(), e.getScreenY());
    }

    /** 打开一个会话：拉历史消息并建立 SSE 订阅 */
    void openSession(Session session) {
        if (session == null) {
            return;
        }
        // 离开上一个会话前先把它的已加载状态存下来（切回来秒开）
        stashSnapshot();

        stopStreamHelper();
        skillCompleter.hide();
        // 换会话：上一会话的贴底锁定必须解除，否则新会话一进来就被拽到底部
        uninstallBottomPinWatcher();
        // 换会话要放掉麦克风，并让在途的识别结果过期（否则会写进新会话的输入框）
        voiceHelper.cancel();

        this.currentSession = session;
        this.sessionId = session.getSessionId();
        this.apiClient = app.apiClient();
        this.messages.clear();
        this.pendingImages.clear();
        this.streamingMessage = null;
        this.streamingActive = false;
        // 换会话：忙碌状态按新会话重置（服务端 in_progress 取列表里带的那一份，
        // 详情回来后会再校正一次；上一会话的在途发送 / 停止都不该带过来）
        this.serverInProgress = session.isInProgress();
        this.sendInFlight = false;
        refreshBusyState();

        // 换会话：分页状态全部重置（串到上一个会话的游标会让增量拉错区间）
        this.loadedServerIndices.clear();
        this.totalMessageCount = session.getMessageCount();
        this.currentSince = 0;
        this.processedServerMessageCount = 0;
        this.isLoadingOlder = false;
        this.lastLoadTriggerTime = 0;
        // 新会话的初始页还没落地：轮询必须等它完成（否则会拉 since=1 的全量历史）
        this.initialLoadComplete = false;
        // 上一会话的轮询状态清干净（在途请求的回包靠 sessionId 比对丢弃）
        stopMessagePolling();

        // 换会话：详情块回到默认折叠，内容按新会话重画（与展开状态无关地保持最新）
        sessionInfoExpanded = false;
        updateSessionMetaDisplay();
        applySessionInfoExpanded();

        // 图片加载器按会话复用（内存缩略图缓存跟着一起保住）
        imageLoader = imageLoaderFor(session);
        skillCompleter.setApiClient(apiClient);
        voiceHelper.setApiClient(apiClient);
        voiceHelper.setSession(session);
        uploadHelper = new DesktopUploadHelper(apiClient, app.settings());
        uploadHelper.setSessionId(sessionId);
        uploadHelper.setListener(uploadListener());

        renderAttachments();

        // 切回看过的会话：先用快照把界面填上（零等待），再去校验增量
        boolean restored = restoreSnapshot(session);
        if (restored) {
            // 快照恢复也要锁定贴底：节点是直接挂回 messagesBox 的，
            // 布局在下一帧才跑，单次 setVvalue 会被 ScrollPane 的比例修正吃掉
            scrollToBottom(EXPLICIT_SCROLL_PIN_MS);
        } else {
            renderMessages();
        }

        if (apiClient == null) {
            app.setStatus(t("请先配置账号（服务器地址 + API Key）"));
            return;
        }
        apiClient.setSession(sessionId);
        if (restored) {
            // 快照已经在屏幕上：只补增量，别把用户翻出来的旧消息顶掉
            refreshAfterRestore();
        } else {
            loadInitialPage();
        }
        startStreamHelper();
        // 历史消息轮询：SSE 不推 error / notice 条目，也不推别的客户端写进来的消息，
        // 只有轮询能把它们同步过来（与 Android startAutoRefresh 同一个节奏）
        startMessagePolling();
    }

    /**
     * 快照恢复后的刷新：校验服务端状态，只补 processedServerMessageCount 之后的新消息
     *
     * 与 loadInitialPage 的区别：那条路会用「最后一页」整份替换列表，
     * 快照里已经向上翻过的更早消息会被丢掉。这里只在「服务端消息数比本地游标
     * 还小」（会话被清空 / 服务端重置）时才退回整页重载。
     */
    private void refreshAfterRestore() {
        if (apiClient == null || sessionId == null) {
            return;
        }
        final String requestingSession = sessionId;
        apiClient.getSession(sessionId, accountId(), new ApiClient.SessionCallback() {
            @Override
            public void onSuccess(Session fresh) {
                if (fresh == null || !requestingSession.equals(sessionId)) {
                    return;
                }
                if (fresh.getMessageCount() < processedServerMessageCount) {
                    // 服务端的消息数比本地游标还小：快照已经不可信（清空 / 重置）
                    applySessionDetail(fresh);
                    reloadMessages();
                    return;
                }
                applySessionDetail(fresh);
                // 快照恢复走的是增量（replace=false），fetchMessagesFrom 里那个
                // 设 initialLoadComplete 的分支不会走到，必须在这里放行轮询
                initialLoadComplete = true;
                fetchNewMessages();
            }

            @Override
            public void onError(String error) {
                if (!requestingSession.equals(sessionId)) {
                    return;
                }
                // 详情只是校验：拉不到也要把快照的新消息补上
                initialLoadComplete = true;
                fetchNewMessages();
            }
        });
    }

    // ==================== 会话快照（切会话秒开）====================

    /** 把当前会话的已加载状态存进快照表（切走 / 关闭时调用） */
    private void stashSnapshot() {
        if (sessionId == null) {
            return;
        }
        String key = snapshotKey(sessionId);
        if (messages.isEmpty()) {
            // 空会话（刚清空 / 一条都没拉到）不能留下旧快照：
            // 否则切回来时那批已经被清空的消息又会「复活」一次
            snapshots.remove(key);
            return;
        }
        // 连控件树一起存：渲染 key 带会话作用域，切回来时旧 key 一个都对不上，
        // 只有消息列表的话 renderMessages() 仍要把整批节点重建一遍（每条消息
        // 还要过 MarkdownRenderer）。存下节点直接挂回去 = 零重建。
        //
        // 只存「历史消息」那一部分（renderedHistoryCount 是分界点）：后缀是
        // 流式尾部项，它是「这一轮还没落地」的临时状态，切走即作废 —— 存进
        // 快照会在恢复时让同一条内容以「尾部气泡 + 历史气泡」出现两次
        // （切走期间增量刷新已经把它从历史里拉回来了）。
        final int keep = Math.min(renderedHistoryCount, renderedKeys.size());
        List<String> keys = new ArrayList<>(renderedKeys.subList(0, keep));
        List<String> signatures = new ArrayList<>(renderedSignatures.subList(0, keep));
        List<Node> nodes = new ArrayList<>(messagesBox.getChildren());
        if (nodes.size() < keep) {
            keys = new ArrayList<>();
            signatures = new ArrayList<>();
            nodes = new ArrayList<>();
        } else if (nodes.size() > keep) {
            nodes = new ArrayList<>(nodes.subList(0, keep));
        }
        snapshots.put(key, new SessionSnapshot(
                new ArrayList<>(messages),
                new HashSet<>(loadedServerIndices),
                totalMessageCount, currentSince, processedServerMessageCount,
                keys, signatures, nodes));
    }

    /**
     * 快照键 = 服务器地址 + 会话 ID
     *
     * 会话 ID 只在某个账号的服务器里唯一，换账号后同名会话的消息不能互相串。
     */
    private String snapshotKey(String sid) {
        String base = apiClient != null ? apiClient.getBaseUrl() : "";
        return base + "|" + sid;
    }

    /**
     * 用快照恢复界面（先把界面填上，再走增量刷新）
     *
     * 快照可能落后于服务端（切走期间会话又长了几条），所以恢复后只做增量
     * （since = processedServerMessageCount + 1），**不能**走 loadInitialPage：
     * 那条路会用「最后一页」整份替换列表，用户已经向上翻出来的旧消息会被丢掉。
     */
    private boolean restoreSnapshot(Session session) {
        SessionSnapshot snap = snapshots.get(snapshotKey(session.getSessionId()));
        if (snap == null || snap.messages.isEmpty()) {
            return false;
        }
        messages.clear();
        messages.addAll(snap.messages);
        loadedServerIndices.clear();
        loadedServerIndices.addAll(snap.loadedServerIndices);
        totalMessageCount = snap.totalMessageCount;
        currentSince = snap.currentSince;
        processedServerMessageCount = snap.processedServerMessageCount;

        // 控件树一起挂回去（快照里存着上次渲染出的节点）：
        // 渲染 key 带会话作用域，切回来时上一帧的 key 全是别的会话的，光靠
        // renderMessages() 的 key 复用会把整批节点重建成新的 —— 每条消息还要
        // 过一遍 MarkdownRenderer。这里直接把节点装回 messagesBox，零重建。
        // 节点属于同一个 messagesBox（只是被切走那轮换下来过），setAll 即可。
        if (!snap.renderedNodes.isEmpty()
                && snap.renderedNodes.size() == snap.renderedKeys.size()
                && snap.renderedSignatures.size() == snap.renderedKeys.size()) {
            renderedKeys.clear();
            renderedKeys.addAll(snap.renderedKeys);
            renderedSignatures.clear();
            renderedSignatures.addAll(snap.renderedSignatures);
            // 快照里存的都是历史项（尾部项不进快照），所以分界点就是全集末尾
            renderedHistoryCount = snap.renderedKeys.size();
            messagesBox.getChildren().setAll(snap.renderedNodes);
            return true;
        }
        // 快照里没有控件树（早先存的快照）：退回整份重绘
        renderMessages();
        return true;
    }

    /**
     * 取该会话的图片加载器（没有就新建，超出上限的最老一个被 shutdown）
     *
     * 缓存键本身含 baseUrl + sessionId，所以复用同一个实例不会串图。
     */
    private DesktopImageLoader imageLoaderFor(Session session) {
        if (apiClient == null || session == null || session.getSessionId() == null) {
            return null;
        }
        String key = apiClient.getBaseUrl() + "|" + session.getSessionId();
        DesktopImageLoader cached = imageLoaders.get(key);
        if (cached != null) {
            return cached;
        }
        DesktopImageLoader loader = new DesktopImageLoader(apiClient.getFileApi(),
                session.getSessionId(), apiClient.getBaseUrl(), app.imageCacheDir());
        imageLoaders.put(key, loader);
        return loader;
    }

    /** 上传回调（换会话时重新装一次，绑到当前上传辅助） */
    private DesktopUploadHelper.Listener uploadListener() {
        return new DesktopUploadHelper.Listener() {
            @Override
            public void onImageUploaded(String relativePath, String mediaType, File sourceFile) {
                pendingImages.add(new ImageRef(relativePath, mediaType));
                if (imageLoader != null && sourceFile != null) {
                    imageLoader.putLocalFile(relativePath, sourceFile);
                }
                renderAttachments();
            }

            @Override
            public void onUploadFinished(int success, int failed) {
                renderAttachments();
                app.setStatus(failed > 0
                        ? t("已上传 {0} 张，失败 {1} 张", success, failed)
                        : t("已上传 {0} 张图片", success));
            }
        };
    }

    /**
     * 新建会话
     *
     * provider / model 取设置页的「默认 Provider / Model」；两者留空时传 null，
     * 由服务端自己选第一个可用模型（与 Android 端一致：设置页的值只是默认值，
     * 留空绝不在客户端猜一个名字）。
     */
    void createSession() {
        if (apiClient == null) {
            app.setStatus(t("请先配置账号（服务器地址 + API Key）"));
            return;
        }
        String accountId = app.activeAccount() != null ? app.activeAccount().getId() : null;
        String provider = AppSettingsPane.defaultProvider(app.settings());
        String model = AppSettingsPane.defaultModel(app.settings());
        // provider 为空时 model 也一起丢弃（否则会提交一个没有 provider 的 model）
        if (provider.isEmpty()) {
            model = "";
        }
        app.setStatus(t("创建会话…"));
        apiClient.createSession(null,
                provider.isEmpty() ? null : provider,
                model.isEmpty() ? null : model,
                accountId, new ApiClient.CreateSessionCallback() {
                    @Override
                    public void onSuccess(Session session) {
                        app.sessionStore().addOrUpdateSession(session, accountId);
                        app.refreshSessions();
                        app.setStatus(t("已创建会话 {0}", session.getSessionId()));
                        openSession(session);
                    }

                    @Override
                    public void onError(String error) {
                        app.setStatus(t("创建会话失败：{0}", error));
                    }
                });
    }

    // ==================== 图片上传 ====================

    private void pickImages() {
        if (apiClient == null || sessionId == null || sessionId.isEmpty()) {
            app.setStatus(t("请先选择一个会话"));
            return;
        }
        uploadHelper.setSessionId(sessionId);
        uploadHelper.setListener(uploadListener());
        uploadHelper.pickAndUpload(app.mainWindow());
    }

    /**
     * 附件条：每个待发送图片一个 chip（文件名 + 移除按钮）
     *
     * 独立一行放在输入行上方，没有附件时整行 GONE —— 输入区高度保持不变
     * （与 Android 的 hs_attachments 一致，不能塞进输入行里）。
     */
    private void renderAttachments() {
        attachmentsBox.getChildren().clear();
        if (pendingImages.isEmpty()) {
            hide(attachmentsBox);
            return;
        }
        for (final ImageRef ref : pendingImages) {
            Label name = new Label(ref.getFileName());
            name.setStyle("-fx-text-fill: #333333; -fx-font-size: 11px;");

            Button remove = NovaIcons.button(NovaIcons.CLOSE, 12, "#666666",
                    t("移除这张图片"));
            remove.setOnAction(e -> {
                pendingImages.remove(ref);
                renderAttachments();
            });

            HBox chip = new HBox(4, name, remove);
            chip.setAlignment(Pos.CENTER_LEFT);
            chip.setStyle("-fx-background-color: #EFEFEF; -fx-background-radius: 4;"
                    + " -fx-padding: 2 4 2 6;");
            attachmentsBox.getChildren().add(chip);
        }
        attachmentsBox.setVisible(true);
        attachmentsBox.setManaged(true);
    }

    // ==================== 历史消息（分页 + 增量，与 Android 同一套规则）====================

    /**
     * 打开会话的初始加载：先问会话详情拿 message_count，再拉最后一页
     *
     * 与 Android ChatActivity 的 refreshSessionStatus(() -> loadMessagesPage()) 一致：
     * GET /messages 自己不带总数，不先取会话详情就只能整份拉全量历史
     * （会话越长越慢，也和安卓行为不一致）。
     *
     * 但「串行等详情、再发消息请求」是冷切会话最大的等待来源（两次往返期间
     * 界面全空）。会话列表的 Session 本来就带 message_count，所以这里先按它
     * 把最后一页拉起来，与详情请求**并行**；详情回来只做校验 —— 数量一致
     * （绝大多数情况）就什么都不用再发，不一致（切走期间又涨了消息）才
     * 按新数字重拉一页。
     */
    private void loadInitialPage() {
        if (apiClient == null || sessionId == null) {
            return;
        }
        final String requestingSession = sessionId;
        final int provisional = currentSession != null ? currentSession.getMessageCount() : 0;
        // 已经用哪个 message_count 发起过分页请求（-1 表示还没发过）
        final int[] usedCount = { -1 };

        if (provisional > 0) {
            totalMessageCount = provisional;
            usedCount[0] = provisional;
            loadMessagesPage();
        }

        apiClient.getSession(sessionId, accountId(), new ApiClient.SessionCallback() {
            @Override
            public void onSuccess(Session fresh) {
                if (fresh == null || !requestingSession.equals(sessionId)) {
                    return;
                }
                applySessionDetail(fresh);
                if (usedCount[0] < 0) {
                    // 列表里没有 message_count（新会话 / 旧版服务端）：只能等详情
                    loadMessagesPage();
                    return;
                }
                if (fresh.getMessageCount() != usedCount[0]) {
                    // 列表里的数量已经过期（切走期间消息又涨了）：重拉正确的那一页
                    loadMessagesPage();
                }
            }

            @Override
            public void onError(String error) {
                if (!requestingSession.equals(sessionId)) {
                    return;
                }
                // 详情拉不到也要把消息加载出来：用本地缓存里的 message_count
                if (usedCount[0] < 0) {
                    totalMessageCount = provisional;
                    loadMessagesPage();
                }
            }
        });
    }

    /**
     * 拉最后一页（[message_count - PAGE_SIZE + 1, message_count]）
     *
     * 与 Android ChatActivity#loadMessagesPage 同规则：只拉最后一页，
     * 更早的部分由 loadOlderMessages() 向上补。
     */
    private void loadMessagesPage() {
        if (apiClient == null || sessionId == null) {
            return;
        }
        if (totalMessageCount <= 0) {
            // 服务端没有 message_count（旧版服务端 / 新会话）：退回 since=1 的一次性拉取，
            // 并把游标对齐，后续增量仍然只拉新消息
            messages.clear();
            loadedServerIndices.clear();
            currentSince = 0;
            processedServerMessageCount = 0;
            fetchMessagesFrom(1, true);
            return;
        }
        final int since = Math.max(1, totalMessageCount - PAGE_SIZE + 1);
        currentSince = since;
        fetchMessagesFrom(since, true);
    }

    /**
     * 从 since 开始拉一段（since >= 1），用于初始页 / 全量兜底
     *
     * @param replace true 表示整份替换列表（初始加载），false 表示增量追加
     */
    private void fetchMessagesFrom(final int since, final boolean replace) {
        final String requestingSession = sessionId;
        // 只有 replace 请求会整份覆盖列表，也只有它们需要认「谁是最新的」
        // （增量请求是往末尾追加，晚到也只是多加几条，无害）
        final int mySeq = replace ? ++messagesRequestSeq : messagesRequestSeq;
        apiClient.getNewMessages(sessionId, since, new ApiClient.MessagesCallback() {
            @Override
            public void onSuccess(List<ChatMessage> chatMessages) {
                // 迟到的响应（已经切到别的会话）直接丢弃
                if (!requestingSession.equals(sessionId)) {
                    return;
                }
                // 同会话内也被更新的一路 replace 请求抢了先：这一份窗口已经过期，
                // 再落地就会把列表覆盖成旧窗口（少几条 / 少几页）
                if (replace && mySeq != messagesRequestSeq) {
                    return;
                }
                if (replace) {
                    messages.clear();
                    loadedServerIndices.clear();
                }
                int added = 0;
                for (int i = 0; i < chatMessages.size(); i++) {
                    ChatMessage raw = chatMessages.get(i);
                    int serverIndex = since + raw.rawIndex;
                    // on_complete 标记：不显示，usage 归属到前一条 assistant 消息
                    if (raw.isOnComplete()) {
                        if (attachRoundUsage(raw.usage, serverIndex)) {
                            added++;
                        }
                        continue;
                    }
                    if (loadedServerIndices.contains(serverIndex)) {
                        continue;
                    }
                    Message msg = ChatMessageMapper.toMessage(raw, serverIndex);

                    // 待确认的 user 气泡：服务端把它写进历史后用正式消息替换同一位置，
                    // 否则同一条消息会在列表里出现两次（pending 一条 + 历史一条）
                    if (raw.error == null && "user".equals(raw.role)) {
                        int pendingIndex = findPendingMessageIndex(raw.content, raw.images);
                        if (pendingIndex >= 0) {
                            messages.set(pendingIndex, msg);
                            loadedServerIndices.add(serverIndex);
                            added++;
                            continue;
                        }
                    }

                    if (!msg.shouldDisplay()) {
                        loadedServerIndices.add(serverIndex);
                        continue;
                    }
                    messages.add(msg);
                    loadedServerIndices.add(serverIndex);
                    added++;
                }
                if (!chatMessages.isEmpty()) {
                    // 用最后一条的 rawIndex 推算真实游标：被过滤掉的消息也算进去，
                    // 否则下次会重复拉同一段（与 Android 同一条理由）
                    processedServerMessageCount =
                            since + chatMessages.get(chatMessages.size() - 1).rawIndex;
                }

                // 官方消息已进入历史：这时才释放冻结尾部项。
                // 反过来（收到 done 就 clearBuffer）会在两次网络往返之间
                // 让整条回复闪一下消失 —— 见类注释。
                if (added > 0 && streamingActive) {
                    clearStreamBuffer();
                }

                // 初始页落地后直接停在底部（与 Android loadMessagesPage 的
                // userAtBottom = true; scrollToBottomSmooth() 一致）；
                // 增量追加只在「请求发出时本来就在底部」才跟随。
                // 贴底必须在 renderMessages 之前调用：渲染里会用
                // 「锁定 ? vmax : 旧 vvalue」恢复位置，先渲染就还是会恢复旧位置。
                if (replace) {
                    scrollToBottom(EXPLICIT_SCROLL_PIN_MS);
                } else if (added > 0 && scrollToBottomOnAppend) {
                    scrollToBottom(STREAM_BOTTOM_PIN_MS);
                }
                renderMessages();

                // 新消息进来后 token 用量 / provider·model 都可能变了：
                // 详情块折叠与否都要保持最新（展开时绝不显示旧数字）
                if (added > 0) {
                    refreshSessionDetail();
                }
                // 初始页（replace）落地了：轮询从下一轮开始工作。
                // 不置位的后果是轮询永远停在 initialLoadComplete == false ——
                // 初始页会经 loadInitialPage / refreshAfterRestore 两条路来，
                // 两边都得走这里，所以放在公共出口而不是各自回调里。
                if (replace) {
                    initialLoadComplete = true;
                }
            }

            @Override
            public void onError(String error) {
                if (!requestingSession.equals(sessionId)) {
                    return;
                }
                // 初始页失败也要放行轮询：否则一次网络抖动会把整个会话的
                // 历史刷新永久锁死（下一轮轮询本该自己重试）
                if (replace) {
                    initialLoadComplete = true;
                }
                app.setStatus(t("消息加载失败：{0}", error));
            }
        });
    }

    /** 增量拉取：只拉 processedServerMessageCount 之后的新消息 */
    private void fetchNewMessages() {
        if (apiClient == null || sessionId == null) {
            return;
        }
        // 贴底跟随：只有「请求发出时用户就在底部」才在结果落地后滚到底，
        // 否则用户正在翻历史，被拽回底部会很难受（与 Android userAtBottom 同规则）
        scrollToBottomOnAppend = isAtBottom();
        fetchMessagesFrom(processedServerMessageCount + 1, false);
    }

    /**
     * 按内容 / 图片引用查找待确认的 user 气泡
     *
     * 纯图片消息（content 为空 + images 非空）必须按图片引用匹配：
     * 只比 content 的话两条纯图消息（都是空字符串）会命中同一条气泡。
     */
    private int findPendingMessageIndex(String content, List<ImageRef> images) {
        boolean hasImages = images != null && !images.isEmpty();
        if (content == null && !hasImages) {
            return -1;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message msg = messages.get(i);
            if (!msg.isPending() || !msg.isUser()) {
                continue;
            }
            boolean contentEq = content != null && content.equals(msg.getContent());
            // 只比路径：服务端回传的 media_type 可能省略或归一化，比它会让匹配失败
            boolean imagesEq = ImageRef.pathsEqual(images, msg.getImages());
            if (contentEq && imagesEq) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 是否已滚到底部（自动跟随新消息用）
     *
     * 按像素判定，不看 vvalue：ScrollPaneSkin 的 boundsChangeListener 在内容
     * 高度变化时会按比例重算滚动条的值，vvalue 会从 1 掉回一个小于 1 的
     * 数（即使视口实际仍停在末尾），用它当判据会把「已经在底部」误判成
     * 「用户上滚了」，于是新消息不再自动下滚。
     */
    private boolean isAtBottom() {
        double contentHeight = messagesBox.getHeight();
        double viewportHeight = scrollPane.getViewportBounds().getHeight();
        double max = contentHeight - viewportHeight;
        if (max <= BOTTOM_SLOP_PX) {
            // 内容还不满一屏（或还没布局完）：此时本来就没有可滚动的空间
            return true;
        }
        double offset = scrollPane.getVvalue() * max;
        return max - offset <= BOTTOM_SLOP_PX;
    }

    /**
     * 滚到底部，并在一段时间内锁定贴底
     *
     * @param pinMs 贴底锁定时长；<= 0 表示不锁定（只滚一次）
     *
     * 锁定是必须的：追加内容之后 ScrollPane 会在布局阶段按比例重算 vvalue，
     * 单次 setVvalue(vmax) 会被它抵消掉。锁定期间每次布局完成都会再补一次，
     * 直到到期或用户自己滚动（见 installBottomPinWatcher）。
     */
    private void scrollToBottom(long pinMs) {
        if (pinMs > 0) {
            pinBottomActive = true;
            pinBottomDeadline = System.currentTimeMillis() + pinMs;
            installBottomPinWatcher();
            pinExpiry.stop();
            pinExpiry.setDuration(Duration.millis(pinMs));
            pinExpiry.setOnFinished(e -> uninstallBottomPinWatcher());
            pinExpiry.playFromStart();
        }
        javafx.application.Platform.runLater(() -> applyVvalue(scrollPane.getVmax()));
    }

    /** 程序性设置 vvalue：屏蔽「滚到顶触发补页」的监听（否则会被误当成用户滚动） */
    private void applyVvalue(double value) {
        programmaticScroll = true;
        try {
            scrollPane.setVvalue(value);
        } finally {
            programmaticScroll = false;
        }
    }

    /**
     * 贴底锁定期间的内容高度监听：内容每长高一次就重新贴底
     *
     * 用 messagesBox 的布局高度变化当触发点（对应 Android 的
     * ViewTreeObserver.OnGlobalLayoutListener）：折叠卡片展开、Markdown 重新
     * 测量、新消息进树都会改这个高度，而 ScrollPane 的边框并不变。
     */
    private void installBottomPinWatcher() {
        if (bottomPinWatcher != null) {
            return;
        }
        bottomPinWatcher = (obs, old, now) -> {
            if (!pinBottomActive) {
                return;
            }
            if (System.currentTimeMillis() > pinBottomDeadline) {
                uninstallBottomPinWatcher();
                return;
            }
            applyVvalue(scrollPane.getVmax());
        };
        messagesBox.heightProperty().addListener(bottomPinWatcher);
    }

    /** 解除贴底锁定（用户自己滚动 / 切会话 / 关闭面板时调用） */
    private void uninstallBottomPinWatcher() {
        pinBottomActive = false;
        pinBottomDeadline = 0L;
        pinExpiry.stop();
        if (bottomPinWatcher != null) {
            messagesBox.heightProperty().removeListener(bottomPinWatcher);
            bottomPinWatcher = null;
        }
    }

    /**
     * 当前视口顶部距离内容顶部的像素数
     *
     * JavaFX 的 ScrollPane 只给 0..1 的 vvalue，向上补页后内容高度会变，
     * vvalue 也就跟着变了 —— 所以锚点必须换算成像素再换算回去。
     */
    private double currentScrollPixels() {
        double contentHeight = messagesBox.getHeight();
        double viewportHeight = scrollPane.getViewportBounds().getHeight();
        double max = Math.max(0, contentHeight - viewportHeight);
        return scrollPane.getVvalue() * max;
    }

    /** 把视口滚到指定像素位置（超出范围时由 ScrollPane 自己夹紧） */
    private void scrollToPixels(double pixels) {
        double contentHeight = messagesBox.getHeight();
        double viewportHeight = scrollPane.getViewportBounds().getHeight();
        double max = contentHeight - viewportHeight;
        if (max <= 0) {
            return;
        }
        applyVvalue(Math.max(0, Math.min(1, pixels / max)));
    }

    /** 是否还有更早的消息可加载（与 Android ChatActivity#canLoadMore 同判据） */
    private boolean canLoadMore() {
        return !isLoadingOlder && currentSince > 1 && totalMessageCount > 0;
    }

    /**
     * 触发一次向上补页（带节流，对应 Android ChatActivity#triggerLoadOlder）
     *
     * 滚动事件很密，不节流会把同一页反复请求多次；300ms 与 Android
     * MIN_LOAD_INTERVAL_MS 一致。
     */
    private void triggerLoadOlder() {
        if (!canLoadMore()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastLoadTriggerTime < MIN_LOAD_INTERVAL_MS) {
            return;
        }
        lastLoadTriggerTime = now;
        loadOlderMessages();
    }

    /**
     * 向上补拉一页更早的消息（[currentSince - PAGE_SIZE, currentSince - 1]）
     *
     * 与 Android ChatActivity#loadOlderMessages 同规则：把新页加在列表头部，
     * 按服务端索引去重，结束后把 currentSince 往前推。
     */
    private void loadOlderMessages() {
        if (apiClient == null || sessionId == null) {
            return;
        }
        if (!canLoadMore()) {
            isLoadingOlder = false;
            app.setStatus(t("已到第一条消息"));
            return;
        }
        isLoadingOlder = true;
        final int newSince = Math.max(1, currentSince - PAGE_SIZE);
        final String requestingSession = sessionId;
        // 补页前记住视口当前像素位置与内容高度：新的一页插到头部后按
        // 「新增高度」补偿，否则用户正在看的那条消息会被顶下去
        // （对应 Android 的 anchorStableKey + offsetToRestore）
        final double oldScrollPixels = currentScrollPixels();
        final double oldContentHeight = messagesBox.getHeight();
        app.setStatus(t("加载更早的消息…"));

        apiClient.getNewMessages(sessionId, newSince, new ApiClient.MessagesCallback() {
            @Override
            public void onSuccess(List<ChatMessage> chatMessages) {
                if (!requestingSession.equals(sessionId)) {
                    isLoadingOlder = false;
                    return;
                }
                if (chatMessages.isEmpty()) {
                    currentSince = 1;
                    isLoadingOlder = false;
                    renderMessages();
                    app.setStatus(t("已到第一条消息"));
                    return;
                }

                int added = 0;
                // 逆序处理：加到队头，所以从页尾往回插，最终顺序才是正的。
                // on_complete 标记的 usage 归属到同一批里的前一条 assistant 消息，
                // 逆序时它还没被创建，因此直接写到 ChatMessage 上（与 Android 一致）。
                for (int i = chatMessages.size() - 1; i >= 0; i--) {
                    ChatMessage raw = chatMessages.get(i);
                    int serverIndex = newSince + raw.rawIndex;
                    if (raw.isOnComplete()) {
                        if (i > 0 && raw.usage != null
                                && "assistant".equals(chatMessages.get(i - 1).role)
                                && chatMessages.get(i - 1).usage == null) {
                            chatMessages.get(i - 1).usage = raw.usage;
                        }
                        continue;
                    }
                    if (loadedServerIndices.contains(serverIndex)) {
                        continue;
                    }
                    Message msg = ChatMessageMapper.toMessage(raw, serverIndex);
                    loadedServerIndices.add(serverIndex);
                    if (!msg.shouldDisplay()) {
                        continue;
                    }
                    messages.add(0, msg);
                    added++;
                }

                currentSince = newSince;
                isLoadingOlder = false;
                renderMessages();
                // 补页后的锚点补偿：新的一页插到头部，内容变高了，
                // 视口按「新增的高度」往下挪，用户正在看的那条消息才不会被顶走。
                // 必须等布局跑完拿新高度（与 Android 的 rvMessages.post 同理）。
                if (added > 0) {
                    javafx.application.Platform.runLater(() -> {
                        double grown = messagesBox.getHeight() - oldContentHeight;
                        scrollToPixels(oldScrollPixels + Math.max(0, grown));
                    });
                }
                app.setStatus(added > 0
                        ? t("已加载 {0} 条更早的消息", added)
                        : t("已到第一条消息"));
            }

            @Override
            public void onError(String error) {
                isLoadingOlder = false;
                if (!requestingSession.equals(sessionId)) {
                    return;
                }
                app.setStatus(t("加载更早消息失败：{0}", error));
            }
        });
    }

    /**
     * on_complete 标记的 usage 归属（与 Android ChatActivity#attachRoundUsage 同规则）
     *
     * 服务端在每次 LLM 请求完成后追加 {on_complete=true, usage=...}，紧跟在该次请求
     * 产出的 assistant 消息之后，因此按「服务端索引恰好小 1」的邻接规则定位。
     * 原地修改不会触发重绘，必须替换成 copyWithUsage 的新对象。
     */
    private boolean attachRoundUsage(MessageUsage usage, int markerServerIndex) {
        if (usage == null || messages.isEmpty()) {
            return false;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message m = messages.get(i);
            if (m.getServerIndex() == markerServerIndex - 1 && m.isAssistant()) {
                if (m.getUsage() == null) {
                    messages.set(i, m.copyWithUsage(usage));
                    return true;
                }
                return false;
            }
        }
        return false;
    }

    /**
     * 整体重载（清空 / 删除消息后服务端索引整体位移，本地不能自己挪）
     *
     * 与 Android ChatActivity#reloadMessages 一致：重置分页状态后重新拉最后一页。
     */
    private void reloadMessages() {
        messages.clear();
        loadedServerIndices.clear();
        processedServerMessageCount = 0;
        currentSince = 0;
        totalMessageCount = 0;
        isLoadingOlder = false;
        // 整份重载期间不要让轮询插进来：新的最后一页落地后
        // fetchMessagesFrom 的 replace 分支会把标记重新置 true
        initialLoadComplete = false;
        renderMessages();
        loadInitialPage();
    }

    // ==================== SSE ====================

    private void startStreamHelper() {
        streamHelper = new ChatStreamHelper(apiClient, sessionId, new ChatStreamHelper.Callback() {
            @Override
            public void onStreamingMessage(Message message) {
                streamingMessage = message;
                streamingActive = message != null;
                // 流式内容出现 / 消失都改忙碌状态（停止按钮 + 生成中标志）
                refreshBusyState();
                // 用户停在底部时流式跟随（与 Android applyStreamingMessage 的
                // `userAtBottom && !isUserScrolling` 同一判据）：续一次贴底锁定，
                // 内容每长高一次都补滚，不会挤在视口下面看不见。
                if (message != null && isAtBottom()) {
                    scrollToBottom(STREAM_BOTTOM_PIN_MS);
                }
                renderMessages();
            }

            @Override
            public void onStreamCompleted(boolean persisted) {
                // persisted=true：尾部项已被 ChatStreamHelper 冻结（内容不再增长，
                // streamSettled=true），这里只做一次增量拉取把正式消息拉进来 ——
                // 释放尾部项由 fetchMessagesFrom 的 added 分支负责。
                // persisted=false：部分文本作废，ChatStreamHelper 已经回调过
                // onStreamingMessage(null)，这里同样只刷新。
                fetchNewMessages();
            }

            @Override
            public void onStreamUnavailable(String reason) {
                app.setStatus(t("SSE 不可用：{0}", reason));
            }
        });
        streamHelper.start();
    }

    private void stopStreamHelper() {
        if (streamHelper != null) {
            streamHelper.stop();
            streamHelper = null;
        }
        streamingMessage = null;
        streamingActive = false;
        refreshBusyState();
    }

    /** 丢弃本地流式缓冲（历史已带回新消息时调用） */
    private void clearStreamBuffer() {
        if (streamHelper != null) {
            streamHelper.clearBuffer();
        }
    }

    // ==================== 历史消息轮询（与 Android 同节奏）====================

    /**
     * 启动历史消息轮询（换会话时先 stop 再启，循环定时器）
     *
     * 为什么必须有它：SSE 只推 content / reasoning / tool_call / done 这几种帧，
     * 服务端写进会话**历史**的 error / notice 条目（限流重试提示等）和别的客户端
     * （Neovim）产生的消息都不走 SSE —— 那种情况下 SSE 既不产生 delta 也不产生
     * done，onStreamCompleted 这个唯一的历史刷新点根本不会触发，消息就永远显示
     * 不出来。Android 端靠 ChatActivity#startAutoRefresh 的 3 秒轮询补上这一块，
     * 桌面端以前没有，所以对齐它。
     */
    private void startMessagePolling() {
        if (messagePollTimeline != null) {
            return;
        }
        messagePollTimeline = new Timeline(new KeyFrame(
                Duration.millis(REFRESH_INTERVAL_MS), e -> pollNewMessages()));
        messagePollTimeline.setCycleCount(Timeline.INDEFINITE);
        messagePollTimeline.play();
    }

    /** 停止轮询（换会话 / 关闭面板时调用） */
    private void stopMessagePolling() {
        if (messagePollTimeline != null) {
            messagePollTimeline.stop();
            messagePollTimeline = null;
        }
        messagePollInFlight = false;
    }

    /**
     * 轮询一轮：先问会话详情的 message_count，比本地游标大才拉增量
     *
     * 与 Android ChatActivity#refreshSessionStatusForIncrementalRefresh 同一套判据：
     * - serverCount > processedServerMessageCount -> 增量拉取（fetchNewMessages）
     * - serverCount < processedServerMessageCount -> 会话被清空 / 重置，整份重载
     * - 相等 -> 什么都不做（每 3 秒一次 GET /sessions/:id，开销可接受）
     */
    private void pollNewMessages() {
        if (apiClient == null || sessionId == null) {
            return;
        }
        // 初始页还没落地 / 正在向上补页 / 上一轮请求还在飞：这一轮跳过
        // （初始页没落地时 processedServerMessageCount 还是 0，那时拉增量
        // 会变成 since=1 的全量历史，长会话一次就是几千条）
        if (!initialLoadComplete || isLoadingOlder || messagePollInFlight) {
            return;
        }
        final String requestingSession = sessionId;
        messagePollInFlight = true;
        apiClient.getSession(sessionId, accountId(), new ApiClient.SessionCallback() {
            @Override
            public void onSuccess(Session fresh) {
                // 迟到的回包（已经切到别的会话）直接丢弃：既不改游标也不解锁
                // inFlight —— 切会话时 stopMessagePolling() 已经把它清掉了
                if (fresh == null || !requestingSession.equals(sessionId)) {
                    return;
                }
                messagePollInFlight = false;
                int serverCount = fresh.getMessageCount();
                if (serverCount < processedServerMessageCount) {
                    // 服务端的消息数比本地游标还小：会话被清空 / 重置，
                    // 本地窗口已经不可信，只能整份重载（与 Android 同分支）
                    applySessionDetail(fresh);
                    reloadMessages();
                    return;
                }
                // 顺带同步 token 用量 / provider·model（别的客户端或 /title 之类
                // 的命令可能改过）。applySessionDetail 只在值真的变了时才写库
                applySessionDetail(fresh);
                if (serverCount > processedServerMessageCount) {
                    fetchNewMessages();
                }
            }

            @Override
            public void onError(String error) {
                messagePollInFlight = false;
                // 轮询失败不打扰用户（不写状态栏）：下一轮自己会重试
            }
        });
    }

    // ==================== 发送 / 停止 ====================

    private void send() {
        if (sessionId == null || apiClient == null) {
            app.setStatus(t("请先选择一个会话"));
            return;
        }
        // 上传还没结束：path 还没回来，此刻发送等于把这批图片丢掉
        if (uploadHelper != null && uploadHelper.isUploading()) {
            app.setStatus(t("图片还在上传，请稍候…"));
            return;
        }
        String content = input.getText() != null ? input.getText().trim() : "";
        // content 为空但带图也是合法一轮（服务端规则：两者至少一项）
        if (content.isEmpty() && pendingImages.isEmpty()) {
            return;
        }

        List<ImageRef> images = new ArrayList<>(pendingImages);
        pendingImages.clear();
        renderAttachments();
        input.clear();
        skillCompleter.hide();

        Message pending = Message.createPending(content, true);
        if (!images.isEmpty()) {
            pending.setImages(images);
        }
        // 在「追加之前」取一次是否在底部（与 fetchNewMessages 的
        // scrollToBottomOnAppend、Android 的 wasAtBottom 同一判据）：
        // 追加之后内容已经变高，那时再看 vvalue 就分不清用户本来在哪了。
        // 只有本来就在底部才自动下滚 —— 用户正翻历史时发消息不该把他拽走。
        boolean wasAtBottom = isAtBottom();
        messages.add(pending);
        if (wasAtBottom) {
            // 追加后内容变高，ScrollPane 会在布局阶段把 vvalue 按比例拉回去 ——
            // 单次 setVvalue 贴不住，必须锁定一段时间（Android 的
            // scrollToBottomSmooth + bottomAlignWatcher 同一套做法）。
            // 必须在 renderMessages 之前设：渲染里按「锁定 ? vmax : 旧 vvalue」
            // 恢复滚动位置，先渲染就还是会把位置放回旧的一处。
            scrollToBottom(EXPLICIT_SCROLL_PIN_MS);
        }
        renderMessages();

        // 请求在飞这段时间也算忙碌（发送按钮禁用 / 停止按钮可用），
        // 而不是像以前那样在 POST / 的回调里来回拨一次 disable
        sendInFlight = true;
        refreshBusyState();
        apiClient.sendMessage(sessionId, content, images.isEmpty() ? null : images,
                new ApiClient.MessageCallback() {
                    @Override
                    public void onSuccess() {
                        sendInFlight = false;
                        refreshBusyState();
                        app.setStatus(t("已发送"));
                    }

                    @Override
                    public void onError(String error) {
                        sendInFlight = false;
                        refreshBusyState();
                        // 同一条规则：只在本来就在底部时跟随
                        boolean errorAtBottom = isAtBottom();
                        messages.add(new Message(error, System.currentTimeMillis() / 1000));
                        if (errorAtBottom) {
                            scrollToBottom(EXPLICIT_SCROLL_PIN_MS);
                        }
                        renderMessages();
                    }
                });
    }

    private void stop() {
        if (apiClient == null || sessionId == null) {
            return;
        }
        // 停止局部立即生效：不再等 POST 的回复（否则点下去要等一次往返才见变化）
        clearStreamBuffer();
        serverInProgress = false;
        sendInFlight = false;
        refreshBusyState();
        apiClient.stopSession(sessionId, new ApiClient.StopCallback() {
            @Override
            public void onSuccess() {
                refreshBusyState();
                app.setStatus(t("已停止"));
            }

            @Override
            public void onError(String error) {
                app.setStatus(t("停止失败：{0}", error));
            }
        });
    }

    // ==================== 会话级动作 ====================

    /**
     * 重试最后一轮（POST /session/:id/retry）
     *
     * 状态码语义与 Android 一致：409 会话正在生成中，400 没有可重试的消息。
     */
    private void retrySession() {
        if (apiClient == null || sessionId == null) {
            app.setStatus(t("请先选择一个会话"));
            return;
        }
        app.setStatus(t("重试中…"));
        apiClient.retrySession(sessionId, new ApiClient.RetryCallback() {
            @Override
            public void onSuccess() {
                app.setStatus(t("已重试"));
                // 重试会让服务端重跑最后一轮并在历史末尾追加新消息 ——
                // 增量拉取即可（整份重载会把已经加载的更早分页丢掉）
                fetchNewMessages();
            }

            @Override
            public void onError(String error) {
                app.setStatus(t("重试失败：{0}", error));
            }
        });
    }

    /**
     * 清空会话消息（POST /session/:id/clear）
     *
     * 只清消息不删会话，且需要确认；清空后尾部项与历史一起丢弃。
     */
    private void clearSession() {
        if (apiClient == null || sessionId == null) {
            app.setStatus(t("请先选择一个会话"));
            return;
        }
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                t("清空这个会话的全部消息？"), ButtonType.OK, ButtonType.CANCEL);
        alert.setTitle(t("清空会话"));
        alert.setHeaderText(null);
        if (app.mainWindow() != null) {
            alert.initOwner(app.mainWindow());
        }
        java.util.Optional<ButtonType> result = alert.showAndWait();
        if (!result.isPresent() || result.get() != ButtonType.OK) {
            return;
        }
        app.setStatus(t("正在清空会话…"));
        apiClient.clearSession(sessionId, new ApiClient.ClearCallback() {
            @Override
            public void onSuccess() {
                messages.clear();
                // 清空后服务端消息计数归零：分页游标一起重置，否则下次增量会带旧 since
                loadedServerIndices.clear();
                totalMessageCount = 0;
                currentSince = 0;
                processedServerMessageCount = 0;
                isLoadingOlder = false;
                clearStreamBuffer();
                renderMessages();
                app.setStatus(t("会话已清空"));
            }

            @Override
            public void onError(String error) {
                app.setStatus(t("清空失败：{0}", error));
            }
        });
    }

    /** 预览会话（GET /session?id= 返回 HTML，放进文本框只读展示） */
    private void showPreview() {
        if (apiClient == null || sessionId == null) {
            app.setStatus(t("请先选择一个会话"));
            return;
        }
        app.setStatus(t("生成预览…"));
        apiClient.getSessionPreview(sessionId, new ApiClient.ApiCallback() {
            @Override
            public void onSuccess(String html) {
                app.setStatus(t("预览已生成"));
                TextArea area = new TextArea(html != null ? html : "");
                area.setEditable(false);
                area.setWrapText(true);
                area.setPrefColumnCount(100);
                area.setPrefRowCount(30);

                Alert alert = new Alert(Alert.AlertType.INFORMATION);
                alert.setTitle(t("会话预览"));
                alert.setHeaderText(null);
                alert.getDialogPane().setContent(area);
                if (app.mainWindow() != null) {
                    alert.initOwner(app.mainWindow());
                }
                alert.showAndWait();
            }

            @Override
            public void onError(String error) {
                app.setStatus(t("预览失败：{0}", error));
            }
        });
    }

    /**
     * 删除某条消息（DELETE /session/:id/messages/:index）
     *
     * serverIndex 是消息在服务端的真实 1-based 索引；缺少索引时不能删。
     * 删除成功后重新拉历史 —— 服务端索引会整体位移，本地不能自己挪。
     */
    private void deleteMessageFromServer(Message message) {
        if (message == null) {
            return;
        }
        final int serverIndex = message.getServerIndex();
        if (apiClient == null || sessionId == null) {
            app.setStatus(t("请先选择一个会话"));
            return;
        }
        if (serverIndex < 1) {
            app.setStatus(t("这条消息还不能删除（缺少服务端索引）"));
            return;
        }
        apiClient.deleteMessage(sessionId, serverIndex,
                new ApiClient.DeleteMessageCallback() {
                    @Override
                    public void onSuccess() {
                        app.setStatus(t("消息已删除"));
                        // 服务端删掉一条后索引整体位移 —— 本地不能自己挪，
                        // 只能整体重载（与 Android ChatActivity#deleteMessageFromServer 一致）
                        reloadMessages();
                    }

                    @Override
                    public void onError(String error) {
                        app.setStatus(t("删除失败：{0}", error));
                    }
                });
    }

    /** 气泡右键菜单：复制 / 删除（对应 Android 的长按弹窗） */
    private ContextMenu buildMessageMenu(Message msg) {
        return buildMessageMenu(msg, null);
    }

    /**
     * 气泡右键菜单（可覆盖复制文本）
     *
     * 复制文本取真正可见的那一份：错误消息是 getError()，提示消息是
     * getNotice()，普通消息 / 工具结果是 getContent() —— 取错字段会复制到
     * 一个空字符串（错误消息的 content 是空的）。
     * 工具调用卡片没有自己的 Message（它是 assistant 的 tool_calls 拆出来的
     * 可见项），所以用 override 传入「工具名 + 参数」（Android 同规则）。
     */
    private ContextMenu buildMessageMenu(Message msg, String copyOverride) {
        final String copyText = copyOverride != null ? copyOverride
                : msg.isError() ? msg.getError()
                : msg.isNotice() ? msg.getNotice()
                : msg.getContent();
        MenuItem copy = new MenuItem(t("复制"));
        copy.setDisable(copyText == null || copyText.isEmpty());
        copy.setOnAction(e -> copyToClipboard(copyText));

        MenuItem delete = new MenuItem(t("删除…"));
        delete.setDisable(msg.getServerIndex() < 1);
        delete.setOnAction(e -> {
            Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                    t("从会话历史里删除这条消息？"), ButtonType.OK, ButtonType.CANCEL);
            alert.setTitle(t("删除消息"));
            alert.setHeaderText(null);
            if (app.mainWindow() != null) {
                alert.initOwner(app.mainWindow());
            }
            java.util.Optional<ButtonType> result = alert.showAndWait();
            if (result.isPresent() && result.get() == ButtonType.OK) {
                deleteMessageFromServer(msg);
            }
        });

        return new ContextMenu(copy, delete);
    }

    // ==================== 可见项拆分 ====================

    /** 时间分隔条（独立可见项，不属于任何一条消息） */
    private static final class TimeSeparatorItem {
        final long timestamp;

        TimeSeparatorItem(long timestamp) {
            this.timestamp = timestamp;
        }

        String getDisplayText() {
            return TimeUtils.formatTimelineTime(timestamp);
        }

        String stableKey() {
            return "ts:" + timestamp;
        }
    }

    /** 思考过程卡片（reasoning_content） */
    private static final class ReasoningItem {
        final Message parent;

        ReasoningItem(Message parent) {
            this.parent = parent;
        }

        String stableKey() {
            if (parent.isStreaming()) {
                return "stream:" + parent.getStreamKey() + ":reasoning";
            }
            if (parent.getServerIndex() > 0) {
                return "msg:" + parent.getServerIndex() + ":reasoning";
            }
            int hash = parent.getReasoningContent() != null
                    ? parent.getReasoningContent().hashCode() : 0;
            return "reasoning:" + parent.getCreated() + ":" + hash;
        }

        /**
         * 是否仍处于「模型正在思考」：流式中、尚未定稿、且还没有正文。
         *
         * 定稿（streamSettled）同样算思考结束 —— 否则冻结尾部项的整个
         * PERSIST_GRACE_MS 窗口里标题都停在「思考中…」。
         */
        boolean isThinking() {
            if (!parent.isStreaming() || parent.isStreamSettled()) {
                return false;
            }
            String content = parent.getContent();
            return content == null || content.trim().isEmpty();
        }
    }

    /** 工具调用卡片 */
    private static final class ToolCallItem {
        final Message parent;
        final ToolCall call;
        final int index;

        ToolCallItem(Message parent, ToolCall call, int index) {
            this.parent = parent;
            this.call = call;
            this.index = index;
        }

        String getToolName() {
            return call.function != null && call.function.name != null
                    ? call.function.name : "";
        }

        String getArguments() {
            return call.function != null ? call.function.arguments : "";
        }

        String stableKey() {
            if (parent.isStreaming()) {
                return "stream:" + parent.getStreamKey() + ":tool:" + index;
            }
            if (parent.getServerIndex() > 0) {
                return "msg:" + parent.getServerIndex() + ":tool:" + index;
            }
            return "tool:" + parent.getCreated() + ":" + index;
        }
    }

    /** 每轮 token 用量徽章 */
    private static final class RoundUsageItem {
        final Message parent;

        RoundUsageItem(Message parent) {
            this.parent = parent;
        }

        MessageUsage getUsage() {
            return parent.getUsage();
        }

        String stableKey() {
            if (parent.getServerIndex() > 0) {
                return "msg:" + parent.getServerIndex() + ":usage";
            }
            int hash = parent.getContent() != null ? parent.getContent().hashCode() : 0;
            return "usage:" + parent.getCreated() + ":" + hash;
        }
    }

    /**
     * 把一条消息拆成可见项（与 Android MessageAdapter#appendMessageItems 同规则）
     *
     * @return 本条消息最后一项的时间戳，供下一条判断是否要插时间分隔条
     */
    private long appendMessageItems(List<Object> out, Message msg, long lastItemTs) {
        if (msg.isToolMessage()) {
            lastItemTs = maybeInsertSeparator(out, msg.getTimestamp(), lastItemTs);
            out.add(msg);
            return lastItemTs;
        }

        // assistant 的思考过程：独立卡片，排在正文之前
        if (msg.isAssistant() && msg.hasReasoning()) {
            lastItemTs = maybeInsertSeparator(out, msg.getTimestamp(), lastItemTs);
            out.add(new ReasoningItem(msg));
        }

        if (msg.isAssistant() && msg.hasToolCalls()) {
            if (msg.getContent() != null && !msg.getContent().trim().isEmpty()) {
                lastItemTs = maybeInsertSeparator(out, msg.getTimestamp(), lastItemTs);
                out.add(msg);
            }
            List<ToolCall> toolCalls = msg.getToolCalls();
            for (int i = 0; i < toolCalls.size(); i++) {
                ToolCallItem item = new ToolCallItem(msg, toolCalls.get(i), i);
                lastItemTs = maybeInsertSeparator(out, msg.getCreated() * 1000, lastItemTs);
                out.add(item);
            }
            // 该轮请求的用量徽章固定跟在 tool_call 之后，
            // 否则带工具的轮次永远看不到 ↑输入 ↓输出 ⚡缓存命中率
            if (msg.getUsage() != null) {
                lastItemTs = maybeInsertSeparator(out, msg.getTimestamp(), lastItemTs);
                out.add(new RoundUsageItem(msg));
            }
            return lastItemTs;
        }

        // assistant 正文为空时（纯思考阶段）不画空气泡；
        // 但带 images 的消息必须保留 —— 图片就是它的全部可见内容
        if (msg.isAssistant()
                && (msg.getContent() == null || msg.getContent().trim().isEmpty())
                && !msg.hasImages()) {
            return lastItemTs;
        }

        lastItemTs = maybeInsertSeparator(out, msg.getTimestamp(), lastItemTs);
        out.add(msg);
        return lastItemTs;
    }

    private long maybeInsertSeparator(List<Object> out, long ts, long lastItemTs) {
        if (ts <= 0) {
            return lastItemTs;
        }
        boolean isFirst = lastItemTs == Long.MIN_VALUE;
        if (isFirst || ts - lastItemTs > TIME_SEPARATOR_GAP_MS) {
            out.add(new TimeSeparatorItem(ts));
        }
        return ts;
    }

    // ==================== 渲染 ====================

    /** 重建消息区：历史消息 + 流式尾部项（内部按可见项展开） */
    private void renderMessages() {
        double scroll = scrollPane.getVvalue();
        // 贴底锁定时不能恢复旧的 vvalue：内容刚刚变高，旧的 vvalue 换回像素
        // 就是「停在旧位置」，发完消息不自动下滚正是这一条造成的。
        // 锁定期间一律按 vmax 渲染，等锁到期 / 用户滚走再恢复原行为。
        boolean pinned = pinBottomActive
                && System.currentTimeMillis() <= pinBottomDeadline;
        double targetVvalue = pinned ? scrollPane.getVmax() : scroll;
        // 先把当前宽度档位同步进来：档位进 itemSignature，所以第一次渲染
        // （窗口已布局）就要用真实档位，否则首帧签名是 -1 那一档，
        // 防抖一结束又整棵树重建一次。
        widthBucket = currentWidthBucket();

        List<Object> items = new ArrayList<>();
        long lastTs = Long.MIN_VALUE;
        for (Message msg : messages) {
            lastTs = appendMessageItems(items, msg, lastTs);
        }
        // 到这里为止是「历史消息」的可见项，后面追加的是流式尾部项。
        // 这个分界点决定了快照能存多少（尾部项不进快照，见 renderedHistoryCount）。
        final int historyItemCount = items.size();
        if (streamingMessage != null) {
            appendMessageItems(items, streamingMessage, lastTs);
        }

        // 上一帧：key -> 节点、key -> 内容签名。
        // 没变化的可见项直接复用旧节点 —— 以前这里是 getChildren().clear()
        // 后整份重建，流式期间每 80ms 就要重建整个会话的控件树。
        Map<String, Node> oldNodes = new HashMap<>();
        Map<String, String> oldSignatures = new HashMap<>();
        ObservableList<Node> children = messagesBox.getChildren();
        for (int i = 0; i < renderedKeys.size() && i < children.size(); i++) {
            oldNodes.put(renderedKeys.get(i), children.get(i));
            oldSignatures.put(renderedKeys.get(i), renderedSignatures.get(i));
        }

        // key 带上会话作用域：换会话后留下的旧 key 绝不能命中新会话的节点
        // （节点的回调闭包捕获的是旧会话的消息，复用会让「删除 / 复制」打到别的会话）
        String scope = (sessionId != null ? sessionId : "") + "|";

        List<String> newKeys = new ArrayList<>(items.size());
        List<String> newSignatures = new ArrayList<>(items.size());
        List<Node> newNodes = new ArrayList<>(items.size());
        Set<String> usedKeys = new HashSet<>();
        // buildItem 可能返回 null（该项不渲染），所以历史项的真实数量要按
        // 「实际进 children 的项」重新数，不能直接用 historyItemCount 下标
        int historyKept = 0;
        for (int i = 0; i < items.size(); i++) {
            Object item = items.get(i);
            String key = scope + itemKey(item);
            String signature = itemSignature(item);
            Node node = oldNodes.get(key);
            // 同一个 key 在这一帧里出现第二次：复用会让同一个节点被加进
            // children 两遍（JavaFX 直接抛 duplicate children），这里强制重建
            if (node == null || usedKeys.contains(key)
                    || !signature.equals(oldSignatures.get(key))) {
                node = buildItem(item);
            }
            if (node == null) {
                continue;
            }
            usedKeys.add(key);
            newKeys.add(key);
            newSignatures.add(signature);
            newNodes.add(node);
            if (i < historyItemCount) {
                historyKept++;
            }
        }

        renderedKeys.clear();
        renderedKeys.addAll(newKeys);
        renderedSignatures.clear();
        renderedSignatures.addAll(newSignatures);
        renderedHistoryCount = historyKept;
        if (!sameNodes(children, newNodes)) {
            children.setAll(newNodes);
        }

        // 重建子节点会把滚动位置顶回顶部，这里恢复一次
        // （走 applyVvalue：这是程序性滚动，不能被当成「用户滚到顶」去触发补页）
        applyVvalue(targetVvalue);
    }

    /** 两个节点列表是否逐项同一个实例（相同就完全不用动子节点） */
    private static boolean sameNodes(List<Node> a, List<Node> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) != b.get(i)) {
                return false;
            }
        }
        return true;
    }

    /** 可见项的稳定 key（同一项在重绘之间要认出来） */
    private String itemKey(Object item) {
        if (item instanceof TimeSeparatorItem) {
            return ((TimeSeparatorItem) item).stableKey();
        }
        if (item instanceof ReasoningItem) {
            return ((ReasoningItem) item).stableKey();
        }
        if (item instanceof ToolCallItem) {
            return ((ToolCallItem) item).stableKey();
        }
        if (item instanceof RoundUsageItem) {
            return ((RoundUsageItem) item).stableKey();
        }
        if (item instanceof Message) {
            return messageKey((Message) item);
        }
        return String.valueOf(item);
    }

    /**
     * 消息项的稳定 key
     *
     * 有服务端索引的按索引（历史消息唯一且重载后不变）；本地临时的
     * （pending / error / notice / 流式尾部）用对象身份 —— 它们没有索引，
     * 按时间戳会和同一秒里的另一条撞上。
     */
    private String messageKey(Message msg) {
        if (msg.isStreaming()) {
            return "stream:" + msg.getStreamKey();
        }
        if (msg.getServerIndex() > 0) {
            return "msg:" + msg.getServerIndex();
        }
        if (msg.isPending()) {
            return "pending:" + System.identityHashCode(msg);
        }
        if (msg.isError()) {
            return "err:" + System.identityHashCode(msg);
        }
        if (msg.isNotice()) {
            return "notice:" + System.identityHashCode(msg);
        }
        return "local:" + System.identityHashCode(msg);
    }

    /**
     * 折叠状态的会话作用域 key
     *
     * reasoning / tool_call 的 stableKey 里带的是 serverIndex，而 serverIndex
     * 在每个会话里都从 1 重新计数 —— 不加会话前缀的话，A 会话展开第 3 条思考卡片，
     * 切到 B 会话时 B 会话的第 3 条也会跟着展开。
     */
    private String collapseKey(String stableKey) {
        return (sessionId != null ? sessionId : "") + "|" + stableKey;
    }

    /**
     * 可见项的内容签名：只有签名变了才需要重建节点
     *
     * 宽度档位是签名的一部分：气泡宽度上限、表格单元格宽度、工具 / 思考卡片的
     * 折行测量全部来自视口宽度。窗口变宽后如果不把档位算进签名，renderMessages()
     * 会认为「内容没变」而把所有节点原样复用，气泡宽度永远停在旧值。
     * 档位按 8px 取整，所以拖动窗口时只有真的跨档才重建。
     */
    private String itemSignature(Object item) {
        String bucket = widthBucket + "|";
        if (item instanceof TimeSeparatorItem) {
            return ((TimeSeparatorItem) item).getDisplayText();
        }
        if (item instanceof ReasoningItem) {
            ReasoningItem r = (ReasoningItem) item;
            return bucket
                    + (r.isThinking() ? "t" : "-")
                    + (expandedReasoning.contains(collapseKey(r.stableKey())) ? "e" : "-")
                    + ":" + hashOf(r.parent.getReasoningContent());
        }
        if (item instanceof ToolCallItem) {
            ToolCallItem t = (ToolCallItem) item;
            return bucket
                    + (expandedToolCalls.contains(collapseKey(t.stableKey())) ? "e" : "-")
                    + ":" + t.getToolName()
                    + ":" + hashOf(t.getArguments());
        }
        if (item instanceof RoundUsageItem) {
            MessageUsage usage = ((RoundUsageItem) item).getUsage();
            return usage == null ? "-" : usageSignature(usage);
        }
        if (item instanceof Message) {
            return bucket + messageSignature((Message) item);
        }
        return "-";
    }

    /** 气泡的内容签名（覆盖 buildBubble 读到的每一个字段） */
    private String messageSignature(Message msg) {
        StringBuilder sb = new StringBuilder(64);
        sb.append(msg.isUser() ? 'u' : '-');
        sb.append(msg.isAssistant() ? 'a' : '-');
        sb.append(msg.isError() ? 'E' : '-');
        sb.append(msg.isNotice() ? 'N' : '-');
        sb.append(msg.isToolMessage() ? 'T' : '-');
        sb.append(msg.isStreaming() ? 'S' : '-');
        sb.append(msg.isStreamSettled() ? 'k' : '-');
        sb.append(msg.isPending() ? 'P' : '-');
        // hasToolCalls 决定用量徽章画在气泡里还是单独成项，hasImages 决定图片行
        // 存不存在 —— 两个都会改 buildBubble 的输出，必须进签名
        sb.append(msg.hasToolCalls() ? 'C' : '-');
        sb.append(msg.hasImages() ? 'I' : '-');
        sb.append(':').append(hashOf(msg.getContent()));
        sb.append(':').append(hashOf(msg.getError()));
        sb.append(':').append(hashOf(msg.getNotice()));
        sb.append(':').append(hashOf(msg.getToolName()));
        sb.append(':').append(hashOf(msg.getToolError()));
        sb.append(':').append(ImageRef.joinPaths(msg.getImages()));
        MessageUsage usage = msg.getUsage();
        sb.append(':').append(usageSignature(usage));
        sb.append(':').append(msg.getTimestamp());
        // 工具结果卡片的折叠状态也在签名里：展开 / 收起必须触发重建，
        // 否则点「展开」后节点被当作未变化而复用（内容看着没变但其实没生效）
        if (msg.isToolMessage()) {
            sb.append(expandedToolResults.contains(collapseKey(messageKey(msg)))
                    ? ":e" : ":-");
        }
        return sb.toString();
    }

    /** 文本的廉价指纹（String#hashCode 有缓存，配上长度避免短串碰撞） */
    private static String hashOf(String text) {
        if (text == null) {
            return "0:0";
        }
        return text.hashCode() + ":" + text.length();
    }

    private Node buildItem(Object item) {
        if (item instanceof TimeSeparatorItem) {
            return buildTimeSeparator((TimeSeparatorItem) item);
        }
        if (item instanceof ReasoningItem) {
            return buildReasoningCard((ReasoningItem) item);
        }
        if (item instanceof ToolCallItem) {
            return buildToolCallCard((ToolCallItem) item);
        }
        if (item instanceof RoundUsageItem) {
            return buildUsageBadge((RoundUsageItem) item);
        }
        if (item instanceof Message) {
            Message msg = (Message) item;
            // 工具执行结果（role=tool）走独立的工具卡片，绝不当消息气泡渲染：
            // 它是 JSON / 日志 / diff，套 Markdown 会把 * _ # ` 当标记吃掉
            if (msg.isToolMessage()) {
                return buildToolResultCard(msg);
            }
            return buildBubble(msg);
        }
        return null;
    }

    /** 时间分隔条：居中的浅色小字（Android item_time_separator：11sp / time_text） */
    private Node buildTimeSeparator(TimeSeparatorItem item) {
        Label label = new Label(item.getDisplayText());
        label.setStyle("-fx-text-fill: " + TIME_TEXT_COLOR + "; -fx-font-size: 11px;");
        HBox row = new HBox(label);
        row.setAlignment(Pos.CENTER);
        row.setPadding(new Insets(4, 0, 4, 0));
        return row;
    }

    /**
     * 思考卡片（Android item_reasoning + bindReasoningViewHolder）
     *
     * 样式逐项对应 Android：
     *   reasoning_bg      -> #E0E0E0 底，无描边，16dp 圆角（与气泡同一档外观）
     *   reasoningTitle    -> 12sp / text_secondary，文案「思考过程」/「思考中…」
     *   reasoningText     -> 12sp / text_secondary，默认折叠 2 行，Markdown 渲染
     *   expandHint        -> 11sp / tool_name_color，固定在卡片右下角，
     *                        内容不足折叠行数时不显示
     *
     * 正文按 Markdown 渲染（与 Android 端 MessageAdapter 用同一个 Markwon
     * 实例渲染 reasoning 是同一条规则）：模型在思考里也常用列表 / 序号步骤 /
     * 代码块，按纯文本显示会把标记符号全露出来。
     */
    private Node buildReasoningCard(ReasoningItem item) {
        final String key = collapseKey(item.stableKey());
        final String reasoning = item.parent.getReasoningContent() != null
                ? item.parent.getReasoningContent() : "";
        final boolean expanded = expandedReasoning.contains(key);

        Label title = new Label(item.isThinking() ? t("思考中…") : t("思考过程"));
        title.setStyle("-fx-text-fill: " + TEXT_SECONDARY + "; -fx-font-size: 12px;");

        HBox header = new HBox(4,
                NovaIcons.of(NovaIcons.BRAIN, 13, TEXT_SECONDARY), title);
        header.setAlignment(Pos.CENTER_LEFT);
        header.setStyle("-fx-cursor: hand;");

        final VBox card = new VBox(4, header);
        card.setStyle("-fx-background-color: " + AI_BUBBLE_BG + ";"
                + cardSurfaceStyle());
        card.setEffect(createCardShadow());

        final FoldHint hint = new FoldHint(expanded);

        // 折叠按钮固定在卡片右下角（Android layout_gravity=end）
        HBox hintRow = new HBox(hint);
        hintRow.setAlignment(Pos.CENTER_RIGHT);

        final Runnable[] rebuildBody = new Runnable[1];
        rebuildBody[0] = () -> {
            boolean nowExpanded = expandedReasoning.contains(key);
            Node body = renderReasoningBody(
                    nowExpanded ? reasoning : foldPreview(reasoning));
            if (card.getChildren().size() > 1) {
                card.getChildren().set(1, body);
            } else {
                card.getChildren().add(body);
            }
        };

        Runnable toggle = () -> {
            if (expandedReasoning.contains(key)) {
                expandedReasoning.remove(key);
            } else {
                expandedReasoning.add(key);
            }
            rebuildBody[0].run();
            hint.setExpanded(expandedReasoning.contains(key));
        };
        // 折叠开关绑在「按下」而不是「点击」上：
        // 流式期间思考内容每 80ms 变一次，内容签名一变 renderMessages() 就整张
        // 重建卡片（新节点），而 JavaFX 的 MOUSE_CLICKED 是松散开时把事件派给
        // 「按下链 / 松开链的共同祖先」（Scene.ClickGenerator.postProcess）——
        // 两次落点在不同节点实例上时共同祖先退化成 messagesBox，卡片收不到点击，
        // 表现就是「思考中…」的卡片点不开。按下是单个事件，永远命中当下那一帧的
        // 节点，不受重建影响（流式贴底时卡片还在往上长，位置漂移也一样免疫）。
        hint.setOnMousePressed(e -> {
            if (e.getButton() != javafx.scene.input.MouseButton.PRIMARY) {
                return;
            }
            toggle.run();
            e.consume();
        });
        header.setOnMousePressed(e -> {
            if (e.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
                toggle.run();
            }
        });

        rebuildBody[0].run();

        // 内容不足折叠行数时没有可折叠的内容，不显示按钮（Android 同规则）
        // 折行宽度跟着窗口走（自适应），不再是写死的 300
        boolean foldable = measureWrappedLines(reasoning,
                Font.font(BODY_FAMILY, 12), reasoningWidth()) > COLLAPSED_REASONING_LINES;
        if (foldable) {
            card.getChildren().add(hintRow);
        }
        return card;
    }

    /**
     * 思考卡片正文节点（Markdown）
     *
     * 思考内容是灰色小字（text_secondary），与正文字号不同 —— 与 Android 的
     * reasoningText（12sp / text_secondary）一致；渲染不出任何内容时退回空
     * Label，卡片仍然有高度。
     *
     * 表格单元格宽度跟着思考卡片的宽度上限走（与气泡同一条规则）：
     * 传 reasoningWidth() 而不是写死在气泡宽度上。
     */
    private Node renderReasoningBody(String text) {
        Node md = MarkdownRenderer.render(text, TEXT_SECONDARY, 12, false, reasoningWidth());
        if (md != null) {
            return md;
        }
        Label empty = new Label("");
        empty.setStyle("-fx-text-fill: " + TEXT_SECONDARY + "; -fx-font-size: 12px;");
        return empty;
    }

    /** 折叠预览：取前 N 行，并裁掉过长的单行 */
    private static String foldPreview(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        int taken = 0;
        for (int i = 0; i < lines.length && taken < COLLAPSED_REASONING_LINES; i++) {
            if (lines[i].trim().isEmpty() && taken == 0) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(lines[i]);
            taken++;
        }
        String preview = sb.length() > 0 ? sb.toString() : text;
        boolean truncated = taken < lines.length || preview.length() < text.length();
        if (preview.length() > 160) {
            preview = preview.substring(0, 160);
            truncated = true;
        }
        return truncated ? preview + " …" : preview;
    }

    /**
     * 工具调用卡片（Android item_tool_call + bindToolCallViewHolder）
     *
     * 结构：🔧 + 工具名（等宽粗体 13sp / tool_name_color）+ 展开提示，
     * 下面是格式化后的 JSON 参数（等宽 11sp / text_secondary，底色
     * code_block_bg = #CCCCCC）。参数不是 Markdown，绝不套 Markdown 渲染。
     */
    private Node buildToolCallCard(ToolCallItem item) {
        final String key = collapseKey(item.stableKey());
        final String raw = item.getArguments() != null ? item.getArguments() : "";
        final String args = prettyJson(raw);
        return buildToolCard(NovaIcons.TOOL, TOOL_NAME_COLOR, item.getToolName(), false, args,
                expandedToolCalls, key, item.getToolName() + "\n" + raw, item.parent);
    }

    /**
     * 工具执行结果卡片（Android item_tool_result + bindToolResultViewHolder）
     *
     * role=tool 的消息是 JSON / 日志 / diff 输出，按纯文本 + 折叠显示；
     * 之前错误地按消息气泡走 Markdown 渲染，会把 `*` `_` `#` 当语法吃掉。
     */
    private Node buildToolResultCard(Message message) {
        final String key = collapseKey(messageKey(message));
        final String toolName = message.getToolName() != null ? message.getToolName() : "";
        final String content = message.getContent() != null ? message.getContent() : "";
        return buildToolCard(
                message.hasToolError() ? NovaIcons.ERROR : NovaIcons.CHECK,
                message.hasToolError() ? ERROR_BORDER_COLOR : SUCCESS_COLOR,
                toolName, message.hasToolError(), content, expandedToolResults, key,
                content, message);
    }

    /**
     * 工具卡片（调用 / 结果共用，Android 两个 layout 结构完全相同）
     *
     * 折叠规则（与 Android applyFoldState 一致）：
     * - 折行后行数 > COLLAPSED_TOOL_LINES(1) 才显示展开提示
     * - 折叠：只显示 1 行
     * - 展开且行数 <= EXPANDED_TOOL_LINES(10)：高度自适应内容
     * - 展开且行数 > 10：固定 10 行高度 + 内部滚动
     */
    private VBox buildToolCard(String statusIconPath, String statusIconColor,
                               String toolName, boolean errorName,
                               String content, Set<String> expandedSet, String key,
                               String copyText, Message parentMessage) {
        final boolean expanded = expandedSet.contains(key);

        Node icon = NovaIcons.of(statusIconPath, 14, statusIconColor);

        Label name = new Label(errorName ? toolName + " (error)" : toolName);
        name.setStyle("-fx-text-fill: "
                + (errorName ? ERROR_BORDER_COLOR : TOOL_NAME_COLOR) + ";"
                + " -fx-font-family: monospace; -fx-font-weight: bold;"
                + " -fx-font-size: 13px;");

        final FoldHint hint = new FoldHint(expanded);

        HBox header = new HBox(4, icon, name, hint);
        header.setAlignment(Pos.CENTER_LEFT);

        final VBox card = new VBox(4, header);
        card.setStyle("-fx-background-color: " + AI_BUBBLE_BG + ";"
                + cardSurfaceStyle());
        card.setEffect(createCardShadow());
        card.setMaxWidth(Region.USE_PREF_SIZE);

        // 右键菜单：复制 / 删除（对应 Android 长按弹窗，工具卡片没有"选择文本"）
        // 复制文本用调用方传进来的那一份：工具调用卡片是「工具名 + 原始参数」，
        // 它没有自己的 Message（可见项是从 assistant 的 tool_calls 拆出来的）
        card.setOnContextMenuRequested(e -> {
            ContextMenu menu = buildMessageMenu(parentMessage, copyText);
            menu.show(card, e.getScreenX(), e.getScreenY());
        });

        final Font monoFont = Font.font(MONO_FAMILY, 11);
        // 折行测量与 Label 上限用同一个自适应宽度（以前两边各读一个写死的 420）
        final double contentWidth = toolContentWidth();
        final int lineCount = measureWrappedLines(content, monoFont, contentWidth);
        final boolean foldable = lineCount > COLLAPSED_TOOL_LINES;
        hint.setVisible(foldable);
        hint.setManaged(foldable);

        final Runnable rebuildBody = () -> rebuildToolBody(card, content, monoFont, lineCount,
                contentWidth, expandedSet.contains(key));

        if (foldable) {
            Runnable toggle = () -> {
                if (expandedSet.contains(key)) {
                    expandedSet.remove(key);
                } else {
                    expandedSet.add(key);
                }
                hint.setExpanded(expandedSet.contains(key));
                rebuildToolBody(card, content, monoFont, lineCount, contentWidth,
                        expandedSet.contains(key));
            };
            // hint 是 header 的子节点：不消费事件的话，点它会被 hint 和
            // header 各处理一次（toggle 两遍 = 看起来没反应）
            //
            // 与思考卡片同一条规则：绑在 MOUSE_PRESSED 而不是 MOUSE_CLICKED。
            // 流式期间 tool_calls 的参数每 80ms 变一次，签名一变就整张卡片重建
            // （新节点），而 MOUSE_CLICKED 是派给「按下链 / 松开链的共同祖先」
            // 的（Scene.ClickGenerator.postProcess）：两次落点落在不同节点实例上
            // 时共同祖先退化成 messagesBox，卡片收不到点击。
            hint.setOnMousePressed(e -> {
                if (e.getButton() != javafx.scene.input.MouseButton.PRIMARY) {
                    return;
                }
                toggle.run();
                e.consume();
            });
            header.setOnMousePressed(e -> {
                if (e.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
                    toggle.run();
                }
            });
        }

        rebuildBody.run();
        return card;
    }

    /**
     * 重建工具卡片正文（折叠 / 展开 / 展开后超高滚动）
     *
     * Body 固定是 index 1（header 在 0），所以切换折叠状态不需要重建整张卡片 ——
     * 卡片的点击回调（闭包里的 expandedSet 状态）因此不会失效。
     */
    private void rebuildToolBody(VBox card, String content, Font monoFont, int lineCount,
                                 double contentWidth, boolean expanded) {
        Node body;
        if (content.isEmpty()) {
            body = null;
        } else if (!expanded && lineCount > COLLAPSED_TOOL_LINES) {
            // 折叠：只留第一行（Android 固定 1 行高度，隐藏溢出）
            body = toolTextNode(firstVisualLine(content, monoFont, contentWidth), contentWidth);
        } else if (expanded && lineCount > EXPANDED_TOOL_LINES) {
            // 展开但超高：固定 10 行高度 + 内部滚动（等价 Android 的
            // ToolContentScrollView 固定高度 + 允许内部滚动）
            Label label = toolTextNode(content, contentWidth);
            ScrollPane scroll = new ScrollPane(label);
            scroll.setFitToWidth(true);
            scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
            scroll.setPrefViewportHeight(EXPANDED_TOOL_LINES * TOOL_LINE_HEIGHT);
            scroll.setMaxHeight(EXPANDED_TOOL_LINES * TOOL_LINE_HEIGHT);
            // 同心圆角 = 卡片圆角 - 卡片内边距（见 Android tool_content_bg.xml）
            scroll.setStyle("-fx-background-color: " + TOOL_CONTENT_BG + ";"
                    + " -fx-background: " + TOOL_CONTENT_BG + ";"
                    + " -fx-background-radius: " + fmt(TOOL_CONTENT_RADIUS) + ";"
                    + " -fx-padding: 0;");
            body = scroll;
        } else {
            body = toolTextNode(content, contentWidth);
        }

        if (card.getChildren().size() > 1) {
            if (body == null) {
                card.getChildren().remove(1);
            } else {
                card.getChildren().set(1, body);
            }
        } else if (body != null) {
            card.getChildren().add(body);
        }
    }

    /** 工具卡片正文 Label：等宽 11sp / text_secondary，底色 code_block_bg
     *  同心圆角 = 卡片圆角 - 卡片内边距（TOOL_CONTENT_RADIUS，与 Android
     *  tool_content_bg.xml 一致：内容块方角嵌在圆弧的卡片里，下方左右角会压着
     *  卡片圆弧，看起来很别扭） */
    private static Label toolTextNode(String text, double maxWidth) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMaxWidth(maxWidth);
        label.setStyle("-fx-font-family: " + MONO_FAMILY + "; -fx-font-size: 11px;"
                + " -fx-text-fill: " + TEXT_SECONDARY + ";"
                + " -fx-background-color: " + TOOL_CONTENT_BG + ";"
                + " -fx-background-radius: " + fmt(TOOL_CONTENT_RADIUS) + ";"
                + " -fx-padding: 3 6 3 6;");
        return label;
    }

    /**
     * 折叠态的首行：按宽度上限截断第一条非空行，超出时补省略号
     * （Android 折叠态是固定 1 行高度，这里等价于只画第一行的可见部分）
     */
    private static String firstVisualLine(String text, Font font, double maxWidth) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String first = null;
        for (String line : text.split("\n", -1)) {
            if (!line.trim().isEmpty()) {
                first = line.replace("\r", "");
                break;
            }
        }
        if (first == null) {
            first = text.replace("\r", "").split("\n", -1)[0];
        }
        if (measureTextWidth(first, font) <= maxWidth) {
            return first;
        }
        // 二分找能放下的最长前缀（O(n log n)，只在折叠态算一次）
        int lo = 0;
        int hi = first.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (measureTextWidth(first.substring(0, mid), font) <= maxWidth) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return first.substring(0, Math.max(0, lo)) + " …";
    }

    /** 单行文本在给定字体下的像素宽度 */
    private static double measureTextWidth(String text, Font font) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        javafx.scene.text.Text probe = new javafx.scene.text.Text(text);
        probe.setFont(font);
        return probe.getLayoutBounds().getWidth();
    }

    /**
     * 折行后的可视行数（等价 Android measureVisualLineCount）
     *
     * 桌面端 Label 没有 getLineCount()，所以按「每条显式换行按宽度上限
     * 贪心折行」估算：一行能放几个字 = ceil(行宽 / 宽度上限)。
     */
    private static int measureWrappedLines(String text, Font font, double maxWidth) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        double limit = maxWidth > 0 ? maxWidth : 400;
        int lines = 0;
        for (String raw : text.split("\n", -1)) {
            String line = raw.replace("\r", "");
            if (line.isEmpty()) {
                lines++;
                continue;
            }
            double width = measureTextWidth(line, font);
            lines += (int) Math.max(1, Math.ceil(width / limit));
        }
        return Math.max(1, lines);
    }

    /**
     * 参数 JSON 美化（与 Android formatJson 同一行为）
     *
     * 工具参数多数是 JSON 字符串，直接显示是一行挤在一起的原文；
     * 解析失败（有些工具的 arguments 是纯文本）时原样返回，绝不抛异常。
     */
    private static String prettyJson(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.charAt(0) != '{') {
            return raw;
        }
        try {
            return formatJson(new org.json.JSONObject(trimmed), 0);
        } catch (Exception e) {
            return raw;
        }
    }

    private static String formatJson(org.json.JSONObject json, int indent) {
        StringBuilder sb = new StringBuilder();
        String pad = indent(indent);
        sb.append("{\n");
        java.util.Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            sb.append(pad).append("  ").append(key).append(": ");
            Object value;
            try {
                value = json.get(key);
            } catch (Exception e) {
                sb.append("?");
                value = null;
            }
            if (value instanceof org.json.JSONObject) {
                sb.append(formatJson((org.json.JSONObject) value, indent + 1));
            } else if (value instanceof org.json.JSONArray) {
                sb.append(formatJsonArray((org.json.JSONArray) value, indent + 1));
            } else if (value instanceof String) {
                sb.append("\"").append(value).append("\"");
            } else if (value != null) {
                sb.append(value);
            }
            if (keys.hasNext()) {
                sb.append(",");
            }
            sb.append("\n");
        }
        sb.append(pad).append("}");
        return sb.toString();
    }

    private static String formatJsonArray(org.json.JSONArray array, int indent) {
        StringBuilder sb = new StringBuilder();
        String pad = indent(indent);
        sb.append("[\n");
        for (int i = 0; i < array.length(); i++) {
            sb.append(pad).append("  ");
            try {
                Object item = array.get(i);
                if (item instanceof org.json.JSONObject) {
                    sb.append(formatJson((org.json.JSONObject) item, indent + 1));
                } else if (item instanceof org.json.JSONArray) {
                    sb.append(formatJsonArray((org.json.JSONArray) item, indent + 1));
                } else {
                    sb.append(item);
                }
            } catch (Exception e) {
                sb.append("?");
            }
            if (i < array.length() - 1) {
                sb.append(",");
            }
            sb.append("\n");
        }
        sb.append(pad).append("]");
        return sb.toString();
    }

    private static String indent(int level) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < level; i++) {
            sb.append("  ");
        }
        return sb.toString();
    }

    /** 每轮 token 用量徽章：↑输入 ↓输出 ⚡命中率（与 Android formatUsageBadge 一致） */
    private Node buildUsageBadge(RoundUsageItem item) {
        MessageUsage usage = item.getUsage();
        if (usage == null || !usage.hasUsage()) {
            return null;
        }
        HBox badge = usageBadgeNode(usage, 10, "#999999");
        badge.setStyle("-fx-background-color: #F3F3F3; -fx-background-radius: 3;"
                + " -fx-padding: 1 5 1 5;");
        HBox row = new HBox(badge);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    /**
     * 用量徽标的内容：↑输入 ↓输出，有缓存命中时追加 ⚡命中率
     *
     * 箭头与闪电都是 SVG（{@link NovaIcons}）—— JavaFX 没有彩色 emoji 字体，
     * `⚡` 在多数平台掉成黑白字形，`↑ ↓` 又和数字不同高。与 Android 端
     * `formatUsageBadge` 的「↑1.2k ↓356 ⚡45%」同序、同字段。
     */
    private static HBox usageBadgeNode(MessageUsage usage, int fontSize, String color) {
        HBox box = new HBox(2);
        box.setAlignment(Pos.CENTER_LEFT);
        box.getChildren().addAll(
                NovaIcons.of(NovaIcons.ARROW_UP, fontSize, color),
                usageText(Session.formatTokens(usage.promptTokens), fontSize, color));

        Node down = NovaIcons.of(NovaIcons.ARROW_DOWN, fontSize, color);
        HBox.setMargin(down, new Insets(0, 0, 0, 4));
        box.getChildren().addAll(
                down,
                usageText(Session.formatTokens(usage.completionTokens), fontSize, color));

        int cachePct = usage.cacheHitPercent();
        if (cachePct > 0) {
            Node bolt = NovaIcons.of(NovaIcons.BOLT, fontSize, NovaIcons.CACHE_BOLT_COLOR);
            HBox.setMargin(bolt, new Insets(0, 0, 0, 4));
            box.getChildren().addAll(bolt, usageText(cachePct + "%", fontSize, color));
        }
        return box;
    }

    private static Label usageText(String text, int fontSize, String color) {
        Label label = new Label(text);
        label.setStyle("-fx-text-fill: " + color + "; -fx-font-size: " + fontSize + "px;");
        return label;
    }

    /**
     * 用量的内容指纹（签名用，不参与渲染 —— 渲染走 {@link #usageBadgeNode}）
     *
     * 徽章从「一个字符串」变成「一串节点」之后，签名不能再用渲染字符串了
     * （图标不进文本），这里直接拼字段值。
     */
    private static String usageSignature(MessageUsage usage) {
        if (usage == null) {
            return "-";
        }
        return usage.promptTokens + ":" + usage.completionTokens + ":" + usage.cachedTokens;
    }

    /**
     * 消息卡片的统一阴影（用户气泡 / 思考卡片 / Content 卡片共用）
     *
     * 与 Android 的 message_shadow_color + elevation 3dp 观感对应：透明度低、
     * 模糊半径适中、垂直偏移小，只起轻微的层次区分作用。
     * 注意两端的数值不是同一个量：JavaFX 的 0.10 是最终不透明度，Android 的
     * 颜色 alpha 是会被主题系数（0.039 / 0.19）再乘一次的权重，所以那边写的是
     * 0x99（≈60%）。对齐的是观感，不是数字。
     * 偏移以向下为主（offsetX = 0），避免出现明显的黑色边缘；
     * 模糊半径 / 颜色集中在静态常量里，两端调参数只改这一处。
     *
     * 还必须把气泡的外层 wrap 留白留够：JavaFX 的 DropShadow 会画到节点
     * bounds 之外，外层容器若裁剪（ChatPane 的 messagesBox 不裁剪，但气泡
     * 所在 HBox 的 padding 只有 8px）就会切掉阴影边缘。
     */
    private static DropShadow createCardShadow() {
        DropShadow shadow = new DropShadow();
        shadow.setBlurType(BlurType.GAUSSIAN);
        shadow.setColor(Color.web(CARD_SHADOW_COLOR));
        shadow.setRadius(CARD_SHADOW_RADIUS);
        shadow.setOffsetY(CARD_SHADOW_OFFSET_Y);
        shadow.setSpread(0);
        return shadow;
    }

    /**
     * 卡片的统一表面样式串（圆角 + 内边距），四类卡片共用
     *
     * 与 Android 的 dimens.xml 一一对应：CARD_RADIUS / CARD_PADDING 改一处，
     * 气泡 / 思考卡 / 工具卡同时跟着变（以前三处各写一份 16 / 10 / 12）。
     */
    private static String cardSurfaceStyle() {
        return " -fx-background-radius: " + fmt(CARD_RADIUS) + ";"
                + " -fx-padding: " + fmt(CARD_PADDING) + ";";
    }

    /** double -> JavaFX CSS 长度（整数时不带小数点：16 而不是 16.0） */
    private static String fmt(double value) {
        long rounded = Math.round(value);
        return Math.abs(value - rounded) < 0.001
                ? String.valueOf(rounded)
                : String.valueOf(value);
    }

    /**
     * 消息气泡（与 Android MessageAdapter#bindMessageViewHolder 同一套规则）
     *
     *   user      -> 蓝底白字，右对齐（user_message_bg + 16dp 圆角 + 12dp 内边距）
     *   assistant -> 灰底黑字，左对齐（ai_message_bg），带 images 时图片在下方
     *   error     -> 居中，error_bg + 1dp error 描边，正文取 message.getError()
     *   notice    -> 居中，notice_bg + 1dp text_hint 描边，正文取 message.getNotice()
     *
     * 正文是 Markdown（AI 与用户各用一套调色板），错误 / 提示是系统文本，
     * 按纯文本渲染。纯图片消息（content 为空 + images 非空）不画空气泡。
     * 工具执行结果（role=tool）不在这里 —— 由 buildToolResultCard 单独渲染。
     */
    private Node buildBubble(Message msg) {
        if (msg.isError() || msg.isNotice()) {
            return buildSystemBubble(msg);
        }

        final boolean isUser = msg.isUser();
        final String content = msg.getContent();

        // 气泡本体：背景 + 圆角 + 内边距全部来自卡片 token（与思考 / 工具 /
        // 用户气泡同一组，见 cardSurfaceStyle）
        // 宽度上限按当前窗口可用宽度实时算（自适应），不再是写死的 520
        VBox bubble = new VBox(4);
        bubble.setStyle("-fx-background-color: "
                + (isUser ? USER_BUBBLE_BG : AI_BUBBLE_BG) + ";"
                + cardSurfaceStyle());
        bubble.setEffect(createCardShadow());
        bubble.setMaxWidth(bubbleMaxWidth());

        // 正文：纯图片消息 content 为空时不画空气泡
        if (content != null && !content.trim().isEmpty()) {
            // 表格单元格宽度跟气泡保持一致（否则气泡变宽了表格还挤在 200 一列）
            Node body = MarkdownRenderer.render(content,
                    isUser ? USER_TEXT_COLOR : AI_TEXT_COLOR, BODY_FONT_SIZE, isUser,
                    bubbleContentWidth());
            if (body != null) {
                bubble.getChildren().add(body);
            }
        }

        // 气泡图片：缩略图 + 文件名标签（失败时只剩标签，绝不空白）
        if (msg.hasImages()) {
            bubble.getChildren().add(buildImagesRow(msg));
        }

        HBox row = new HBox(bubble);
        row.setAlignment(isUser ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);

        // 右键菜单：复制 / 删除（对应 Android 长按弹窗的同一组动作）
        row.setOnContextMenuRequested(e -> {
            ContextMenu menu = buildMessageMenu(msg);
            menu.show(row, e.getScreenX(), e.getScreenY());
        });

        // 没有 tool_calls 的消息：用量徽标直接跟在气泡下面
        // （带 tool_calls 的轮次由 RoundUsageItem 单独渲染，避免重复）
        if (!isUser && !msg.hasToolCalls()
                && msg.getUsage() != null && msg.getUsage().hasUsage()) {
            HBox usage = usageBadgeNode(msg.getUsage(), 10, TEXT_SECONDARY);
            VBox.setMargin(usage, new Insets(2, 0, 0, 12));
            VBox wrap = new VBox(row, usage);
            return wrap;
        }

        return row;
    }

    /**
     * 错误 / 提示气泡：居中系统文本（Android item_message_error / _notice）
     *
     * 正文取 message.getError() / getNotice() —— 不是 getContent()：
     * 错误消息的 content 是空字符串，取错字段会渲染出一个空气泡。
     */
    private Node buildSystemBubble(Message msg) {
        final boolean error = msg.isError();
        String text = error ? msg.getError() : msg.getNotice();
        if (text == null || text.isEmpty()) {
            text = msg.getContent();
        }

        Label body = new Label(text == null ? "" : text);
        body.setWrapText(true);
        body.setMaxWidth(systemBubbleMaxWidth());
        body.setStyle("-fx-font-size: " + (int) BODY_FONT_SIZE + "px;"
                + " -fx-text-fill: " + (error ? ERROR_TEXT_COLOR : NOTICE_TEXT_COLOR) + ";"
                + " -fx-background-color: " + (error ? ERROR_BG_COLOR : NOTICE_BG_COLOR) + ";"
                + " -fx-background-radius: 12;"
                + " -fx-border-color: "
                + (error ? ERROR_BORDER_COLOR : NOTICE_BORDER_COLOR) + ";"
                + " -fx-border-radius: 12;"
                + " -fx-padding: 10;");

        HBox row = new HBox(body);
        row.setAlignment(Pos.CENTER);
        row.setOnContextMenuRequested(e -> {
            ContextMenu menu = buildMessageMenu(msg);
            menu.show(row, e.getScreenX(), e.getScreenY());
        });
        return row;
    }

    /**
     * 气泡里的图片行：缩略图（拿到像素才显示）+ 文件名标签（占位 / 兜底）
     *
     * ImageView 一开始不可见，只有解码成功才换成它；任何失败（404 / 403 / 网络）
     * 都保持文件名标签，气泡永远不是空框。
     *
     * 标签配色跟随气泡（Android image_ref_user_bg / image_ref_bot_bg）：
     * 用户蓝底用半透明白，AI 灰底用半透明黑。
     */
    private Node buildImagesRow(Message msg) {
        final boolean isUser = msg.isUser();
        FlowPane row = new FlowPane(6, 6);
        for (final ImageRef ref : msg.getImages()) {
            final Label chip = new Label(ref.getFileName());
            chip.setStyle("-fx-font-size: 11px;"
                    + " -fx-text-fill: " + (isUser ? USER_TEXT_COLOR : AI_TEXT_COLOR) + ";"
                    + " -fx-background-color: "
                    + (isUser ? "rgba(255,255,255,0.20)" : "rgba(0,0,0,0.13)") + ";"
                    + " -fx-background-radius: 8;"
                    + " -fx-border-color: "
                    + (isUser ? "rgba(255,255,255,0.40)" : "rgba(0,0,0,0.20)") + ";"
                    + " -fx-border-radius: 8;"
                    + " -fx-padding: 4 8 4 8;");
            chip.setTooltip(new Tooltip(ref.getPath() != null ? ref.getPath() : ""));

            final ImageView view = new ImageView();
            view.setFitWidth(140);
            view.setPreserveRatio(true);
            view.setSmooth(true);
            view.setVisible(false);

            VBox unit = new VBox(2, chip, view);
            unit.setAlignment(Pos.TOP_LEFT);

            if (imageLoader != null && ref.getPath() != null && !ref.getPath().isEmpty()) {
                imageLoader.load(ref.getPath(), new DesktopImageLoader.Callback() {
                    @Override
                    public void onSuccess(Image image) {
                        view.setImage(image);
                        view.setVisible(true);
                    }

                    @Override
                    public void onFailure(int httpCode) {
                        // 保留文件名标签，不显示空白框
                        view.setVisible(false);
                    }
                });
            }
            row.getChildren().add(unit);
        }
        return row;
    }

    private void copyToClipboard(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
        app.setStatus(t("已复制到剪贴板"));
    }

    private static void hide(Node node) {
        node.setVisible(false);
        node.setManaged(false);
    }

    /**
     * 展开 / 收起提示：文字 + 箭头图标（两者一起切）
     *
     * 箭头是 SVG（JavaFX 没有彩色 emoji 字体，`▲` `▼` 在各平台字形大小不一，
     * 和 11px 文字并排时对不齐）。折叠态箭头朝下 = 展开，展开态朝上 = 收起，
     * 与 Android 文案里的 `展开 ▼` / `收起 ▲` 同义。
     *
     * 只换图标路径、不重建节点 —— 折叠状态是在卡片上闭包改的，换节点会让
     * 闭包指向旧控件。
     */
    private static final class FoldHint extends HBox {

        private final Label label = new Label();
        private final NovaIcons.Icon chevron;

        FoldHint(boolean expanded) {
            super(2);
            chevron = NovaIcons.of(NovaIcons.CHEVRON_DOWN, 11, TOOL_NAME_COLOR);
            setAlignment(Pos.CENTER_LEFT);
            // 透明底色让整块（含 padding）都能接住点击 —— HBox 没有背景时
            // 空白处不参与拾取，只能点到文字上
            setStyle("-fx-padding: 4; -fx-cursor: hand; -fx-background-color: transparent;");
            label.setStyle("-fx-text-fill: " + TOOL_NAME_COLOR + "; -fx-font-size: 11px;");
            getChildren().addAll(label, chevron);
            setExpanded(expanded);
        }

        void setExpanded(boolean expanded) {
            label.setText(expanded ? t("收起") : t("展开"));
            chevron.setPath(expanded ? NovaIcons.CHEVRON_UP : NovaIcons.CHEVRON_DOWN);
        }
    }

    void shutdown() {
        // 停掉宽度防抖：窗口关掉后它若还在跑，会去碰已经销毁的控件
        resizeDebounce.stop();
        // 轮询定时器同理：面板关掉后不能再发请求、也不能再往已销毁的节点里塞消息
        stopMessagePolling();
        // 贴底锁定挂着 messagesBox 的高度监听，销毁前必须摘掉
        uninstallBottomPinWatcher();
        stopStreamHelper();
        if (voiceHelper != null) {
            // 退出前必须放开麦克风，也避免迟到的识别结果回写已销毁的输入框
            voiceHelper.cancel();
        }
        // 复用的加载器不止一个（每个会话一个），退出时全部关掉
        for (DesktopImageLoader loader : imageLoaders.values()) {
            if (loader != null) {
                loader.shutdown();
            }
        }
        imageLoaders.clear();
        imageLoader = null;
    }
}

