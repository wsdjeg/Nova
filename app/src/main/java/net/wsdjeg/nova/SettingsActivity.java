package net.wsdjeg.nova;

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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.appcompat.widget.Toolbar;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 应用设置页面（新建会话默认 provider/model、外观、语言等）
 *
 * 版式与 SessionSettingsActivity 一致：三张 MaterialCardView 卡片
 * （新建会话默认设置 / 外观 / 会话列表），卡片头部为
 * "20dp 图标 + 15sp 粗体标题（+ 右侧徽标）"，字段标签 12sp 次要色，
 * 选择器统一 48dp 高 + @drawable/ai_selector_bg，item 用 item_selector_spinner
 * 与 item_selector_dropdown，因此本页与会话设置页的选择器视觉完全一致。
 *
 * 主题模式 / 语言都是少数固定选项，用下拉选择器代替原来的一列 RadioButton，
 * 省下纵向空间，也不必再造一套单选样式。
 *
 * 微信集成入口不在这里：微信凭证保存在账号对应的服务端上，不同账号彼此独立，
 * 因此入口属于账号编辑页（AccountEditActivity），由它带上 account_id 打开
 * WeChatLoginActivity。本页只保留与账号无关的全局设置。
 *
 * 模型列表延迟加载：chat.nvim 服务端的模型列表为异步加载，首次请求 GET /providers 时
 * 部分 provider 的 models 为空数组。选中此类 provider 时，model 下拉框显示占位项并
 * 静默轮询拉取，模型就绪后自动填充（不重置用户当前的选择）。
 *
 * 占位项下仍可保存：此时 model 留空，等同"服务端默认"。新建会话时 chat.nvim 会在
 * 设置 provider 后自动选用第一个可用模型，并在创建响应中回传实际 model。
 */
public class SettingsActivity extends AppCompatActivity {
    
    private static final String TAG = "SettingsActivity";
    
    public static final String EXTRA_SETTINGS_SAVED = "settings_saved";
    public static final String EXTRA_THEME_CHANGED = "theme_changed";
    public static final String EXTRA_COLOR_CHANGED = "color_changed";
    public static final String EXTRA_LANGUAGE_CHANGED = "language_changed";
    
    /** 主题选择器的项顺序：与 SettingsManager.THEME_* 一致，可直接当索引用 */
    private static final int[] THEME_VALUES = {
        SettingsManager.THEME_SYSTEM,
        SettingsManager.THEME_LIGHT,
        SettingsManager.THEME_DARK
    };
    
    /** 语言选择器的项顺序：与 SettingsManager.LANGUAGE_* 一致，可直接当索引用 */
    private static final int[] LANGUAGE_VALUES = {
        SettingsManager.LANGUAGE_SYSTEM,
        SettingsManager.LANGUAGE_ENGLISH,
        SettingsManager.LANGUAGE_CHINESE
    };
    
    /** 语音识别方式选择器的项顺序：与 SettingsManager.VOICE_* 一致，可直接当索引用 */
    private static final int[] VOICE_MODE_VALUES = {
        SettingsManager.VOICE_AUTO,
        SettingsManager.VOICE_SERVER,
        SettingsManager.VOICE_LOCAL
    };
    
    // 表示"留空/服务端默认"的占位字符串
    private String getEmptyOption() { return getString(R.string.empty_option); } // Localized "empty" option
    
    private Spinner spinnerTheme, spinnerLanguage, spinnerVoiceMode;
    private ImageView ivThemeArrow, ivLanguageArrow, ivProviderArrow, ivModelArrow, ivVoiceModeArrow;
    private TextView tvAiStatusBadge;
    private TextView tvOfflineModelStatus;
    private android.widget.Button btnOfflineModel;
    private ProgressBar pbOfflineModel;
    private LinearLayout colorPickerContainer;
    private Spinner spinnerProvider, spinnerModel;
    private ProgressBar progressBar;
    private TextView tvProviderStatus;
    private SettingsManager settingsManager;
    private AccountManager accountManager;
    private ApiClient apiClient;
    
    private TagColorPicker tagColorPicker;
    
    // Provider 和 Model 数据
    private List<Provider> providers;
    private Map<String, List<String>> providerModelsMap;
    private List<String> providerNames;
    private List<String> currentModels;
    
    private ArrayAdapter<String> providerAdapter;
    private ArrayAdapter<String> modelAdapter;
    
    /** 当前活跃账号 ID：provider 展示名缓存按账号隔离，无账号时为 null */
    private String accountId;
    
    private boolean isProviderLoaded = false;
    private boolean isInitializingSpinner = false;
    // 两个选择器的适配器在 initViews 里就会触发一次 onItemSelected（选中第 0 项），
    // 此刻还没读 SharedPreferences，必须先在初始化态，否则会把「跟随系统」写回设置。
    // loadSettings 设置完真实选中项后才把它们置回 false。
    private boolean isInitializingLanguage = true;
    private boolean isInitializingTheme = true;
    // 语音识别方式同理：初始化时选中项会回调一次 onItemSelected，先用守卫跳过
    private boolean isInitializingVoiceMode = true;
    private int selectedProviderIndex = -1;
    private int selectedModelIndex = -1;
    
    // 保存的默认 provider/model（来自 SettingsManager）
    private String savedProvider;
    private String savedModel;
    
    // 模型列表延迟加载轮询（见类注释）
    private static final int MODELS_MAX_RETRY = 10;
    private static final long MODELS_RETRY_INTERVAL_MS = 2000L;
    private final Handler modelsRetryHandler = new Handler(Looper.getMainLooper());
    private int modelsRetryCount = 0;

    // 离线语音模型（Vosk）按需下载：下载是进程级的，页面只负责观察与触发
    private VoskModelDownloader.Listener offlineModelListener;
    
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        
        // 设置 Toolbar 作为 ActionBar
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        
        settingsManager = new SettingsManager(this);
        accountManager = AccountManager.getInstance(this);
        
        initViews();
        loadSettings();
    }
    
    @Override
    protected void onStart() {
        super.onStart();
        // 下载是进程级的：进入页面时绑上监听器就能看到正在跑的进度
        if (offlineModelListener != null) {
            VoskModelDownloader.addListener(offlineModelListener);
            renderOfflineModel();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (offlineModelListener != null) {
            VoskModelDownloader.removeListener(offlineModelListener);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cancelModelsRetry();
    }
    
    private void initViews() {
        spinnerTheme = findViewById(R.id.spinner_theme);
        spinnerLanguage = findViewById(R.id.spinner_language);
        spinnerVoiceMode = findViewById(R.id.spinner_voice_mode);
        ivThemeArrow = findViewById(R.id.iv_theme_arrow);
        ivLanguageArrow = findViewById(R.id.iv_language_arrow);
        ivVoiceModeArrow = findViewById(R.id.iv_voice_mode_arrow);
        colorPickerContainer = findViewById(R.id.color_picker_container);
        spinnerProvider = findViewById(R.id.spinner_provider);
        spinnerModel = findViewById(R.id.spinner_model);
        ivProviderArrow = findViewById(R.id.iv_provider_arrow);
        ivModelArrow = findViewById(R.id.iv_model_arrow);
        progressBar = findViewById(R.id.progress_bar);
        tvProviderStatus = findViewById(R.id.tv_provider_status);
        tvAiStatusBadge = findViewById(R.id.tv_ai_status_badge);
        tvOfflineModelStatus = findViewById(R.id.tv_offline_model_status);
        btnOfflineModel = findViewById(R.id.btn_offline_model);
        pbOfflineModel = findViewById(R.id.pb_offline_model);

        // 离线语音模型：下载是进程级的，页面重建后重新绑定即可看到进度
        offlineModelListener = new VoskModelDownloader.Listener() {
            @Override
            public void onProgress(long downloaded, long total) {
                runOnUiThread(() -> renderOfflineModelIfDownloading(downloaded, total));
            }

            @Override
            public void onStateChanged(int state, String error) {
                runOnUiThread(() -> renderOfflineModelState(state, error));
            }
        };
        btnOfflineModel.setOnClickListener(v -> onOfflineModelButtonClicked());
        renderOfflineModel();
        
        // 下拉箭头：点击等同于点击 Spinner（与 SessionSettingsActivity 一致）
        ivThemeArrow.setOnClickListener(v -> spinnerTheme.performClick());
        ivLanguageArrow.setOnClickListener(v -> spinnerLanguage.performClick());
        ivVoiceModeArrow.setOnClickListener(v -> spinnerVoiceMode.performClick());
        ivProviderArrow.setOnClickListener(v -> spinnerProvider.performClick());
        ivModelArrow.setOnClickListener(v -> spinnerModel.performClick());
        
        // 连接状态初始为「未连接」，loadProviders 在途时会切到「检测中」
        setAiStatusDisconnected();
        
        // 主题选择器（项顺序与 SettingsManager.THEME_* 一致）
        String[] themeLabels = {
            getString(R.string.theme_system),
            getString(R.string.theme_light),
            getString(R.string.theme_dark)
        };
        ArrayAdapter<String> themeAdapter = new ArrayAdapter<>(this,
            R.layout.item_selector_spinner, new ArrayList<>(Arrays.asList(themeLabels)));
        themeAdapter.setDropDownViewResource(R.layout.item_selector_dropdown);
        spinnerTheme.setAdapter(themeAdapter);
        spinnerTheme.setSelection(0);
        
        spinnerTheme.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (isInitializingTheme) return;
                if (position < 0 || position >= THEME_VALUES.length) return;
                int themeMode = THEME_VALUES[position];
                settingsManager.setThemeMode(themeMode);
                applyTheme(themeMode);
                
                // 通知需要重建界面
                Intent resultIntent = new Intent();
                resultIntent.putExtra(EXTRA_THEME_CHANGED, true);
                setResult(RESULT_OK, resultIntent);
            }
            
            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        
        // 语言选择器（项顺序与 SettingsManager.LANGUAGE_* 一致）
        String[] languageLabels = {
            getString(R.string.language_system),
            getString(R.string.language_english),
            getString(R.string.language_chinese)
        };
        ArrayAdapter<String> languageAdapter = new ArrayAdapter<>(this,
            R.layout.item_selector_spinner, new ArrayList<>(Arrays.asList(languageLabels)));
        languageAdapter.setDropDownViewResource(R.layout.item_selector_dropdown);
        spinnerLanguage.setAdapter(languageAdapter);
        spinnerLanguage.setSelection(0);
        
        spinnerLanguage.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (isInitializingLanguage) return;
                if (position < 0 || position >= LANGUAGE_VALUES.length) return;
                int language = LANGUAGE_VALUES[position];
                settingsManager.setLanguage(language);
                
                // 通知需要重建界面
                Intent resultIntent = new Intent();
                resultIntent.putExtra(EXTRA_LANGUAGE_CHANGED, true);
                setResult(RESULT_OK, resultIntent);
                
                // applyLanguage 内部调用 AppCompatDelegate.setApplicationLocales()
                // 该方法会自动触发 Activity 重建，无需手动调用 recreate()
                // 手动 recreate() 会与 setApplicationLocales() 的重建冲突，
                // 导致重建时 locale 尚未更新，UI 仍显示旧语言
                SettingsManager.applyLanguage(language);
            }
            
            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        
        // 语音识别方式选择器（项顺序与 SettingsManager.VOICE_* 一致）
        String[] voiceModeLabels = {
            getString(R.string.voice_mode_auto),
            getString(R.string.voice_mode_server),
            getString(R.string.voice_mode_local)
        };
        ArrayAdapter<String> voiceModeAdapter = new ArrayAdapter<>(this,
            R.layout.item_selector_spinner, new ArrayList<>(Arrays.asList(voiceModeLabels)));
        voiceModeAdapter.setDropDownViewResource(R.layout.item_selector_dropdown);
        spinnerVoiceMode.setAdapter(voiceModeAdapter);
        spinnerVoiceMode.setSelection(0);
        
        spinnerVoiceMode.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (isInitializingVoiceMode) return;
                if (position < 0 || position >= VOICE_MODE_VALUES.length) return;
                // 立即落盘：ChatVoiceHelper 每次开始语音输入时现读该设置项，
                // 返回聊天页即可生效，不必等右上角保存
                settingsManager.setVoiceInputMode(VOICE_MODE_VALUES[position]);
            }
            
            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        
        // 初始化 Spinner adapters
        providerNames = new ArrayList<>();
        currentModels = new ArrayList<>();
        providerModelsMap = new HashMap<>();
        
        // Provider / Model 选择器共用同一份 item 布局，视觉完全一致；
        // Provider 只把"画出来的文字"换成展示名（display_name），数据仍是模块名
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
        
        // Provider 选择监听
        spinnerProvider.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (isProviderLoaded && !isInitializingSpinner && position >= 0 && position < providerNames.size()) {
                    if (position != selectedProviderIndex) {
                        String selectedProvider = providerNames.get(position);
                        // 如果选的是"留空"选项，model 也重置为"留空"
                        if (getEmptyOption().equals(selectedProvider)) {
                            cancelModelsRetry();
                            currentModels.clear();
                            currentModels.add(getEmptyOption());
                            modelAdapter.notifyDataSetChanged();
                            spinnerModel.setSelection(0);
                            selectedModelIndex = 0;
                        } else {
                            updateModelSpinner(selectedProvider, null);
                        }
                        selectedProviderIndex = position;
                        Log.d(TAG, "User selected provider: " + selectedProvider);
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
        
        // 初始化颜色选择器
        initColorPicker();
    }
    
    /**
     * 初始化颜色选择器
     * 圆点尺寸与 AccountEditActivity 保持一致（36dp / 6dp 间距），
     * 保证"自动 + 5 色"在任何屏宽下都能完整显示
     */
    private void initColorPicker() {
        tagColorPicker = new TagColorPicker(this, colorPickerContainer, "A", 36, 6,
                this::onTagColorSelected);
    }
    
    /**
     * 标签颜色选中回调（存储索引语义：-1 = 自动，0-4 = 固定颜色）
     */
    private void onTagColorSelected(int colorIndex) {
        settingsManager.setAccountTagColorIndex(colorIndex);
        
        // 通知需要刷新界面
        Intent resultIntent = new Intent();
        resultIntent.putExtra(EXTRA_COLOR_CHANGED, true);
        setResult(RESULT_OK, resultIntent);
    }

    private void loadSettings() {
        // 加载主题设置（项顺序与 THEME_VALUES 一致，值本身即索引）
        isInitializingTheme = true;
        spinnerTheme.setSelection(themeIndex(settingsManager.getThemeMode()));
        isInitializingTheme = false;
        
        // 加载语言设置
        isInitializingLanguage = true;
        spinnerLanguage.setSelection(languageIndex(settingsManager.getLanguage()));
        isInitializingLanguage = false;
        
        // 加载语音识别方式
        isInitializingVoiceMode = true;
        spinnerVoiceMode.setSelection(voiceModeIndex(settingsManager.getVoiceInputMode()));
        isInitializingVoiceMode = false;
        
        // 加载账户标签颜色设置
        tagColorPicker.setSelected(settingsManager.getAccountTagColorIndex());
        
        // 加载已保存的默认 provider 和 model
        savedProvider = settingsManager.getDefaultProvider();
        savedModel = settingsManager.getDefaultModel();
        
        // 获取当前活跃账号，创建 ApiClient 从服务器获取 provider/model 列表
        Account account = accountManager.getActiveAccount();
        if (account != null) {
            accountId = account.getId();
            apiClient = new ApiClient(account.getUrl(), account.getApiKey());
            loadProviders();
        } else {
            // 没有账号时，仍然显示已保存的值
            tvProviderStatus.setText(getString(R.string.no_account_no_list));
            setupSpinnersWithoutApi();
        }
    }
    
    /** 主题值 -> 选择器项下标（未知值回落到「跟随系统」） */
    private static int themeIndex(int themeMode) {
        for (int i = 0; i < THEME_VALUES.length; i++) {
            if (THEME_VALUES[i] == themeMode) {
                return i;
            }
        }
        return 0;
    }
    
    /** 语言值 -> 选择器项下标（未知值回落到「跟随系统」） */
    private static int languageIndex(int language) {
        for (int i = 0; i < LANGUAGE_VALUES.length; i++) {
            if (LANGUAGE_VALUES[i] == language) {
                return i;
            }
        }
        return 0;
    }
    
    /** 语音识别方式值 -> 选择器项下标（未知值回落到「自动」） */
    private static int voiceModeIndex(int voiceMode) {
        for (int i = 0; i < VOICE_MODE_VALUES.length; i++) {
            if (VOICE_MODE_VALUES[i] == voiceMode) {
                return i;
            }
        }
        return 0;
    }
    
    /**
     * 没有账号/API 不可用时，使用已保存的值初始化 spinner
     */
    private void setupSpinnersWithoutApi() {
        providerNames.clear();
        providerModelsMap.clear();
        
        // 添加"留空"选项
        providerNames.add(getEmptyOption());
        // 如果有已保存的 provider 且不是空，添加到列表
        if (savedProvider != null && !savedProvider.isEmpty()) {
            providerNames.add(savedProvider);
            List<String> models = new ArrayList<>();
            models.add(getEmptyOption());
            if (savedModel != null && !savedModel.isEmpty()) {
                models.add(savedModel);
            }
            providerModelsMap.put(savedProvider, models);
        }
        providerAdapter.notifyDataSetChanged();
        
        // 设置当前选择
        isInitializingSpinner = true;
        if (savedProvider != null && !savedProvider.isEmpty()) {
            int idx = providerNames.indexOf(savedProvider);
            if (idx >= 0) {
                spinnerProvider.setSelection(idx);
                selectedProviderIndex = idx;
                updateModelSpinner(savedProvider, savedModel);
            }
        } else {
            spinnerProvider.setSelection(0);
            selectedProviderIndex = 0;
            currentModels.clear();
            currentModels.add(getEmptyOption());
            modelAdapter.notifyDataSetChanged();
            spinnerModel.setSelection(0);
            selectedModelIndex = 0;
        }
        isProviderLoaded = true;
        isInitializingSpinner = false;
    }
    
    /**
     * 从服务器获取 providers 列表
     */
    private void loadProviders() {
        progressBar.setVisibility(View.VISIBLE);
        tvProviderStatus.setText(getString(R.string.loading_providers_models));
        // provider 列表请求在途：连接状态先置为检测中，结果回来后再切换
        setAiStatusChecking();
        
        apiClient.getProviders(new ApiClient.ProvidersCallback() {
            @Override
            public void onSuccess(List<Provider> providersList) {
                runOnUiThread(() -> {
                    progressBar.setVisibility(View.GONE);
                    tvProviderStatus.setText("");
                    setAiStatusConnected();
                    
                    providers = providersList;
                    providerNames.clear();
                    providerModelsMap.clear();
                    
                    // 第一个选项是"留空 / 服务端默认"
                    providerNames.add(getEmptyOption());
                    
                    for (Provider provider : providers) {
                        providerNames.add(provider.name);
                        providerModelsMap.put(provider.name, provider.models);
                    }
                    
                    // 顺手刷新该账号的展示名缓存：本页已经拿到 display_name，
                    // 会话列表 / 聊天页顶部就能直接复用，不必各自再请求一次
                    if (settingsManager != null && accountId != null) {
                        settingsManager.saveProviderDisplayNames(accountId,
                                Provider.toDisplayNameMap(providers));
                    }
                    
                    providerAdapter.notifyDataSetChanged();
                    
                    // 设置当前保存的 provider/model
                    setCurrentSelection();
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    progressBar.setVisibility(View.GONE);
                    tvProviderStatus.setText(getString(R.string.load_providers_models_failed, error));
                    setAiStatusError();
                    
                    // 使用已保存的值备用
                    setupSpinnersWithoutApi();
                });
            }
        });
    }
    
    /**
     * 设置当前保存的 provider/model 选择
     */
    private void setCurrentSelection() {
        isInitializingSpinner = true;
        
        Log.d(TAG, "setCurrentSelection: savedProvider=" + savedProvider + ", savedModel=" + savedModel);
        
        if (savedProvider != null && !savedProvider.isEmpty()) {
            int providerIndex = providerNames.indexOf(savedProvider);
            if (providerIndex >= 0) {
                selectedProviderIndex = providerIndex;
                spinnerProvider.setSelection(providerIndex);
                updateModelSpinner(savedProvider, savedModel);
                Log.d(TAG, "Set provider to index " + providerIndex + ": " + savedProvider);
            } else {
                // 保存的 provider 不在列表中，添加到列表
                providerNames.add(savedProvider);
                List<String> models = new ArrayList<>();
                models.add(getEmptyOption());
                if (savedModel != null && !savedModel.isEmpty()) {
                    models.add(savedModel);
                }
                providerModelsMap.put(savedProvider, models);
                providerAdapter.notifyDataSetChanged();
                
                selectedProviderIndex = providerNames.size() - 1;
                spinnerProvider.setSelection(selectedProviderIndex);
                updateModelSpinner(savedProvider, savedModel);
                Log.d(TAG, "Added missing provider: " + savedProvider);
            }
        } else {
            // 没有保存的 provider，选择"留空"
            selectedProviderIndex = 0;
            spinnerProvider.setSelection(0);
            currentModels.clear();
            currentModels.add(getEmptyOption());
            modelAdapter.notifyDataSetChanged();
            spinnerModel.setSelection(0);
            selectedModelIndex = 0;
        }
        
        isProviderLoaded = true;
        isInitializingSpinner = false;
        
        Log.d(TAG, "setCurrentSelection done: isProviderLoaded=" + isProviderLoaded);
    }
    
    /**
     * 更新 Model Spinner
     * @param providerName provider 名称（可能是 getEmptyOption()）
     * @param selectModel 要选择的 model，如果为 null 则选择第一个
     *
     * 服务端模型列表为延迟加载：首次请求 /providers 时部分 provider 的 models 为空数组。
     * 列表为空时显示占位项并静默轮询拉取，模型就绪后自动填充。
     */
    private void updateModelSpinner(String providerName, String selectModel) {
        // 取消进行中的模型轮询（用户可能已切换 provider）
        cancelModelsRetry();
        
        currentModels.clear();
        
        // 添加"留空"选项
        currentModels.add(getEmptyOption());
        
        if (!getEmptyOption().equals(providerName)) {
            List<String> models = providerModelsMap.get(providerName);
            if (models != null) {
                currentModels.addAll(models);
            }
            
            // 除"留空"外没有任何模型：模型列表延迟加载中，显示占位项并轮询
            if (currentModels.size() == 1) {
                currentModels.add(getString(R.string.models_loading));
                modelAdapter.notifyDataSetChanged();
                if (selectModel != null && !selectModel.isEmpty()) {
                    // 已保存的 model 排在占位项之后，优先选中它
                    currentModels.add(selectModel);
                    modelAdapter.notifyDataSetChanged();
                    spinnerModel.setSelection(2);
                    selectedModelIndex = 2;
                } else {
                    spinnerModel.setSelection(0);
                    selectedModelIndex = 0;
                }
                scheduleModelsRetry(providerName, 0);
                return;
            }
        }
        
        modelAdapter.notifyDataSetChanged();
        
        // 选择指定的 model 或第一个
        if (selectModel != null && !selectModel.isEmpty()) {
            int modelIndex = currentModels.indexOf(selectModel);
            if (modelIndex >= 0) {
                spinnerModel.setSelection(modelIndex);
                selectedModelIndex = modelIndex;
            } else {
                // 保存的 model 不在列表中，添加到列表并选择
                currentModels.add(0, selectModel);
                modelAdapter.notifyDataSetChanged();
                spinnerModel.setSelection(0);
                selectedModelIndex = 0;
            }
        } else {
            spinnerModel.setSelection(0);
            selectedModelIndex = 0;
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
                            if (!getEmptyOption().equals(m)
                                    && !getString(R.string.models_loading).equals(m)) {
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

    // ==================== 卡片 3b：离线语音模型（按需下载） ====================

    /**
     * 按当前真实状态渲染离线模型那一行
     *
     * 「是否就绪」只看 VoskModelStore（磁盘事实），下载进度看
     * VoskModelDownloader（进程级快照）—— 二者不会互相覆盖。
     */
    private void renderOfflineModel() {
        if (VoskModelDownloader.isRunning()) {
            renderOfflineModelIfDownloading(
                    VoskModelDownloader.getDownloadedBytes(),
                    VoskModelStore.MODEL_ZIP_BYTES);
            return;
        }
        int state = VoskModelDownloader.getCurrentState();
        if (state == VoskModelDownloader.STATE_FAILED) {
            renderOfflineModelState(state, VoskModelDownloader.getLastError());
            return;
        }
        renderOfflineModelState(
                VoskModelStore.isReady(this)
                        ? VoskModelDownloader.STATE_READY
                        : VoskModelDownloader.STATE_IDLE,
                null);
    }

    /** 下载进度（%1$d%% + 已下载 / 总量），同时保持进度条可见 */
    private void renderOfflineModelIfDownloading(long downloaded, long total) {
        if (tvOfflineModelStatus == null) {
            return;
        }
        long expected = total > 0 ? total : VoskModelStore.MODEL_ZIP_BYTES;
        int percent = expected > 0 ? (int) Math.min(100, downloaded * 100 / expected) : 0;
        tvOfflineModelStatus.setText(getString(R.string.offline_model_status_downloading,
                percent,
                VoskModelStore.formatSize(downloaded),
                VoskModelStore.formatSize(expected)));
        pbOfflineModel.setVisibility(View.VISIBLE);
        pbOfflineModel.setProgress(percent);
        // 下载中不给按钮：取消由退出页面/系统回收处理，这里只保留重试时机
        btnOfflineModel.setVisibility(View.INVISIBLE);
        btnOfflineModel.setEnabled(false);
    }

    /** 状态渲染（READY / FAILED / CANCELLED / IDLE + 校验解压阶段） */
    private void renderOfflineModelState(int state, String error) {
        if (tvOfflineModelStatus == null) {
            return;
        }
        pbOfflineModel.setVisibility(View.GONE);
        btnOfflineModel.setVisibility(View.VISIBLE);
        btnOfflineModel.setEnabled(true);

        switch (state) {
            case VoskModelDownloader.STATE_READY:
                tvOfflineModelStatus.setText(getString(R.string.offline_model_status_ready,
                        VoskModelStore.formatSize(VoskModelStore.getDiskUsage(this))));
                btnOfflineModel.setText(R.string.offline_model_delete);
                break;

            case VoskModelDownloader.STATE_DOWNLOADING:
                renderOfflineModelIfDownloading(VoskModelDownloader.getDownloadedBytes(),
                        VoskModelStore.MODEL_ZIP_BYTES);
                break;

            case VoskModelDownloader.STATE_VERIFYING:
                tvOfflineModelStatus.setText(R.string.offline_model_status_verifying);
                btnOfflineModel.setVisibility(View.INVISIBLE);
                btnOfflineModel.setEnabled(false);
                break;

            case VoskModelDownloader.STATE_EXTRACTING:
                tvOfflineModelStatus.setText(R.string.offline_model_status_extracting);
                btnOfflineModel.setVisibility(View.INVISIBLE);
                btnOfflineModel.setEnabled(false);
                break;

            case VoskModelDownloader.STATE_FAILED:
                tvOfflineModelStatus.setText(getString(R.string.offline_model_status_failed,
                        error != null ? error : ""));
                btnOfflineModel.setText(R.string.offline_model_retry);
                break;

            case VoskModelDownloader.STATE_CANCELLED:
                tvOfflineModelStatus.setText(R.string.offline_model_status_cancelled);
                btnOfflineModel.setText(R.string.offline_model_download);
                break;

            default:
                tvOfflineModelStatus.setText(R.string.offline_model_status_missing);
                btnOfflineModel.setText(R.string.offline_model_download);
                break;
        }
    }

    /** 按钮点击：未下载 -> 下载；已就绪 -> 确认后删除；失败 -> 重试 */
    private void onOfflineModelButtonClicked() {
        if (VoskModelDownloader.isRunning()) {
            return;
        }
        if (VoskModelStore.isReady(this)) {
            new androidx.appcompat.app.AlertDialog.Builder(this)
                    .setMessage(R.string.offline_model_delete_confirm)
                    .setPositiveButton(R.string.offline_model_delete, (dialog, which) -> {
                        VoskModelStore.delete(this);
                        VoskModelDownloader.resetState();
                        Toast.makeText(this, R.string.offline_model_deleted,
                                Toast.LENGTH_SHORT).show();
                        renderOfflineModel();
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
            return;
        }
        VoskModelDownloader.download(this, offlineModelListener);
        renderOfflineModelIfDownloading(0L, VoskModelStore.MODEL_ZIP_BYTES);
    }
    
    private void applyTheme(int themeMode) {
        switch (themeMode) {
            case SettingsManager.THEME_LIGHT:
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO);
                break;
            case SettingsManager.THEME_DARK:
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES);
                break;
            default:
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
                break;
        }
    }
    
    // ==================== 卡片 1：Provider 列表加载状态 Badge ====================
    
    /** 连接状态：列表拉取成功 */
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
    
    /** 连接状态：连接异常（列表拉取失败） */
    private void setAiStatusError() {
        setAiStatusBadge(getString(R.string.ai_status_error),
                R.color.ai_status_error_bg, R.color.ai_status_error_text);
    }
    
    /**
     * 渲染状态 Badge：同一个 drawable 用 tint 着色，文案与配色由调用方给出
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
    
    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.settings_menu, menu);
        return true;
    }
    
    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        } else if (item.getItemId() == R.id.action_save) {
            saveSettings();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
    
    /**
     * 保存设置
     */
    private void saveSettings() {
        String provider = "";
        String model = "";
        
        if (selectedProviderIndex >= 0 && selectedProviderIndex < providerNames.size()) {
            String selectedProvider = providerNames.get(selectedProviderIndex);
            if (!getEmptyOption().equals(selectedProvider)) {
                provider = selectedProvider;
            }
        }
        
        if (selectedModelIndex >= 0 && selectedModelIndex < currentModels.size()) {
            String selectedModel = currentModels.get(selectedModelIndex);
            // 占位项（模型列表延迟加载中）不视为用户指定：
            // model 留空，新建会话时由服务端自动选择第一个可用模型
            if (!getEmptyOption().equals(selectedModel)
                    && !getString(R.string.models_loading).equals(selectedModel)) {
                model = selectedModel;
            }
        }
        
        // 如果 provider 为空，model 也清空
        if (provider.isEmpty()) {
            model = "";
        }
        
        settingsManager.setDefaultProvider(provider);
        settingsManager.setDefaultModel(model);
        
        // 通知设置已保存
        Intent resultIntent = new Intent();
        resultIntent.putExtra(EXTRA_SETTINGS_SAVED, true);
        setResult(RESULT_OK, resultIntent);
        
        Toast.makeText(this, getString(R.string.settings_saved), Toast.LENGTH_SHORT).show();
        Log.d(TAG, "Saved: provider=" + provider + ", model=" + model);
        // 与会话设置页保持一致：保存成功后关闭本页
        finish();
    }
}

