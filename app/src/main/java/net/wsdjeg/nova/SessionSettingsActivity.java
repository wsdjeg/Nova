package net.wsdjeg.nova;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import com.google.android.material.card.MaterialCardView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 会话设置页面
 * 显示当前会话的 title、provider、model、cwd、上传路径和 token 用量，并允许从服务器获取可用的 provider/model 列表
 * 支持修改会话配置并调用 API 更新
 *
 * 模型列表延迟加载：chat.nvim 服务端的模型列表为异步加载，首次请求 GET /providers 时
 * 部分 provider 的 models 为空数组。选中此类 provider 时，model 下拉框显示占位项并
 * 静默轮询拉取，模型就绪后自动填充（不重置用户当前的选择）。
 *
 * 占位项下仍可保存：chat.nvim 的 HTTP API 支持在设置 provider 时省略 model，
 * 由服务端自动选用第一个可用模型。因此占位项不再拦截保存，而是仅提交 provider，
 * 保存成功后回读会话取得服务端实际选定的 model。
 *
 * 订阅配额（GET /quota）：provider 侧统计的滚动窗口额度（5h / 7d / 1m 等，
 * 窗口数量由 provider 自己声明 —— opencode_go 就同时声明 5h / 7d / 1m 三条），
 * 卡片按服务端返回的 meters 逐条渲染，不假设固定几条。
 * 与上面的 Token 用量是两套数据。配额只在本页面拉取 —— 进入页面时按当前
 * provider 拉一次，用户切换 provider 时强制重拉一次。聊天页与每次 LLM 回复
 * 完成后都不刷新：服务端已有 60s TTL，且额度随窗口缓慢变化，无需实时同步。
 */
public class SessionSettingsActivity extends AppCompatActivity {
    
    private static final String TAG = "SessionSettingsActivity";
    
    public static final String EXTRA_SESSION_ID = "session_id";
    public static final String EXTRA_ACCOUNT_ID = "account_id";
    public static final String EXTRA_PROVIDER = "provider";
    public static final String EXTRA_MODEL = "model";
    public static final String EXTRA_CWD = "cwd";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_REASONING_EFFORT = "reasoning_effort";
    
    // Result extras for returning data to caller
    public static final String RESULT_PROVIDER = "result_provider";
    public static final String RESULT_MODEL = "result_model";
    public static final String RESULT_CWD = "result_cwd";
    public static final String RESULT_TITLE = "result_title";
    public static final String RESULT_UPLOAD_PATH = "result_upload_path";
    public static final String RESULT_REASONING_EFFORT = "result_reasoning_effort";
    public static final String RESULT_ASR_ENGINE = "result_asr_engine";
    
    private Toolbar toolbar;
    private TextView tvSessionId;
    private ImageView btnCopySessionId;
    private EditText etTitle;
    private EditText etCwd;
    private EditText etUploadPath;
    private Spinner spinnerProvider;
    private Spinner spinnerModel;
    private Spinner spinnerReasoningEffort;
    private Spinner spinnerAsrEngine;
    private ProgressBar progressBar;
    private TextView tvStatus;
    
    // Token 用量卡片（卡片外壳是 MaterialCardView，与其它卡片外观一致）
    private MaterialCardView llTokenUsageCard;
    private TextView tvTokenTotal;
    private TextView tvTokenInput;
    private TextView tvTokenOutput;
    private TextView tvTokenCached;
    private TextView tvCacheHitBadge;
    private ProgressBar pbCacheHit;
    private LinearLayout llTokenCached;
    
    // 订阅配额区块（hidden 直到服务端确认该 provider 支持)
    private LinearLayout llQuota;
    private LinearLayout llQuotaMeters;
    private TextView tvQuotaStatus;
    private TextView tvQuotaAge;
    private ProgressBar pbQuotaRefresh;
    private ImageView btnQuotaRefresh;
    private ImageView ivQuotaUpdated;

    // AI 设置卡片头部（连接状态 Badge）
    private TextView tvAiStatusBadge;
    private ImageView ivProviderArrow;
    private ImageView ivModelArrow;
    private ImageView ivEffortArrow;
    // 每会话 ASR 引擎区块（GET /asr 的 engine_override=true 时才显示）
    private LinearLayout llAsrEngineSection;
    private ImageView ivAsrEngineArrow;

    // 配额刷新中标记：防止重复点击，同时驱动刷新按钮与加载圈的切换
    private boolean quotaRefreshing = false;
    
    private String sessionId;
    private String accountId;
    private String currentProvider;
    private String currentModel;
    // 思考强度（reasoning effort）：low / medium / high，空字符串表示 provider 默认
    private String currentReasoningEffort = "";
    private String cwd;
    private String title;
    private String originalCwd;  // 保存原始 cwd 用于比较
    private String originalTitle;  // 保存原始 title 用于比较
    private String originalUploadPath;  // 保存原始上传路径用于比较
    private String originalReasoningEffort = "";  // 保存原始思考强度用于比较
    private String pendingReasoningEffort = "";   // 本次待保存的思考强度（供收尾流程使用）

    // 每会话 ASR 引擎（服务端会话属性 asr_engine）：空字符串 = 跟随服务端默认 asr.engine
    private String currentAsrEngine = "";
    private String originalAsrEngine = "";
    private String pendingAsrEngine = "";
    // GET /asr 能力清单（null 表示尚未拿到 / 服务端不支持）：决定选择器是否可用
    private AsrCapabilities asrCapabilities;
    // 选择器候选引擎名：下标 0 恒为 ""（跟随服务端默认），其余来自 capabilities.engines
    private final List<String> asrEngineNames = new ArrayList<>();
    private ArrayAdapter<String> asrEngineAdapter;
    private boolean isInitializingAsrSpinner = false;

    // 思考强度选项：UI 文案对应 API 的 reasoning_effort 取值
    // 索引 0 为"默认"（清除，回落 provider 自身默认思考深度），其余对应 low/medium/high
    // 顺序必须与 initViews 中构建的 labels 数组严格一致
    private static final String[] EFFORT_TOKENS = {"", "low", "medium", "high"};
    
    private ApiClient apiClient;
    private SettingsManager settingsManager;
    private AccountManager accountManager;
    private SessionManager sessionManager;
    
    // Provider 和 Model 数据
    private List<Provider> providers;
    private Map<String, List<String>> providerModelsMap;  // provider -> models
    private List<String> providerNames;
    private List<String> currentModels;
    
    private ArrayAdapter<String> providerAdapter;
    private ArrayAdapter<String> modelAdapter;
    
    // Bridge 相关
    private static final String[] AVAILABLE_PLATFORMS = {
        "discord", "dingtalk", "lark", "slack", "telegram", "wecom", "weixin"
    };
    private Spinner spinnerBridgePlatform;
    private Button btnBridgeAdd;
    private LinearLayout llBridgeList;
    private TextView tvNoBridges;
    private Button btnUnbridgeAll;
    private List<String> currentBridges;
    private ArrayAdapter<String> bridgePlatformAdapter;
    
    private boolean isProviderLoaded = false;
    private boolean isInitializingSpinner = false;  // 标记正在初始化 spinner
    private int selectedProviderIndex = -1;
    private int selectedModelIndex = -1;
    
    // 模型列表延迟加载轮询（见类注释）
    private static final int MODELS_MAX_RETRY = 10;
    private static final long MODELS_RETRY_INTERVAL_MS = 2000L;
    private final Handler modelsRetryHandler = new Handler(Looper.getMainLooper());
    private int modelsRetryCount = 0;
    
    // 配额首次拉取重试：服务端 GET /quota 是异步上游请求，首次响应通常是
    // refreshing=true 且没有 meters，需要短延迟重试（见 QuotaApi 注释）
    private static final int QUOTA_MAX_RETRY = 3;
    private static final long QUOTA_RETRY_INTERVAL_MS = 1500L;
    private final Handler quotaRetryHandler = new Handler(Looper.getMainLooper());
    private int quotaRetryCount = 0;
    // 当前正在查询的 provider（重试时用，避免用过期 provider 覆盖 UI）
    private String quotaProvider = null;
    
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_session_settings);
        
        // 获取传入的参数
        sessionId = getIntent().getStringExtra(EXTRA_SESSION_ID);
        accountId = getIntent().getStringExtra(EXTRA_ACCOUNT_ID);
        // 从 Intent 获取初始值（备用）
        currentProvider = getIntent().getStringExtra(EXTRA_PROVIDER);
        currentModel = getIntent().getStringExtra(EXTRA_MODEL);
        currentReasoningEffort = getIntent().getStringExtra(EXTRA_REASONING_EFFORT);
        if (currentReasoningEffort == null) {
            currentReasoningEffort = "";
        }
        cwd = getIntent().getStringExtra(EXTRA_CWD);
        title = getIntent().getStringExtra(EXTRA_TITLE);
        
        if (sessionId == null || sessionId.isEmpty()) {
            Toast.makeText(this, getString(R.string.invalid_session_id), Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        
        settingsManager = new SettingsManager(this);
        accountManager = AccountManager.getInstance(this);
        sessionManager = new SessionManager(this);
        
        initViews();
        loadSessionInfo();
    }
    
    @Override
    protected void onDestroy() {
        super.onDestroy();
        cancelModelsRetry();
        cancelQuotaRetry();
    }
    
    private void initViews() {
        toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        getSupportActionBar().setTitle(R.string.title_session_settings);
        
        tvSessionId = findViewById(R.id.tv_session_id);
        btnCopySessionId = findViewById(R.id.btn_copy_session_id);
        etTitle = findViewById(R.id.et_title);
        etCwd = findViewById(R.id.et_cwd);
        etUploadPath = findViewById(R.id.et_upload_path);
        spinnerProvider = findViewById(R.id.spinner_provider);
        spinnerModel = findViewById(R.id.spinner_model);
        spinnerReasoningEffort = findViewById(R.id.spinner_reasoning_effort);
        spinnerAsrEngine = findViewById(R.id.spinner_asr_engine);
        ivAsrEngineArrow = findViewById(R.id.iv_asr_engine_arrow);
        llAsrEngineSection = findViewById(R.id.ll_asr_engine_section);
        progressBar = findViewById(R.id.progress_bar);
        tvStatus = findViewById(R.id.tv_status);
        
        llTokenUsageCard = findViewById(R.id.ll_token_usage_card);
        tvTokenTotal = findViewById(R.id.tv_token_total);
        tvTokenInput = findViewById(R.id.tv_token_input);
        tvTokenOutput = findViewById(R.id.tv_token_output);
        llTokenCached = findViewById(R.id.ll_token_cached);
        tvTokenCached = findViewById(R.id.tv_token_cached);
        tvCacheHitBadge = findViewById(R.id.tv_cache_hit_badge);
        pbCacheHit = findViewById(R.id.pb_cache_hit);
        
        llQuota = findViewById(R.id.ll_quota);
        llQuotaMeters = findViewById(R.id.ll_quota_meters);
        tvQuotaStatus = findViewById(R.id.tv_quota_status);
        tvQuotaAge = findViewById(R.id.tv_quota_age);
        pbQuotaRefresh = findViewById(R.id.pb_quota_refresh);
        btnQuotaRefresh = findViewById(R.id.btn_quota_refresh);
        ivQuotaUpdated = findViewById(R.id.iv_quota_updated);

        // AI 设置卡片头部 + 三个选择器的下拉箭头
        tvAiStatusBadge = findViewById(R.id.tv_ai_status_badge);
        ivProviderArrow = findViewById(R.id.iv_provider_arrow);
        ivModelArrow = findViewById(R.id.iv_model_arrow);
        ivEffortArrow = findViewById(R.id.iv_effort_arrow);
        
        // 初始化 Spinner adapters
        providerNames = new ArrayList<>();
        currentModels = new ArrayList<>();
        providerModelsMap = new HashMap<>();
        
        // Provider / Model 选择器共用同一份 item 布局，视觉完全一致
        // Provider 选择器只把"画出来的文字"换成展示名（display_name），
        // 列表里的数据仍是模块名 —— providerNames.get(position) 会被写进会话、
        // 提交给 PUT /session/:id/provider，并作为 GET /quota?provider= 的参数。
        providerAdapter = new ProviderLabelAdapter(this,
            R.layout.item_selector_spinner, providerNames,
            name -> settingsManager != null
                    ? settingsManager.getProviderDisplayName(accountId, name)
                    : name);
        providerAdapter.setDropDownViewResource(R.layout.item_selector_dropdown);
        spinnerProvider.setAdapter(providerAdapter);
        
        modelAdapter = new ArrayAdapter<>(this,
            R.layout.item_selector_spinner, currentModels);
        modelAdapter.setDropDownViewResource(R.layout.item_selector_dropdown);
        spinnerModel.setAdapter(modelAdapter);

        // 下拉箭头：点击等同于点击 Spinner（箭头本身不拦截触摸，交给 Spinner 处理）
        ivProviderArrow.setOnClickListener(v -> spinnerProvider.performClick());
        ivModelArrow.setOnClickListener(v -> spinnerModel.performClick());
        ivEffortArrow.setOnClickListener(v -> spinnerReasoningEffort.performClick());

        // 会话 ID 复制按钮：把完整 ID 放进剪贴板（界面上 ID 过长会中间省略）
        btnCopySessionId.setOnClickListener(v -> copySessionIdToClipboard());

        // 额度刷新按钮：独立触发一次强制拉取（force=true 跳过服务端 60s TTL）
        btnQuotaRefresh.setOnClickListener(v -> refreshQuota());

        // 连接状态初始为「未连接」，loadProviders 在途时会切到「检测中」
        setAiStatusDisconnected();
        
        // 思考强度 Spinner：索引 0 为"默认"（清除，回落 provider 自身默认），其余对应 low/medium/high
        String[] effortLabels = {
            getString(R.string.reasoning_effort_default),
            getString(R.string.reasoning_effort_low),
            getString(R.string.reasoning_effort_medium),
            getString(R.string.reasoning_effort_high)
        };
        ArrayAdapter<String> effortAdapter = new ArrayAdapter<>(this,
            R.layout.item_selector_spinner, new ArrayList<>(Arrays.asList(effortLabels)));
        effortAdapter.setDropDownViewResource(R.layout.item_selector_dropdown);
        spinnerReasoningEffort.setAdapter(effortAdapter);
        spinnerReasoningEffort.setSelection(0);
        
        spinnerReasoningEffort.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < EFFORT_TOKENS.length) {
                    currentReasoningEffort = EFFORT_TOKENS[position];
                }
            }
            
            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        
        // 每会话 ASR 引擎 Spinner：下标 0 恒为"跟随服务端默认"（""），
        // 其余项来自 GET /asr 的 engines[]（数据是引擎名，渲染换成 display_name）。
        // 图标/文字只在能力清单确认 engine_override=true 后才可见 —— 旧服务端
        // 不支持 ?engine=，选中了也不会生效，因此整块保持 GONE。
        asrEngineAdapter = new ProviderLabelAdapter(this,
            R.layout.item_selector_spinner, asrEngineNames,
            name -> {
                if (name == null || name.isEmpty()) {
                    return getString(R.string.asr_engine_default);
                }
                AsrEngine engine = asrCapabilities != null
                        ? asrCapabilities.findEngine(name) : null;
                if (engine == null) {
                    return name;
                }
                String label = engine.getDisplayName();
                return engine.isAvailable() ? label
                        : getString(R.string.asr_engine_unavailable_suffix, label);
            });
        asrEngineAdapter.setDropDownViewResource(R.layout.item_selector_dropdown);
        spinnerAsrEngine.setAdapter(asrEngineAdapter);
        asrEngineNames.add("");
        asrEngineAdapter.notifyDataSetChanged();
        spinnerAsrEngine.setSelection(0);
        
        spinnerAsrEngine.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (isInitializingAsrSpinner) return;
                if (position < 0 || position >= asrEngineNames.size()) return;
                currentAsrEngine = asrEngineNames.get(position);
            }
            
            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        
        ivAsrEngineArrow.setOnClickListener(v -> {
            if (llAsrEngineSection != null && llAsrEngineSection.getVisibility() == View.VISIBLE) {
                spinnerAsrEngine.performClick();
            }
        });
        
        // Provider 选择监听
        spinnerProvider.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                Log.d(TAG, "Provider onItemSelected: position=" + position + ", isProviderLoaded=" + isProviderLoaded + ", isInitializingSpinner=" + isInitializingSpinner);
                // 只有在数据加载完成、不在初始化、且用户手动选择不同的 provider 时才更新 model
                if (isProviderLoaded && !isInitializingSpinner && position >= 0 && position < providerNames.size()) {
                    // 检查是否是用户手动选择（position 与当前选中的不同）
                    if (position != selectedProviderIndex) {
                        String selectedProvider = providerNames.get(position);
                        // 当用户手动选择 provider 时，重置 model 为第一个
                        updateModelSpinner(selectedProvider, null);
                        selectedProviderIndex = position;
                        Log.d(TAG, "User selected different provider: " + selectedProvider);
                        // 配额是按 provider 统计的，切换 provider 时才需要重拉
                        // （force=true 跳过服务端 60s TTL，拿到该 provider 的最新快照）
                        loadQuota(selectedProvider, true);
                    }
                }
            }
            
            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        
        // Model 选择监听
        spinnerModel.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < currentModels.size()) {
                    selectedModelIndex = position;
                }
            }
            
            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        
        // Bridge 平台选择 Spinner
        spinnerBridgePlatform = findViewById(R.id.spinner_bridge_platform);
        btnBridgeAdd = findViewById(R.id.btn_bridge_add);
        llBridgeList = findViewById(R.id.ll_bridge_list);
        tvNoBridges = findViewById(R.id.tv_no_bridges);
        btnUnbridgeAll = findViewById(R.id.btn_unbridge_all);
        
        currentBridges = new ArrayList<>();
        bridgePlatformAdapter = new ArrayAdapter<>(this,
            R.layout.item_selector_spinner,
            new ArrayList<>(Arrays.asList(AVAILABLE_PLATFORMS)));
        bridgePlatformAdapter.setDropDownViewResource(R.layout.item_selector_dropdown);
        spinnerBridgePlatform.setAdapter(bridgePlatformAdapter);

        // 下拉箭头：点击等同点击 Spinner（与 Provider / Model 同款写法）
        ImageView ivBridgePlatformArrow = findViewById(R.id.iv_bridge_platform_arrow);
        ivBridgePlatformArrow.setOnClickListener(v -> spinnerBridgePlatform.performClick());
        
        btnBridgeAdd.setOnClickListener(v -> {
            int pos = spinnerBridgePlatform.getSelectedItemPosition();
            if (pos >= 0 && pos < AVAILABLE_PLATFORMS.length) {
                String platform = AVAILABLE_PLATFORMS[pos];
                if (currentBridges.contains(platform)) {
                    Toast.makeText(this, getString(R.string.bridge_already_bound, platform), Toast.LENGTH_SHORT).show();
                    return;
                }
                doBridge(platform);
            }
        });
        
        btnUnbridgeAll.setOnClickListener(v -> {
            if (currentBridges.isEmpty()) {
                return;
            }
            doUnbridgeAll();
        });
    }
    
    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.session_settings_menu, menu);
        return true;
    }
    
    /**
     * 复制会话 ID 到剪贴板。
     *
     * 界面上 ID 过长时会中间省略（ellipsize="middle"），这里始终复制完整值，
     * 因此不能直接用 tvSessionId.getText()。
     */
    private void copySessionIdToClipboard() {
        if (sessionId == null || sessionId.isEmpty()) {
            return;
        }
        ClipboardManager clipboard =
                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) {
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.session_id_caption), sessionId));
        Toast.makeText(this, getString(R.string.session_id_copied), Toast.LENGTH_SHORT).show();
    }
    
    private void loadSessionInfo() {
        // 显示会话基本信息
        // 会话 ID：标签已是独立一行（session_id_caption），这里只放裸 ID，
        // 过长时由 TextView 的 ellipsize="middle" 中间省略，复制按钮始终取完整值。
        tvSessionId.setText(sessionId != null ? sessionId : "");
        etCwd.setText(cwd != null ? cwd : "");
        etTitle.setText(title != null ? title : "");
        originalCwd = cwd;
        originalTitle = title;
        // 思考强度：先用 Intent 带入的值，服务器返回后覆盖
        originalReasoningEffort = currentReasoningEffort != null ? currentReasoningEffort : "";
        setEffortSelection(originalReasoningEffort);
        
        // 加载本地保存的上传路径
        String uploadPath = settingsManager.getDefaultUploadPath(sessionId);
        etUploadPath.setText(uploadPath != null ? uploadPath : "");
        originalUploadPath = uploadPath != null ? uploadPath : "";
        
        // 先用本地缓存的会话数据初始化用量显示（服务器数据到达后覆盖）
        Session localSession = sessionManager.getSession(sessionId);
        updateUsageDisplay(localSession);
        
        // 获取账号信息并创建 ApiClient
        Account account = null;
        if (accountId != null && !accountId.isEmpty()) {
            account = accountManager.getAccountById(accountId);
        }
        if (account == null) {
            account = accountManager.getActiveAccount();
        }
        
        if (account == null) {
            tvStatus.setText(getString(R.string.no_account_info));
            setAiStatusDisconnected();
            return;
        }
        
        apiClient = new ApiClient(account.getUrl(), account.getApiKey());
        
        // 从服务器获取当前会话的最新信息
        fetchSessionFromServer();
    }
    
    /**
     * 从服务器获取当前会话的最新信息
     */
    private void fetchSessionFromServer() {
        progressBar.setVisibility(View.VISIBLE);
        tvStatus.setText(getString(R.string.getting_session_info));
        
        // 使用新的 getSession API 直接获取单个会话
        apiClient.getSession(sessionId, accountId, new ApiClient.SessionCallback() {
            @Override
            public void onSuccess(Session session) {
                runOnUiThread(() -> {
                    // 从服务器获取最新的 provider/model/cwd/title
                    currentProvider = session.getProvider();
                    currentModel = session.getModel();
                    cwd = session.getCwd();
                    title = session.getTitle();
                    originalCwd = cwd;
                    originalTitle = title;
                    // 思考强度以服务器为准（本地缓存可能落后）
                    originalReasoningEffort = session.getReasoningEffort();
                    setEffortSelection(originalReasoningEffort);
                    // 每会话 ASR 引擎同样以服务器为准（'' = 跟随服务端默认）
                    originalAsrEngine = session.getAsrEngine();
                    currentAsrEngine = originalAsrEngine;
                    
                    // 更新显示
                    etCwd.setText(cwd != null ? cwd : "");
                    etTitle.setText(title != null ? title : "");
                    
                    // 更新 Token 用量显示（服务器最新数据）
                    updateUsageDisplay(session);
                    
                    Log.d(TAG, "Session from server: provider=" + currentProvider + ", model=" + currentModel + ", cwd=" + cwd + ", title=" + title);
                    
                    // 更新本地 SessionManager
                    Session localSession = sessionManager.getSession(sessionId);
                    if (localSession != null) {
                        localSession.setProvider(currentProvider);
                        localSession.setModel(currentModel);
                        localSession.setCwd(cwd);
                        localSession.setTitle(title);
                        localSession.setReasoningEffort(originalReasoningEffort);
                        localSession.setAsrEngine(originalAsrEngine);
                        localSession.setUsageTotalTokens(session.getUsageTotalTokens());
                        localSession.setUsagePromptTokens(session.getUsagePromptTokens());
                        localSession.setUsageCompletionTokens(session.getUsageCompletionTokens());
                        localSession.setUsageCachedTokens(session.getUsageCachedTokens());
                        sessionManager.updateSession(localSession);
                    }
                    
                    // 加载 providers 列表
                    loadProviders();
                    // 加载 bridge 列表
                    loadBridges();
                    // 加载 ASR 能力清单（GET /asr，决定每会话引擎选择器是否可用）
                    loadAsrCapabilities();
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    progressBar.setVisibility(View.GONE);
                    tvStatus.setText(getString(R.string.get_session_info_failed, error));
                    
                    // 使用本地 session 信息备用
                    Session localSession = sessionManager.getSession(sessionId);
                    if (localSession != null) {
                        currentProvider = localSession.getProvider();
                        currentModel = localSession.getModel();
                        cwd = localSession.getCwd();
                        title = localSession.getTitle();
                        originalCwd = cwd;
                        originalTitle = title;
                        // 离线降级：思考强度回落到本地缓存值
                        originalReasoningEffort = localSession.getReasoningEffort();
                        setEffortSelection(originalReasoningEffort);
                        // 每会话 ASR 引擎同样回落到本地缓存（'' = 跟随服务端默认）
                        originalAsrEngine = localSession.getAsrEngine();
                        currentAsrEngine = originalAsrEngine;
                        etCwd.setText(cwd != null ? cwd : "");
                        etTitle.setText(title != null ? title : "");
                        // 用本地缓存的用量数据备用显示
                        updateUsageDisplay(localSession);
                        loadProviders();
                        loadBridges();
                        loadAsrCapabilities();
                    }
                });
            }
        });
    }
    
    /**
     * 更新 Token 用量卡片
     *
     * 数据全部来自当前会话的真实统计，格式化沿用会话列表的 k/M 紧凑单位
     * （Session.formatTokens），缓存命中率沿用 Session.getUsageCacheHitPercent()，
     * 本方法只负责呈现，不参与任何计算。
     *
     * 总量为 0 时整张卡片隐藏（新会话或服务器未返回数据）；缓存命中为 0 时
     * 隐藏缓存命中行（含进度条），此时徽标显示 0%，不伪造任何数值。
     */
    private void updateUsageDisplay(Session session) {
        if (session == null || session.getUsageTotalTokens() <= 0) {
            llTokenUsageCard.setVisibility(View.GONE);
            return;
        }
        
        tvTokenTotal.setText(Session.formatTokens(session.getUsageTotalTokens()));
        tvTokenInput.setText(Session.formatTokens(session.getUsagePromptTokens()));
        tvTokenOutput.setText(Session.formatTokens(session.getUsageCompletionTokens()));
        
        // 缓存命中率：顶部徽标 + 进度条共用同一份计算结果
        int cachePct = session.getUsageCacheHitPercent();
        tvCacheHitBadge.setText(getString(R.string.token_usage_cache_hit_rate, cachePct + "%"));
        
        if (session.getUsageCachedTokens() > 0) {
            llTokenCached.setVisibility(View.VISIBLE);
            tvTokenCached.setText(Session.formatTokens(session.getUsageCachedTokens()));
            pbCacheHit.setProgress(cachePct);
        } else {
            llTokenCached.setVisibility(View.GONE);
            pbCacheHit.setProgress(0);
        }
        
        llTokenUsageCard.setVisibility(View.VISIBLE);
    }
    
    // ==================== 订阅配额（GET /quota） ====================
    
    /**
     * 拉取并渲染某个 provider 的订阅配额
     *
     * 只在两个时机调用：进入本页（当前 provider）与用户手动切换 provider。
     * 聊天页与每条 LLM 回复完成后都不刷新 —— 配额随订阅窗口缓慢变化，
     * 服务端已有 60s TTL，重复请求没有意义。
     *
     * @param provider provider 名称；null / 空串时取消重试并隐藏区块
     * @param force    true 时跳过服务端 TTL，用于用户主动切换 provider
     */
    private void loadQuota(String provider, boolean force) {
        cancelQuotaRetry();
        
        if (apiClient == null || provider == null || provider.isEmpty()) {
            llQuota.setVisibility(View.GONE);
            setQuotaRefreshing(false);
            return;
        }
        quotaProvider = provider;
        
        // 进入页面先给出占位提示，避免区块从无到有的跳动
        llQuota.setVisibility(View.VISIBLE);
        if (llQuotaMeters.getChildCount() == 0) {
            showQuotaStatus(getString(R.string.quota_loading));
        }
        // 强制拉取（切换 provider / 手动刷新）时按钮原地换成加载圈
        if (force) {
            setQuotaRefreshing(true);
        }
        
        apiClient.getQuota(provider, force, new ApiClient.QuotaCallback() {
            @Override
            public void onSuccess(Map<String, ProviderQuota> quotas) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    // 响应回来时用户可能已切换到别的 provider，丢弃过期结果
                    if (!provider.equals(quotaProvider)) {
                        return;
                    }
                    ProviderQuota quota = quotas.get(provider);
                    if (quota == null) {
                        // 服务端没有返回该 provider：旧版本或未支持
                        renderUnsupported();
                        return;
                    }
                    if (!quota.isSupported()) {
                        renderUnsupported();
                        return;
                    }
                    // 异步上游请求：首次响应通常 refreshing=true 且还没有数值
                    if (!quota.hasData() && quota.isRefreshing()) {
                        scheduleQuotaRetry(provider);
                        return;
                    }
                    quotaRetryCount = 0;
                    renderQuota(quota);
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    if (!provider.equals(quotaProvider)) {
                        return;
                    }
                    Log.w(TAG, "loadQuota failed: " + error);
                    setQuotaRefreshing(false);
                    // 旧版服务端没有 /quota（404）：不显示配额区块，避免误报错误
                    if (error.contains("404")) {
                        llQuota.setVisibility(View.GONE);
                        return;
                    }
                    llQuota.setVisibility(View.VISIBLE);
                    showQuotaStatus(getString(R.string.quota_failed));
                });
            }
        });
    }
    
    /**
     * 首次拉取未拿到数值时短延迟重试（服务端 60s TTL 会让后续请求变便宜）
     */
    private void scheduleQuotaRetry(final String provider) {
        if (apiClient == null || isFinishing() || isDestroyed()) {
            return;
        }
        if (quotaRetryCount >= QUOTA_MAX_RETRY) {
            Log.d(TAG, "Quota retry exhausted for provider: " + provider);
            if (provider.equals(quotaProvider)) {
                setQuotaRefreshing(false);
                showQuotaStatus(getString(R.string.quota_failed));
            }
            return;
        }
        quotaRetryCount++;
        llQuota.setVisibility(View.VISIBLE);
        showQuotaStatus(getString(R.string.quota_loading));
        quotaRetryHandler.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            if (!provider.equals(quotaProvider)) {
                return;
            }
            fetchQuotaSilently(provider);
        }, QUOTA_RETRY_INTERVAL_MS);
    }
    
    /**
     * 静默重试一次配额（不清空已有进度条）
     */
    private void fetchQuotaSilently(final String provider) {
        if (apiClient == null) {
            return;
        }
        apiClient.getQuota(provider, false, new ApiClient.QuotaCallback() {
            @Override
            public void onSuccess(Map<String, ProviderQuota> quotas) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || !provider.equals(quotaProvider)) {
                        return;
                    }
                    ProviderQuota quota = quotas.get(provider);
                    if (quota == null || !quota.isSupported()) {
                        renderUnsupported();
                        return;
                    }
                    if (!quota.hasData() && quota.isRefreshing()) {
                        scheduleQuotaRetry(provider);
                        return;
                    }
                    quotaRetryCount = 0;
                    renderQuota(quota);
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || !provider.equals(quotaProvider)) {
                        return;
                    }
                    Log.w(TAG, "fetchQuotaSilently failed: " + error);
                    if (error.contains("404")) {
                        llQuota.setVisibility(View.GONE);
                        setQuotaRefreshing(false);
                        return;
                    }
                    scheduleQuotaRetry(provider);
                });
            }
        });
    }
    
    private void cancelQuotaRetry() {
        quotaRetryHandler.removeCallbacksAndMessages(null);
        quotaRetryCount = 0;
    }
    
    /**
     * 该 provider 不支持配额（未声明 usage）：整块隐藏
     */
    private void renderUnsupported() {
        llQuota.setVisibility(View.GONE);
        llQuotaMeters.removeAllViews();
        tvQuotaStatus.setVisibility(View.GONE);
        hideQuotaAge();
        setQuotaRefreshing(false);
    }
    
    /**
     * 渲染账户计量快照：订阅窗口每个一行（图标 + 标签 + 进度条 + 百分比），
     * 余额一行（钱包图标 + 标签 + 金额）。
     *
     * 两类计量可以只出现其一（订阅型 provider 只报窗口，按量付费 key 只报余额），
     * 也可以同时出现，因此判空用 hasData()（任一非空）而不是 hasMeters()。
     *
     * 进度条填充固定为绿色（quota_meter_progress），阈值告警体现在百分比文字上
     * （<70% 常规 / <90% 橙 / ≥90% 红）。
     * percent 的方向（已用 / 剩余）不做假设，原样呈现，与 Neovim 标题栏一致。
     */
    private void renderQuota(ProviderQuota quota) {
        setQuotaRefreshing(false);
        llQuota.setVisibility(View.VISIBLE);
        llQuotaMeters.removeAllViews();
        
        if (!quota.hasData()) {
            // 没有数值：可能是拉取失败，也可能是服务端暂无数据
            showQuotaStatus(getString(quota.isFailed()
                    ? R.string.quota_failed : R.string.quota_loading));
            hideQuotaAge();
            return;
        }
        
        tvQuotaStatus.setVisibility(View.GONE);
        
        for (QuotaMeter meter : quota.getMeters()) {
            View row = getLayoutInflater().inflate(R.layout.item_quota_meter, llQuotaMeters, false);
            ImageView ivIcon = row.findViewById(R.id.iv_meter_icon);
            TextView tvLabel = row.findViewById(R.id.tv_meter_label);
            ProgressBar pbMeter = row.findViewById(R.id.pb_meter);
            TextView tvPercent = row.findViewById(R.id.tv_meter_percent);
            
            // 窗口图标：按窗口名区分（5h → 时钟，7d / 1m → 日历）
            ivIcon.setImageResource(meterIcon(meter.getLabel()));
            tvLabel.setText(getString(R.string.quota_window_label, meter.getLabel()));
            pbMeter.setProgress(meter.getPercent());
            tvPercent.setText(meter.getPercent() + "%");
            // 超过阈值时用文字颜色提示，不改变任何额度数值的含义
            tvPercent.setTextColor(quotaColor(meter.getPercent()));
            
            llQuotaMeters.addView(row);
        }
        
        // 账户余额：与窗口行并列，金额保留服务端给的字符串（"110.00"），
        // 因此不转数值、不做格式化，行宽不会随数值变化而抖动
        if (quota.hasBalance()) {
            llQuotaMeters.addView(buildBalanceRow(quota.getBalance()));
        }
        
        // 上一次拉取失败但仍保留了旧数值：明确标注，避免误当成实时数据
        if (quota.isFailed()) {
            showQuotaStatus(getString(R.string.quota_stale));
        }
        
        // 快照年龄：服务端给出 age_ms 时提示数据新鲜度
        if (quota.getAgeMs() >= 0) {
            long seconds = quota.getAgeMs() / 1000L;
            if (seconds >= 60) {
                tvQuotaAge.setText(getString(R.string.quota_age_minutes, (int) (seconds / 60L)));
            } else {
                tvQuotaAge.setText(getString(R.string.quota_age_seconds, (int) seconds));
            }
            tvQuotaAge.setVisibility(View.VISIBLE);
            ivQuotaUpdated.setVisibility(View.VISIBLE);
        } else {
            hideQuotaAge();
        }
    }
    
    /**
     * 构造账户余额行：钱包图标 + 标签 + 金额，副行显示赠送 / 充值明细。
     *
     * 金额与明细里的数值都用服务端原样字符串（"110.00"），不转 float ——
     * 解析成数值会丢掉末尾的 0，读数会随数值在等宽列里左右抖动。
     *
     * available=false 是 provider 直给的状态（DeepSeek：调用会被 402 拒绝），
     * 不由金额推导，因此金额仍照常显示，只把副行换成不可用提示并染成告警色。
     */
    private View buildBalanceRow(QuotaBalance balance) {
        View row = getLayoutInflater().inflate(R.layout.item_quota_balance, llQuotaMeters, false);
        TextView tvAmount = row.findViewById(R.id.tv_balance_amount);
        TextView tvDetail = row.findViewById(R.id.tv_balance_detail);
        
        tvAmount.setText(balance.format());
        tvAmount.setTextColor(balance.isAvailable()
                ? getColor(R.color.text_primary) : getColor(R.color.error));
        
        if (!balance.isAvailable()) {
            tvDetail.setText(getString(R.string.quota_balance_unavailable));
            tvDetail.setTextColor(getColor(R.color.error));
            tvDetail.setVisibility(View.VISIBLE);
            return row;
        }
        
        // 副行：赠送 / 充值两个分量都是可选的，服务端不给就不打印
        StringBuilder detail = new StringBuilder();
        if (balance.hasGranted()) {
            detail.append(getString(R.string.quota_balance_granted,
                    balance.formatAmount(balance.getGranted())));
        }
        if (balance.hasToppedUp()) {
            if (detail.length() > 0) {
                detail.append(" · ");
            }
            detail.append(getString(R.string.quota_balance_topped_up,
                    balance.formatAmount(balance.getToppedUp())));
        }
        if (detail.length() > 0) {
            tvDetail.setText(detail.toString());
            tvDetail.setVisibility(View.VISIBLE);
        } else {
            tvDetail.setVisibility(View.GONE);
        }
        return row;
    }
    
    /**
     * 隐藏数据更新时间（服务端未给出 age_ms）。
     * 只隐藏图标与文字，刷新按钮必须始终可用。
     */
    private void hideQuotaAge() {
        tvQuotaAge.setVisibility(View.GONE);
        ivQuotaUpdated.setVisibility(View.GONE);
    }
    
    /**
     * 窗口图标：按窗口名的时长单位区分 —— 小时窗（5h / hour）用时钟，
     * 天 / 周 / 月窗（7d / 1w / 1m / month）用日历。
     *
     * 注意 "month" 里也含字母 h，所以判小时必须排除 month，
     * 否则月窗会被误判成小时窗；没有任何时长单位时回落到日历。
     */
    private int meterIcon(String label) {
        if (label == null) {
            return R.drawable.ic_quota_calendar;
        }
        String lower = label.toLowerCase();
        boolean isHourWindow = lower.contains("h") && !lower.contains("month");
        return isHourWindow ? R.drawable.ic_quota_clock : R.drawable.ic_quota_calendar;
    }
    
    /**
     * 刷新中：按钮换成加载圈（占同一位置，避免布局跳动），并阻断重复点击
     */
    private void setQuotaRefreshing(boolean refreshing) {
        quotaRefreshing = refreshing;
        if (pbQuotaRefresh == null || btnQuotaRefresh == null) {
            return;
        }
        pbQuotaRefresh.setVisibility(refreshing ? View.VISIBLE : View.GONE);
        btnQuotaRefresh.setVisibility(refreshing ? View.INVISIBLE : View.VISIBLE);
        btnQuotaRefresh.setEnabled(!refreshing);
    }
    
    /**
     * 手动刷新配额：独立刷新按钮触发
     *
     * force=true 跳过服务端 60s TTL，拿到该 provider 的最新快照；
     * 已有的进度条保留在界面上，不因刷新而清空（避免闪烁）。
     */
    private void refreshQuota() {
        if (quotaRefreshing) {
            return;
        }
        String provider = quotaProvider != null && !quotaProvider.isEmpty()
                ? quotaProvider : currentProvider;
        if (apiClient == null || provider == null || provider.isEmpty()) {
            return;
        }
        loadQuota(provider, true);
    }
    
    private void showQuotaStatus(String text) {
        tvQuotaStatus.setText(text);
        tvQuotaStatus.setVisibility(View.VISIBLE);
    }
    
    /**
     * 配额百分比文字颜色：<70% 常规 / <90% 橙 / ≥90% 红
     */
    private int quotaColor(int percent) {
        if (percent >= 90) {
            return getColor(R.color.error);
        }
        if (percent >= 70) {
            return getColor(R.color.warning);
        }
        return getColor(R.color.text_primary);
    }

    // ==================== AI 设置卡片：Provider 连接状态 Badge ====================

    /** 连接状态：已连接（provider 列表拉取成功） */
    private void setAiStatusConnected() {
        setAiStatusBadge(getString(R.string.ai_status_connected),
                R.color.ai_status_connected_bg, R.color.ai_status_connected_text);
    }

    /** 连接状态：未连接（无账号 / 尚未开始检测） */
    private void setAiStatusDisconnected() {
        setAiStatusBadge(getString(R.string.ai_status_disconnected),
                R.color.ai_status_disconnected_bg, R.color.ai_status_disconnected_text);
    }

    /** 连接状态：检测中（请求在途） */
    private void setAiStatusChecking() {
        setAiStatusBadge(getString(R.string.ai_status_checking),
                R.color.ai_status_checking_bg, R.color.ai_status_checking_text);
    }

    /** 连接状态：连接异常（provider 列表拉取失败） */
    private void setAiStatusError() {
        setAiStatusBadge(getString(R.string.ai_status_error),
                R.color.ai_status_error_bg, R.color.ai_status_error_text);
    }

    /**
     * 渲染连接状态 Badge：同一个 drawable 用 tint 着色，文案与配色由调用方给出
     */
    private void setAiStatusBadge(String text, int bgColorRes, int textColorRes) {
        if (tvAiStatusBadge == null) {
            return;
        }
        tvAiStatusBadge.setText(text);
        tvAiStatusBadge.setBackgroundTintList(
                ColorStateList.valueOf(getColor(bgColorRes)));
        tvAiStatusBadge.setTextColor(getColor(textColorRes));
    }
    
    /**
     * 加载 providers 列表
     */
    private void loadProviders() {
        progressBar.setVisibility(View.VISIBLE);
        tvStatus.setText(getString(R.string.loading_providers));
        // provider 列表请求在途：连接状态先置为检测中，结果回来后再切换
        setAiStatusChecking();
        
        apiClient.getProviders(new ApiClient.ProvidersCallback() {
            @Override
            public void onSuccess(List<Provider> providersList) {
                runOnUiThread(() -> {
                    progressBar.setVisibility(View.GONE);
                    tvStatus.setText("");
                    setAiStatusConnected();
                    
                    providers = providersList;
                    providerNames.clear();
                    providerModelsMap.clear();
                    
                    for (Provider provider : providers) {
                        providerNames.add(provider.name);
                        providerModelsMap.put(provider.name, provider.models);
                    }
                    
                    // 顺手刷新该账号的展示名缓存：本页已经拿到 display_name，
                    // 会话列表 / 聊天页顶部就能直接复用，不必各自再请求一次
                    if (settingsManager != null) {
                        settingsManager.saveProviderDisplayNames(accountId,
                                Provider.toDisplayNameMap(providers));
                    }
                    
                    providerAdapter.notifyDataSetChanged();
                    
                    // 设置当前 provider/model
                    setCurrentProviderModel();
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    progressBar.setVisibility(View.GONE);
                    tvStatus.setText(getString(R.string.load_providers_failed, error));
                    setAiStatusError();
                    
                    // 使用默认的 provider/model 显示
                    providerNames.clear();
                    if (currentProvider != null && !currentProvider.isEmpty()) {
                        providerNames.add(currentProvider);
                    }
                    providerAdapter.notifyDataSetChanged();
                    
                    currentModels.clear();
                    if (currentModel != null && !currentModel.isEmpty()) {
                        currentModels.add(currentModel);
                    }
                    modelAdapter.notifyDataSetChanged();
                    
                    // 即使加载失败，也设置当前值
                    if (currentModel != null && !currentModel.isEmpty()) {
                        selectedModelIndex = 0;
                    }
                    if (currentProvider != null && !currentProvider.isEmpty()) {
                        selectedProviderIndex = 0;
                    }
                    
                    isProviderLoaded = true;
                    
                    // providers 加载失败不影响配额：配额只需要 provider 名字
                    loadQuota(currentProvider, false);
                });
            }
        });
    }
    
    /**
     * 设置当前的 provider 和 model
     */
    private void setCurrentProviderModel() {
        // 标记正在初始化，避免监听器干扰
        isInitializingSpinner = true;
        
        Log.d(TAG, "setCurrentProviderModel: provider=" + currentProvider + ", model=" + currentModel);
        
        if (currentProvider != null && !currentProvider.isEmpty()) {
            int providerIndex = providerNames.indexOf(currentProvider);
            if (providerIndex >= 0) {
                selectedProviderIndex = providerIndex;
                spinnerProvider.setSelection(providerIndex);
                
                // 更新 model spinner 并选择正确的 model
                updateModelSpinner(currentProvider, currentModel);
                
                Log.d(TAG, "Set provider to index " + providerIndex + ": " + currentProvider);
                Log.d(TAG, "Set model to: " + currentModel);
            } else {
                // 当前 provider 不在列表中，添加到开头
                providerNames.add(0, currentProvider);
                List<String> models = new ArrayList<>();
                if (currentModel != null && !currentModel.isEmpty()) {
                    models.add(currentModel);
                }
                providerModelsMap.put(currentProvider, models);
                providerAdapter.notifyDataSetChanged();
                
                selectedProviderIndex = 0;
                spinnerProvider.setSelection(0);
                updateModelSpinner(currentProvider, currentModel);
                
                Log.d(TAG, "Added missing provider: " + currentProvider);
            }
        }
        
        // 初始化完成
        // 注意：必须先设置 isProviderLoaded = true，再设置 isInitializingSpinner = false
        // 这样可以确保在两个标志位切换之间不会有监听器被触发
        isProviderLoaded = true;
        isInitializingSpinner = false;
        
        // 进入页面时按当前 provider 拉一次配额（非强制，服务端 TTL 内的快照直接复用）
        loadQuota(currentProvider, false);
        
        Log.d(TAG, "setCurrentProviderModel done: isProviderLoaded=" + isProviderLoaded + ", isInitializingSpinner=" + isInitializingSpinner);
    }
    
    /**
     * 更新 Model Spinner
     * @param providerName provider 名称
     * @param selectModel 要选择的 model，如果为 null 则选择第一个
     *
     * 服务端模型列表为延迟加载：首次请求 /providers 时部分 provider 的 models 为空数组。
     * 列表为空时显示占位项并静默轮询拉取，模型就绪后自动填充。
     */
    private void updateModelSpinner(String providerName, String selectModel) {
        // 取消进行中的模型轮询（用户可能已切换 provider）
        cancelModelsRetry();
        
        List<String> models = providerModelsMap.get(providerName);
        currentModels.clear();
        if (models != null) {
            currentModels.addAll(models);
        }
        
        if (currentModels.isEmpty()) {
            if (selectModel != null && !selectModel.isEmpty()) {
                // 列表为空但有已保存的 model，先显示它，同时后台拉取完整列表
                currentModels.add(selectModel);
                modelAdapter.notifyDataSetChanged();
                spinnerModel.setSelection(0);
                selectedModelIndex = 0;
                scheduleModelsRetry(providerName, MODELS_RETRY_INTERVAL_MS);
            } else {
                // 模型列表延迟加载中：显示占位项并立即轮询
                currentModels.add(getString(R.string.models_loading));
                modelAdapter.notifyDataSetChanged();
                spinnerModel.setSelection(0);
                selectedModelIndex = 0;
                scheduleModelsRetry(providerName, 0);
            }
            return;
        }
        
        modelAdapter.notifyDataSetChanged();
        
        // 选择指定的 model 或第一个
        if (selectModel != null && !selectModel.isEmpty()) {
            int modelIndex = currentModels.indexOf(selectModel);
            if (modelIndex >= 0) {
                spinnerModel.setSelection(modelIndex);
                selectedModelIndex = modelIndex;
                Log.d(TAG, "Model spinner set to index " + modelIndex + ": " + selectModel);
            } else {
                // 如果找不到指定的 model，添加到列表并选择
                currentModels.add(0, selectModel);
                modelAdapter.notifyDataSetChanged();
                spinnerModel.setSelection(0);
                selectedModelIndex = 0;
                Log.d(TAG, "Model not found in list, added and set to index 0: " + selectModel);
            }
        } else {
            spinnerModel.setSelection(0);
            selectedModelIndex = 0;
            Log.d(TAG, "Model spinner set to first (selectModel is null)");
        }
    }
    
    /**
     * 静默重新拉取 providers，只合并各 provider 的 models 数据，不重置用户当前的选择
     * 用于服务端模型列表延迟加载的场景
     */
    private void fetchModelsSilently(final String providerName) {
        if (apiClient == null) {
            return;
        }
        apiClient.getProviders(new ApiClient.ProvidersCallback() {
            @Override
            public void onSuccess(List<Provider> providersList) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    boolean hasModels = false;
                    for (Provider p : providersList) {
                        if (p.models != null && !p.models.isEmpty()) {
                            providerModelsMap.put(p.name, p.models);
                            if (providerName != null && providerName.equals(p.name)) {
                                hasModels = true;
                            }
                        }
                    }
                    if (!hasModels) {
                        // 模型仍未就绪，继续轮询
                        scheduleModelsRetry(providerName, MODELS_RETRY_INTERVAL_MS);
                        return;
                    }
                    modelsRetryCount = 0;
                    // 仅当轮询目标仍是当前选中的 provider 时刷新，避免覆盖用户已切换的选择
                    if (selectedProviderIndex >= 0 && selectedProviderIndex < providerNames.size()
                            && providerName.equals(providerNames.get(selectedProviderIndex))) {
                        String preserveModel = null;
                        if (selectedModelIndex >= 0 && selectedModelIndex < currentModels.size()) {
                            String m = currentModels.get(selectedModelIndex);
                            if (!getString(R.string.models_loading).equals(m)) {
                                preserveModel = m;
                            }
                        }
                        updateModelSpinner(providerName, preserveModel);
                        Log.d(TAG, "Models loaded for provider: " + providerName);
                    }
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    // 网络错误时静默继续轮询
                    scheduleModelsRetry(providerName, MODELS_RETRY_INTERVAL_MS);
                });
            }
        });
    }
    
    private void scheduleModelsRetry(final String providerName, long delayMs) {
        if (apiClient == null || isFinishing() || isDestroyed()) {
            return;
        }
        if (modelsRetryCount >= MODELS_MAX_RETRY) {
            Log.d(TAG, "Models retry exhausted for provider: " + providerName);
            return;
        }
        modelsRetryCount++;
        modelsRetryHandler.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            fetchModelsSilently(providerName);
        }, delayMs);
    }
    
    private void cancelModelsRetry() {
        modelsRetryHandler.removeCallbacksAndMessages(null);
        modelsRetryCount = 0;
    }
    
    /**
     * 根据 reasoning_effort 取值同步 Spinner 选中项
     * @param effort "low" / "medium" / "high"，其他取值（含空串）一律回落到"默认"
     */
    private void setEffortSelection(String effort) {
        String normalized = effort != null ? effort.trim().toLowerCase() : "";
        int index = 0;
        for (int i = 0; i < EFFORT_TOKENS.length; i++) {
            if (EFFORT_TOKENS[i].equals(normalized)) {
                index = i;
                break;
            }
        }
        spinnerReasoningEffort.setSelection(index);
        currentReasoningEffort = EFFORT_TOKENS[index];
    }
    
    // ==================== 每会话 ASR 引擎（GET / PUT /session/:id/asr） ====================
    
    /**
     * 拉取服务端 ASR 能力清单（GET /asr），据 engine_override 决定是否显示选择器
     *
     * 旧版服务端没有该端点（404），或 engine_override=false（服务端忽略 ?engine=）时
     * 整节保持 GONE：选择了也不会生效，不该给用户假的控制力。
     */
    private void loadAsrCapabilities() {
        if (apiClient == null) {
            return;
        }
        apiClient.getAsrCapabilities(new ApiClient.AsrCapabilitiesCallback() {
            @Override
            public void onSuccess(AsrCapabilities capabilities) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    asrCapabilities = capabilities;
                    if (capabilities == null || !capabilities.isEngineOverride()) {
                        // 服务端不支持 ?engine=：整节隐藏
                        if (llAsrEngineSection != null) {
                            llAsrEngineSection.setVisibility(View.GONE);
                        }
                        return;
                    }
                    rebuildAsrEngineSpinner();
                    if (llAsrEngineSection != null) {
                        llAsrEngineSection.setVisibility(View.VISIBLE);
                    }
                });
            }
            
            @Override
            public void onError(int httpCode, String error) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    Log.w(TAG, "loadAsrCapabilities failed: " + httpCode + " " + error);
                    // 404（旧服务端）/ 网络错误：不显示选择器，不影响其它设置
                    if (llAsrEngineSection != null) {
                        llAsrEngineSection.setVisibility(View.GONE);
                    }
                });
            }
        });
    }
    
    /**
     * 用能力清单重建引擎选择器：下标 0 恒为 ""（跟随服务端默认），
     * 其余按服务端顺序列出；并同步当前会话的 asrEngine 选中项。
     *
     * 服务端返回的 asrEngine 可能不在清单里（引擎被卸载了）：追加到末尾并保留，
     * 不静默改成"默认"，否则用户一保存就把服务端设置覆盖掉了。
     */
    private void rebuildAsrEngineSpinner() {
        isInitializingAsrSpinner = true;
        asrEngineNames.clear();
        asrEngineNames.add("");
        if (asrCapabilities != null) {
            for (AsrEngine engine : asrCapabilities.getEngines()) {
                if (!engine.getName().isEmpty()) {
                    asrEngineNames.add(engine.getName());
                }
            }
        }
        if (currentAsrEngine != null && !currentAsrEngine.isEmpty()
                && !asrEngineNames.contains(currentAsrEngine)) {
            asrEngineNames.add(currentAsrEngine);
        }
        asrEngineAdapter.notifyDataSetChanged();
        int index = 0;
        if (currentAsrEngine != null && !currentAsrEngine.isEmpty()) {
            int found = asrEngineNames.indexOf(currentAsrEngine);
            if (found >= 0) {
                index = found;
            }
        }
        spinnerAsrEngine.setSelection(index);
        if (index < asrEngineNames.size()) {
            currentAsrEngine = asrEngineNames.get(index);
        }
        isInitializingAsrSpinner = false;
    }
    
    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            // 返回
            finish();
            return true;
        } else if (item.getItemId() == R.id.action_save) {
            // 保存设置
            saveSessionSettings();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
    
    /**
     * 保存会话设置
     */
    private void saveSessionSettings() {
        if (!isProviderLoaded) {
            Toast.makeText(this, getString(R.string.data_not_loaded), Toast.LENGTH_SHORT).show();
            return;
        }
        
        if (selectedProviderIndex < 0 || selectedProviderIndex >= providerNames.size()) {
            Toast.makeText(this, getString(R.string.please_select_provider), Toast.LENGTH_SHORT).show();
            return;
        }
        
        if (selectedModelIndex < 0 || selectedModelIndex >= currentModels.size()) {
            Toast.makeText(this, getString(R.string.please_select_model), Toast.LENGTH_SHORT).show();
            return;
        }
        
        String newProvider = providerNames.get(selectedProviderIndex);
        String selectedModelName = currentModels.get(selectedModelIndex);
        
        // 占位项表示服务端的模型列表尚未就绪（异步加载中）：
        // 此时不指定 model，仅提交 provider，由服务端自动选择第一个可用模型。
        // 保存成功后再回读会话，取得服务端实际选定的 model。
        boolean modelAutoSelect = getString(R.string.models_loading).equals(selectedModelName);
        String newModel = modelAutoSelect ? "" : selectedModelName;
        
        String newCwd = etCwd.getText().toString().trim();
        String newTitle = etTitle.getText().toString().trim();
        String newUploadPath = etUploadPath.getText().toString().trim();
        // 思考强度：空串表示清除（回落 provider 默认）
        String newEffort = currentReasoningEffort != null ? currentReasoningEffort : "";
        pendingReasoningEffort = newEffort;
        // 每会话 ASR 引擎：空串表示清除（跟随服务端 asr.engine）
        String newAsrEngine = currentAsrEngine != null ? currentAsrEngine : "";
        pendingAsrEngine = newAsrEngine;
        
        // 检查是否有变化
        boolean providerChanged = !newProvider.equals(currentProvider);
        boolean modelChanged = !newModel.equals(currentModel);
        boolean cwdChanged = !newCwd.equals(originalCwd != null ? originalCwd : "");
        boolean titleChanged = !newTitle.equals(originalTitle != null ? originalTitle : "");
        boolean uploadPathChanged = !newUploadPath.equals(originalUploadPath != null ? originalUploadPath : "");
        boolean effortChanged = !newEffort.equals(originalReasoningEffort != null ? originalReasoningEffort : "");
        boolean asrEngineChanged = !newAsrEngine.equals(originalAsrEngine != null ? originalAsrEngine : "");
        
        // 上传路径是本地存储，立即保存
        if (uploadPathChanged) {
            if (newUploadPath.isEmpty()) {
                settingsManager.clearDefaultUploadPath(sessionId);
            } else {
                settingsManager.setDefaultUploadPath(sessionId, newUploadPath);
            }
        }
        
        if (!providerChanged && !modelChanged && !cwdChanged && !titleChanged
                && !effortChanged && !asrEngineChanged) {
            if (uploadPathChanged) {
                // 只有上传路径变化，无需调用服务器 API
                Toast.makeText(this, getString(R.string.settings_saved), Toast.LENGTH_SHORT).show();
                Intent result = new Intent();
                result.putExtra(RESULT_UPLOAD_PATH, newUploadPath);
                setResult(RESULT_OK, result);
                finish();
                return;
            }
            // 配置未改变，直接关闭
            finish();
            return;
        }
        
        progressBar.setVisibility(View.VISIBLE);
        tvStatus.setText(getString(R.string.saving));
        
        Log.d(TAG, "Saving session settings: provider=" + newProvider + ", model=" + newModel
                + ", modelAutoSelect=" + modelAutoSelect + ", cwd=" + newCwd + ", title=" + newTitle
                + ", effort=" + newEffort + ", asrEngine=" + newAsrEngine);
        
        // 使用计数器跟踪多个 API 调用的完成状态
        final int[] pendingCalls = new int[1];
        final boolean[] hasError = new boolean[1];
        final String[] errorMessage = new String[1];
        
        // 需要调用的 API 数量
        int apiCallsNeeded = (providerChanged || modelChanged ? 1 : 0) + (cwdChanged ? 1 : 0)
                + (titleChanged ? 1 : 0) + (effortChanged ? 1 : 0) + (asrEngineChanged ? 1 : 0);
        
        if (apiCallsNeeded == 0) {
            // 没有需要调用的 API，直接保存到本地
            completeSave(newProvider, newModel, modelAutoSelect, newCwd, newTitle, newUploadPath);
            return;
        }
        
        pendingCalls[0] = apiCallsNeeded;
        
        // 更新 provider 和 model（这两个使用同一个 API 调用）
        // newModel 为空时 updateSession 只提交 provider，交由服务端自动选择模型
        if (providerChanged || modelChanged) {
            apiClient.updateSession(sessionId, newProvider, newModel, new ApiClient.UpdateSessionCallback() {
                @Override
                public void onSuccess() {
                    runOnUiThread(() -> {
                        pendingCalls[0]--;
                        if (pendingCalls[0] == 0 && !hasError[0]) {
                            completeSave(newProvider, newModel, modelAutoSelect, newCwd, newTitle, newUploadPath);
                        }
                    });
                }
                
                @Override
                public void onError(String error) {
                    runOnUiThread(() -> {
                        pendingCalls[0]--;
                        // 如果 API 不支持，允许继续（后续会保存到本地）
                        if (error.contains("PATCH") || error.contains("not supported") || error.contains("404")) {
                            if (pendingCalls[0] == 0) {
                                completeSave(newProvider, newModel, modelAutoSelect, newCwd, newTitle, newUploadPath);
                            }
                        } else {
                            hasError[0] = true;
                            errorMessage[0] = getString(R.string.provider_model_update_failed, error);
                            progressBar.setVisibility(View.GONE);
                            tvStatus.setText("");
                            Toast.makeText(SessionSettingsActivity.this, errorMessage[0], Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            });
        }
        
        // 更新 cwd
        if (cwdChanged) {
            apiClient.setSessionCwd(sessionId, newCwd, new ApiClient.UpdateSessionCallback() {
                @Override
                public void onSuccess() {
                    runOnUiThread(() -> {
                        pendingCalls[0]--;
                        if (pendingCalls[0] == 0 && !hasError[0]) {
                            completeSave(newProvider, newModel, modelAutoSelect, newCwd, newTitle, newUploadPath);
                        }
                    });
                }
                
                @Override
                public void onError(String error) {
                    runOnUiThread(() -> {
                        pendingCalls[0]--;
                        // 如果 API 不支持，允许继续（后续会保存到本地）
                        if (error.contains("404") || error.contains("not supported")) {
                            if (pendingCalls[0] == 0) {
                                completeSave(newProvider, newModel, modelAutoSelect, newCwd, newTitle, newUploadPath);
                            }
                        } else {
                            hasError[0] = true;
                            errorMessage[0] = getString(R.string.cwd_update_failed, error);
                            progressBar.setVisibility(View.GONE);
                            tvStatus.setText("");
                            Toast.makeText(SessionSettingsActivity.this, errorMessage[0], Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            });
        }
        
        // 更新 title
        if (titleChanged) {
            apiClient.setSessionTitle(sessionId, newTitle, new ApiClient.UpdateSessionCallback() {
                @Override
                public void onSuccess() {
                    runOnUiThread(() -> {
                        pendingCalls[0]--;
                        if (pendingCalls[0] == 0 && !hasError[0]) {
                            completeSave(newProvider, newModel, modelAutoSelect, newCwd, newTitle, newUploadPath);
                        }
                    });
                }
                
                @Override
                public void onError(String error) {
                    runOnUiThread(() -> {
                        pendingCalls[0]--;
                        // 如果 API 不支持，允许继续（后续会保存到本地）
                        if (error.contains("404") || error.contains("not supported")) {
                            if (pendingCalls[0] == 0) {
                                completeSave(newProvider, newModel, modelAutoSelect, newCwd, newTitle, newUploadPath);
                            }
                        } else {
                            hasError[0] = true;
                            errorMessage[0] = getString(R.string.title_update_failed, error);
                            progressBar.setVisibility(View.GONE);
                            tvStatus.setText("");
                            Toast.makeText(SessionSettingsActivity.this, errorMessage[0], Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            });
        }
        
        // 更新思考强度（PUT /session/:id/reasoning）
        // 空串表示清除，API 层会发送 JSON null 回落 provider 默认
        if (effortChanged) {
            apiClient.setSessionReasoningEffort(sessionId, newEffort, new ApiClient.UpdateSessionCallback() {
                @Override
                public void onSuccess() {
                    runOnUiThread(() -> {
                        pendingCalls[0]--;
                        if (pendingCalls[0] == 0 && !hasError[0]) {
                            completeSave(newProvider, newModel, modelAutoSelect, newCwd, newTitle, newUploadPath);
                        }
                    });
                }
                
                @Override
                public void onError(String error) {
                    runOnUiThread(() -> {
                        pendingCalls[0]--;
                        // 服务端不支持该端点（旧版本）时降级为本地保存，不阻断其他设置
                        if (error.contains("404") || error.contains("not supported")) {
                            if (pendingCalls[0] == 0) {
                                completeSave(newProvider, newModel, modelAutoSelect, newCwd, newTitle, newUploadPath);
                            }
                        } else {
                            hasError[0] = true;
                            errorMessage[0] = getString(R.string.reasoning_effort_update_failed, error);
                            progressBar.setVisibility(View.GONE);
                            tvStatus.setText("");
                            Toast.makeText(SessionSettingsActivity.this, errorMessage[0], Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            });
        }
        
        // 更新每会话 ASR 引擎（PUT /session/:id/asr）
        // 空串表示清除，API 层会发送 JSON null 回落服务端默认 asr.engine。
        // 该端点没有 409：ASR 引擎只影响客户端上传音频时的选择，会话生成中也能改。
        if (asrEngineChanged) {
            apiClient.setSessionAsrEngine(sessionId, newAsrEngine, new ApiClient.UpdateSessionCallback() {
                @Override
                public void onSuccess() {
                    runOnUiThread(() -> {
                        pendingCalls[0]--;
                        if (pendingCalls[0] == 0 && !hasError[0]) {
                            completeSave(newProvider, newModel, modelAutoSelect, newCwd, newTitle, newUploadPath);
                        }
                    });
                }
                
                @Override
                public void onError(String error) {
                    runOnUiThread(() -> {
                        pendingCalls[0]--;
                        // 旧版服务端没有该端点（404）时不阻断其它设置，但也不静默丢掉：
                        // 本地缓存照样记下来，由下次进入页面时与服务端对齐
                        if (error.contains("404") || error.contains("not supported")) {
                            if (pendingCalls[0] == 0) {
                                completeSave(newProvider, newModel, modelAutoSelect, newCwd, newTitle, newUploadPath);
                            }
                        } else {
                            hasError[0] = true;
                            errorMessage[0] = getString(R.string.asr_engine_update_failed, error);
                            progressBar.setVisibility(View.GONE);
                            tvStatus.setText("");
                            Toast.makeText(SessionSettingsActivity.this, errorMessage[0], Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            });
        }
    }
    
    /**
     * 收尾保存：若本次保存未指定 model（占位项），先回读会话取得服务端自动选定的 model，
     * 再写入本地并返回给调用者。回读失败时降级为传空 model，不阻断保存流程。
     */
    private void completeSave(final String newProvider, final String newModel, boolean modelAutoSelect,
                              final String newCwd, final String newTitle, final String newUploadPath) {
        if (!modelAutoSelect || apiClient == null) {
            finishSave(newProvider, newModel, newCwd, newTitle, newUploadPath);
            return;
        }
        
        tvStatus.setText(getString(R.string.saving));
        
        apiClient.getSession(sessionId, accountId, new ApiClient.SessionCallback() {
            @Override
            public void onSuccess(Session session) {
                runOnUiThread(() -> {
                    String resolvedModel = session.getModel();
                    String resolvedProvider = session.getProvider();
                    if (resolvedModel == null || resolvedModel.isEmpty()) {
                        resolvedModel = newModel;
                    }
                    if (resolvedProvider == null || resolvedProvider.isEmpty()) {
                        resolvedProvider = newProvider;
                    }
                    Log.d(TAG, "Auto-selected model from server: " + resolvedModel);
                    finishSave(resolvedProvider, resolvedModel, newCwd, newTitle, newUploadPath);
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    Log.w(TAG, "Failed to resolve auto-selected model: " + error);
                    finishSave(newProvider, newModel, newCwd, newTitle, newUploadPath);
                });
            }
        });
    }
    
    /**
     * 完成保存操作
     */
    private void finishSave(String newProvider, String newModel, String newCwd, String newTitle, String newUploadPath) {
        progressBar.setVisibility(View.GONE);
        tvStatus.setText("");
        
        // 更新本地 SessionManager
        Session session = sessionManager.getSession(sessionId);
        if (session != null) {
            session.setProvider(newProvider);
            session.setModel(newModel);
            session.setCwd(newCwd);
            session.setTitle(newTitle);
            session.setReasoningEffort(pendingReasoningEffort);
            session.setAsrEngine(pendingAsrEngine);
            sessionManager.updateSession(session);
        }
        
        // 返回结果给调用者
        Intent result = new Intent();
        result.putExtra(RESULT_PROVIDER, newProvider);
        result.putExtra(RESULT_MODEL, newModel);
        result.putExtra(RESULT_CWD, newCwd);
        result.putExtra(RESULT_TITLE, newTitle);
        result.putExtra(RESULT_UPLOAD_PATH, newUploadPath);
        result.putExtra(RESULT_REASONING_EFFORT, pendingReasoningEffort);
        result.putExtra(RESULT_ASR_ENGINE, pendingAsrEngine);
        setResult(RESULT_OK, result);
        
        Toast.makeText(SessionSettingsActivity.this, getString(R.string.settings_saved), Toast.LENGTH_SHORT).show();
        finish();
    }
    
    // ==================== Bridge 相关方法 ====================
    
    /**
     * 从服务器加载当前会话已绑定的集成列表
     */
    private void loadBridges() {
        if (apiClient == null) {
            updateBridgeUI();
            return;
        }
        
        apiClient.getBridges(sessionId, new ApiClient.BridgesCallback() {
            @Override
            public void onSuccess(List<String> bridges) {
                runOnUiThread(() -> {
                    currentBridges.clear();
                    currentBridges.addAll(bridges);
                    updateBridgeUI();
                    Log.d(TAG, "Loaded bridges: " + bridges);
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    Log.w(TAG, "Failed to load bridges: " + error);
                    updateBridgeUI();
                });
            }
        });
    }
    
    /**
     * 更新 Bridge UI 显示
     */
    private void updateBridgeUI() {
        llBridgeList.removeAllViews();
        
        if (currentBridges.isEmpty()) {
            tvNoBridges.setVisibility(View.VISIBLE);
            btnUnbridgeAll.setVisibility(View.GONE);
        } else {
            tvNoBridges.setVisibility(View.GONE);
            btnUnbridgeAll.setVisibility(View.VISIBLE);
            
            for (String platform : currentBridges) {
                View itemView = getLayoutInflater().inflate(R.layout.item_bridge, llBridgeList, false);
                TextView tvName = itemView.findViewById(R.id.tv_bridge_name);
                Button btnRemove = itemView.findViewById(R.id.btn_bridge_remove);
                
                tvName.setText(platform);
                btnRemove.setOnClickListener(v -> doUnbridge(platform));
                
                llBridgeList.addView(itemView);
            }
        }
    }
    
    /**
     * 绑定集成到会话
     */
    private void doBridge(String platform) {
        btnBridgeAdd.setEnabled(false);
        btnBridgeAdd.setText(getString(R.string.bridge_adding));
        
        apiClient.bridgeIntegration(sessionId, platform, new ApiClient.BridgeCallback() {
            @Override
            public void onSuccess(String resultPlatform) {
                runOnUiThread(() -> {
                    btnBridgeAdd.setEnabled(true);
                    btnBridgeAdd.setText(getString(R.string.bridge_add));
                    if (!currentBridges.contains(resultPlatform)) {
                        currentBridges.add(resultPlatform);
                    }
                    updateBridgeUI();
                    Toast.makeText(SessionSettingsActivity.this,
                        getString(R.string.bridge_bound, resultPlatform), Toast.LENGTH_SHORT).show();
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    btnBridgeAdd.setEnabled(true);
                    btnBridgeAdd.setText(getString(R.string.bridge_add));
                    Toast.makeText(SessionSettingsActivity.this,
                        getString(R.string.bridge_bind_failed, error), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }
    
    /**
     * 解绑指定集成
     */
    private void doUnbridge(String platform) {
        apiClient.unbridgeIntegration(sessionId, platform, new ApiClient.UpdateSessionCallback() {
            @Override
            public void onSuccess() {
                runOnUiThread(() -> {
                    currentBridges.remove(platform);
                    updateBridgeUI();
                    Toast.makeText(SessionSettingsActivity.this,
                        getString(R.string.bridge_unbound, platform), Toast.LENGTH_SHORT).show();
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    Toast.makeText(SessionSettingsActivity.this,
                        getString(R.string.bridge_unbind_failed, error), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }
    
    /**
     * 解绑所有集成
     */
    private void doUnbridgeAll() {
        btnUnbridgeAll.setEnabled(false);
        btnUnbridgeAll.setText(getString(R.string.bridge_unbridging));
        
        apiClient.unbridgeAll(sessionId, new ApiClient.UpdateSessionCallback() {
            @Override
            public void onSuccess() {
                runOnUiThread(() -> {
                    btnUnbridgeAll.setEnabled(true);
                    btnUnbridgeAll.setText(getString(R.string.bridge_unbridge_all));
                    currentBridges.clear();
                    updateBridgeUI();
                    Toast.makeText(SessionSettingsActivity.this,
                        getString(R.string.bridge_all_unbound), Toast.LENGTH_SHORT).show();
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    btnUnbridgeAll.setEnabled(true);
                    btnUnbridgeAll.setText(getString(R.string.bridge_unbridge_all));
                    Toast.makeText(SessionSettingsActivity.this,
                        getString(R.string.bridge_unbind_failed, error), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }
}

