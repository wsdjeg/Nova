package net.wsdjeg.nova;

import android.content.Context;
import android.content.Intent;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.util.Log;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.floatingactionbutton.FloatingActionButton;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 聊天界面 Activity
 * 
 * 核心逻辑：
 * 1. 消息排序：API 返回升序 [oldest, ..., newest]
 * 2. 本地列表：保持升序，最新消息在末尾
 * 3. 显示过滤：只显示 content 不为空且 role 不是 tool 的消息
 * 4. 错误消息：带有 error 字段的消息以红色背景特殊显示
 * 5. 工具调用：assistant 消息中的 tool_calls 拆分显示
 * 6. 工具结果：role=tool 的消息单独显示（带工具名称和状态）
 * 
 * 消息计数说明：
 * - totalMessageCount: 服务端返回的总消息数（包含 tool 等不可显示消息）
 * - currentSince: 服务端消息索引（从1开始，基于服务端消息位置）
 * - processedServerMessageCount: 已处理的服务端消息数（基于服务端计数）
 * - adapter.getItemCount(): 显示的消息数（过滤后的，与服务端计数无关）
 * 
 * 下拉加载更多 - 位置恢复机制（StableKey 版本）：
 * - 使用 MessageAdapter.computeStableKey 生成的全局唯一键作为锚点
 * - Key 来源：
 *   - tool_call: tc:<tool_call.id>     (LLM 生成的全局唯一 ID)
 *   - tool_msg:  tr:<tool_call_id>     (引用对应 toolCall)
 *   - 普通消息:   msg:<serverIndex>     (服务端 1-indexed 索引)
 * - 不再使用 created 时间戳，因为同一 assistant 消息拆分为多个 visibleItem
 *   时共享同一 created，会导致定位错误。
 * 
 * Pending 消息机制：
 * - 发送消息时添加 pending 消息（临时显示）
 * - 服务端返回后，用正式消息替换 pending 消息
 * - 避免重复消息问题
 * - 例外：以 / 开头的 skill 命令不插入 pending 气泡。服务端把 /name 当作
 *   skill 调用，不会落库一条同内容的 user 消息，pending 气泡永远无法被替换；
 *   内容型 skill 的回执由增量刷新正常追加，状态型 skill 完全静默。
 * 
 * 键盘处理机制：
 * - 键盘弹出/关闭时，RecyclerView 高度变化
 * - 使用 scrollBy 补偿，保持消息相对于输入框的位置不变
 * - 使用防抖机制避免 GlobalLayoutListener 多次触发导致的重复滚动
 * 
 * Skills 自动补全：
 * - 输入以 / 开头且不含空格时，在输入框上方弹出 skill 列表
 * - 数据来源 GET /skills，懒加载并缓存（5 分钟 TTL）
 * - 继续输入时按 name/description 实时过滤
 * - 点击条目补全为 "/name " 并保留焦点
 * - 弹窗高度动态限制（最多约 220dp），条目少时自适应收缩
 * - 状态反馈：数据未到/加载中/加载失败/无匹配时显示状态行，
 *   保证弹窗始终可见（避免空列表高度为 0 导致"看不见"）
 * - 弹窗位于根布局层级（layout_above inputArea）：
 *   显示/隐藏不再改变 inputArea 高度，避免键盘 insets 连锁重排
 */
public class ChatActivity extends AppCompatActivity {
    
    private static final String TAG = "ChatActivity";
    private static final int REFRESH_INTERVAL_MS = 3000;
    private static final int PAGE_SIZE = 50;
    static final int STATE_NORMAL = 0;
    static final int STATE_SENDING = 1;
    static final int STATE_LISTENING = 2;
    // 自动跟随底部的像素容差：用户在该范围内视为仍停在底部
    private static final int AUTO_FOLLOW_SLOP_DP = 16;
    // 流式输出期间贴底跟随时效（毫秒）：覆盖 Markwon 重新测量的若干帧
    private static final long STREAM_BOTTOM_FOLLOW_MS = 400L;
    // 最后一项尚未布局时，“贴底定位”的最大重试次数
    private static final int MAX_BOTTOM_PIN_RETRY = 3;
    private static final int REQUEST_SESSION_SETTINGS = 1001;
    private static final int REQUEST_VOICE_INPUT = 1002;
    private static final int REQUEST_RECORD_AUDIO_PERMISSION = 1003;
    private static final int REQUEST_PICK_IMAGE = 1004;
    
    // 加载更多防抖：最小触发间隔
    private static final long MIN_LOAD_INTERVAL_MS = 300;

    // 首屏加载超时兜底（会话状态阶段）：必须大于 SessionApi#getSession 的
    // readTimeout(30s)，否则慢但正常的请求会先弹出"加载超时"再被数据清掉
    private static final long INITIAL_SESSION_TIMEOUT_MS = 35000L;
    // 首屏加载超时兜底（消息分页阶段）：必须大于 MessageApi#getMessagesWithOptions
    // 的 readTimeout(60s)
    private static final long INITIAL_PAGE_TIMEOUT_MS = 65000L;
    // 首屏重试的整轮兜底：一轮重试串行跑 getSession(30s) + 消息分页(60s)，
    // 阈值必须大于两者之和，否则正常但慢的重试会被误判为挂起
    private static final long INITIAL_RETRY_TIMEOUT_MS = 95000L;
    
    // 键盘防抖：最小触发间隔
    private static final long MIN_KEYBOARD_SCROLL_INTERVAL_MS = 50;

    // Skills 缓存有效期
    private static final long SKILLS_CACHE_TTL_MS = 5 * 60 * 1000;

    // Skills 弹窗最大高度（dp）
    private static final int SKILLS_POPUP_MAX_HEIGHT_DP = 220;
    
    public static final String EXTRA_SESSION_ID = "session_id";
    public static final String EXTRA_SESSION_TITLE = "session_title";
    /**
     * 待发送图片引用（相对路径）与对应 MIME，供 ShareActivity 上传完成后带入
     * 本页作为待发送附件。路径必须是 POST /session/:id/upload 返回的 path。
     */
    public static final String EXTRA_PENDING_IMAGES = "pending_images";
    public static final String EXTRA_PENDING_IMAGE_MIMES = "pending_image_mimes";
    
    private Toolbar toolbar;
    private TextView tvSessionTitle;
    /** 收起态附加行（model · 思考强度）；展开态隐藏，避免与详情块第 2 行重复 */
    private TextView tvSessionSummaryMeta;
    private TextView tvSessionInfo;
    private TextView tvSessionProvider;
    private TextView tvSessionPath;
    private LinearLayout llSessionUsage;
    private TextView tvSessionUsageTokens;
    private TextView tvSessionCacheHit;
    // 顶栏收起态：标题行（只有标题，没有任何箭头 / 指示符号）常显，详情块（provider · model /
    // cwd / 用量摘要）默认隐藏。点标题行任意位置展开；点标题行以外的地方（含输入框）收起。
    // 收起 / 展开的反馈只体现在详情块本身以及标题字号（收起态与其它页面 Toolbar 标题一致，
    // 展开态保留本页原有的 16sp 粗体），不再有方向箭头。
    private View llSessionSummaryRow;
    private View llSessionDetail;
    private boolean sessionInfoExpanded = false;
    private TextView tvLoadMore;
    private RecyclerView rvMessages;
    private EditText etMessage;
    private ImageButton btnSend;
    private FloatingActionButton fabScrollBottom;
    private FloatingActionButton fabScrollPrevUser;
    private MessageAdapter adapter;
    private List<Message> messages;
    private ApiClient apiClient;
    private SettingsManager settingsManager;
    private SessionManager sessionManager;
    private AccountManager accountManager;
    
    private String currentSessionId;
    private String currentSessionTitle;
    private String currentProvider;
    private String currentModel;
    /** 思考强度（reasoning effort）：low / medium / high，空串表示 provider 默认 */
    private String currentReasoningEffort = "";
    private long usageTotalTokens = 0;   // 会话累计 token 用量（工具栏显示，来自 GET /sessions/{id}）
    private long usagePromptTokens = 0;  // 累计输入 tokens（缓存命中率计算）
    private long usageCachedTokens = 0;  // 累计缓存命中 tokens（缓存命中率计算）
    private String accountId;
    private Account currentAccount;
    
    private Handler refreshHandler;
    private Runnable refreshRunnable;
    private Handler initialLoadTimeoutHandler;
    private Runnable initialLoadTimeoutRunnable;
    private boolean isAutoRefreshEnabled = true;
    
    // 服务端消息计数（包含所有消息，不区分是否可显示）
    private int totalMessageCount = 0;
    private int currentSince = 0;
    private int processedServerMessageCount = 0;
    
    // 「整份替换」型消息请求的序号。首屏 / 重载会并发发出多份（详情校验出
    // message_count 变了之后会按新数字重拉一页），迟到的旧窗口不能再覆盖新窗口。
    // 增量请求（fetchNewMessagesAndRestorePosition）不参与这个序号。
    private int messagesRequestSeq = 0;
    // 首屏并行：本次是否已经用本地缓存的 message_count 起过分页请求（-1 = 没起过）
    private int initialPageUsedCount = -1;
    // 首屏并行：并行发出的那一页是否已经成功落地（消息已经在屏幕上了）。
    // 详情请求（GET /sessions/:id）失败时靠它决定要不要把「状态未知」记下来 ——
    // 消息都已经显示出来了，再标成"状态未知"会让之后每一次 loadMessagesPage
    // （菜单刷新 / 删除消息后的重载）把列表清成"加载失败"。
    private boolean initialPageLoaded = false;
    // 首屏并行：分页请求自己失败过。详情成功（refreshSessionStatus）会把
    // initialLoadRetryPending 清掉，但并行首屏里「分页失败 + 详情成功」是常态
    // 组合（两个请求各自独立），清掉就会让页面永久停在"加载失败"上，所以详情
    // 要看着这个标记决定能不能清。
    private boolean initialPageFailed = false;
    
    // 首次加载完成标志：确保在首次加载完成前不显示"下拉加载更多"提示
    private boolean isInitialLoadComplete = false;

    // 会话状态（GET /sessions/:id）拉取失败：「状态未知」必须与「会话确实 0 条」区分开，
    // 否则一次网络错误会被伪装成「暂无消息」，用户以为会话是空的。
    private boolean sessionStatusFailed = false;
    private String sessionStatusError = null;
    // 首屏停在"加载失败"提示上，等待自动刷新按正常节奏重试首屏加载
    private boolean initialLoadRetryPending = false;
    // 首屏重试请求在途：自动刷新每 3 秒一次，没有这个标记会并发堆起多条重复请求
    private boolean initialRetryInFlight = false;
    // 重试请求自己的超时兜底（重试期间 isInitialLoadComplete 已为 true，
    // 首屏那条 timeoutRunnable 的占位消息分支不会再生效，需要单独兜）
    private Runnable initialRetryTimeoutRunnable;

    // 图片上传辅助
    private ChatUploadHelper uploadHelper;

    // 消息气泡图片的加载器（缩略图来自 GET /session/:id/file + 本地 Uri 即时预览）
    private SessionImageLoader imageLoader;

    // 待发送图片引用（上传成功后累积，随 POST / 的 images 字段一起发送）
    // 服务端只接受已上传到会话目录的本地路径引用，远程 URL 会被拒绝
    private final List<ImageRef> pendingImages = new ArrayList<>();
    // 输入框上方的附件条（有附件时才显示，不影响无图时的输入区高度）
    private HorizontalScrollView hsAttachments;
    private LinearLayout llAttachments;

    // SSE 流式订阅辅助：显示当前会话尚未落库的未完成内容
    // （GET /sessions/{id}/stream 推送的 assistant 输出）
    private ChatStreamHelper streamHelper;
    // SSE 是否永久不可用（503 服务端关闭流式 / 超出订阅上限等），
    // 一旦置位就不再重连，继续依赖 3 秒轮询
    private boolean streamUnavailable = false;
    // 流式贴底改为"增量补偿"（见 pinBottomNow），不再按时间节流
    // SSE 是否正在推送未完成内容
    // 为 true 时不再让轮询去拉取"最后一条消息"的中间态，
    // 避免同一份未完成文本被 SSE 与轮询重复渲染
    private boolean streamingActive = false;
    
    private int buttonState = STATE_NORMAL;
    private boolean isInProgress = false;
    private Menu chatMenu;
    
    // 位置恢复：使用 StableKey 作为锚点
    private String anchorStableKey = null;
    private int offsetToRestore = 0;
    private boolean isRestoringPosition = false;
    
    // 加载更早消息的状态标志
    private boolean isLoadingOlder = false;
    private long lastLoadTriggerTime = 0;
    // “跳到上一条用户消息”补拉标志：已加载区间内没有 user 消息（初始只拉最后一页，
    // 可能整页都是 assistant / tool 消息），正在向上补拉更早的页
    private boolean prevUserJumpLoading = false;
    // 一次 loadOlderMessages 返回后是否要接着走“找上一条 user 消息”的流程
    private boolean pendingPrevUserJump = false;
    
    // 消息指纹缓存（格式：created:role:toolcallid:content）
    private Set<String> messageFingerprints = new HashSet<>();

    // Pending 消息：存储正在发送的消息内容，等待服务端确认（用于UI显示）
    private Map<String, Long> pendingMessages = new HashMap<>();
    
    // Bug 2 修复：消息池等待集合
    private Set<String> messagesInPool = new HashSet<>();
    
    private boolean userAtBottom = true;
    private boolean isUserScrolling = false;
    private ViewTreeObserver.OnGlobalLayoutListener bottomAlignWatcher = null;
    private long bottomAlignDeadline = 0L;
    // 同一帧内的多次“贴底”请求合并成一次
    private boolean bottomPinScheduled = false;
    // 贴底时“最后一项尚未布局”的重试计数
    private int bottomPinRetry = 0;
    // 兜底卸载监听器的定时任务（复用同一个实例，避免流式期间堆积）
    private Runnable bottomAlignUninstallRunnable = null;
    // 键盘状态追踪
    private int lastKeyboardHeight = 0;
    private boolean isKeyboardVisible = false;
    private Handler keyboardHandler = new Handler(Looper.getMainLooper());
    private Runnable keyboardScrollRunnable = null;
    private int lastRecyclerViewHeight = -1;
    private long lastKeyboardScrollTime = 0;
    private int accumulatedHeightDelta = 0;

    // 语音识别辅助
    private ChatVoiceHelper voiceHelper;

    // Skills 自动补全
    private RecyclerView rvSkills;
    private SkillAdapter skillAdapter;
    private boolean skillsLoaded = false;
    private boolean isSkillsLoading = false;
    private boolean skillsLoadFailed = false;
    private String lastSkillsError = "";
    private boolean skillsErrorToasted = false;
    private long lastSkillsLoadTime = 0;

    // ==================== 会话内搜索 ====================
    // 菜单“搜索”进入搜索模式：搜索行合并进顶栏（替换 Toolbar 中的会话信息，
    // 隐藏 Toolbar 导航图标与右上角菜单），调用 GET /session/:id/search?q=
    // 获取匹配消息的 1-based 下标列表，支持“上一个/下一个”跳转（越界环绕）。
    private View sessionInfoContainer;
    private View searchBar;
    private ImageButton btnSearchClose;
    private EditText etSearch;
    private ImageButton btnSearchPrev;
    private ImageButton btnSearchNext;
    private TextView tvSearchCount;
    private final List<Integer> searchResultIndices = new ArrayList<>();
    private int searchResultCursor = -1;     // 当前结果在 searchResultIndices 中的下标（0-based）
    private boolean searchPerformed = false; // 是否已执行过搜索（控制计数显示）
    private boolean searchJumpLoading = false; // 正在为搜索跳转补拉更早的消息
    private int searchSeq = 0;               // 搜索代数，用于作废过期回调（新搜索/退出/重载会递增）

    // 搜索跳转补拉时，目标上方额外加载的消息数（保证跳转后有上文可见）
    private static final int SEARCH_LOAD_CONTEXT = 20;

    
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_chat);
        
        toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        // 启用返回按钮
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        getSupportActionBar().setDisplayShowHomeEnabled(true);
        
        // 设置返回箭头颜色为白色
        Drawable navigationIcon = toolbar.getNavigationIcon();
        if (navigationIcon != null) {
            navigationIcon.setColorFilter(ContextCompat.getColor(this, android.R.color.white), PorterDuff.Mode.SRC_IN);
            toolbar.setNavigationIcon(navigationIcon);
        }
        
        tvSessionTitle = findViewById(R.id.tv_session_title);
        tvSessionSummaryMeta = findViewById(R.id.tv_session_summary_meta);
        tvSessionInfo = findViewById(R.id.tv_session_info);
        tvSessionProvider = findViewById(R.id.tv_session_provider);
        tvSessionPath = findViewById(R.id.tv_session_path);
        llSessionUsage = findViewById(R.id.ll_session_usage);
        tvSessionUsageTokens = findViewById(R.id.tv_session_usage_tokens);
        tvSessionCacheHit = findViewById(R.id.tv_session_cache_hit);
        llSessionSummaryRow = findViewById(R.id.ll_session_summary_row);
        llSessionDetail = findViewById(R.id.ll_session_detail);
        tvLoadMore = findViewById(R.id.tv_load_more);

        // 标题行整行可点击：展开 / 收起会话详情块（provider · model / cwd / 用量摘要）。
        // 没有任何箭头 / 指示符号，点标题行的任意位置都算。
        if (llSessionSummaryRow != null) {
            llSessionSummaryRow.setOnClickListener(v -> toggleSessionInfoExpanded());
        }
        applySessionInfoExpanded();
        
        currentSessionId = getIntent().getStringExtra(EXTRA_SESSION_ID);
        currentSessionTitle = getIntent().getStringExtra(EXTRA_SESSION_TITLE);
        String intentProvider = getIntent().getStringExtra("provider");
        String intentModel = getIntent().getStringExtra("model");
        String intentCwd = getIntent().getStringExtra("cwd");
        boolean intentInProgress = getIntent().getBooleanExtra("in_progress", false);
        
        if (currentSessionId == null || currentSessionId.isEmpty()) {
            Toast.makeText(this, getString(R.string.invalid_session_id), Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        
        toolbar.setTitle("");
        settingsManager = new SettingsManager(this);
        sessionManager = new SessionManager(this);
        accountManager = AccountManager.getInstance(this);
        
        Session session = sessionManager.getSession(currentSessionId);
        Account sessionAccount = null;
        
        Log.d(TAG, "Initializing with sessionId: " + currentSessionId);
        // intent 里的 in_progress 只能覆盖"正在生成"这一个标志，不能把 session 的
        // 消息计数与账号解析一起跳过：SessionListActivity 打开正在生成的会话时必带
        // 这个 extra，旧的 if / else if 结构让 totalMessageCount 恒为 0
        //（首屏永远停在"暂无消息"），sessionAccount 也退化成 getActiveAccount()
        // —— 多账号时请求打到另一台服务器上，GET /sessions/:id 直接 404。
        if (session != null) {
            Log.d(TAG, "Session: accountId=" + session.getAccountId());
            totalMessageCount = session.getMessageCount();
            currentSince = 0;
            isInProgress = session.isInProgress();
            Log.d(TAG, "Using session in_progress: " + isInProgress);
            
            if (session.getAccountId() != null && !session.getAccountId().isEmpty()) {
                sessionAccount = accountManager.getAccountById(session.getAccountId());
            }
        }
        
        // intent 比本地缓存更新（列表刚刷新过），它说正在生成就以它为准
        if (intentInProgress) {
            isInProgress = true;
            Log.d(TAG, "Using intent in_progress: true");
        }
        
        if (sessionAccount == null) {
            sessionAccount = accountManager.getActiveAccount();
        }
        if (sessionAccount == null) {
            Toast.makeText(this, getString(R.string.please_add_account), Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        
        currentAccount = sessionAccount;
        
        accountId = sessionAccount.getId();
        String baseUrl = sessionAccount.getUrl();
        String apiKey = sessionAccount.getApiKey();
        
        if (baseUrl == null || baseUrl.isEmpty() || apiKey == null || apiKey.isEmpty()) {
            Toast.makeText(this, getString(R.string.please_configure_account), Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        
        apiClient = new ApiClient(baseUrl, apiKey);
        apiClient.setSession(currentSessionId);

        // 气泡缩略图加载器：服务端只保存路径引用，像素要从
        // GET /session/:id/file?path= 拉；刚上传的图片另有本地 Uri 可即时解码
        imageLoader = new SessionImageLoader(this, apiClient.getFileApi(),
                currentSessionId, apiClient.getBaseUrl());
        
        // 先把 provider 展示名缓存刷新一次（过期才真的发请求）：
        // 工具栏第二行显示的是展示名，缓存未就绪时先回落模块名，拉到后再重绘
        refreshProviderDisplayNames();
        
        uploadHelper = new ChatUploadHelper(this, apiClient, settingsManager);
        uploadHelper.setSessionId(currentSessionId);
        // 上传成功后把服务端返回的相对路径累积成待发送附件：
        // 服务端 POST / 只接受已上传的本地路径引用，不交出 path 就等于图片白传。
        // sourceUri 一并带上来：气泡用本地 Uri 即时解码缩略图（省一次网络往返）
        uploadHelper.setUploadListener((relativePath, mediaType, sourceUri) ->
            onImageUploaded(relativePath, mediaType, sourceUri));
        
        rvMessages = findViewById(R.id.rv_messages);
        etMessage = findViewById(R.id.et_message);
        btnSend = findViewById(R.id.btn_send);
        hsAttachments = findViewById(R.id.hs_attachments);
        llAttachments = findViewById(R.id.ll_attachments);
        fabScrollBottom = findViewById(R.id.fab_scroll_bottom);
        fabScrollPrevUser = findViewById(R.id.fab_scroll_prev_user);

        // 分享入口带入的待发送图片（ShareActivity 上传完成后跳转过来）：
        // 这些 path 已经落盘在服务端，直接作为待发送附件显示，用户点发送即可
        restorePendingImagesFromIntent(getIntent());
        
        // 输入层面即时规范化：输入法输出的斜杠变体（全角／分数⁄除号∕）
        // 直接转为半角 /，确保输入 / 立即触发 skills 补全，所见即所得
        etMessage.setFilters(new android.text.InputFilter[] {
            (source, start, end, dest, dstart, dend) -> {
                if (source == null) return null;
                boolean changed = false;
                StringBuilder sb = new StringBuilder(end - start);
                for (int i = start; i < end; i++) {
                    char c = source.charAt(i);
                    if (c == '\uFF0F' || c == '\u2044' || c == '\u2215') {
                        sb.append('/');
                        changed = true;
                    } else {
                        sb.append(c);
                    }
                }
                return changed ? sb : null;
            }
        });
        
        // 初始化 Skills 自动补全弹窗
        rvSkills = findViewById(R.id.rv_skills);
        skillAdapter = new SkillAdapter(skill -> {
            // 点击补全：替换输入框内容为 "/name "，光标移到末尾继续输入参数
            etMessage.setText(skill.getCommand() + " ");
            etMessage.setSelection(etMessage.getText().length());
            etMessage.requestFocus();
            hideSkillsPopup();
        });
        rvSkills.setLayoutManager(new LinearLayoutManager(this));
        rvSkills.setAdapter(skillAdapter);
        // 数据变化后动态限制弹窗高度（RecyclerView 不支持 android:maxHeight）
        skillAdapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override
            public void onChanged() {
                capSkillsPopupHeight();
            }
        });
        
        // 初始化会话内搜索
        sessionInfoContainer = findViewById(R.id.session_info_container);
        searchBar = findViewById(R.id.search_bar);
        btnSearchClose = findViewById(R.id.btn_search_close);
        etSearch = findViewById(R.id.et_search);
        btnSearchPrev = findViewById(R.id.btn_search_prev);
        btnSearchNext = findViewById(R.id.btn_search_next);
        tvSearchCount = findViewById(R.id.tv_search_count);
        btnSearchClose.setOnClickListener(v -> exitSearchMode());
        btnSearchPrev.setOnClickListener(v -> {
            if (searchResultIndices.isEmpty()) return;
            jumpToSearchResult(searchResultCursor - 1); // 越界环绕到最后一个
        });
        btnSearchNext.setOnClickListener(v -> {
            if (searchResultIndices.isEmpty()) return;
            jumpToSearchResult(searchResultCursor + 1); // 越界环绕到第一个
        });
        etSearch.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || (event != null && event.getAction() == KeyEvent.ACTION_DOWN
                        && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                performSearch();
                return true;
            }
            return false;
        });
        
        if (isInProgress) {
            setButtonStateSending();
        } else {
            setButtonStateNormal();
        }
        
        restoreDraft();
        
        messages = new ArrayList<>();
        adapter = new MessageAdapter(messages, this);
        // 气泡缩略图的数据来源：服务端只给路径引用，像素要自己拉
        adapter.setImageLoader(imageLoader);
        adapter.setOnImageClickListener(this::showImagePreview);
        adapter.setOnMessageActionListener(new MessageAdapter.OnMessageActionListener() {
            @Override
            public void onCopyMessage(String text) {
                copyMessageToClipboard(text);
            }
            
            @Override
            public void onDeleteMessage(Message message) {
                confirmDeleteMessage(message);
            }
        });
        LinearLayoutManager layoutManager = new LinearLayoutManager(this);
        rvMessages.setLayoutManager(layoutManager);
        rvMessages.setItemAnimator(null);
        rvMessages.setAdapter(adapter);
        
        // SSE 流式订阅：显示当前会话尚未落库的未完成内容
        // 内容作为列表尾部临时项渲染，不进入 messages 列表，
        // 因此不会干扰服务端消息索引 / 消息计数 / 分页逻辑
        streamHelper = new ChatStreamHelper(apiClient, currentSessionId,
                new ChatStreamHelper.Callback() {
            @Override
            public void onStreamingMessage(Message message) {
                applyStreamingMessage(message);
            }

            @Override
            public void onStreamCompleted(boolean persisted) {
                handleStreamCompleted(persisted);
            }

            @Override
            public void onStreamUnavailable(String reason) {
                // 服务端未启用流式 / 订阅数已满 / 密钥或会话无效：
                // 不再重连，后续完全依赖 3 秒轮询
                streamUnavailable = true;
                Log.d(TAG, "SSE unavailable, fallback to polling: " + reason);
            }
        });
        
        setupScrollListener();
        setupKeyboardListener();
        
        fabScrollBottom.setOnClickListener(v -> {
            userAtBottom = true;
            scrollToBottomSmooth();
            // [FIX] 用户回到底部后立即刷新，追回漏掉的新消息
            refreshMessages();
        });
        
        fabScrollPrevUser.setOnClickListener(v -> jumpToPrevUserMessage());
        
        btnSend.setOnClickListener(v -> {
            if (buttonState == STATE_SENDING) {
                stopSession();
            } else if (buttonState == STATE_LISTENING) {
                voiceHelper.stopListening();
            } else {
                String content = etMessage.getText().toString().trim();
                // 纯图轮次（content 为空但有待发送图片）也要能发送：
                // 服务端 POST / 允许 content 为空 + images 非空
                if (content.isEmpty() && pendingImages.isEmpty()) {
                    voiceHelper.startVoiceInput(REQUEST_VOICE_INPUT, REQUEST_RECORD_AUDIO_PERMISSION);
                } else {
                    sendMessage();
                }
            }
        });
        
        etMessage.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            
            @Override
            public void afterTextChanged(android.text.Editable s) {
                updateButtonAppearance();
                handleSkillsAutocomplete(s.toString());
            }
        });
        
        tvSessionTitle.setText(currentSessionTitle != null ? currentSessionTitle : currentSessionId);
        updateSessionInfo(intentProvider, intentModel, intentCwd);
        
        // 初始化语音识别辅助
        voiceHelper = new ChatVoiceHelper(this, new ChatVoiceHelper.VoiceCallback() {
            @Override
            public EditText getEditText() { return etMessage; }
            @Override
            public ImageButton getSendButton() { return btnSend; }
            @Override
            public boolean isInProgress() { return isInProgress; }
            @Override
            public void onButtonStateChanged(int state) { buttonState = state; }
            @Override
            public void onUpdateButtonAppearance() { updateButtonAppearance(); }
        });
        // 语音输入走服务端识别（POST /asr），服务端不支持（404）时自动回退本地 Vosk / 系统识别
        voiceHelper.setApiClient(apiClient);
        // 每会话 ASR 引擎（asr_engine）：上传时按当前会话读取，没设置就不带 ?engine=
        voiceHelper.setSessionId(currentSessionId);
        voiceHelper.init();
        
        // 首屏加载超时兜底：只用来兜住"回调永远不来"的情况，因此阈值必须**大于**
        // 对应 HTTP 调用的 readTimeout（会话状态 30s / 消息分页 60s），否则慢但正常的
        // 请求会先弹出"加载超时"，再被随后的真实数据覆盖，两个提示自相矛盾。
        // 兜底必须先于 loadInitialPage() 装配好：并行首屏会在这一帧里就发出分页
        // 请求，进入分页阶段时要把阈值放大到 60s 以上，handler 还没建就会跳过。
        initialLoadTimeoutHandler = new Handler(Looper.getMainLooper());
        initialLoadTimeoutRunnable = () -> {
            if (!isInitialLoadComplete && !messages.isEmpty()) {
                boolean hasPlaceholder = getString(R.string.loading_messages).equals(messages.get(0).getContent())
                        && messages.get(0).getServerIndex() == -1
                        && !messages.get(0).isPending();
                if (hasPlaceholder) {
                    Log.e(TAG, "Initial load timeout! Clearing placeholder.");
                    messages.clear();
                    messageFingerprints.clear();
                    pendingMessages.clear();
                    messagesInPool.clear();
                    addSystemMessage(getString(R.string.load_timeout));
                    adapter.notifyDataSetChangedWithUpdate();
                    hideLoadMoreHint();
                    isInitialLoadComplete = true;
                    // 超时只是一次失败：网络恢复后要能被自动刷新重跑首屏，
                    // 否则页面会永久停在"加载超时"这条提示上
                    initialLoadRetryPending = true;
                }
            }
        };
        // 默认按会话状态阶段（30s）兜底；loadMessagesPage 进入分页阶段会放大到 60s+
        scheduleInitialLoadTimeout(INITIAL_SESSION_TIMEOUT_MS);
        
        messages.add(new Message(getString(R.string.loading_messages), false));
        adapter.notifyDataSetChangedWithUpdate();
        loadInitialPage();
        startAutoRefresh();
    }

    /**
     * 重排首屏加载超时兜底
     *
     * 首屏分两段请求：先 GET /sessions/:id 拿消息计数（readTimeout 30s），
     * 再 GET /messages 拉最后一页（readTimeout 60s）。两段各有各的阈值，
     * 且都必须大于对应的 readTimeout，所以阶段切换时要重排一次。
     */
    private void scheduleInitialLoadTimeout(long delayMs) {
        if (initialLoadTimeoutHandler == null || initialLoadTimeoutRunnable == null) return;
        initialLoadTimeoutHandler.removeCallbacks(initialLoadTimeoutRunnable);
        initialLoadTimeoutHandler.postDelayed(initialLoadTimeoutRunnable, delayMs);
    }
    
    /**
     * Skills 自动补全：
     * - 输入以 / 开头且不含空格时显示弹窗（如 "/"、"/cl"）
     * - 关键词取 / 之后的部分，实时过滤 name/description
     * - 其他情况隐藏弹窗
     */
    /**
     * 将各种 Unicode 斜杠变体统一规范化为半角 '/' (U+002F)：
     * - 全角斜杠 ／ (U+FF0F)：中文输入法全角标点模式
     * - 分数斜杠 ⁄ (U+2044)：部分输入法符号面板
     * - 除号斜杠 ∕ (U+2215)：部分输入法符号面板
     */
    private static String normalizeSlashVariants(String text) {
        if (text == null) return null;
        return text
            .replace('\uFF0F', '/')
            .replace('\u2044', '/')
            .replace('\u2215', '/');
    }

    private void handleSkillsAutocomplete(String text) {
        if (rvSkills == null || skillAdapter == null) return;
        
        // Fix: 输入法可能输出各种 Unicode 斜杠变体，统一规范化为半角 "/" 再匹配
        String normalized = normalizeSlashVariants(text);
        
        if (normalized != null && normalized.startsWith("/") && !normalized.contains(" ")) {
            String keyword = normalized.substring(1);
            ensureSkillsLoaded();
            skillAdapter.filter(keyword);
            updateSkillsStatus();
            rvSkills.setVisibility(View.VISIBLE);
        } else {
            hideSkillsPopup();
        }
    }
    
    /**
     * 隐藏 Skills 自动补全弹窗
     */
    private void hideSkillsPopup() {
        if (rvSkills != null && rvSkills.getVisibility() == View.VISIBLE) {
            rvSkills.setVisibility(View.GONE);
        }
    }
    
    /**
     * 根据加载状态更新弹窗状态行：
     * - 有匹配项 -> 清除状态，显示列表
     * - 数据未就绪 -> "正在加载 skills..."
     * - 加载失败 -> 错误信息（旧版服务端无 /skills 端点时提示升级）
     * - 服务端无 skills / 过滤无匹配 -> 相应提示
     */
    private void updateSkillsStatus() {
        if (skillAdapter == null) return;
        
        if (skillAdapter.hasMatch()) {
            skillAdapter.clearStatus();
            return;
        }
        
        // 无匹配项：根据数据状态显示提示
        if (!skillAdapter.hasSkills()) {
            if (isSkillsLoading) {
                skillAdapter.setStatus(getString(R.string.skills_loading));
            } else if (skillsLoadFailed) {
                skillAdapter.setStatus(getString(R.string.skills_load_failed, lastSkillsError));
            } else if (skillsLoaded) {
                skillAdapter.setStatus(getString(R.string.skills_empty));
            } else {
                // 尚未发起请求（理论上不会走到，ensureSkillsLoaded 已触发）
                skillAdapter.setStatus(getString(R.string.skills_loading));
            }
        } else {
            skillAdapter.setStatus(getString(R.string.skills_no_match));
        }
    }
    
    /**
     * 动态限制 Skills 弹窗高度：
     * - 条目少时自适应（wrap_content 效果）
     * - 条目多时限制在约 220dp，内部滚动
     * RecyclerView 原生不支持 android:maxHeight，需手动处理
     */
    private void capSkillsPopupHeight() {
        if (rvSkills == null) return;
        rvSkills.post(() -> {
            ViewGroup.LayoutParams lp = rvSkills.getLayoutParams();
            int count = (skillAdapter != null) ? skillAdapter.getItemCount() : 0;
            if (count == 0 || rvSkills.getChildCount() == 0) {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                rvSkills.setLayoutParams(lp);
                return;
            }
            float density = getResources().getDisplayMetrics().density;
            int maxPx = (int) (SKILLS_POPUP_MAX_HEIGHT_DP * density);
            int itemHeight = rvSkills.getChildAt(0).getHeight();
            // Fix: 弹窗刚 VISIBLE、尚未完成 layout 时 child 高度可能为 0，
            // 此时按 0 计算 desired 会把弹窗高度锁死为 0（不可见）。
            // 回退到 WRAP_CONTENT，等下一轮数据变化再精确收缩。
            if (itemHeight <= 0) {
                if (lp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                    rvSkills.setLayoutParams(lp);
                }
                return;
            }
            int desired = Math.min(count * itemHeight, maxPx);
            if (lp.height != desired) {
                lp.height = desired;
                rvSkills.setLayoutParams(lp);
            }
        });
    }
    
    /**
     * 懒加载 skills 列表（GET /skills）
     * 缓存有效期 5 分钟，过期后自动刷新
     */
    private void ensureSkillsLoaded() {
        if (skillsLoaded && !skillsLoadFailed
                && System.currentTimeMillis() - lastSkillsLoadTime < SKILLS_CACHE_TTL_MS) {
            return;
        }
        if (isSkillsLoading || apiClient == null) return;
        
        isSkillsLoading = true;
        skillsLoadFailed = false;
        Log.d(TAG, "Loading skills from server...");
        if (skillAdapter != null && !skillAdapter.hasSkills()) {
            skillAdapter.setStatus(getString(R.string.skills_loading));
        }
        apiClient.getSkills(new ApiClient.SkillsCallback() {
            @Override
            public void onSuccess(List<Skill> skills) {
                runOnUiThread(() -> {
                    isSkillsLoading = false;
                    skillsLoaded = true;
                    skillsLoadFailed = false;
                    lastSkillsLoadTime = System.currentTimeMillis();
                    if (skillAdapter != null) {
                        skillAdapter.setSkills(skills);
                        Log.d(TAG, "Loaded " + skills.size() + " skills");
                        updateSkillsStatus();
                    }
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    isSkillsLoading = false;
                    skillsLoadFailed = true;
                    lastSkillsError = error != null ? error : "unknown";
                    Log.d(TAG, "Skills load failed: " + error);
                    updateSkillsStatus();
                    // 只提示一次，避免每次输入 / 都弹 Toast
                    if (!skillsErrorToasted) {
                        skillsErrorToasted = true;
                        Toast.makeText(ChatActivity.this,
                                getString(R.string.skills_load_failed, lastSkillsError),
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }
    
    /**
     * 从 ChatMessage 创建 Message 对象
     */
    private Message createMessageFromChatMessage(ChatMessage msg, int serverIndex) {
        Message message;
        
        if (msg.hasNotice()) {
            message = Message.createNotice(msg.notice, msg.created);
        } else if (msg.error != null && !msg.error.isEmpty()) {
            message = new Message(msg.error, msg.created);
        } else {
            message = new Message(msg.content, msg.role, msg.created);
            message.setUsage(msg.usage);
            // thinking 模型的思考过程（reasoning_content），与正文分开显示
            message.setReasoningContent(msg.reasoningContent);
            // 图片引用（服务端返回 {path, media_type}，纯图消息 content 为空）
            if (msg.hasImages()) {
                message.setImages(msg.images);
            }

            if (msg.toolCalls != null && !msg.toolCalls.isEmpty()) {
                message.setToolCalls(msg.toolCalls);
                Log.d(TAG, "createMessageFromChatMessage: set toolCalls=" + msg.toolCalls.size() + " for role=" + msg.role);
            }
            
            if (msg.toolCallState != null) {
                message.setToolName(msg.toolCallState.name);
                message.setToolError(msg.toolCallState.error);
            }
            
            if (msg.toolCallId != null && !msg.toolCallId.isEmpty()) {
                message.setToolCallId(msg.toolCallId);
            }
        }
        
        if (serverIndex > 0) {
            message.setServerIndex(serverIndex);
        }
        
        return message;
    }
    
    private Message createMessageFromChatMessage(ChatMessage msg) {
        return createMessageFromChatMessage(msg, -1);
    }
    
    private String getMessageFingerprint(ChatMessage msg) {
        // on_complete 标记：按 rawIndex 区分（同秒完成的多次请求共享 created）
        if (msg.isOnComplete()) {
            return msg.created + ":on_complete::" + msg.rawIndex;
        }
        String toolCallId = "";
        if (msg.toolCalls != null && !msg.toolCalls.isEmpty()) {
            toolCallId = msg.toolCalls.get(0).id != null ? msg.toolCalls.get(0).id : "";
        }
        String content = "";
        if (msg.hasNotice()) {
            content = "notice:" + msg.notice;
        } else if (msg.error != null && !msg.error.isEmpty()) {
            content = "error:" + msg.error;
        } else if (msg.content != null) {
            content = msg.content;
        }
        // 图片引用参与指纹：纯图消息 content 为空，若不计入 images，
        // 同一秒内的两条带图消息会被判成重复而丢掉一条
        String imagesPart = msg.hasImages() ? ImageRef.joinPaths(msg.images) : "";
        return msg.created + ":" + (msg.role != null ? msg.role : "") + ":"
            + toolCallId + ":" + content + ":" + imagesPart;
    }

    private void setupScrollListener() {
        rvMessages.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView recyclerView, int dx, int dy) {
                LinearLayoutManager lm = (LinearLayoutManager) recyclerView.getLayoutManager();
                if (lm == null) return;
                
                int firstVisible = lm.findFirstVisibleItemPosition();
                int total = adapter.getItemCount();
                
                // 按像素判定是否停在底部：最后一条消息高于屏幕时，
                // “最后一项可见”并不代表用户停在末尾（可能正停在消息开头看历史），
                // 用索引判定会误开启自动跟随，把用户反复拽回底部
                boolean isAtBottom = isAtBottomByPixels();

                applyScrollFabVisibility(isAtBottom);
                
                int scrollState = recyclerView.getScrollState();
                boolean userDriven = (scrollState == RecyclerView.SCROLL_STATE_DRAGGING
                        || scrollState == RecyclerView.SCROLL_STATE_SETTLING);
                
                if (userDriven && !isRestoringPosition) {
                    userAtBottom = isAtBottom;
                }
                
                if (firstVisible >= 0 && !isRestoringPosition && userDriven) {
                    String key = adapter.getStableKeyAt(firstVisible);
                    if (key != null) {
                        anchorStableKey = key;
                        View firstChild = lm.findViewByPosition(firstVisible);
                        if (firstChild != null) {
                            offsetToRestore = firstChild.getTop();
                        }
                    }
                }

                boolean isAtTop = (firstVisible == 0 && total > 0);
                if (!isLoadingOlder) {
                    if (isAtTop && canLoadMore()) {
                        showLoadMoreHint(getString(R.string.load_more));
                    } else {
                        hideLoadMoreHint();
                    }
                }
            }
            
            @Override
            public void onScrollStateChanged(RecyclerView recyclerView, int newState) {
                super.onScrollStateChanged(recyclerView, newState);
                
                isUserScrolling = (newState == RecyclerView.SCROLL_STATE_DRAGGING
                        || newState == RecyclerView.SCROLL_STATE_SETTLING);
                
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    LinearLayoutManager lm = (LinearLayoutManager) recyclerView.getLayoutManager();
                    if (lm == null) return;
                    
                    int firstVisible = lm.findFirstVisibleItemPosition();
                    int total = adapter.getItemCount();
                    boolean isAtTop = (firstVisible == 0 && total > 0);
                    
                    if (isAtTop && canLoadMore() && !isLoadingOlder) {
                        long now = System.currentTimeMillis();
                        if (now - lastLoadTriggerTime >= MIN_LOAD_INTERVAL_MS) {
                            lastLoadTriggerTime = now;
                            triggerLoadOlder();
                        }
                    }
                    
                    // [FIX] 用户滚回底部后立即刷新，追回漏掉的新消息
                    if (userAtBottom) {
                        refreshMessages();
                    }
                }
            }
        });
    }
    
    private void setupKeyboardListener() {
        View rootView = findViewById(android.R.id.content);
        
        rvMessages.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                int currentHeight = rvMessages.getHeight();
                
                if (lastRecyclerViewHeight > 0 && currentHeight != lastRecyclerViewHeight) {
                    int heightDelta = currentHeight - lastRecyclerViewHeight;
                    long now = System.currentTimeMillis();
                    
                    accumulatedHeightDelta += heightDelta;
                    
                    if (now - lastKeyboardScrollTime >= MIN_KEYBOARD_SCROLL_INTERVAL_MS) {
                        if (accumulatedHeightDelta < 0) {
                            rvMessages.scrollBy(0, -accumulatedHeightDelta);
                            Log.d(TAG, "Keyboard show scroll: accumulatedDelta=" + accumulatedHeightDelta);
                        }
                        
                        accumulatedHeightDelta = 0;
                        lastKeyboardScrollTime = now;
                    }
                    
                    lastRecyclerViewHeight = currentHeight;
                } else if (lastRecyclerViewHeight < 0) {
                    lastRecyclerViewHeight = currentHeight;
                }
            }
        });
        
        ViewCompat.setOnApplyWindowInsetsListener(rootView, (v, insets) -> {
            Insets imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime());
            int keyboardHeight = imeInsets.bottom;
            
            boolean keyboardNowVisible = keyboardHeight > 100;
            
            if (keyboardNowVisible != isKeyboardVisible) {
                isKeyboardVisible = keyboardNowVisible;
                lastKeyboardHeight = keyboardHeight;
                
                if (keyboardNowVisible) {
                    scheduleKeyboardScroll();
                }
            } else if (keyboardNowVisible && keyboardHeight != lastKeyboardHeight) {
                lastKeyboardHeight = keyboardHeight;
                scheduleKeyboardScroll();
            }
            
            return insets;
        });
        
        etMessage.setOnFocusChangeListener((view, hasFocus) -> {
            if (hasFocus && isKeyboardVisible) {
                scheduleKeyboardScroll();
            }
        });
    }
    
    private void scheduleKeyboardScroll() {
        if (keyboardScrollRunnable != null) {
            keyboardHandler.removeCallbacks(keyboardScrollRunnable);
        }
        
        keyboardScrollRunnable = () -> {
            if (userAtBottom) {
                scrollToBottomSmooth();
            }
        };
        
        keyboardHandler.postDelayed(keyboardScrollRunnable, 150);
    }
    
    private void showLoadMoreHint(String text) {
        if (tvLoadMore != null) {
            tvLoadMore.setVisibility(View.VISIBLE);
            tvLoadMore.setText(text);
            if (text.contains(getString(R.string.loading)) || text.contains(getString(R.string.loading).substring(0, 2))) {
                tvLoadMore.setBackgroundColor(Color.parseColor("#FFBB33"));
            } else {
                tvLoadMore.setBackgroundColor(Color.parseColor("#2196F3"));
            }
        }
    }
    
    private void hideLoadMoreHint() {
        if (tvLoadMore != null) {
            tvLoadMore.setVisibility(View.GONE);
        }
    }
    
    private void restoreDraft() {
        if (sessionManager == null || currentSessionId == null || etMessage == null) return;
        
        String draft = sessionManager.getDraft(currentSessionId);
        if (draft != null && !draft.isEmpty()) {
            etMessage.setText(draft);
            etMessage.setSelection(draft.length());
        }
    }
    
    private void saveDraft() {
        if (sessionManager == null || currentSessionId == null || etMessage == null) return;
        
        String content = etMessage.getText().toString().trim();
        if (content.isEmpty()) {
            sessionManager.clearDraft(currentSessionId);
        } else {
            sessionManager.saveDraft(currentSessionId, content);
        }
    }
    
    @Override
    protected void onResume() {
        super.onResume();
        isAutoRefreshEnabled = true;
        startAutoRefresh();
        // 页面可见时重新建立 SSE 订阅（onPause 会释放服务端订阅名额）
        startStreamSubscription();
    }
    
    @Override
    protected void onPause() {
        super.onPause();
        isAutoRefreshEnabled = false;
        stopAutoRefresh();
        stopStreamSubscription();
        // 页面不可见时不该继续占着麦克风，也不该让在途的服务端识别结果回来改写输入框
        if (voiceHelper != null) {
            voiceHelper.cancelRemoteListening();
        }
        saveDraft();
    }
    
    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.chat_menu, menu);
        chatMenu = menu;
        updateMenuVisibility(menu);
        return true;
    }
    
    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == android.R.id.home) {
            // 搜索模式下导航图标是“取消搜索”的 ✕
            if (searchBar != null && searchBar.getVisibility() == View.VISIBLE) {
                exitSearchMode();
                return true;
            }
            finish();
            return true;
        }

        if (id == R.id.action_retry) {
            retrySession();
            return true;
        } else if (id == R.id.action_refresh) {
            reloadMessages();
            return true;
        } else if (id == R.id.action_search) {
            enterSearchMode();
            return true;
        } else if (id == R.id.action_upload_image) {
            uploadHelper.pickImage(REQUEST_PICK_IMAGE);
            return true;
        } else if (id == R.id.action_clear_session) {
            clearSession();
            return true;
        } else if (id == R.id.action_delete_session) {
            deleteSession();
            return true;
        } else if (id == R.id.action_preview) {
            openPreviewUrl();
            return true;
        } else if (id == R.id.action_settings) {
            openSessionSettings();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /**
     * 头层触摸分发：详情块展开时，点标题行以外的地方（详情块本身、消息列表、
     * 输入框、发送按钮……）立刻收起
     *
     * 收起只是改可见性，不影响本次触摸的下发，所以点击输入框会同时完成
     * "收起顶栏 + 聚焦输入框"，不需要用户先点一次标题再点输入框。
     * 展开入口只有一个：标题行本身（见 llSessionSummaryRow 的点击监听）。
     */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (sessionInfoExpanded && ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            View titleRow = llSessionSummaryRow != null ? llSessionSummaryRow : sessionInfoContainer;
            if (titleRow != null && !isPointInsideView(titleRow, ev)) {
                setSessionInfoExpanded(false);
            }
        }
        return super.dispatchTouchEvent(ev);
    }
    
    /**
     * 触摸点是否落在某个 View 的当前屏幕矩形内
     *
     * 用 getRawX/getRawY 与 getLocationOnScreen 比较，避免坐标空间不一致
     * （MotionEvent 的 getX/getY 是相对当前 View 的，不是窗口坐标）。
     */
    private boolean isPointInsideView(View view, MotionEvent ev) {
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        float x = ev.getRawX();
        float y = ev.getRawY();
        return x >= location[0] && x < location[0] + view.getWidth()
                && y >= location[1] && y < location[1] + view.getHeight();
    }
    
    private void updateSessionInfo(String intentProvider, String intentModel, String intentCwd) {
        // 先取本地会话的累计用量（服务器数据到达后由刷新逻辑覆盖）
        Session localSession = sessionManager.getSession(currentSessionId);
        if (localSession != null) {
            usageTotalTokens = localSession.getUsageTotalTokens();
            usagePromptTokens = localSession.getUsagePromptTokens();
            usageCachedTokens = localSession.getUsageCachedTokens();
            // 思考强度同样先取本地缓存，服务器详情回来后再覆盖
            currentReasoningEffort = localSession.getReasoningEffort();
        }
        
        if (intentProvider != null && !intentProvider.isEmpty() && 
            intentModel != null && !intentModel.isEmpty()) {
            currentProvider = intentProvider;
            currentModel = intentModel;
            updateSessionMetaDisplay();
            // 路径行直接显示裸路径：这一行本身已无歧义，前缀只会吃掉开头的目录名
            tvSessionPath.setText(intentCwd != null ? intentCwd : "");
            return;
        }
        
        if (localSession != null) {
            currentProvider = localSession.getProvider();
            currentModel = localSession.getModel();
            updateSessionMetaDisplay();
            tvSessionPath.setText(localSession.getCwd() != null ? localSession.getCwd() : "");
        }
    }
    
    /**
     * 刷新工具栏会话信息
     *
     * 收起态（默认）两行：标题 + 「model · 思考强度」摘要行（`tv_session_summary_meta`）
     * 展开态（点标题行任意位置）：摘要行隐藏，追加详情块：
     *   provider · model → cwd 路径（裸路径，不带前缀）→ 用量摘要（tokens ⚡ 82%）
     *
     * 标题是顶栏最重要的信息，任何状态下都常显；provider / 路径 / 用量
     * 都属于"展开才需要看"的部分，因此收进详情块。model 与思考强度两项
     * 收起态也常显（最常看的两个值），展开后详情块第 2 行已经负载 model，
     * 所以摘要行在展开态隐藏，避免同一个值出现两遍。每行只放一类信息，
     * 互不争抢宽度。
     *
     * 数据全部来自当前会话的真实累计统计，本方法只负责呈现，不做任何计算。
     * 缺失数据时逐项隐藏：总量为 0（新会话）隐藏整个用量容器；缓存命中率为 0
     * 时把 ⚡ 项置为 invisible（占位不显示），这样 Token 数字不会因为 ⚡ 项
     * 出现/消失而左右跳动。
     */
    private void updateSessionMetaDisplay() {
        // provider 显示服务端声明的展示名（display_name），未声明时回退到模块名。
        // currentProvider 本身仍是模块名 —— 它会被传给会话设置页与所有接口调用。
        String provider = currentProvider != null ? currentProvider : "";
        String providerLabel = settingsManager != null
                ? settingsManager.getProviderDisplayName(accountId, provider)
                : provider;
        String model = currentModel != null ? currentModel : "";
        if (tvSessionProvider != null) {
            tvSessionProvider.setText(providerLabel);
        }
        // 摘要行只承载 model 一段，不再拼 provider 与分隔符
        if (tvSessionInfo != null) {
            tvSessionInfo.setText(model);
        }
        // 收起态附加行：model · 思考强度
        // model 为空（新会话 / 服务端还没选模型）时整行隐藏 —— 只挂着一个"默认"
        // 毫无信息量；有 model 时思考强度一定有一项（空值本身就是"默认"）。
        if (tvSessionSummaryMeta != null) {
            if (model.isEmpty()) {
                tvSessionSummaryMeta.setText("");
                tvSessionSummaryMeta.setVisibility(View.GONE);
            } else {
                tvSessionSummaryMeta.setText(
                        model + " · " + formatReasoningEffortLabel(currentReasoningEffort));
                tvSessionSummaryMeta.setVisibility(
                        sessionInfoExpanded ? View.GONE : View.VISIBLE);
            }
        }
        
        if (llSessionUsage == null || tvSessionUsageTokens == null || tvSessionCacheHit == null) {
            return;
        }
        
        if (usageTotalTokens <= 0) {
            llSessionUsage.setVisibility(View.GONE);
            return;
        }
        llSessionUsage.setVisibility(View.VISIBLE);
        tvSessionUsageTokens.setText(Session.formatTokens(usageTotalTokens));
        
        int cachePct = currentCacheHitPercent();
        if (cachePct > 0) {
            tvSessionCacheHit.setText("⚡ " + cachePct + "%");
            tvSessionCacheHit.setContentDescription(
                    getString(R.string.token_usage_cache_hit_rate, cachePct + "%"));
            tvSessionCacheHit.setVisibility(View.VISIBLE);
        } else {
            tvSessionCacheHit.setText("");
            tvSessionCacheHit.setContentDescription("");
            tvSessionCacheHit.setVisibility(View.INVISIBLE);
        }
    }
    
    /**
     * 思考强度（reasoning_effort）的界面文案
     *
     * 空串（含未知取值）= "默认"（清除该会话的设置，回落 provider 自身默认深度）。
     * 文案与 SessionSettingsActivity 的下拉框一致，两边共用
     * R.string.reasoning_effort_* 这一组字符串。
     */
    private String formatReasoningEffortLabel(String effort) {
        String normalized = effort != null ? effort.trim().toLowerCase() : "";
        switch (normalized) {
            case "low":
                return getString(R.string.reasoning_effort_low);
            case "medium":
                return getString(R.string.reasoning_effort_medium);
            case "high":
                return getString(R.string.reasoning_effort_high);
            default:
                return getString(R.string.reasoning_effort_default);
        }
    }
    
    /**
     * 切换会话信息详情块的展开 / 收起
     *
     * 只改可见性，不动任何数据：详情块里的 provider · model / 路径 / 用量摘要
     * 一直持有最新值，展开时无需重新拉取，也不会有布局跳动以外的副作用。
     */
    private void toggleSessionInfoExpanded() {
        setSessionInfoExpanded(!sessionInfoExpanded);
    }
    
    /**
     * 设置会话信息详情块的展开状态
     *
     * 展开入口只有标题行（点标题行的任意位置）；
     * 收起入口有两个：再点一次标题行，或点标题行以外的地方（消息列表、
     * 输入框……，见 dispatchTouchEvent）。
     */
    private void setSessionInfoExpanded(boolean expanded) {
        if (sessionInfoExpanded == expanded) return;
        sessionInfoExpanded = expanded;
        applySessionInfoExpanded();
    }
    
    /**
     * 应用当前的展开状态到顶栏（详情块可见性 + 标题字号）
     *
     * 收起态只留标题行，展开态追加详情块。标题行没有任何箭头 / 指示符号，
     * 展开或收起只体现在详情块本身以及标题字号：
     *  - 收起态（默认）标题字体与其它页面的 Toolbar 标题一致
     *    （直接套用主题里给 Toolbar 的 titleTextAppearance）
     *  - 展开态保持本页原有的 16sp 粗体
     */
    private void applySessionInfoExpanded() {
        if (llSessionDetail != null) {
            llSessionDetail.setVisibility(sessionInfoExpanded ? View.VISIBLE : View.GONE);
        }
        // 收起态附加行（model · 思考强度）只在收起态显示：
        // 展开后详情块第 2 行已经负载 model，两处同时显示同一个值就是重复。
        if (tvSessionSummaryMeta != null) {
            boolean hasContent = tvSessionSummaryMeta.getText() != null
                    && tvSessionSummaryMeta.getText().length() > 0;
            tvSessionSummaryMeta.setVisibility(
                    (!sessionInfoExpanded && hasContent) ? View.VISIBLE : View.GONE);
        }
        applySessionTitleAppearance();
    }
    
    /**
     * 按展开状态切换标题字号 / 字重
     *
     * 收起态的字体不写死在布局里，而是运行时从主题的 toolbarStyle 取
     * titleTextAppearance —— 这样和其它 13 个页面的 Toolbar 标题永远是同一套，
     * 主题换了标题字号这里跟着换。布局里的 22sp 只是解析不到 appearance 时的兜底。
     */
    private void applySessionTitleAppearance() {
        if (tvSessionTitle == null) return;
        if (sessionInfoExpanded) {
            tvSessionTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
            tvSessionTitle.setTypeface(null, Typeface.BOLD);
        } else {
            int appearance = resolveToolbarTitleTextAppearance();
            if (appearance != 0) {
                tvSessionTitle.setTextAppearance(appearance);
            } else {
                tvSessionTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
                tvSessionTitle.setTypeface(null, Typeface.NORMAL);
            }
        }
        tvSessionTitle.setTextColor(Color.WHITE);
    }
    
    /**
     * 主题里 Toolbar 标题的 TextAppearance 资源 id（解析不到时返回 0）
     *
     * 走的是主题属性 toolbarStyle → 该样式里的 titleTextAppearance，
     * 与 Toolbar 自己创建标题 TextView 时用的是同一个来源。
     */
    private int resolveToolbarTitleTextAppearance() {
        TypedValue styleValue = new TypedValue();
        if (!getTheme().resolveAttribute(androidx.appcompat.R.attr.toolbarStyle, styleValue, true)
                || styleValue.resourceId == 0) {
            return 0;
        }
        TypedArray a = obtainStyledAttributes(
                styleValue.resourceId, new int[]{androidx.appcompat.R.attr.titleTextAppearance});
        try {
            return a.getResourceId(0, 0);
        } finally {
            a.recycle();
        }
    }
    
    /**
     * 当前会话缓存命中率（0~100 整数，无数据时为 0）
     *
     * 优先取 Session.getUsageCacheHitPercent() —— 会话统计的唯一权威实现；
     * 工具栏持有的用量字段先于本地会话缓存刷新时（刚收到 GET /sessions/{id}
     * 响应的短暂窗口），退回同一套静态实现 Session.cacheHitPercent(...)，
     * 两者公式完全一致，不引入第二套统计逻辑。
     */
    private int currentCacheHitPercent() {
        Session session = sessionManager != null ? sessionManager.getSession(currentSessionId) : null;
        if (session != null && session.getUsageTotalTokens() > 0) {
            return session.getUsageCacheHitPercent();
        }
        return Session.cacheHitPercent(usagePromptTokens, usageCachedTokens);
    }
    
    /**
     * 刷新 provider 展示名缓存（GET /providers）
     *
     * 展示名只影响渲染层：缓存未过期时不发请求；拉回后按账号写入
     * SettingsManager（10 分钟 TTL），并重绘工具栏里显示 provider 的那一行
     * （展开态详情块内的 provider 行）。
     * 失败时静默保留旧缓存 —— 渲染层查不到展示名就回落模块名，不阻断任何功能。
     */
    private void refreshProviderDisplayNames() {
        if (apiClient == null || settingsManager == null) {
            return;
        }
        if (!settingsManager.isProviderDisplayNamesStale(accountId)) {
            return;
        }
        apiClient.getProviders(new ApiClient.ProvidersCallback() {
            @Override
            public void onSuccess(List<Provider> providers) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    settingsManager.saveProviderDisplayNames(accountId,
                            Provider.toDisplayNameMap(providers));
                    updateSessionMetaDisplay();
                });
            }

            @Override
            public void onError(String error) {
                Log.d(TAG, "provider display names unavailable: " + error);
            }
        });
    }

    private void updateSessionInfoDisplay() {
        if (currentProvider != null && currentModel != null) {
            updateSessionMetaDisplay();
        } else {
            Session session = sessionManager.getSession(currentSessionId);
            if (session != null) {
                currentProvider = session.getProvider();
                currentModel = session.getModel();
                currentReasoningEffort = session.getReasoningEffort();
                usageTotalTokens = session.getUsageTotalTokens();
                usagePromptTokens = session.getUsagePromptTokens();
                usageCachedTokens = session.getUsageCachedTokens();
                updateSessionMetaDisplay();
                tvSessionPath.setText(session.getCwd() != null ? session.getCwd() : "");
            }
        }
    }
    
    /**
     * 应用会话设置页返回的结果
     * @param effort 思考强度（low/medium/high，空串表示 provider 默认），null 表示本次未修改
     * @param asrEngine 每会话 ASR 引擎（空串表示跟随服务端默认），null 表示本次未修改
     */
    private void updateSessionInfoFromResult(String provider, String model, String cwd, String title,
                                            String effort, String asrEngine) {
        if (provider != null && !provider.isEmpty()) {
            currentProvider = provider;
        }
        if (model != null && !model.isEmpty()) {
            currentModel = model;
        }
        if (title != null && !title.isEmpty()) {
            currentSessionTitle = title;
            tvSessionTitle.setText(title);
        }
        // 思考强度：空串是合法取值（表示回落 provider 默认），仅 null 视为未修改
        if (effort != null) {
            currentReasoningEffort = effort;
        }

        if (currentProvider != null && currentModel != null) {
            updateSessionMetaDisplay();
        }
        if (cwd != null) {
            tvSessionPath.setText(cwd);
        }
        
        Session session = sessionManager.getSession(currentSessionId);
        if (session != null) {
            if (provider != null && !provider.isEmpty()) {
                session.setProvider(provider);
            }
            if (model != null && !model.isEmpty()) {
                session.setModel(model);
            }
            if (cwd != null) {
                session.setCwd(cwd);
            }
            if (title != null && !title.isEmpty()) {
                session.setTitle(title);
            }
            // 思考强度：空串是合法取值（表示回落 provider 默认），仅 null 视为未修改
            if (effort != null) {
                session.setReasoningEffort(effort);
            }
            // 每会话 ASR 引擎：空串是合法取值（跟随服务端默认），仅 null 视为未修改
            if (asrEngine != null) {
                session.setAsrEngine(asrEngine);
            }
            sessionManager.updateSession(session);
        }
    }
    
    /**
     * 将 on_complete 标记携带的 usage 归属到它对应的 assistant 消息。
     *
     * 服务端在每次 LLM 请求完成后追加 {on_complete=true, usage=...} 标记，
     * 紧跟在该次请求产出的 assistant 消息之后，因此按"服务端索引恰好小 1"
     * 的邻接规则定位目标消息。
     *
     * 原地修改无法触发 MessageAdapter 的 DiffUtil 内容变化检测，
     * 必须替换为携带 usage 的新对象（Message.copyWithUsage）。
     *
     * @param usage             标记携带的该次请求用量
     * @param markerServerIndex 标记的服务端 1-based 索引
     * @return true 如果 usage 成功归属到一条 assistant 消息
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
                // 已有 usage（同批已归属或消息自带），无需替换
                return false;
            }
        }
        return false;
    }
    
    /**
     * 应用 SSE 推送的未完成内容
     *
     * 内容作为列表尾部临时项渲染（MessageAdapter#setStreamingMessage），
     * 不进入 messages 列表，因此服务端索引、消息计数与分页逻辑均不受影响。
     * 用户停在底部时自动跟随滚动；贴底采用幂等的“增量补偿”
     * （见 {@link #pinBottomNow(boolean)}），因此不需要按时间节流。
     *
     * @param message 最新未完成内容快照；null 表示清空
     */
    private void applyStreamingMessage(Message message) {
        if (adapter == null) return;

        streamingActive = message != null;
        adapter.setStreamingMessage(message);
        adapter.notifyDataSetChangedWithUpdate();

        // 流式跟随必须用“增量补偿”，不能整项重新锚定：
        // scrollToPositionWithOffset(lastPos, offset) 会把最后一项的顶部钉死在
        // 固定偏移上，内容继续长高时视口留在原处、反复露出已经看过的文字，
        // 这正是滚动位置“回跳”的主因。这里只补“最后一项超出视口底部的高度”，
        // 每增长多少就滚动多少，视口始终贴着最新内容。
        if (message != null && userAtBottom && !isUserScrolling) {
            scheduleBottomPin(STREAM_BOTTOM_FOLLOW_MS);
        }
    }

    /**
     * SSE 本轮生成结束回调
     *
     * 尾部未完成内容已由 ChatStreamHelper 清空（done 帧附带完整文本，
     * 落库后由历史消息渲染，避免与正式消息重复显示）。
     * 这里只需刷新一次，尽快把已落库的正式消息拉到列表里：
     * - persisted=true：内容已写入会话历史
     * - persisted=false：被停止或连接失败，部分文本作废
     */
    private void handleStreamCompleted(boolean persisted) {
        Log.d(TAG, "SSE round completed, persisted=" + persisted);
        refreshMessages();
    }

    /**
     * 丢弃本地流式缓冲（历史已出现正式 assistant 消息 / 会话被停止或清空时调用）
     */
    private void clearStreamBuffer() {
        if (streamHelper != null) {
            streamHelper.clearBuffer();
        }
    }

    /**
     * 启动 SSE 订阅（页面可见时调用）
     * 服务端已明确关闭流式（503）或订阅确实不可用时不重连，继续依赖轮询
     */
    private void startStreamSubscription() {
        if (streamUnavailable || streamHelper == null) return;
        streamHelper.start();
    }

    /**
     * 停止 SSE 订阅（页面不可见 / 销毁时调用），释放服务端订阅名额
     */
    private void stopStreamSubscription() {
        if (streamHelper != null) {
            streamHelper.stop();
        }
        streamingActive = false;
        if (adapter != null && adapter.hasStreamingMessage()) {
            adapter.setStreamingMessage(null);
            adapter.notifyDataSetChangedWithUpdate();
        }
    }

    private void startAutoRefresh() {
        if (refreshHandler == null) {
            refreshHandler = new Handler(Looper.getMainLooper());
        }
        stopAutoRefresh();
        refreshRunnable = new Runnable() {
            @Override
            public void run() {
                if (!isAutoRefreshEnabled || isLoadingOlder || !isInitialLoadComplete) {
                    refreshHandler.postDelayed(this, REFRESH_INTERVAL_MS);
                    return;
                }
                if (isUserScrolling && !userAtBottom) {
                    Log.d(TAG, "skip refresh: user is scrolling (not at bottom)");
                    refreshHandler.postDelayed(this, REFRESH_INTERVAL_MS);
                    return;
                }
                refreshMessages();
                refreshHandler.postDelayed(this, REFRESH_INTERVAL_MS);
            }
        };
        refreshHandler.postDelayed(refreshRunnable, REFRESH_INTERVAL_MS);
    }
    
    private void stopAutoRefresh() {
        if (refreshHandler != null && refreshRunnable != null) {
            refreshHandler.removeCallbacks(refreshRunnable);
        }
    }
    
    private void refreshMessages() {
        if (apiClient == null || currentSessionId == null || isLoadingOlder) return;
        // 重试在途：本轮的 loadMessagesPage 会 messages.clear() 重建列表，
        // 此时再插一脚增量刷新会把它刚拉回来的消息清掉
        if (initialRetryInFlight) return;
        // 首屏没拿到数据（会话状态 404 / 网络错误 / 超时兜底兜住）时，这里接着按
        // 自动刷新的节奏重试首屏；否则页面会永久停在"加载失败"/"加载超时"，
        // 用户只能退出重进。
        if (initialLoadRetryPending) {
            retryInitialLoad();
            return;
        }
        if (!isInitialLoadComplete) return;
        refreshSessionStatusForIncrementalRefresh();
    }

    /**
     * 重试首屏加载（会话状态 -> 最新一页消息）
     *
     * 静默重试：不清屏、不插占位消息、不把 isInitialLoadComplete 撤回 false。
     * 自动刷新每 3 秒就会走一次这里，任何一次清屏 / 换文案都会让页面在
     * "加载失败" 与 "正在加载消息..." 之间来回闪；而 isInitialLoadComplete=false 更糟——
     * refreshRunnable 见 !isInitialLoadComplete 直接跳过，重试一次之后永远不再触发。
     * 结果由 loadMessagesPage 自己替换：成功就换成消息，失败则重设
     * initialLoadRetryPending 等下一轮。
     */
    private void retryInitialLoad() {
        // 自动刷新每 3 秒一轮，重试本身可能要等 30s/60s 才回来：
        // 没有这个在途标记，每一轮都会再堆一条请求，网络挂住时会越积越多
        if (initialRetryInFlight) return;
        initialLoadRetryPending = false;
        sessionStatusFailed = false;
        sessionStatusError = null;
        initialRetryInFlight = true;
        Log.d(TAG, "Retrying initial load after previous failure/timeout");
        // 重试期间 isInitialLoadComplete 已是 true，首屏那条 timeoutRunnable 的
        // 占位消息分支不会再生效（列表里已没有占位消息），所以重试要自带兜底，
        // 否则请求挂住时会永远停在"加载失败"且再也不重试
        if (initialLoadTimeoutHandler == null) {
            initialLoadTimeoutHandler = new Handler(Looper.getMainLooper());
        }
        if (initialRetryTimeoutRunnable == null) {
            initialRetryTimeoutRunnable = () -> {
                if (!initialRetryInFlight) return;
                Log.e(TAG, "Initial load retry timed out");
                initialRetryInFlight = false;
                // 交回给自动刷新：下一轮 refreshMessages 会再重试
                initialLoadRetryPending = true;
            };
        }
        initialLoadTimeoutHandler.removeCallbacks(initialRetryTimeoutRunnable);
        initialLoadTimeoutHandler.postDelayed(initialRetryTimeoutRunnable, INITIAL_RETRY_TIMEOUT_MS);
        refreshSessionStatus(() -> {
            if (initialRetryTimeoutRunnable != null) {
                initialLoadTimeoutHandler.removeCallbacks(initialRetryTimeoutRunnable);
            }
            initialRetryInFlight = false;
            loadMessagesPage();
        });
    }
    
    private void refreshSessionStatusForIncrementalRefresh() {
        apiClient.getSession(currentSessionId, accountId, new ApiClient.SessionCallback() {
            @Override
            public void onSuccess(Session session) {
                runOnUiThread(() -> {
                    boolean wasInProgress = isInProgress;
                    isInProgress = session.isInProgress();
                    
                    int serverCount = session.getMessageCount();
                    
                    // 更新会话标题/provider/model（处理 /title 等命令修改后的刷新）
                    String serverTitle = session.getTitle();
                    String serverProvider = session.getProvider();
                    String serverModel = session.getModel();
                    Session localSession = sessionManager.getSession(currentSessionId);
                    if (localSession != null) {
                        boolean sessionInfoUpdated = false;
                        if (serverTitle != null && !serverTitle.isEmpty()
                            && !serverTitle.equals(localSession.getTitle())) {
                            localSession.setTitle(serverTitle);
                            currentSessionTitle = serverTitle;
                            tvSessionTitle.setText(serverTitle);
                            sessionInfoUpdated = true;
                        }
                        if (serverProvider != null && !serverProvider.isEmpty()
                            && !serverProvider.equals(localSession.getProvider())) {
                            localSession.setProvider(serverProvider);
                            currentProvider = serverProvider;
                            sessionInfoUpdated = true;
                        }
                        if (serverModel != null && !serverModel.isEmpty()
                            && !serverModel.equals(localSession.getModel())) {
                            localSession.setModel(serverModel);
                            currentModel = serverModel;
                            sessionInfoUpdated = true;
                        }
                        // 思考强度可能被 /reasoning 之类的命令从别的客户端改掉
                        String serverEffort = session.getReasoningEffort();
                        if (serverEffort != null
                            && !serverEffort.equals(localSession.getReasoningEffort())) {
                            localSession.setReasoningEffort(serverEffort);
                            currentReasoningEffort = serverEffort;
                            sessionInfoUpdated = true;
                        }
                        // 同步累计 token 用量（工具栏徽标 + 本地缓存持久化）
                        if (session.getUsageTotalTokens() != localSession.getUsageTotalTokens()) {
                            localSession.setUsageTotalTokens(session.getUsageTotalTokens());
                            localSession.setUsagePromptTokens(session.getUsagePromptTokens());
                            localSession.setUsageCompletionTokens(session.getUsageCompletionTokens());
                            localSession.setUsageCachedTokens(session.getUsageCachedTokens());
                            usageTotalTokens = session.getUsageTotalTokens();
                            usagePromptTokens = session.getUsagePromptTokens();
                            usageCachedTokens = session.getUsageCachedTokens();
                            sessionInfoUpdated = true;
                        }
                        if (sessionInfoUpdated) {
                            sessionManager.updateSession(localSession);
                            if (currentProvider != null && currentModel != null) {
                                updateSessionMetaDisplay();
                            }
                        }
                    } else {
                        // 本地无缓存：仅更新工具栏
                        if (session.getUsageTotalTokens() != usageTotalTokens) {
                            usageTotalTokens = session.getUsageTotalTokens();
                            usagePromptTokens = session.getUsagePromptTokens();
                            usageCachedTokens = session.getUsageCachedTokens();
                            if (currentProvider != null && currentModel != null) {
                                updateSessionMetaDisplay();
                            }
                        }
                    }
                    
                    if (isInProgress) {
                        setButtonStateSending();
                    } else {
                        if (wasInProgress || messagesInPool.size() > 0) {
                            messagesInPool.clear();
                            setButtonStateNormal();
                            fetchNewMessagesAndRestorePosition();
                        } else {
                            setButtonStateNormal();
                        }
                    }
                    
                    if (serverCount > processedServerMessageCount) {
                        fetchNewMessagesAndRestorePosition();
                    } else if (serverCount < processedServerMessageCount) {
                        reloadMessages();
                    } else if (isInProgress) {
                        checkLastMessageUpdate();
                    }
                    
                    totalMessageCount = serverCount;
                });
            }
            
            @Override
            public void onError(String error) {
                Log.d(TAG, "Session status refresh failed: " + error);
            }
        });
    }
    
    private void fetchNewMessagesAndRestorePosition() {
        final int sinceIndex = processedServerMessageCount + 1;
        
        Log.d(TAG, "Fetching messages from server index: since=" + sinceIndex);
        
        apiClient.getNewMessages(currentSessionId, sinceIndex, new ApiClient.MessagesCallback() {
            @Override
            public void onSuccess(List<ChatMessage> chatMessages) {
                runOnUiThread(() -> {
                    if (chatMessages.isEmpty()) return;
                    
                    // 移除"正在加载消息..."占位消息（初始加载期间自动刷新可能触发此方法）
                    if (!messages.isEmpty() && messages.get(0).getServerIndex() == -1
                            && !messages.get(0).isPending()
                            && getString(R.string.loading_messages).equals(messages.get(0).getContent())) {
                        messages.remove(0);
                    }
                    
                    Log.d(TAG, "=== FETCH: received " + chatMessages.size() + " messages ===");
                    boolean addedNew = false;
                    for (int i = 0; i < chatMessages.size(); i++) {
                        ChatMessage msg = chatMessages.get(i);
                        int serverIndex = sinceIndex + msg.rawIndex;
                        
                        // on_complete 标记：不加入显示列表，将 usage 归属到前一条 assistant 消息
                        if (msg.isOnComplete()) {
                            if (attachRoundUsage(msg.usage, serverIndex)) {
                                addedNew = true;
                            }
                            messageFingerprints.add(getMessageFingerprint(msg));
                            continue;
                        }
                        
                        boolean hasToolCalls = msg.toolCalls != null && !msg.toolCalls.isEmpty();
                        boolean isTool = "tool".equals(msg.role);

                        StringBuilder tcInfo = new StringBuilder();
                        if (hasToolCalls) {
                            tcInfo.append("tool_calls[").append(msg.toolCalls.size()).append("]:");
                            for (ToolCall tc : msg.toolCalls) {
                                tcInfo.append(tc.function.name).append(",");
                            }
                        }
                        Log.d(TAG, "  MSG[" + i + "] svrIdx=" + serverIndex + ", role=" + msg.role + 
                              ", hasToolCalls=" + hasToolCalls + 
                              ", isTool=" + isTool + 
                              ", toolCallState=" + (msg.toolCallState != null ? msg.toolCallState.name : "null") +
                              ", toolCallId=" + (msg.toolCallId != null ? msg.toolCallId : "null") +
                              ", contentLen=" + (msg.content == null ? "null" : msg.content.length()) +
                              (tcInfo.length() > 0 ? ", " + tcInfo.toString() : ""));
                        
                        if (messageFingerprints.contains(getMessageFingerprint(msg))) {
                            Log.d(TAG, "  -> SKIP: already exists");
                            continue;
                        }

                        if (msg.error == null && "user".equals(msg.role)) {
                            int pendingIndex = findPendingMessageIndex(msg.content, msg.images);
                            if (pendingIndex >= 0) {
                                Log.d(TAG, "  -> REPLACE pending at " + pendingIndex);
                                messages.set(pendingIndex, createMessageFromChatMessage(msg, serverIndex));
                                pendingMessages.remove(buildPendingKey(msg.content, msg.images));
                                messagesInPool.remove(buildPendingKey(msg.content, msg.images));
                                messageFingerprints.add(getMessageFingerprint(msg));
                                continue;
                            }
                        }
                        
                        messages.add(createMessageFromChatMessage(msg, serverIndex));
                        String fingerprint = getMessageFingerprint(msg);
                        messageFingerprints.add(fingerprint);
                        Log.d(TAG, "  -> ADD: fingerprint=" + fingerprint);
                        addedNew = true;
                    }
                    
                    // 使用最后一条消息的 rawIndex 计算真实的已处理消息数
                    // 避免过滤掉空消息后计数偏小，导致下次重复拉取
                    if (!chatMessages.isEmpty()) {
                        processedServerMessageCount = sinceIndex + chatMessages.get(chatMessages.size() - 1).rawIndex;
                    }
                    
                    cleanupPendingMessages();
                    
                    // 官方消息已追加到历史（SSE done 之外的路径，如朴素轮询先到）：
                    // 清掉尾部未完成内容，否则同一份文本会同时出现在历史气泡与尾部项里
                    if (addedNew && streamingActive) {
                        clearStreamBuffer();
                    }
                    
                    final boolean wasAtBottom = userAtBottom;
                    
                    adapter.notifyDataSetChangedWithUpdate();
                    
                    if (addedNew) {
                        if (wasAtBottom) {
                            scrollToBottomSmooth();
                        } else {
                            restoreScrollPosition();
                        }
                    }
                });
            }
            
            @Override
            public void onError(String error) {
                Log.d(TAG, "Incremental fetch failed: " + error);
            }
        });
    }

    /**
     * 按内容 / 图片引用查找待确认的 user 气泡
     *
     * 纯图片消息（content 为空 + images 非空）必须按图片引用匹配：
     * 只比 content 的话两条纯图消息（都是空字符串）会命中同一条气泡。
     */
    private int findPendingMessageIndex(String content, List<ImageRef> images) {
        boolean hasImages = images != null && !images.isEmpty();
        if (content == null && !hasImages) return -1;

        for (int i = messages.size() - 1; i >= 0; i--) {
            Message msg = messages.get(i);
            if (!msg.isPending() || !msg.isUser()) continue;
            boolean contentEq = content != null && content.equals(msg.getContent());
            // 只比路径：服务端回传的 media_type 可能省略或归一化，比它会让匹配失败
            boolean imagesEq = ImageRef.pathsEqual(images, msg.getImages());
            if (contentEq && imagesEq) {
                return i;
            }
        }
        return -1;
    }
    
    private void cleanupPendingMessages() {
        long now = System.currentTimeMillis();
        List<String> toRemove = new ArrayList<>();
        
        for (Map.Entry<String, Long> entry : pendingMessages.entrySet()) {
            if (now - entry.getValue() > 30000) {
                toRemove.add(entry.getKey());
                for (int i = messages.size() - 1; i >= 0; i--) {
                    Message msg = messages.get(i);
                    if (msg.isPending() && entry.getKey().equals(
                            buildPendingKey(msg.getContent(), msg.getImages()))) {
                        messages.remove(i);
                        Log.d(TAG, "Removed timeout pending message");
                        break;
                    }
                }
            }
        }
        
        for (String key : toRemove) {
            pendingMessages.remove(key);
        }
    }
    
    private boolean canLoadMore() {
        return isInitialLoadComplete && currentSince > 1 && totalMessageCount > 0;
    }
    
    private void triggerLoadOlder() {
        if (isLoadingOlder || searchJumpLoading || !canLoadMore()) return;
        
        isLoadingOlder = true;
                        showLoadMoreHint(getString(R.string.loading_more_hint));
        stopAutoRefresh();
        
        saveScrollPosition();
        
        loadOlderMessages();
    }
    
    private void saveScrollPosition() {
        LinearLayoutManager lm = (LinearLayoutManager) rvMessages.getLayoutManager();
        if (lm == null) return;
        
        int firstVisiblePosition = lm.findFirstVisibleItemPosition();
        if (firstVisiblePosition >= 0) {
            String key = adapter.getStableKeyAt(firstVisiblePosition);
            if (key != null) {
                anchorStableKey = key;
            }
            View firstChild = lm.findViewByPosition(firstVisiblePosition);
            if (firstChild != null) {
                offsetToRestore = firstChild.getTop();
            }
            Log.d(TAG, "Saved position: anchorKey=" + anchorStableKey + ", offset=" + offsetToRestore);
        }
    }
    
    private void restoreScrollPosition() {
        if (anchorStableKey == null) return;
        
        LinearLayoutManager lm = (LinearLayoutManager) rvMessages.getLayoutManager();
        if (lm == null) return;
        
        final String savedAnchor = anchorStableKey;
        final int savedOffset = offsetToRestore;
        
        Log.d(TAG, "Restore position: anchorKey=" + savedAnchor + ", offset=" + savedOffset);
        
        isRestoringPosition = true;
        rvMessages.post(() -> {
            try {
                int pos = adapter.findVisiblePositionByKey(savedAnchor);
                if (pos >= 0 && pos < adapter.getItemCount()) {
                    lm.scrollToPositionWithOffset(pos, savedOffset);
                    Log.d(TAG, "Restored to position " + pos + " with offset " + savedOffset);
                } else {
                    Log.d(TAG, "Restore skipped: anchor not found in visible items");
                }
            } finally {
                rvMessages.post(() -> isRestoringPosition = false);
            }
        });
    }
    
    /**
     * 首屏加载：GET /sessions/:id 与最后一页消息**并行**发出
     *
     * 旧路径是「先 GET /sessions/:id（readTimeout 30s）拿到 message_count，
     * 回来之后才发 GET /messages（readTimeout 60s）」，两次往返严格串行 ——
     * 弱网下这两段直接叠加，进页面先空屏等两轮 RTT。
     *
     * 会话列表的 Session 本来就带 message_count（intent 进来时已经写进
     * totalMessageCount），所以先按它把最后一页拉起来，与详情请求并行；
     * 详情回来只做校验：数量一致（绝大多数情况）就什么都不用再发，
     * 不一致（切走期间消息又涨了）才按新数字重拉一页。
     * 本地没有 message_count（新会话 / 旧版服务端）时退回原来的串行路径。
     */
    private void loadInitialPage() {
        initialPageFailed = false;
        initialPageLoaded = false;
        initialPageUsedCount = -1;
        
        if (apiClient == null || currentSessionId == null) {
            loadMessagesPage();
            return;
        }
        
        if (totalMessageCount > 0) {
            // 先用本地缓存的数量起分页请求，不等详情
            initialPageUsedCount = totalMessageCount;
            loadMessagesPage();
        }
        
        refreshSessionStatus(() -> {
            if (initialPageUsedCount < 0) {
                // 本地没有 message_count：只能等详情，按它拉最后一页
                loadMessagesPage();
            } else if (totalMessageCount != initialPageUsedCount) {
                // 列表里的数量已过期（切走期间消息又涨了）：按新数字重拉一页。
                // 上一次的窗口由 messagesRequestSeq 拦掉，不会覆盖新窗口。
                loadMessagesPage();
            }
        });
    }
    
    private void loadMessagesPage() {
        if (apiClient == null || currentSessionId == null) {
            // 即使 apiClient 或 sessionId 为空，也要清除占位消息并标记加载完成
            messages.clear();
            messageFingerprints.clear();
            pendingMessages.clear();
            messagesInPool.clear();
            addSystemMessage(getString(R.string.init_failed));
            adapter.notifyDataSetChangedWithUpdate();
            hideLoadMoreHint();
            isInitialLoadComplete = true;
            return;
        }
        
        // GET /sessions/:id 失败 -> 「状态未知」，不是「会话是空的」。
        // 这一步不区分的话，一次网络错误会被显示成"暂无消息"，用户以为会话被清空了。
        if (sessionStatusFailed) {
            messages.clear();
            messageFingerprints.clear();
            pendingMessages.clear();
            messagesInPool.clear();
            addSystemMessage(getString(R.string.load_failed,
                    sessionStatusError == null ? "" : sessionStatusError));
            processedServerMessageCount = 0;
            currentSince = 0;
            adapter.notifyDataSetChangedWithUpdate();
            hideLoadMoreHint();
            isInitialLoadComplete = true;
            // 交给自动刷新重试首屏：网络恢复后不需要用户手动重进页面
            initialLoadRetryPending = true;
            return;
        }
        
        if (totalMessageCount <= 0) {
            messages.clear();
            messageFingerprints.clear();
            pendingMessages.clear();
            messagesInPool.clear();
            addSystemMessage(getString(R.string.no_messages));
            processedServerMessageCount = 0;
            currentSince = 0;
            adapter.notifyDataSetChangedWithUpdate();
            hideLoadMoreHint();
            isInitialLoadComplete = true;
            return;
        }
        
        // 进入消息分页阶段：这一段的 readTimeout 是 60s，超时兜底要跟着放大
        scheduleInitialLoadTimeout(INITIAL_PAGE_TIMEOUT_MS);
        
        final int since = Math.max(1, totalMessageCount - PAGE_SIZE + 1);
        currentSince = since;
        // 整份替换型请求的序号：首屏并行之后，同一会话可能同时有两份替换请求在途
        // （详情校验发现 message_count 变了会按新数字重拉一页）。只有最新的一份
        // 允许落地，否则迟到的旧窗口会把新窗口覆盖成少几条的版本。
        final int mySeq = ++messagesRequestSeq;
        // 新的一次分页尝试：上一次的失败标记归零（详情请求靠它决定要不要清"待重试"）
        initialPageFailed = false;
        apiClient.getNewMessages(currentSessionId, since, new ApiClient.MessagesCallback() {
            @Override
            public void onSuccess(List<ChatMessage> chatMessages) {
                runOnUiThread(() -> {
                    // 已被更新的替换请求抢了先：这份窗口已经过期，直接丢弃
                    if (mySeq != messagesRequestSeq) {
                        return;
                    }
                    // 分页成功：清掉上一次失败留下的"待重试"标记
                    // （本次若失败，会在下面的 catch / onError 里重新置位）
                    initialPageLoaded = true;
                    initialLoadRetryPending = false;
                    try {
                        messages.clear();
                        messageFingerprints.clear();
                        pendingMessages.clear();
                        messagesInPool.clear();
                        
                        if (chatMessages.isEmpty()) {
                            addSystemMessage(getString(R.string.no_messages));
                            processedServerMessageCount = 0;
                            currentSince = 0;
                            adapter.notifyDataSetChangedWithUpdate();
                            hideLoadMoreHint();
                            return;
                        }
                        
                        for (int i = 0; i < chatMessages.size(); i++) {
                            ChatMessage msg = chatMessages.get(i);
                            int serverIndex = since + msg.rawIndex;
                            // on_complete 标记：不显示，将 usage 归属到前一条 assistant 消息
                            if (msg.isOnComplete()) {
                                attachRoundUsage(msg.usage, serverIndex);
                                messageFingerprints.add(getMessageFingerprint(msg));
                                continue;
                            }
                            messages.add(createMessageFromChatMessage(msg, serverIndex));
                            messageFingerprints.add(getMessageFingerprint(msg));
                        }
                        
                        // 用最后一条的 rawIndex 推算真实游标（被过滤掉的消息也算进去）。
                        // 不能再写 totalMessageCount：它是详情接口回的值，并行首屏时
                        // 可能比这一页对应的数量更新，会让增量刷新从错误的位置开始。
                        processedServerMessageCount =
                                since + chatMessages.get(chatMessages.size() - 1).rawIndex;
                        sessionManager.updateFirstMessageIndex(currentSessionId, currentSince);
                        adapter.notifyDataSetChangedWithUpdate();
                        
                        hideLoadMoreHint();
                        
                        userAtBottom = true;
                        scrollToBottomSmooth();
                    } catch (Exception e) {
                        Log.e(TAG, "loadMessagesPage onSuccess error", e);
                        messages.clear();
                        addSystemMessage(getString(R.string.message_parse_failed, e.getMessage()));
                        adapter.notifyDataSetChangedWithUpdate();
                        hideLoadMoreHint();
                        // 首屏这次没成功：交给自动刷新重试，别把页面钉死在错误提示上
                        initialPageFailed = true;
                        initialLoadRetryPending = true;
                    } finally {
                        // 确保无论如何都标记初始加载完成
                        isInitialLoadComplete = true;
                    }
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    // 过期的失败请求：更新的那份已经（或正在）成功，不能在这里把
                    // 列表清成"加载失败"
                    if (mySeq != messagesRequestSeq) {
                        return;
                    }
                    try {
                        messages.clear();
                        messageFingerprints.clear();
                        pendingMessages.clear();
                        messagesInPool.clear();
                        addSystemMessage(getString(R.string.load_failed, error));
                        currentSince = 0;
                        adapter.notifyDataSetChangedWithUpdate();
                        hideLoadMoreHint();
                        // 同上：网络恢复后由自动刷新重跑首屏，不用用户退出重进
                        initialPageFailed = true;
                        initialLoadRetryPending = true;
                    } catch (Exception e) {
                        Log.e(TAG, "loadMessagesPage onError error", e);
                    } finally {
                        // 确保无论如何都标记初始加载完成
                        isInitialLoadComplete = true;
                    }
                });
            }
        });
    }
    
    private void loadOlderMessages() {
        if (!canLoadMore()) {
            isLoadingOlder = false;
            pendingPrevUserJump = false;
            prevUserJumpLoading = false;
            hideLoadMoreHint();
            Toast.makeText(this, getString(R.string.reached_first_message), Toast.LENGTH_SHORT).show();
            return;
        }
        
        final int newSince = Math.max(1, currentSince - PAGE_SIZE);
        
        apiClient.getNewMessages(currentSessionId, newSince, new ApiClient.MessagesCallback() {
            @Override
            public void onSuccess(List<ChatMessage> chatMessages) {
                runOnUiThread(() -> {
                    if (chatMessages.isEmpty()) {
                        currentSince = 1;
                        isLoadingOlder = false;
                        // 已无更早的页：无论是否在等“上一条用户消息”，都到此为止
                        pendingPrevUserJump = false;
                        prevUserJumpLoading = false;
                        hideLoadMoreHint();
                        Toast.makeText(ChatActivity.this, getString(R.string.reached_first_message), Toast.LENGTH_SHORT).show();
                        startAutoRefresh();
                        return;
                    }
                    
                    int newTotalCount = 0;
                    int newVisibleCount = 0;
                    
                    for (int i = chatMessages.size() - 1; i >= 0; i--) {
                        ChatMessage msg = chatMessages.get(i);
                        int serverIndex = newSince + msg.rawIndex;
                        // on_complete 标记：不显示，usage 归属到批次内前一条 assistant 消息
                        // （逆序处理时该消息在下一轮循环才被加入，故直接写入批内对象）
                        if (msg.isOnComplete()) {
                            if (i > 0 && msg.usage != null
                                    && "assistant".equals(chatMessages.get(i - 1).role)
                                    && chatMessages.get(i - 1).usage == null) {
                                chatMessages.get(i - 1).usage = msg.usage;
                            }
                            messageFingerprints.add(getMessageFingerprint(msg));
                            continue;
                        }
                        if (!messageFingerprints.contains(getMessageFingerprint(msg))) {
                            Message message = createMessageFromChatMessage(msg, serverIndex);
                            messages.add(0, message);
                            messageFingerprints.add(getMessageFingerprint(msg));
                            newTotalCount++;
                            
                            if (message.shouldDisplay()) {
                                newVisibleCount++;
                            }
                        }
                    }
                    
                    Log.d(TAG, "Loaded messages: total=" + newTotalCount + ", visible=" + newVisibleCount);
                    
                    if (newTotalCount == 0) {
                        currentSince = newSince;
                        isLoadingOlder = false;
                        if (pendingPrevUserJump) {
                            // 整页都已在列表里（新消息数为 0）：直接继续跳转流程，
                            // 由 jumpToPrevUserMessage 决定是否还要再补拉一页
                            resumePendingPrevUserJump();
                            return;
                        }
                        if (canLoadMore()) {
                            showLoadMoreHint(getString(R.string.continue_loading_hint));
                            rvMessages.postDelayed(() -> triggerLoadOlder(), 200);
                        } else {
                            hideLoadMoreHint();
                            Toast.makeText(ChatActivity.this, getString(R.string.reached_first_message), Toast.LENGTH_SHORT).show();
                            startAutoRefresh();
                        }
                        return;
                    }
                    
                    currentSince = newSince;
                    sessionManager.updateFirstMessageIndex(currentSessionId, newSince);
                    
                    adapter.notifyDataSetChangedWithUpdate();
                    
                    final String savedAnchor = anchorStableKey;
                    final int savedOffset = offsetToRestore;
                    final int loadedVisible = newVisibleCount;
                    
                    rvMessages.post(() -> {
                        LinearLayoutManager lm = (LinearLayoutManager) rvMessages.getLayoutManager();
                        if (lm != null) {
                            int newPosition = (savedAnchor != null)
                                    ? adapter.findVisiblePositionByKey(savedAnchor)
                                    : -1;
                            
                            Log.d(TAG, "Position restore: anchorKey=" + savedAnchor + 
                                  ", oldVisiblePos=" + newPosition + 
                                  ", newVisibleAdded=" + loadedVisible);
                            
                            if (newPosition >= 0 && newPosition < adapter.getItemCount()) {
                                lm.scrollToPositionWithOffset(newPosition, savedOffset);
                                Log.d(TAG, "Restored to visible position " + newPosition + " with offset " + savedOffset);
                            } else {
                                Log.d(TAG, "Anchor message not found in visibleMessages");
                            }
                        }
                        
                        isLoadingOlder = false;
                        
                        if (pendingPrevUserJump) {
                            // 这次补拉是为了“跳到上一条用户消息”：先把跳转流程走完
                            resumePendingPrevUserJump();
                            return;
                        }
                        
                        if (canLoadMore()) {
                            showLoadMoreHint(getString(R.string.loaded_visible_messages, loadedVisible));
                            rvMessages.postDelayed(() -> {
                                LinearLayoutManager lm2 = (LinearLayoutManager) rvMessages.getLayoutManager();
                                if (lm2 != null && lm2.findFirstVisibleItemPosition() == 0 && canLoadMore()) {
                                    showLoadMoreHint(getString(R.string.load_more));
                                } else {
                                    hideLoadMoreHint();
                                }
                            }, 1500);
                        } else {
                            showLoadMoreHint(getString(R.string.reached_first_hint));
                            rvMessages.postDelayed(() -> hideLoadMoreHint(), 1500);
                        }
                        
                        startAutoRefresh();
                    });
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    isLoadingOlder = false;
                    pendingPrevUserJump = false;
                    prevUserJumpLoading = false;
                    hideLoadMoreHint();
                    Toast.makeText(ChatActivity.this, getString(R.string.load_failed, error), Toast.LENGTH_SHORT).show();
                    startAutoRefresh();
                });
            }
        });
    }
    
    /**
     * 走完“跳到上一条用户消息”的补拉流程
     *
     * 一次向上补拉结束后调用：清掉在途标志，然后重新尝试跳转。
     * 若新加载的页里仍然没有 user 消息，jumpToPrevUserMessage 会再补拉一页
     * （currentSince 每次递减 PAGE_SIZE，因此必然终止）。
     */
    private void resumePendingPrevUserJump() {
        if (!pendingPrevUserJump) return;
        pendingPrevUserJump = false;
        prevUserJumpLoading = false;
        hideLoadMoreHint();
        // 等布局跑完再找目标：此时新加载的项已经进入 visibleItems
        rvMessages.post(this::jumpToPrevUserMessage);
        startAutoRefresh();
    }
    
    private void checkLastMessageUpdate() {
        if (!userAtBottom) return;
        // SSE 正在推送未完成内容时跳过：轮询拉到的最后一条消息往往只是
        // 服务端中间态，与 SSE 尾部项重复显示同一份文本。
        // done 帧（complete=true）落库后由 handleStreamCompleted 触发刷新补齐。
        if (streamingActive) {
            Log.d(TAG, "skip polling last-message update: SSE streaming active");
            return;
        }
        
        final int sinceIndex = processedServerMessageCount + 1;
        
        apiClient.getNewMessages(currentSessionId, sinceIndex, new ApiClient.MessagesCallback() {
            @Override
            public void onSuccess(List<ChatMessage> chatMessages) {
                runOnUiThread(() -> {
                    if (!userAtBottom) return;
                    if (chatMessages.isEmpty()) return;

                    ChatMessage latestFiltered = null;
                    int latestSvrIdx = -1;
                    for (int i = chatMessages.size() - 1; i >= 0; i--) {
                        ChatMessage msg = chatMessages.get(i);
                        if (msg.error != null && !msg.error.isEmpty()) {
                            latestFiltered = msg;
                            latestSvrIdx = sinceIndex + msg.rawIndex;
                            break;
                        }
                        // thinking 模型在纯思考阶段 content 为空、只有 reasoning_content，
                        // 必须同时接受 reasoning，否则思考过程不会有任何流式刷新
                        if ("tool".equals(msg.role)) continue;
                        boolean hasContent = msg.content != null && !msg.content.isEmpty();
                        boolean hasReasoning = msg.reasoningContent != null && !msg.reasoningContent.isEmpty();
                        if (hasContent || hasReasoning) {
                            latestFiltered = msg;
                            latestSvrIdx = sinceIndex + msg.rawIndex;
                            break;
                        }
                    }
                    
                    if (latestFiltered == null) return;
                    
                    if (messages.size() > 0) {
                        String newContent = latestFiltered.error != null ? latestFiltered.error : latestFiltered.content;
                        String newReasoning = latestFiltered.reasoningContent;
                        
                        // 按服务端索引精确定位目标消息，而不是假定它就是列表最后一条：
                        // thinking 模型的思考过程与正文写在同一条 assistant 消息里，
                        // 只有索引相同才允许原地替换，否则会把另一条消息
                        // （连同它已显示的思考卡片）顶掉。
                        int targetIdx = -1;
                        for (int i = messages.size() - 1; i >= 0; i--) {
                            if (messages.get(i).getServerIndex() == latestSvrIdx) {
                                targetIdx = i;
                                break;
                            }
                        }
                        
                        if (targetIdx < 0) {
                            // 兜底：索引不一致时保留原有"更新最后一条"行为，
                            // 避免漏掉服务端原地改写但索引未对齐的场景
                            targetIdx = messages.size() - 1;
                        }
                        
                        Message targetMsg = messages.get(targetIdx);
                        String oldContent = targetMsg.isError() ? targetMsg.getError() : targetMsg.getContent();
                        String oldReasoning = targetMsg.getReasoningContent();
                        
                        boolean contentChanged = newContent != null && !newContent.equals(oldContent);
                        boolean reasoningChanged = newReasoning != null && !newReasoning.equals(oldReasoning);
                        
                        if (contentChanged || reasoningChanged) {
                            messages.set(targetIdx, createMessageFromChatMessage(latestFiltered, latestSvrIdx));
                            messageFingerprints.add(getMessageFingerprint(latestFiltered));
                            adapter.notifyDataSetChangedWithUpdate();
                            scrollToBottomSmooth();
                        }
                    }
                });
            }
            
            @Override
            public void onError(String error) {
                Log.d(TAG, "Check update failed: " + error);
            }
        });
    }
    
    private void reloadMessages() {
        isInitialLoadComplete = false;
        // 消息将整体重载，旧的搜索结果（1-based 下标）不再可信
        resetSearchResults();
        
        saveScrollPosition();
        
        messages.clear();
        messageFingerprints.clear();
        pendingMessages.clear();
        messagesInPool.clear();
        processedServerMessageCount = 0;
        currentSince = 0;
        sessionManager.updateFirstMessageIndex(currentSessionId, 0);
        // 整体重载：未完成内容也可能已失效，一并清掉，等新的 snapshot 重建
        clearStreamBuffer();
        hideLoadMoreHint();
        loadMessagesPage();
    }
    
    /**
     * 复制消息内容到剪贴板
     */
    private void copyMessageToClipboard(String text) {
        if (text == null || text.isEmpty()) {
            Toast.makeText(this, getString(R.string.message_empty), Toast.LENGTH_SHORT).show();
            return;
        }
        android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
            getSystemService(android.content.Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            android.content.ClipData clip = android.content.ClipData.newPlainText(getString(R.string.message_content_label), text);
            clipboard.setPrimaryClip(clip);
            Toast.makeText(this, getString(R.string.copied_to_clipboard), Toast.LENGTH_SHORT).show();
        }
    }
    
    /**
     * 确认删除消息（弹出确认对话框）
     */
    private void confirmDeleteMessage(Message message) {
        if (message == null || message.getServerIndex() < 1) {
            Toast.makeText(this, getString(R.string.cannot_delete_message), Toast.LENGTH_SHORT).show();
            return;
        }
        
        new androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.delete_message_title))
            .setMessage(getString(R.string.delete_message_confirm))
            .setPositiveButton(getString(R.string.delete), (dialog, which) -> deleteMessageFromServer(message))
            .setNegativeButton(getString(R.string.cancel), null)
            .show();
    }
    
    /**
     * 调用 API 删除服务端消息，成功后重新加载消息列表。
     * 
     * serverIndex 通过 since + msg.rawIndex 计算，是消息在服务端的真实 1-based 索引。
     * 直接使用即可，无需从服务端拉取全部消息重新匹配。
     */
    private void deleteMessageFromServer(Message message) {
        final int serverIndex = message.getServerIndex();
        Log.d(TAG, "Delete requested: serverIndex=" + serverIndex);

        if (serverIndex < 1) {
            Toast.makeText(this, getString(R.string.cannot_delete_message), Toast.LENGTH_SHORT).show();
            return;
        }

        apiClient.deleteMessage(currentSessionId, serverIndex,
                new ApiClient.DeleteMessageCallback() {
            @Override
            public void onSuccess() {
                runOnUiThread(() -> {
                    Toast.makeText(ChatActivity.this,
                            getString(R.string.message_deleted), Toast.LENGTH_SHORT).show();
                    reloadMessages();
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    Toast.makeText(ChatActivity.this,
                            getString(R.string.delete_failed, error), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }
    
    /**
     * 显式“回到底部”（FAB 点击 / 发送消息 / 首次加载完成）
     *
     * 与流式跟随共用 {@link #pinBottomNow(boolean)}：它只滚动“最后一项超出视口
     * 底部的高度”，不把最后一项的顶部钉在固定偏移上，因此内容继续长高时
     * 视口不会回跳。
     */
    private void scrollToBottomSmooth() {
        if (rvMessages == null || adapter == null) return;
        if (adapter.getItemCount() == 0) return;

        bottomPinRetry = 0;
        pinBottomNow(true);
        installBottomAlignWatcher(600L);
    }

    /**
     * 同步两个滚动辅助按钮的显隐
     *
     * 向下按钮跟随“是否停在底部”；向上按钮与它同进同退，但上方确实没有
     * 用户消息时隐藏，避免出现一个点了没反应的按钮。
     */
    private void applyScrollFabVisibility(boolean isAtBottom) {
        if (fabScrollBottom != null) {
            fabScrollBottom.setVisibility(isAtBottom ? View.GONE : View.VISIBLE);
        }
        if (fabScrollPrevUser != null) {
            // 已加载区间内没有 user 消息时仍要显示：初始只拉最后一页（PAGE_SIZE 条），
            // 整页可能全是 assistant / tool 消息，此时上方还有未加载的用户消息，
            // 点击由 jumpToPrevUserMessage 先向上补拉再跳转。
            boolean showPrevUser = !isAtBottom
                    && (prevUserMessageTarget() >= 0 || canLoadMore());
            fabScrollPrevUser.setVisibility(showPrevUser ? View.VISIBLE : View.GONE);
        }
    }

    /**
     * “当前消息之前最近的 user 消息”所在 position
     *
     * 当前消息以首个可见项为准：若它本身就是一条被滚出屏幕上缘的用户消息，
     * 那它才是用户想跳回去的那条；否则往上找最近的一条用户消息。
     *
     * @return 可见项 position，找不到返回 -1
     */
    private int prevUserMessageTarget() {
        if (adapter == null || rvMessages == null) return -1;
        LinearLayoutManager lm = (LinearLayoutManager) rvMessages.getLayoutManager();
        if (lm == null) return -1;
        int firstVisible = lm.findFirstVisibleItemPosition();
        if (firstVisible < 0) return -1;

        Object item = adapter.getVisibleItemAt(firstVisible);
        if (item instanceof Message) {
            Message msg = (Message) item;
            if (msg.isUser() && msg.shouldDisplay()) {
                View firstChild = lm.findViewByPosition(firstVisible);
                if (firstChild != null && firstChild.getTop() < rvMessages.getPaddingTop()) {
                    return firstVisible;
                }
            }
        }
        return adapter.findUserMessagePositionAbove(firstVisible);
    }

    /**
     * 跳到当前消息之前最近的 user 消息（顶部可见项 = 当前阅读位置）
     *
     * 已加载区间里找不到 user 消息时不能直接返回：初始只拉最后一页（PAGE_SIZE 条），
     * 整页可能全是 assistant / tool 消息，而上方还有未加载的用户消息。
     * 此时先向上补拉一页，加载完成后（见 loadOlderMessages 里的 pendingPrevUserJump）
     * 再回来重试，直到找到 user 消息或确实到达第一条消息。
     */
    private void jumpToPrevUserMessage() {
        if (adapter == null || rvMessages == null) return;
        int pos = prevUserMessageTarget();
        if (pos < 0) {
            if (canLoadMore()) {
                // 在途加载已在进行：设置标志即可，由该次加载的回调接着重试
                pendingPrevUserJump = true;
                if (!prevUserJumpLoading && !isLoadingOlder && !searchJumpLoading) {
                    prevUserJumpLoading = true;
                    triggerLoadOlder();
                }
            } else {
                prevUserJumpLoading = false;
                pendingPrevUserJump = false;
                Toast.makeText(this, getString(R.string.reached_first_message), Toast.LENGTH_SHORT).show();
            }
            return;
        }
        LinearLayoutManager lm = (LinearLayoutManager) rvMessages.getLayoutManager();
        if (lm == null) return;

        int offset = rvMessages.getPaddingTop();
        // 程序化跳转视为离开底部：避免后续自动刷新把画面拉回底部
        userAtBottom = false;
        // 更新滚动锚点，避免增量刷新后 restoreScrollPosition 跳回旧位置
        String anchorKey = adapter.getStableKeyAt(pos);
        if (anchorKey != null) {
            anchorStableKey = anchorKey;
            offsetToRestore = offset;
        }
        lm.scrollToPositionWithOffset(pos, offset);
        // 布局下一帧才完成，按钮显隐先按跳转后的状态同步一次
        rvMessages.post(() -> applyScrollFabVisibility(isAtBottomByPixels()));
    }

    /**
     * 是否停在底部（按像素判定）
     *
     * 不能用“最后一个可见项下标 >= 总数 - N”判定：当最后一条消息本身比屏幕还高时，
     * 视口完全落在该消息内部，用户可能正停在消息开头看历史，
     * 索引判定却认为“在底部”，自动跟随就会反复把画面拽到末尾。
     */
    private boolean isAtBottomByPixels() {
        if (rvMessages == null || adapter == null) return true;
        int itemCount = adapter.getItemCount();
        if (itemCount == 0) return true;
        // 已经无法继续下滑（内容不满一屏 / 已在末尾）即为底部
        if (!rvMessages.canScrollVertically(1)) return true;
        LinearLayoutManager lm = (LinearLayoutManager) rvMessages.getLayoutManager();
        if (lm == null) return true;
        View lastChild = lm.findViewByPosition(itemCount - 1);
        if (lastChild == null) {
            // 最后一项还没布局出来：说明视口停留在更上方
            return false;
        }
        int recyclerBottom = rvMessages.getHeight() - rvMessages.getPaddingBottom();
        // FIX: 这里必须计算“最后一项底部超出视口底部的高度”，减法顺序不能反。
        // 旧写法 (recyclerBottom - lastChild.getBottom()) 在最后一项本身高过屏幕
        // （高亮的思考卡片 / 很长的回答）时恒为负数，<= slop 永远成立，
        // 于是“停在长消息内部看历史”被误判成“在底部”，直接导致：
        //   1. 回到底部按钮被永久隐藏（用户上滚后看不到向下的按钮）；
        //   2. userAtBottom 被置为 true，流式内容每更新一次就把画面拽回末尾。
        int overflow = lastChild.getBottom() - recyclerBottom;
        return overflow <= autoFollowSlopPx();
    }

    /**
     * 底部判定的像素容差（宽松值，避免误差导致跟随被误关掉）
     */
    private int autoFollowSlopPx() {
        return (int) (AUTO_FOLLOW_SLOP_DP * getResources().getDisplayMetrics().density);
    }

    /**
     * 请求一次贴底，并顺带延长兜底监听时效（流式期间由它覆盖 Markwon 重新测量）
     */
    private void scheduleBottomPin(long followMs) {
        installBottomAlignWatcher(followMs);
        scheduleBottomPin();
    }

    /**
     * 合并同一帧内的多次贴底请求（同帧只做一次，避免滚动堆叠）
     */
    private void scheduleBottomPin() {
        if (bottomPinScheduled) return;
        if (rvMessages == null) return;
        bottomPinScheduled = true;
        rvMessages.post(() -> {
            bottomPinScheduled = false;
            pinBottomNow(false);
        });
    }

    /**
     * 贴底（幂等，可重复调用）
     *
     * 核心原则：只把“最后一项超出视口底部的那部分”滚进来，
     * 绝不把最后一项的顶部钉到某个固定偏移。
     * 整项重锚（scrollToPositionWithOffset(lastPos, offset)）在 Markwon 重新测量、
     * 内容继续长高之后会让视口停在旧位置，表现为滚动位置跳动 / 回退到已看过的内容。
     *
     * @param force true 时无视 userAtBottom / 滚动状态，用于显式的“回到底部”
     */
    private void pinBottomNow(boolean force) {
        if (rvMessages == null || adapter == null) return;
        int itemCount = adapter.getItemCount();
        if (itemCount == 0) return;
        if (!force && (!userAtBottom || isUserScrolling || isRestoringPosition)) return;

        LinearLayoutManager lm = (LinearLayoutManager) rvMessages.getLayoutManager();
        if (lm == null) return;

        final int lastPosition = itemCount - 1;
        View lastChild = lm.findViewByPosition(lastPosition);
        if (lastChild == null) {
            // 最后一项尚未布局（数据刚切换 / 尺寸未测量）：
            // 先跳到它但不钉偏移，布局完成后再精确贴底
            if (bottomPinRetry >= MAX_BOTTOM_PIN_RETRY) {
                bottomPinRetry = 0;
                return;
            }
            bottomPinRetry++;
            lm.scrollToPosition(lastPosition);
            rvMessages.post(() -> pinBottomNow(force));
            return;
        }

        bottomPinRetry = 0;

        int recyclerBottom = rvMessages.getHeight() - rvMessages.getPaddingBottom();
        int overflow = lastChild.getBottom() - recyclerBottom;
        if (overflow <= 0) return;

        // 内容长高多少就滚动多少：画面连续向下推进，不会跳变。
        // 已到末尾时 scrollBy 会被 RecyclerView 自动钳制为无操作，
        // 不会产生滚动事件，因此不存在 onGlobalLayout 自激循环。
        rvMessages.scrollBy(0, overflow);
    }

    private void installBottomAlignWatcher(long durationMs) {
        if (rvMessages == null) return;

        long now = System.currentTimeMillis();
        bottomAlignDeadline = Math.max(bottomAlignDeadline, now + durationMs);

        if (bottomAlignWatcher == null) {
            // 必须使用 ViewTreeObserver.OnGlobalLayoutListener 而不是 rvMessages 的
            // OnLayoutChangeListener（后者只在 RecyclerView 自身边框变化时回调）：
            // “底对齐”错位的真正来源几乎都是 item 内部高度变化（工具调用折叠展开、
            // Markwon 重新测量、消息内容更新），这些变化不会改变 RV 边框，
            // 旧监听器在这种情况下永远不触发，导致打开会话后画面停在消息中间。
            // 全局布局监听在每一轮布局完成后都会回调，可可靠捕获并重新对齐。
            bottomAlignWatcher = new ViewTreeObserver.OnGlobalLayoutListener() {
                @Override
                public void onGlobalLayout() {
                    if (System.currentTimeMillis() > bottomAlignDeadline) {
                        uninstallBottomAlignWatcher();
                        return;
                    }
                    if (isUserScrolling) {
                        uninstallBottomAlignWatcher();
                        return;
                    }
                    if (!userAtBottom) {
                        uninstallBottomAlignWatcher();
                        return;
                    }
                    // 只补“超出视口底部的高度”，不做整项重锚：
                    // 整项重锚会把它钉在旧偏移上，Markwon 重新测量后画面回退
                    pinBottomNow(false);
                }
            };
            rvMessages.getViewTreeObserver().addOnGlobalLayoutListener(bottomAlignWatcher);
        }

        // 每次调用都重置兜底卸载计时，与截止时间保持一致。
        // 必须复用同一个 Runnable 并先移除旧任务：流式期间每 ~80ms 刷新一次，
        // 若每次都 postDelayed 一个新任务，延时任务会无限堆积。
        if (bottomAlignUninstallRunnable != null) {
            rvMessages.removeCallbacks(bottomAlignUninstallRunnable);
        }
        bottomAlignUninstallRunnable = this::uninstallBottomAlignWatcher;
        rvMessages.postDelayed(bottomAlignUninstallRunnable, durationMs + 50);
    }

    private void uninstallBottomAlignWatcher() {
        if (rvMessages != null && bottomAlignUninstallRunnable != null) {
            rvMessages.removeCallbacks(bottomAlignUninstallRunnable);
        }
        bottomAlignUninstallRunnable = null;
        if (bottomAlignWatcher != null && rvMessages != null) {
            rvMessages.getViewTreeObserver().removeOnGlobalLayoutListener(bottomAlignWatcher);
        }
        bottomAlignWatcher = null;
        bottomAlignDeadline = 0L;
    }

    private void refreshSessionStatus() {
        refreshSessionStatus(null);
    }
    
    private void refreshSessionStatus(Runnable onComplete) {
        apiClient.getSession(currentSessionId, accountId, new ApiClient.SessionCallback() {
            @Override
            public void onSuccess(Session serverSession) {
                runOnUiThread(() -> {
                    try {
                        isInProgress = serverSession.isInProgress();
                        totalMessageCount = serverSession.getMessageCount();
                        // 状态已拿到：「状态未知」的标记清掉，后续的 0 条才算真的没消息
                        sessionStatusFailed = false;
                        sessionStatusError = null;
                        // 首屏并行时分页与详情是两份独立请求：「分页失败 + 详情成功」
                        // 是常态组合。这里无条件清掉重试标记会让页面永久停在
                        // "加载失败"上（自动刷新看到标记为 false 就不再重跑首屏），
                        // 所以分页自己失败过时要保留。
                        if (!initialPageFailed) {
                            initialLoadRetryPending = false;
                        }
                        
                        if (isInProgress) {
                            setButtonStateSending();
                        } else {
                            setButtonStateNormal();
                        }
                        
                        Session localSession = sessionManager.getSession(currentSessionId);
                        if (localSession != null) {
                            boolean updated = false;
                            String serverProvider = serverSession.getProvider();
                            String serverModel = serverSession.getModel();
                            String serverTitle = serverSession.getTitle();
                            
                            if (serverProvider != null && !serverProvider.isEmpty() 
                                && !serverProvider.equals(localSession.getProvider())) {
                                localSession.setProvider(serverProvider);
                                currentProvider = serverProvider;
                                updated = true;
                            }
                            if (serverModel != null && !serverModel.isEmpty() 
                                && !serverModel.equals(localSession.getModel())) {
                                localSession.setModel(serverModel);
                                currentModel = serverModel;
                                updated = true;
                            }
                            if (serverTitle != null && !serverTitle.isEmpty()
                                && !serverTitle.equals(localSession.getTitle())) {
                                localSession.setTitle(serverTitle);
                                currentSessionTitle = serverTitle;
                                tvSessionTitle.setText(serverTitle);
                                updated = true;
                            }
                            // 思考强度可能被 /reasoning 等命令从别的客户端改掉
                            String serverEffort = serverSession.getReasoningEffort();
                            if (serverEffort != null
                                && !serverEffort.equals(localSession.getReasoningEffort())) {
                                localSession.setReasoningEffort(serverEffort);
                                currentReasoningEffort = serverEffort;
                                updated = true;
                            }
                            
                            // 同步累计 token 用量（工具栏徽标 + 本地缓存持久化）
                            if (serverSession.getUsageTotalTokens() != localSession.getUsageTotalTokens()) {
                                localSession.setUsageTotalTokens(serverSession.getUsageTotalTokens());
                                localSession.setUsagePromptTokens(serverSession.getUsagePromptTokens());
                                localSession.setUsageCompletionTokens(serverSession.getUsageCompletionTokens());
                                localSession.setUsageCachedTokens(serverSession.getUsageCachedTokens());
                                usageTotalTokens = serverSession.getUsageTotalTokens();
                                usagePromptTokens = serverSession.getUsagePromptTokens();
                                usageCachedTokens = serverSession.getUsageCachedTokens();
                                updated = true;
                            }
                            
                            if (updated) {
                                sessionManager.updateSession(localSession);
                                updateSessionMetaDisplay();
                            }
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "refreshSessionStatus onSuccess processing error", e);
                    } finally {
                        // 确保 onComplete 一定会被调用，避免占位消息卡住
                        if (onComplete != null) {
                            onComplete.run();
                        }
                    }
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    Log.e(TAG, "refreshSessionStatus onError: " + error);
                    // 首屏并行时这一页可能已经成功落地（消息就在屏幕上）：
                    // 这时不能再记「状态未知」，否则之后每一次 loadMessagesPage
                    // （菜单刷新 / 删除消息后的重载）都会把列表清成"加载失败"。
                    if (!initialPageLoaded) {
                        // 「状态未知」不能当成「会话 0 条」：记下失败原因，由
                        // loadMessagesPage 决定提示"加载失败"而不是"暂无消息"
                        sessionStatusFailed = true;
                        sessionStatusError = error;
                    }
                    // 确保 onComplete 一定会被调用
                    if (onComplete != null) {
                        onComplete.run();
                    }
                });
            }
        });
    }
    
    private void updateMenuVisibility(Menu menu) {
        if (menu == null) return;
        MenuItem previewItem = menu.findItem(R.id.action_preview);
        if (previewItem != null) {
            previewItem.setVisible(true);
        }
    }
    
    private void openPreviewUrl() {
        if (currentSessionId == null) return;
        if (currentAccount == null) {
            Toast.makeText(this, getString(R.string.account_invalid), Toast.LENGTH_SHORT).show();
            return;
        }
        String url = currentAccount.getUrl();
        if (url == null || url.isEmpty()) {
            Toast.makeText(this, getString(R.string.please_configure_server), Toast.LENGTH_SHORT).show();
            return;
        }
        String previewUrl = url + "/session?id=" + currentSessionId;
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(previewUrl));
        startActivity(intent);
    }
    
    private void openSessionSettings() {
        Intent intent = new Intent(this, SessionSettingsActivity.class);
        intent.putExtra(SessionSettingsActivity.EXTRA_SESSION_ID, currentSessionId);
        intent.putExtra(SessionSettingsActivity.EXTRA_ACCOUNT_ID, accountId);
        intent.putExtra(SessionSettingsActivity.EXTRA_PROVIDER, currentProvider);
        intent.putExtra(SessionSettingsActivity.EXTRA_MODEL, currentModel);
        Session session = sessionManager.getSession(currentSessionId);
        if (session != null) {
            intent.putExtra(SessionSettingsActivity.EXTRA_CWD, session.getCwd());
            intent.putExtra(SessionSettingsActivity.EXTRA_TITLE, session.getTitle());
            intent.putExtra(SessionSettingsActivity.EXTRA_REASONING_EFFORT, session.getReasoningEffort());
        }
        startActivityForResult(intent, REQUEST_SESSION_SETTINGS);
    }
    
    private void sendMessage() {
        String raw = etMessage.getText().toString().trim();
        // Fix: 各种 Unicode 斜杠变体统一规范化为半角，确保 /clear 等命令在中文输入法下生效
        // 注意声明为 final：后续 lambda 回调需要引用该变量
        final String content = normalizeSlashVariants(raw);

        // 图片还在上传：path 还没回到本地，此刻发送等于把这批图丢掉
        if (uploadHelper != null && uploadHelper.isUploading()) {
            Toast.makeText(this, getString(R.string.attachment_uploading), Toast.LENGTH_SHORT).show();
            return;
        }

        // 本次发送携带的图片引用快照（发送后即清空待发送列表）
        final List<ImageRef> images = new ArrayList<>(pendingImages);

        // content 与 images 至少要有一项（服务端 POST / 的校验规则）
        if (content.isEmpty() && images.isEmpty()) return;
        
        // 斜杠命令（skill）：不进入消息列表（skill 不携带图片）
        if (content.startsWith("/")) {
            sendSkillCommand(content);
            return;
        }
        
        hideSkillsPopup();
        etMessage.setText("");
        clearPendingImages();
        
        Message pendingMsg = Message.createPending(content, true);
        if (!images.isEmpty()) {
            pendingMsg.setImages(images);
        }
        messages.add(pendingMsg);
        // pendingMessages 的键必须区分带图轮次：纯图片消息 content 为空，
        // 只用 content 当键会让两条纯图消息互相覆盖、超时清理时删错气泡
        final String pendingKey = buildPendingKey(content, images);
        pendingMessages.put(pendingKey, System.currentTimeMillis());
        adapter.notifyDataSetChangedWithUpdate();
        scrollToBottomSmooth();
        
        setButtonStateSending();
        isInProgress = true;
        
        apiClient.sendMessage(currentSessionId, content, images.isEmpty() ? null : images,
                new ApiClient.MessageCallback() {
            @Override
            public void onSuccess() {
                runOnUiThread(() -> {
                    messagesInPool.add(pendingKey);
                    fetchNewMessagesAndRestorePosition();
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    pendingMessages.remove(pendingKey);
                    messagesInPool.remove(pendingKey);
                    for (int i = messages.size() - 1; i >= 0; i--) {
                        Message msg = messages.get(i);
                        if (msg.isPending() && pendingKey.equals(
                                buildPendingKey(msg.getContent(), msg.getImages()))) {
                            messages.remove(i);
                            break;
                        }
                    }
                    adapter.notifyDataSetChangedWithUpdate();
                    setButtonStateNormal();
                    isInProgress = false;
                    Toast.makeText(ChatActivity.this, getString(R.string.send_failed, error), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /**
     * 待确认消息的键
     *
     * 文本消息仍是纯 content（与服务端回传的 content 一一对应）；
     * 带图消息追加图片引用路径，避免纯图轮次（content 为空）互相碰撞。
     */
    private static String buildPendingKey(String content, List<ImageRef> images) {
        String text = content != null ? content : "";
        if (images == null || images.isEmpty()) return text;
        return text + "\u0000" + ImageRef.joinPaths(images);
    }

    /**
     * 单张图片上传成功：累积为待发送附件引用
     *
     * 服务端 POST / 只接受已上传到会话目录的本地路径引用（远程 URL 会被拒绝），
     * 所以上传接口返回的 path 必须保留下来，等用户点发送时随 images 一起提交。
     *
     * sourceUri 是这张图在手机上的原始 Uri，交给 imageLoader 做即时预览：
     * 气泡用它在本地解码缩略图，不必等 GET /session/:id/file 的网络往返。
     */
    private void onImageUploaded(String relativePath, String mediaType, Uri sourceUri) {
        if (relativePath == null || relativePath.isEmpty()) return;

        // 登记本地 Uri：同一个 path 的缩略图请求会优先本地解码
        if (sourceUri != null && imageLoader != null) {
            imageLoader.putLocalUri(relativePath, sourceUri.toString());
        }

        for (ImageRef existing : pendingImages) {
            if (relativePath.equals(existing.getPath())) {
                // 同一路径重复上传：保留一份，避免 images 里出现重复引用
                renderAttachments();
                return;
            }
        }
        pendingImages.add(new ImageRef(relativePath, mediaType));
        renderAttachments();
        updateButtonAppearance();
    }

    /**
     * 点击气泡里的图片：弹出大图预览
     *
     * 缩略图是降采样的（160dp），这里按屏幕宽度重新拉一次（同一份磁盘缓存，
     * 不会再走网络），拿不到像素时提示而不是显示空白页。
     */
    private void showImagePreview(ImageRef ref) {
        if (ref == null) return;
        final String path = ref.getPath();
        if (path == null || path.isEmpty()) return;
        if (imageLoader == null) return;

        android.widget.FrameLayout container = new android.widget.FrameLayout(this);
        container.setBackgroundColor(android.graphics.Color.BLACK);

        android.widget.ImageView imageView = new android.widget.ImageView(this);
        imageView.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        imageView.setContentDescription(path);
        container.addView(imageView, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        android.widget.ProgressBar progress = new android.widget.ProgressBar(this);
        container.addView(progress, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.CENTER));

        androidx.appcompat.app.AlertDialog dialog =
            new androidx.appcompat.app.AlertDialog.Builder(this)
                .setView(container)
                .create();
        dialog.show();

        // 点图片区域任意位置关闭
        container.setOnClickListener(v -> dialog.dismiss());

        imageLoader.load(path, imageLoader.largeMaxPx(), new SessionImageLoader.Callback() {
            @Override
            public void onSuccess(android.graphics.Bitmap bitmap) {
                progress.setVisibility(View.GONE);
                imageView.setImageBitmap(bitmap);
            }

            @Override
            public void onFailure(int httpCode) {
                progress.setVisibility(View.GONE);
                Toast.makeText(ChatActivity.this,
                        getString(R.string.image_preview_failed), Toast.LENGTH_SHORT).show();
            }
        });
    }

    /**
     * 接收外部带入的待发送图片（ShareActivity 上传完成后跳转 / 复用本页）
     *
     * path 已在服务端落盘，直接进待发送附件列表；
     * mime 数组按同一下标补齐（缺项时留空即可，服务端只读 path）。
     */
    private void restorePendingImagesFromIntent(Intent intent) {
        if (intent == null) return;
        ArrayList<String> paths = intent.getStringArrayListExtra(EXTRA_PENDING_IMAGES);
        if (paths == null || paths.isEmpty()) return;
        ArrayList<String> mimes = intent.getStringArrayListExtra(EXTRA_PENDING_IMAGE_MIMES);

        for (int i = 0; i < paths.size(); i++) {
            String path = paths.get(i);
            if (path == null || path.isEmpty()) continue;
            String mime = (mimes != null && i < mimes.size()) ? mimes.get(i) : null;
            // 分享来的图片是在 ShareActivity 里上传的，本页没有本地 Uri，
            // 缩略图只能走 GET /session/:id/file（端点未上线时回退文件名标签）
            onImageUploaded(path, mime, null);
        }
        intent.removeExtra(EXTRA_PENDING_IMAGES);
        intent.removeExtra(EXTRA_PENDING_IMAGE_MIMES);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // ShareActivity 用 CLEAR_TOP|SINGLE_TOP 跳转过来，本页可能被复用而不是新建：
        // 此时要接住它带来的图片引用，否则分享的图片到不了待发送列表
        if (intent != null) {
            String newSessionId = intent.getStringExtra(EXTRA_SESSION_ID);
            if (newSessionId != null && !newSessionId.isEmpty()
                    && !newSessionId.equals(currentSessionId)) {
                // 会话不同：重新走一遍加载流程
                recreate();
                return;
            }
            restorePendingImagesFromIntent(intent);
        }
    }

    /**
     * 清空待发送图片（发送成功后 / 会话被清空 / 页面销毁）
     */
    private void clearPendingImages() {
        if (pendingImages.isEmpty()) {
            renderAttachments();
            return;
        }
        pendingImages.clear();
        renderAttachments();
        updateButtonAppearance();
    }

    /**
     * 重绘输入框上方的附件条
     *
     * 无附件时整条 GONE，输入区高度与之前完全一致；
     * 每张图一个可点删除的 chip（显示文件名），多张时横向滚动。
     */
    private void renderAttachments() {
        if (hsAttachments == null || llAttachments == null) return;
        llAttachments.removeAllViews();

        if (pendingImages.isEmpty()) {
            hsAttachments.setVisibility(View.GONE);
            return;
        }

        float density = getResources().getDisplayMetrics().density;
        int padH = (int) (8 * density);
        int padV = (int) (4 * density);
        int marginEnd = (int) (6 * density);

        for (int i = 0; i < pendingImages.size(); i++) {
            final ImageRef ref = pendingImages.get(i);
            TextView chip = new TextView(this);
            String name = ref.getFileName();
            if (name == null || name.isEmpty()) {
                name = ref.getPath();
            }
            chip.setText(getString(R.string.attachment_chip_format, name));
            chip.setTextSize(12);
            chip.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
            chip.setBackgroundResource(R.drawable.account_tag_bg);
            chip.setPadding(padH, padV, padH, padV);
            chip.setSingleLine(true);
            chip.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            chip.setContentDescription(getString(R.string.attachment_remove));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(marginEnd);
            chip.setLayoutParams(lp);

            chip.setOnClickListener(v -> {
                pendingImages.remove(ref);
                renderAttachments();
                updateButtonAppearance();
            });

            llAttachments.addView(chip);
        }
        hsAttachments.setVisibility(View.VISIBLE);
    }
    
    /**
     * 发送斜杠命令（skill）。
     *
     * 命令本身不进入消息列表：
     * - 不插入 pending 气泡。服务端把 /name 当作 skill 调用，不会落库一条
     *   同内容的 user 消息，pending 气泡永远等不到"被服务端消息替换"的时刻，
     *   只会永久留在列表里（既污染界面，也会被误认为已发送的对话内容）。
     * - 不切换到"生成中"按钮状态。skill 由服务端排队处理后立即返回，不产生
     *   LLM 生成；把按钮显示成"停止"会让用户以为可以取消一个并不存在的请求。
     *
     * 回执由后续刷新取得，分两种：
     * - 内容型 skill（/help、未知命令提示等）：服务端追加一条 assistant 消息，
     *   自动刷新（3s）按服务端消息数变化拉取并显示；
     * - 状态型 skill（/title、/model、/provider、/cwd、/pin、/retry 等）：
     *   服务端完全静默（回执只走本地弹窗），这里也就什么都不显示，状态变化
     *   由自动刷新同步到工具栏（标题 / provider / model / cwd / 消息数）。
     *
     * 另外主动刷新一次：服务端消息数可能在这一轮里就已经变了（如 /clear 使
     * 消息数下降），不必等下一次轮询。
     *
     * @param content 已规范化的命令文本，以 "/" 开头
     */
    private void sendSkillCommand(final String content) {
        hideSkillsPopup();
        etMessage.setText("");
        
        apiClient.sendMessage(currentSessionId, content, new ApiClient.MessageCallback() {
            @Override
            public void onSuccess() {
                runOnUiThread(() -> refreshMessages());
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> Toast.makeText(ChatActivity.this,
                        getString(R.string.send_failed, error), Toast.LENGTH_SHORT).show());
            }
        });
    }
    
    private void stopSession() {
        messagesInPool.clear();
        // 停止生成：SSE 推送的部分文本随即作废（服务端会发 done {aborted:true}），
        // 这里先清掉尾部项，避免残留在界面上
        clearStreamBuffer();
        
        apiClient.stopSession(currentSessionId, new ApiClient.StopCallback() {
            @Override
            public void onSuccess() {
                runOnUiThread(() -> {
                    setButtonStateNormal();
                    isInProgress = false;
                    refreshMessages();
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    setButtonStateNormal();
                    isInProgress = false;
                    Toast.makeText(ChatActivity.this, getString(R.string.stop_failed, error), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }
    
    private void retrySession() {
        if (isInProgress) {
            Toast.makeText(this, getString(R.string.session_in_progress), Toast.LENGTH_SHORT).show();
            return;
        }
        
        Toast.makeText(this, getString(R.string.retrying), Toast.LENGTH_SHORT).show();
        
        apiClient.retrySession(currentSessionId, new ApiClient.RetryCallback() {
            @Override
            public void onSuccess() {
                runOnUiThread(() -> {
                    setButtonStateSending();
                    isInProgress = true;
                    Toast.makeText(ChatActivity.this, getString(R.string.retry_started), Toast.LENGTH_SHORT).show();
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    Toast.makeText(ChatActivity.this, getString(R.string.retry_failed, error), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }
    
    private void setButtonStateSending() {
        if (voiceHelper != null && voiceHelper.isListening()) return;
        buttonState = STATE_SENDING;
        updateButtonAppearance();
    }
    
    private void setButtonStateNormal() {
        if (voiceHelper != null && voiceHelper.isListening()) return;
        buttonState = STATE_NORMAL;
        updateButtonAppearance();
    }
    
    private void updateButtonAppearance() {
        if (buttonState == STATE_SENDING) {
            btnSend.setImageResource(R.drawable.ic_stop);
            btnSend.setBackgroundResource(R.drawable.btn_stop_bg);
        } else if (buttonState == STATE_LISTENING) {
            btnSend.setImageResource(R.drawable.ic_voice_wave);
            btnSend.setBackgroundResource(R.drawable.listening_button_bg);
        } else {
            String content = etMessage.getText().toString().trim();
            // 有待发送图片时按钮也必须是"发送"：纯图轮次的输入框可以空着，
            // 若只看输入框文本会一直显示麦克风，用户无法把图片发出去
            if (!content.isEmpty() || !pendingImages.isEmpty()) {
                btnSend.setImageResource(R.drawable.ic_send);
                btnSend.setBackgroundResource(R.drawable.send_button_bg);
            } else {
                btnSend.setImageResource(R.drawable.ic_mic);
                btnSend.setBackgroundResource(R.drawable.mic_button_bg);
            }
        }
        btnSend.setBackgroundTintList(null);
    }

    private void clearSession() {
        new android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.clear_session_title))
            .setMessage(getString(R.string.clear_session_message))
            .setPositiveButton(getString(R.string.clear), (dialog, which) -> {
                apiClient.clearSession(currentSessionId, new ApiClient.ClearCallback() {
                    @Override
                    public void onSuccess() {
                        runOnUiThread(() -> {
                            messages.clear();
                            messageFingerprints.clear();
                            pendingMessages.clear();
                            messagesInPool.clear();
                            processedServerMessageCount = 0;
                            currentSince = 0;
                            totalMessageCount = 0;
                            // 会话已清空：待发送的图片引用同样失效（服务端文件已不在会话目录）
                            clearPendingImages();
                            // 会话已清空：SSE 尾部未完成内容同样失效
                            clearStreamBuffer();
                            adapter.notifyDataSetChangedWithUpdate();
                            addSystemMessage(getString(R.string.session_cleared));
                            sessionManager.updateFirstMessageIndex(currentSessionId, 0);
                            resetSearchResults();
                            Toast.makeText(ChatActivity.this, getString(R.string.session_cleared), Toast.LENGTH_SHORT).show();
                        });
                    }

                    @Override
                    public void onError(String error) {
                        runOnUiThread(() -> {
                            Toast.makeText(ChatActivity.this, getString(R.string.clear_failed, error), Toast.LENGTH_SHORT).show();
                        });
                    }
                });
            })
            .setNegativeButton(getString(R.string.cancel), null)
            .show();
    }
    
    private void deleteSession() {
        new android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.delete_session_title))
            .setMessage(getString(R.string.delete_session_message))
            .setPositiveButton(getString(R.string.delete), (dialog, which) -> {
                apiClient.deleteSession(currentSessionId, new ApiClient.DeleteSessionCallback() {
                    @Override
                    public void onSuccess() {
                        runOnUiThread(() -> {
                            sessionManager.deleteSession(currentSessionId);
                            Toast.makeText(ChatActivity.this, getString(R.string.session_deleted), Toast.LENGTH_SHORT).show();
                            finish();
                        });
                    }
                    
                    @Override
                    public void onError(String error) {
                        runOnUiThread(() -> {
                            Toast.makeText(ChatActivity.this, getString(R.string.delete_failed, error), Toast.LENGTH_SHORT).show();
                        });
                    }
                });
            })
            .setNegativeButton(getString(R.string.cancel), null)
            .show();
    }
    
    private void addSystemMessage(String text) {
        messages.add(new Message(text, false));
        adapter.notifyDataSetChangedWithUpdate();
    }
    
    // ==================== 会话内搜索 ====================
    
    /**
     * 进入搜索模式：顶栏切换为搜索行（替换会话信息）并聚焦输入框
     *
     * 空间分配：左侧取消 ✕ 占 1 个单元(40dp)，中间搜索框吃掉剩余全部宽度，
     * 右侧上一个/下一个各占 1 个单元。因此需要隐藏 Toolbar 自带的导航图标，
     * 否则它会和搜索行左侧的 ✕ 抢位置、压缩搜索框。
     */
    private void enterSearchMode() {
        if (searchBar == null || toolbar == null) return;
        // 搜索行替换 Toolbar 中的会话信息，与顶栏合为一体
        if (sessionInfoContainer != null) {
            sessionInfoContainer.setVisibility(View.GONE);
        }
        searchBar.setVisibility(View.VISIBLE);
        // 取消职责交给搜索行左侧的 ✕，顶栏导航图标隐藏以让出宽度
        hideToolbarNavigationIcon();
        // 隐藏右上角菜单，把整条顶栏交给搜索行
        setOverflowMenuVisible(false);
        updateSearchCounter();
        etSearch.requestFocus();
        etSearch.postDelayed(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(etSearch, 0);
            }
        }, 100);
    }
    
    /**
     * 退出搜索模式：恢复顶栏会话信息/返回箭头/菜单，清空输入与结果
     */
    private void exitSearchMode() {
        if (searchBar != null) {
            searchBar.setVisibility(View.GONE);
        }
        // 恢复会话信息、返回箭头（染白）和右上角菜单
        if (sessionInfoContainer != null) {
            sessionInfoContainer.setVisibility(View.VISIBLE);
        }
        updateToolbarNavigationIcon(R.drawable.ic_arrow_back, true);
        setOverflowMenuVisible(true);
        if (etSearch != null) {
            etSearch.setText("");
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(etSearch.getWindowToken(), 0);
            }
        }
        resetSearchResults();
    }
    
    /**
     * 隐藏 Toolbar 导航图标
     *
     * 搜索模式下顶栏左侧由搜索行的 ✕ 接管，置空导航图标后 Toolbar 不再为它
     * 预留 contentInsetStartWithNavigation，搜索行可以从最左侧开始排布。
     */
    private void hideToolbarNavigationIcon() {
        if (toolbar == null) return;
        toolbar.setNavigationIcon(null);
    }
    
    /**
     * 更新 Toolbar 导航图标
     *
     * @param iconResId 图标资源
     * @param whiteTint 是否染白（返回箭头需要；✕ 本身是白色，不重复染）
     */
    private void updateToolbarNavigationIcon(int iconResId, boolean whiteTint) {
        if (toolbar == null) return;
        Drawable icon = ContextCompat.getDrawable(this, iconResId);
        if (icon == null) return;
        if (whiteTint) {
            icon.mutate().setColorFilter(
                    ContextCompat.getColor(this, android.R.color.white), PorterDuff.Mode.SRC_IN);
        }
        toolbar.setNavigationIcon(icon);
    }
    
    /**
     * 显示/隐藏右上角溢出菜单（搜索模式下隐藏，退出搜索时恢复）
     */
    private void setOverflowMenuVisible(boolean visible) {
        if (chatMenu == null) return;
        MenuItem moreItem = chatMenu.findItem(R.id.action_more);
        if (moreItem != null) {
            moreItem.setVisible(visible);
        }
    }
    
    /**
     * 清空搜索结果并作废在途请求
     * 消息删除/清空/整体重载后调用（服务端 1-based 下标已变，旧结果不可信）
     */
    private void resetSearchResults() {
        searchSeq++;
        searchResultIndices.clear();
        searchResultCursor = -1;
        searchPerformed = false;
        updateSearchCounter();
    }
    
    /**
     * 执行搜索（GET /session/:id/search?q=）
     * 成功后跳转到第一个结果，失败 Toast 提示
     */
    private void performSearch() {
        if (etSearch == null || apiClient == null || currentSessionId == null) return;
        String query = etSearch.getText().toString().trim();
        if (query.isEmpty()) {
            Toast.makeText(this, getString(R.string.search_query_empty), Toast.LENGTH_SHORT).show();
            return;
        }
        // 搜索后需要看列表，先收起软键盘
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(etSearch.getWindowToken(), 0);
        }
        final int seq = ++searchSeq;
        apiClient.searchMessages(currentSessionId, query, new ApiClient.SearchCallback() {
            @Override
            public void onSuccess(List<Integer> indices) {
                runOnUiThread(() -> {
                    if (seq != searchSeq) return; // 已发起新搜索或退出
                    searchResultIndices.clear();
                    searchResultIndices.addAll(indices);
                    Collections.sort(searchResultIndices);
                    searchPerformed = true;
                    searchResultCursor = -1;
                    updateSearchCounter();
                    if (searchResultIndices.isEmpty()) {
                        Toast.makeText(ChatActivity.this,
                                getString(R.string.search_no_results), Toast.LENGTH_SHORT).show();
                    } else {
                        jumpToSearchResult(0);
                    }
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    if (seq != searchSeq) return;
                    Toast.makeText(ChatActivity.this,
                            getString(R.string.search_failed, error), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }
    
    /**
     * 跳转到第 cursor 个搜索结果（0-based，越界环绕）
     * - 结果消息早于 currentSince（未加载）：先补拉该区间消息再滚动
     * - 结果消息比已加载的最新消息还新（增量刷新滞后）：顺手触发一次增量刷新，
     *   scrollToSearchTarget 更新的锚点会让 restoreScrollPosition 落在目标附近
     */
    private void jumpToSearchResult(int cursor) {
        if (searchResultIndices.isEmpty()) return;
        if (cursor < 0) cursor = searchResultIndices.size() - 1;
        if (cursor >= searchResultIndices.size()) cursor = 0;
        searchResultCursor = cursor;
        updateSearchCounter();
        
        final int targetIndex = searchResultIndices.get(cursor);
        Log.d(TAG, "Search jump to server index " + targetIndex
                + " (result " + (cursor + 1) + "/" + searchResultIndices.size() + ")");
        
        if (currentSince > 1 && targetIndex < currentSince) {
            loadOlderForSearchJump(targetIndex);
        } else {
            if (targetIndex > processedServerMessageCount) {
                // 结果比当前已加载的最新消息还新：先补拉增量（异步），
                // 本次先滚到最接近的可见项，增量到达后锚点会定位到目标
                refreshMessages();
            }
            scrollToSearchTarget(targetIndex);
        }
    }
    
    /**
     * 滚动到服务端 1-based 下标对应的消息
     * 目标消息不可见（如空消息）时定位到最接近的可见项
     */
    private void scrollToSearchTarget(int targetIndex) {
        if (adapter == null || rvMessages == null) return;
        int pos = adapter.findVisiblePositionByServerIndex(targetIndex);
        if (pos < 0) return;
        LinearLayoutManager lm = (LinearLayoutManager) rvMessages.getLayoutManager();
        if (lm == null) return;
        // 搜索行在 Toolbar 内，列表从 Toolbar 下缘开始：留约 1/6 屏的上方上下文
        int offset = rvMessages.getPaddingTop() + rvMessages.getHeight() / 6;
        // 程序化跳转视为离开底部：避免后续自动刷新把画面拉回底部
        userAtBottom = false;
        // 更新滚动锚点，避免增量刷新后 restoreScrollPosition 跳回旧位置
        String anchorKey = adapter.getStableKeyAt(pos);
        if (anchorKey != null) {
            anchorStableKey = anchorKey;
            offsetToRestore = offset;
        }
        lm.scrollToPositionWithOffset(pos, offset);
    }
    
    /**
     * 为搜索跳转补拉更早的消息，加载完成后滚动定位
     * 一次性拉取 [newSince, currentSince-1] 区间（目标上方多留若干条上下文），
     * 避免逐页（每页 PAGE_SIZE 条）多次往返
     */
    private void loadOlderForSearchJump(int targetIndex) {
        if (searchJumpLoading || isLoadingOlder) {
            // 已有加载进行中：稍后重试（在途加载完成后由该重试完成跳转）
            rvMessages.postDelayed(() -> {
                if (searchResultCursor >= 0 && searchResultCursor < searchResultIndices.size()) {
                    jumpToSearchResult(searchResultCursor);
                }
            }, 400);
            return;
        }
        
        final int seq = searchSeq;
        final int newSince = Math.max(1, targetIndex - SEARCH_LOAD_CONTEXT);
        final int limit = currentSince - newSince; // 覆盖 [newSince, currentSince-1]
        if (limit <= 0) {
            scrollToSearchTarget(targetIndex);
            return;
        }
        
        searchJumpLoading = true;
        showLoadMoreHint(getString(R.string.loading_more_hint));
        
        apiClient.getMessagesWithOptions(currentSessionId, newSince, limit, false,
                new ApiClient.MessagesCallback() {
            @Override
            public void onSuccess(List<ChatMessage> chatMessages) {
                runOnUiThread(() -> {
                    searchJumpLoading = false;
                    hideLoadMoreHint();
                    if (seq != searchSeq) return; // 搜索已重置/重载，放弃本次跳转
                    try {
                        int inserted = 0;
                        for (int i = chatMessages.size() - 1; i >= 0; i--) {
                            ChatMessage msg = chatMessages.get(i);
                            int serverIndex = newSince + msg.rawIndex;
                            // on_complete 标记：不显示，usage 归属到批次内前一条 assistant 消息
                            // （逆序处理时该消息在下一轮循环才被加入，故直接写入批内对象）
                            if (msg.isOnComplete()) {
                                if (i > 0 && msg.usage != null
                                        && "assistant".equals(chatMessages.get(i - 1).role)
                                        && chatMessages.get(i - 1).usage == null) {
                                    chatMessages.get(i - 1).usage = msg.usage;
                                }
                                messageFingerprints.add(getMessageFingerprint(msg));
                                continue;
                            }
                            if (!messageFingerprints.contains(getMessageFingerprint(msg))) {
                                messages.add(0, createMessageFromChatMessage(msg, serverIndex));
                                messageFingerprints.add(getMessageFingerprint(msg));
                                inserted++;
                            }
                        }
                        if (inserted > 0) {
                            currentSince = Math.min(currentSince, newSince);
                            sessionManager.updateFirstMessageIndex(currentSessionId, currentSince);
                            adapter.notifyDataSetChangedWithUpdate();
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Search jump load error", e);
                    } finally {
                        rvMessages.post(() -> scrollToSearchTarget(targetIndex));
                    }
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    searchJumpLoading = false;
                    hideLoadMoreHint();
                    if (seq != searchSeq) return;
                    Toast.makeText(ChatActivity.this,
                            getString(R.string.load_failed, error), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }
    
    /**
     * 更新搜索结果计数显示（当前第 n 个 / 共 m 个）
     * 未执行过搜索时留空；搜索无结果时显示 0/0
     */
    private void updateSearchCounter() {
        if (tvSearchCount == null) return;
        if (!searchPerformed) {
            tvSearchCount.setText("");
            return;
        }
        int cur = (searchResultCursor >= 0 && searchResultCursor < searchResultIndices.size())
                ? searchResultCursor + 1 : 0;
        tvSearchCount.setText(cur + "/" + searchResultIndices.size());
    }
    
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_SESSION_SETTINGS && resultCode == RESULT_OK && data != null) {
            String newProvider = data.getStringExtra(SessionSettingsActivity.RESULT_PROVIDER);
            String newModel = data.getStringExtra(SessionSettingsActivity.RESULT_MODEL);
            String newCwd = data.getStringExtra(SessionSettingsActivity.RESULT_CWD);
            String newTitle = data.getStringExtra(SessionSettingsActivity.RESULT_TITLE);
            String newEffort = data.getStringExtra(SessionSettingsActivity.RESULT_REASONING_EFFORT);
            String newAsrEngine = data.getStringExtra(SessionSettingsActivity.RESULT_ASR_ENGINE);
            
            updateSessionInfoFromResult(newProvider, newModel, newCwd, newTitle, newEffort, newAsrEngine);
        } else if (requestCode == REQUEST_VOICE_INPUT && resultCode == RESULT_OK && data != null) {
            ArrayList<String> results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (results != null && !results.isEmpty()) {
                // 系统识别回退同样走归一化：合并 CJK 之间的空格并补句末标点，
                // 然后按两侧字符决定与已有草稿之间是否插空格
                String text = VoiceTextNormalizer.normalizeFinal(results.get(0));
                String current = etMessage.getText().toString().trim();
                etMessage.setText(VoiceTextNormalizer.join(current, text));
                etMessage.setSelection(etMessage.length());
                etMessage.requestFocus();
            }
        } else if (requestCode == REQUEST_PICK_IMAGE) {
            uploadHelper.handleImageResult(resultCode, data);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        voiceHelper.handlePermissionResult(requestCode, grantResults,
                REQUEST_RECORD_AUDIO_PERMISSION, REQUEST_VOICE_INPUT, REQUEST_RECORD_AUDIO_PERMISSION);
    }

    @Override
    public void onBackPressed() {
        // 搜索模式下，返回键先退出搜索而不是关闭页面
        if (searchBar != null && searchBar.getVisibility() == View.VISIBLE) {
            exitSearchMode();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        // 释放底对齐监听器与延时任务，避免回调打到已销毁的视图上
        uninstallBottomAlignWatcher();
        bottomPinScheduled = false;
        // 先停止 SSE 订阅，避免回调在页面销毁后仍然触发
        stopStreamSubscription();
        if (streamHelper != null) {
            streamHelper.stop();
            streamHelper = null;
        }
        super.onDestroy();
        if (voiceHelper != null) {
            voiceHelper.destroy();
        }
        // 取消初始加载超时定时器（含首屏重试自己的兜底）
        if (initialLoadTimeoutHandler != null) {
            if (initialLoadTimeoutRunnable != null) {
                initialLoadTimeoutHandler.removeCallbacks(initialLoadTimeoutRunnable);
            }
            if (initialRetryTimeoutRunnable != null) {
                initialLoadTimeoutHandler.removeCallbacks(initialRetryTimeoutRunnable);
            }
        }
        initialRetryInFlight = false;
        initialLoadRetryPending = false;
        // 释放图片加载线程池与内存缓存（磁盘缓存保留，下次进入还能命中）
        if (imageLoader != null) {
            imageLoader.shutdown();
            imageLoader = null;
        }
    }
}

