package net.wsdjeg.nova;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用量统计界面
 *
 * 基于 chat.nvim HTTP API:
 * - GET /usage-stats: 按 provider/model 查询请求与 token 统计（支持 hours/days 窗口）
 * - DELETE /usage-stats: 清空全部统计
 *
 * 页面结构与会话设置页（activity_session_settings.xml）同一套卡片：
 * - 卡片 1 统计范围：账号 / Provider / Model / 时间窗口 四个紧凑下拉选择器
 *   （40dp，item 用 item_selector_spinner_compact：本页把标签与选择器压在同一行，
 *   48dp 的框会让卡片撑满半屏；弹层仍是 item_selector_dropdown。数据是模块名，
 *   渲染走 ProviderLabelAdapter 的 display_name）
 * - 卡片 2 统计概要：当前筛选后的汇总（总 / 输入 / 输出 Token、缓存命中率徽标
 *   与进度条、请求次数与记录条数）；没有记录时整卡隐藏
 * - 卡片 3 明细：provider / model 各一行，行由 item_usage_record 动态 inflate 到
 *   ll_usage_records（与会话设置页把 item_quota_meter 塞进 ll_quota_meters 同手法），
 *   行间 1dp 分隔线由行布局自己提供、第一条由代码隐藏
 *
 * 时间窗口与筛选都会改变数据源：窗口重新请求服务端，provider / model 是本地筛选
 * （服务端只认时间窗口），切换它们不重复请求。
 */
public class UsageStatsActivity extends AppCompatActivity {

    /** 窗口类型（数组下标与 Spinner 下标一一对应） */
    private static final int WINDOW_TOTAL = 0;
    private static final int WINDOW_24H = 1;
    private static final int WINDOW_7D = 2;
    private static final int WINDOW_30D = 3;

    /** Spinner "全部" 选项的哨兵值（真实 provider/model 名不会是 "*"） */
    private static final String ALL = "*";

    /** 旋转屏幕后恢复所选账号的 key */
    private static final String STATE_ACCOUNT_ID = "state_usage_account_id";

    private AccountManager accountManager;
    private SettingsManager settingsManager;
    private ApiClient apiClient;

    private Spinner spAccount;
    private Spinner spProvider;
    private Spinner spModel;
    private Spinner spWindow;
    private ProgressBar progressBar;
    private TextView tvUsageStatus;

    private TextView tvCacheHitBadge;
    private TextView tvTokenTotal;
    private TextView tvTokenInput;
    private TextView tvTokenOutput;
    private TextView tvTokenCached;
    private LinearLayout llTokenCached;
    private ProgressBar pbCacheHit;
    private TextView tvUsageCounts;
    private View cardUsageSummary;

    private LinearLayout llUsageRecords;
    private TextView tvUsageEmpty;

    private ArrayAdapter<String> accountAdapter;
    private ProviderLabelAdapter providerAdapter;
    private ArrayAdapter<String> modelAdapter;
    private ArrayAdapter<String> windowAdapter;

    /** 可用于统计查询的账号（URL 与 API Key 均非空） */
    private final List<Account> usageAccounts = new ArrayList<>();

    /** Spinner 选项列表（首项为本地化的"全部"标签） */
    private final List<String> accountLabels = new ArrayList<>();
    private final List<String> providerNames = new ArrayList<>();
    private final List<String> modelNames = new ArrayList<>();
    private final List<String> windowLabels = new ArrayList<>();

    /** 当前筛选状态 */
    private int currentWindow = WINDOW_TOTAL;
    private String currentProvider = ALL;
    private String currentModel = ALL;

    /** 当前账号 ID（provider display_name 缓存的 key，随账号切换） */
    private String currentAccountId;

    /** 最近一次成功拉取的完整数据（本地筛选，切换 provider/model 不重复请求） */
    private UsageStats lastStats;

    /** "全部" 选项的本地化文案，用于标签 -> 协议值的反向映射 */
    private String allFilterLabel;

    /** provider 展示名在途保护：TTL 只在成功保存后刷新，避免每次切账号都重复请求 */
    private boolean providerNamesRefreshing = false;

    private boolean suppressAccountListener = false;
    private boolean suppressProviderListener = false;
    private boolean suppressModelListener = false;
    private boolean suppressWindowListener = false;
    private boolean loading = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_usage_stats);

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle(R.string.title_usage_stats);
        }

        accountManager = AccountManager.getInstance(this);
        settingsManager = new SettingsManager(this);
        collectUsageAccounts();

        if (usageAccounts.isEmpty()) {
            // 没有任何配置完整的账号，无法查询统计
            if (accountManager.hasAccounts()) {
                Toast.makeText(this, R.string.account_config_incomplete, Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, R.string.please_add_account, Toast.LENGTH_SHORT).show();
            }
            finish();
            return;
        }

        initViews();

        String preferredId = savedInstanceState != null
                ? savedInstanceState.getString(STATE_ACCOUNT_ID) : null;
        if (preferredId == null && accountManager.getCurrentAccount() != null) {
            preferredId = accountManager.getCurrentAccount().getId();
        }

        int initialIndex = indexOfAccountId(preferredId);
        suppressAccountListener = true;
        spAccount.setSelection(initialIndex);
        suppressAccountListener = false;

        activateAccount(usageAccounts.get(initialIndex));
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (spAccount != null && spAccount.getSelectedItemPosition() >= 0
                && spAccount.getSelectedItemPosition() < usageAccounts.size()) {
            outState.putString(STATE_ACCOUNT_ID,
                    usageAccounts.get(spAccount.getSelectedItemPosition()).getId());
        }
    }

    private void initViews() {
        spAccount = findViewById(R.id.sp_usage_account);
        spProvider = findViewById(R.id.sp_usage_provider);
        spModel = findViewById(R.id.sp_usage_model);
        spWindow = findViewById(R.id.sp_usage_window);
        progressBar = findViewById(R.id.progress_bar);
        tvUsageStatus = findViewById(R.id.tv_usage_status);

        tvCacheHitBadge = findViewById(R.id.tv_cache_hit_badge);
        tvTokenTotal = findViewById(R.id.tv_token_total);
        tvTokenInput = findViewById(R.id.tv_token_input);
        tvTokenOutput = findViewById(R.id.tv_token_output);
        tvTokenCached = findViewById(R.id.tv_token_cached);
        llTokenCached = findViewById(R.id.ll_token_cached);
        pbCacheHit = findViewById(R.id.pb_cache_hit);
        tvUsageCounts = findViewById(R.id.tv_usage_counts);
        cardUsageSummary = findViewById(R.id.card_usage_summary);

        llUsageRecords = findViewById(R.id.ll_usage_records);
        tvUsageEmpty = findViewById(R.id.tv_usage_empty);

        allFilterLabel = getString(R.string.usage_filter_all);

        // 四个选择器共用 item_selector_spinner_compact（40dp）+ item_selector_dropdown
        // 与 @drawable/ai_selector_bg，因此高度 / 圆角 / 背景 / 字号 / 内边距天然一致。
        // 选中项用紧凑版 40dp 而不是标准的 48dp：本页把标签与选择器压在同行，
        // 48dp 的框会让这张卡撑成半屏、也比同行的标签显得过大；弹层行高不变。
        // 不要把它换成 item_selector_spinner —— 那一份是其它页面的 48dp token。

        accountAdapter = new ArrayAdapter<>(this,
                R.layout.item_selector_spinner_compact, accountLabels);
        accountAdapter.setDropDownViewResource(R.layout.item_selector_dropdown);
        spAccount.setAdapter(accountAdapter);

        // Provider 只把"画出来的文字"换成 display_name，列表里的数据仍是模块名
        // （currentProvider 与 stats 的 key 都是模块名）
        providerAdapter = new ProviderLabelAdapter(this,
                R.layout.item_selector_spinner_compact, providerNames,
                name -> {
                    if (name == null || name.equals(allFilterLabel)) {
                        return name;
                    }
                    return settingsManager != null
                            ? settingsManager.getProviderDisplayName(currentAccountId, name)
                            : name;
                });
        providerAdapter.setDropDownViewResource(R.layout.item_selector_dropdown);
        spProvider.setAdapter(providerAdapter);

        modelAdapter = new ArrayAdapter<>(this,
                R.layout.item_selector_spinner_compact, modelNames);
        modelAdapter.setDropDownViewResource(R.layout.item_selector_dropdown);
        spModel.setAdapter(modelAdapter);

        // 时间窗口：下标与 WINDOW_* 常量一一对应
        windowLabels.add(getString(R.string.usage_window_total));
        windowLabels.add(getString(R.string.usage_window_24h));
        windowLabels.add(getString(R.string.usage_window_7d));
        windowLabels.add(getString(R.string.usage_window_30d));
        windowAdapter = new ArrayAdapter<>(this,
                R.layout.item_selector_spinner_compact, windowLabels);
        windowAdapter.setDropDownViewResource(R.layout.item_selector_dropdown);
        spWindow.setAdapter(windowAdapter);
        suppressWindowListener = true;
        spWindow.setSelection(currentWindow);
        suppressWindowListener = false;

        // 下拉箭头：点击等同点击 Spinner（与设置页 / 会话设置页一致）
        findViewById(R.id.iv_usage_account_arrow).setOnClickListener(v -> spAccount.performClick());
        findViewById(R.id.iv_usage_provider_arrow).setOnClickListener(v -> spProvider.performClick());
        findViewById(R.id.iv_usage_model_arrow).setOnClickListener(v -> spModel.performClick());
        findViewById(R.id.iv_usage_window_arrow).setOnClickListener(v -> spWindow.performClick());

        // Account 选择监听：切换服务器后重新拉取
        spAccount.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (suppressAccountListener || position < 0 || position >= usageAccounts.size()) {
                    return;
                }
                activateAccount(usageAccounts.get(position));
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        // Provider 选择监听（本地筛选，不重新请求）
        spProvider.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (suppressProviderListener || position < 0 || position >= providerNames.size()) {
                    return;
                }
                String selected = keyFromLabel(providerNames.get(position));
                currentProvider = selected;
                updateModelSpinner(lastStats, ALL.equals(selected) ? null : selected);
                currentModel = ALL;
                applyFilter();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        // Model 选择监听
        spModel.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (suppressModelListener || position < 0 || position >= modelNames.size()) {
                    return;
                }
                currentModel = keyFromLabel(modelNames.get(position));
                applyFilter();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        // 时间窗口选择监听：窗口是服务端参数，必须重新拉取
        spWindow.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (suppressWindowListener || position < 0 || position > WINDOW_30D) {
                    return;
                }
                if (position != currentWindow) {
                    currentWindow = position;
                    refresh();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    // ------------------------------------------------------------------
    // 账号切换
    // ------------------------------------------------------------------

    /** 收集配置完整（URL 与 API Key 均非空）的账号，用于账号筛选 Spinner */
    private void collectUsageAccounts() {
        usageAccounts.clear();
        accountLabels.clear();
        for (Account account : accountManager.getAccounts()) {
            if (account.getUrl() == null || account.getUrl().isEmpty()) {
                continue;
            }
            if (account.getApiKey() == null || account.getApiKey().isEmpty()) {
                continue;
            }
            usageAccounts.add(account);
            // 默认账号追加标记，便于区分同名账号
            String label = account.getDisplayName();
            if (account.isDefault()) {
                label = label + " · " + getString(R.string.default_account);
            }
            accountLabels.add(label);
        }
    }

    /** 根据账号 ID 找到 Spinner 下标，找不到时返回 0 */
    private int indexOfAccountId(String accountId) {
        if (accountId != null) {
            for (int i = 0; i < usageAccounts.size(); i++) {
                if (accountId.equals(usageAccounts.get(i).getId())) {
                    return i;
                }
            }
        }
        return 0;
    }

    /** 切换到指定账号：重建 ApiClient、重置筛选状态并重新拉取数据 */
    private void activateAccount(Account account) {
        apiClient = new ApiClient(account.getUrl(), account.getApiKey());
        currentAccountId = account.getId();

        // 切换数据源后旧的筛选结果不再有效，全部重置
        lastStats = null;
        currentProvider = ALL;
        currentModel = ALL;

        suppressProviderListener = true;
        providerNames.clear();
        providerNames.add(allFilterLabel);
        providerAdapter.notifyDataSetChanged();
        spProvider.setSelection(0);
        suppressProviderListener = false;

        updateModelSpinner(null, null);

        clearRecords();
        renderSummary(0, 0, 0, 0, 0, 0);

        refreshProviderDisplayNames(account);
        refresh();
    }

    /**
     * 拉取 provider 展示名（display_name）
     *
     * 与 SessionListActivity / ChatActivity 同一套缓存：只在 SettingsManager 判定
     * 过期时才请求，成功后落盘并重绘（把 provider 展示名换进明细行标题）。
     * 请求失败完全静默 —— 没有展示名时回落模块名，不影响统计本身。
     */
    private void refreshProviderDisplayNames(Account account) {
        if (settingsManager == null || account == null) {
            return;
        }
        final String accountId = account.getId();
        if (!settingsManager.isProviderDisplayNamesStale(accountId)) {
            return;
        }
        if (providerNamesRefreshing) {
            return;
        }
        providerNamesRefreshing = true;
        new ApiClient(account.getUrl(), account.getApiKey())
                .getProviders(new ApiClient.ProvidersCallback() {
                    @Override
                    public void onSuccess(List<Provider> providers) {
                        providerNamesRefreshing = false;
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) {
                                return;
                            }
                            settingsManager.saveProviderDisplayNames(accountId,
                                    Provider.toDisplayNameMap(providers));
                            // 只重绘标题（provider 展示名），不再发请求
                            if (accountId.equals(currentAccountId)) {
                                providerAdapter.notifyDataSetChanged();
                                applyFilter();
                            }
                        });
                    }

                    @Override
                    public void onError(String error) {
                        providerNamesRefreshing = false;
                    }
                });
    }

    // ------------------------------------------------------------------
    // 数据加载
    // ------------------------------------------------------------------

    /** 按当前时间窗口从服务端拉取数据 */
    private void refresh() {
        if (apiClient == null || loading) {
            return;
        }
        loading = true;
        progressBar.setVisibility(View.VISIBLE);
        tvUsageStatus.setText("");
        tvUsageStatus.setVisibility(View.GONE);

        int hours = 0;
        int days = 0;
        switch (currentWindow) {
            case WINDOW_24H:
                hours = 24;
                break;
            case WINDOW_7D:
                days = 7;
                break;
            case WINDOW_30D:
                days = 30;
                break;
            case WINDOW_TOTAL:
            default:
                break;
        }

        apiClient.getUsageStats(hours, days, new ApiClient.UsageStatsCallback() {
            @Override
            public void onSuccess(UsageStats stats) {
                runOnUiThread(() -> {
                    loading = false;
                    progressBar.setVisibility(View.GONE);
                    lastStats = stats;
                    rebuildSpinners();
                    applyFilter();
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    loading = false;
                    progressBar.setVisibility(View.GONE);
                    // 失败提示放在筛选卡底部那一行（文案沿用全局 load_failed）；
                    // 布局里默认 GONE，这里必须同时置 VISIBLE，否则失败原因看不见
                    tvUsageStatus.setText(getString(R.string.load_failed, error));
                    tvUsageStatus.setVisibility(View.VISIBLE);
                });
            }
        });
    }

    /** 数据加载后重建 Provider Spinner 选项（"全部" + 所有 provider），并重置筛选 */
    private void rebuildSpinners() {
        currentProvider = ALL;
        currentModel = ALL;

        suppressProviderListener = true;
        providerNames.clear();
        providerNames.add(allFilterLabel);
        if (lastStats != null) {
            providerNames.addAll(lastStats.getStats().keySet());
        }
        providerAdapter.notifyDataSetChanged();
        spProvider.setSelection(0);
        suppressProviderListener = false;

        updateModelSpinner(lastStats, null);
    }

    /**
     * 根据 provider 筛选重建 Model Spinner
     * @param provider null 表示"全部"（聚合所有 provider 的 model 去重）
     */
    private void updateModelSpinner(UsageStats stats, String provider) {
        suppressModelListener = true;
        modelNames.clear();
        modelNames.add(allFilterLabel);
        if (stats != null) {
            Map<String, Boolean> seen = new LinkedHashMap<>();
            for (Map.Entry<String, Map<String, UsageRecord>> entry : stats.getStats().entrySet()) {
                if (provider != null && !provider.equals(entry.getKey())) {
                    continue;
                }
                for (String model : entry.getValue().keySet()) {
                    seen.put(model, Boolean.TRUE);
                }
            }
            modelNames.addAll(seen.keySet());
        }
        modelAdapter.notifyDataSetChanged();
        spModel.setSelection(0);
        suppressModelListener = false;
    }

    // ------------------------------------------------------------------
    // 本地筛选与展示
    // ------------------------------------------------------------------

    /** 按当前 provider/model 筛选并刷新明细行与概要卡 */
    private void applyFilter() {
        llUsageRecords.removeAllViews();

        int recordCount = 0;
        long totalRequests = 0;
        long totalTokens = 0;
        long totalPrompt = 0;
        long totalCompletion = 0;
        long totalCached = 0;

        if (lastStats != null) {
            for (Map.Entry<String, Map<String, UsageRecord>> providerEntry
                    : lastStats.getStats().entrySet()) {
                String provider = providerEntry.getKey();
                if (!ALL.equals(currentProvider) && !currentProvider.equals(provider)) {
                    continue;
                }
                // 明细行标题里的 provider 用展示名渲染，模块名仍是筛选的主键
                String providerLabel = settingsManager != null
                        ? settingsManager.getProviderDisplayName(currentAccountId, provider)
                        : provider;
                for (Map.Entry<String, UsageRecord> modelEntry
                        : providerEntry.getValue().entrySet()) {
                    String model = modelEntry.getKey();
                    if (!ALL.equals(currentModel) && !currentModel.equals(model)) {
                        continue;
                    }
                    UsageRecord record = modelEntry.getValue();
                    // 未筛选 provider 时显示 "provider / model"，已筛选时只显示 model
                    String title = ALL.equals(currentProvider)
                            ? providerLabel + " / " + model : model;
                    addUsageRow(recordCount, title, record);
                    recordCount++;
                    totalRequests += record.getRequests();
                    totalTokens += record.getTotalTokens();
                    totalPrompt += record.getPromptTokens();
                    totalCompletion += record.getCompletionTokens();
                    totalCached += record.getCachedTokens();
                }
            }
        }

        tvUsageEmpty.setVisibility(recordCount == 0 ? View.VISIBLE : View.GONE);

        // 概要卡汇总当前筛选后的全部记录。总量直接用服务端 total_tokens 的累加值
        // （= prompt + completion），而不是把输入输出再相加一遍，避免与服务器口径
        // 不一致时出现对不上的数字。
        renderSummary(recordCount, totalRequests, totalTokens,
                totalPrompt, totalCompletion, totalCached);
    }

    /** 清空明细行（切账号 / 重建时用，避免旧行留一帧） */
    private void clearRecords() {
        llUsageRecords.removeAllViews();
        tvUsageEmpty.setVisibility(View.GONE);
    }

    /**
     * 追加一行明细（item_usage_record）
     *
     * 行本身没有背景 / 圆角 / 外边距，卡片表面由外层 @style/Widget.Nova.Card 提供，
     * 行间 1dp 分隔线在行布局里，第一条由这里隐藏。
     */
    private void addUsageRow(int index, String title, UsageRecord record) {
        View row = LayoutInflater.from(this)
                .inflate(R.layout.item_usage_record, llUsageRecords, false);
        if (index == 0) {
            row.findViewById(R.id.usage_record_divider).setVisibility(View.GONE);
        }
        ((TextView) row.findViewById(R.id.tv_usage_title)).setText(title);
        ((TextView) row.findViewById(R.id.tv_usage_tokens)).setText(
                getString(R.string.usage_tokens_format,
                        Session.formatTokens(record.getTotalTokens()),
                        Session.formatTokens(record.getPromptTokens()),
                        Session.formatTokens(record.getCompletionTokens())));
        ((TextView) row.findViewById(R.id.tv_usage_requests)).setText(
                getString(R.string.usage_row_requests_format, record.getRequests()));

        TextView tvCached = row.findViewById(R.id.tv_usage_cached);
        if (record.getCachedTokens() > 0) {
            int cachePct = Session.cacheHitPercent(
                    record.getPromptTokens(), record.getCachedTokens());
            tvCached.setText(getString(R.string.usage_cached_format,
                    Session.formatTokens(record.getCachedTokens()), cachePct + "%"));
            tvCached.setVisibility(View.VISIBLE);
        } else {
            tvCached.setVisibility(View.GONE);
        }
        llUsageRecords.addView(row);
    }

    /**
     * 渲染统计概要卡片
     *
     * 结构照搬会话设置页的 Token 用量卡片：三列（总 / 输入 / 输出）+ 缓存命中
     * 数值与进度条 + 一行明细统计。没有记录时整卡隐藏。
     *
     * cached 为 0（例如该 provider 不使用前缀缓存）时省略缓存徽标与缓存行，
     * 避免出现没有信息量的「⚡0%」。
     */
    private void renderSummary(int recordCount, long totalRequests, long totalTokens,
                               long totalPrompt, long totalCompletion, long totalCached) {
        if (recordCount <= 0) {
            cardUsageSummary.setVisibility(View.GONE);
            return;
        }
        cardUsageSummary.setVisibility(View.VISIBLE);

        tvTokenTotal.setText(Session.formatTokens(totalTokens));
        tvTokenInput.setText(Session.formatTokens(totalPrompt));
        tvTokenOutput.setText(Session.formatTokens(totalCompletion));
        tvUsageCounts.setText(getString(R.string.usage_counts_format,
                Session.formatTokens(totalRequests), recordCount));

        if (totalCached > 0) {
            int cachePct = Session.cacheHitPercent(totalPrompt, totalCached);
            tvCacheHitBadge.setText(getString(R.string.token_usage_cache_hit_rate, cachePct + "%"));
            tvCacheHitBadge.setVisibility(View.VISIBLE);
            llTokenCached.setVisibility(View.VISIBLE);
            tvTokenCached.setText(Session.formatTokens(totalCached));
            pbCacheHit.setProgress(cachePct);
        } else {
            tvCacheHitBadge.setVisibility(View.GONE);
            llTokenCached.setVisibility(View.GONE);
            pbCacheHit.setProgress(0);
        }
    }

    // ------------------------------------------------------------------
    // 清空统计
    // ------------------------------------------------------------------

    private void confirmClear() {
        if (apiClient == null) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.usage_clear_title)
                .setMessage(R.string.usage_clear_message)
                .setPositiveButton(R.string.clear, (dialog, which) -> clearUsageStats())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void clearUsageStats() {
        if (apiClient == null) {
            return;
        }
        apiClient.clearUsageStats(new ApiClient.ClearUsageStatsCallback() {
            @Override
            public void onSuccess() {
                runOnUiThread(() -> {
                    Toast.makeText(UsageStatsActivity.this,
                            R.string.usage_cleared, Toast.LENGTH_SHORT).show();
                    refresh();
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() ->
                        Toast.makeText(UsageStatsActivity.this,
                                getString(R.string.usage_clear_failed, error),
                                Toast.LENGTH_SHORT).show());
            }
        });
    }

    // ------------------------------------------------------------------
    // 菜单
    // ------------------------------------------------------------------

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.usage_stats_menu, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == android.R.id.home) {
            finish();
            return true;
        }
        if (id == R.id.action_refresh) {
            refresh();
            return true;
        }
        if (id == R.id.action_clear) {
            confirmClear();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    // ------------------------------------------------------------------
    // 工具方法
    // ------------------------------------------------------------------

    /** Spinner 标签 -> 真实键："全部"标签映射为 "*"，其余原样返回 */
    private String keyFromLabel(String label) {
        if (label == null || label.equals(allFilterLabel)) {
            return ALL;
        }
        return label;
    }
}

