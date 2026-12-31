package net.wsdjeg.nova;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.chip.ChipGroup;

import java.util.ArrayList;
import java.util.List;

/**
 * 服务端运行时日志查看器
 *
 * 基于 chat.nvim HTTP API:
 * - GET /logs: 获取运行时日志（支持 after 行号游标 + level 级别过滤）
 * - DELETE /logs: 清空服务端日志
 *
 * 增量轮询（不再每轮全量拉取）:
 * 每轮带上上一轮响应里的 next 作为 after 游标，只取新增的行。
 * - 游标是原始缓冲区的**行号**；level / name / tail 只影响返回哪些行，绝不移动游标，
 *   所以开着级别过滤也能一直推进，不会因为被过滤掉的行而原地打转。
 * - reset=true 表示游标失效（日志被清空 / 截断），本轮内容作为新的全量积压替换列表。
 * - 旧版服务端不返回 next，此时 cursorSupported=false，自动退化为每轮全量拉取。
 * 游标只决定「取哪些行」；过滤器变更、手动刷新、清空日志、切换账号都要求
 * 一次全量重载（丢弃游标并作废在途响应）。
 *
 * 功能:
 * - 账号选择 Spinner: 每台服务器各自暴露 /logs，日志互不相同，切换账号即切换数据源
 * - 级别筛选 Chip: 全部 / 错误 / 警告及以上 / 信息及以上 / 调试及以上
 * - 自动刷新（默认开启，3 秒轮询，可在菜单中开关）
 * - 点击日志行查看完整内容并复制
 * - 复制全部日志 / 清空服务端日志（需确认）
 */
public class ServerLogActivity extends AppCompatActivity implements ServerLogAdapter.OnLogClickListener {

    private static final long AUTO_REFRESH_INTERVAL_MS = 3000;

    /**
     * 首次 / 全量请求只取末尾这么多行。
     * 服务端日志缓冲区可以长得很大（几万行），全量拉回手机会直接卡死；
     * 游标对齐之后的增量轮询不带 tail（否则一次涌出超过该行数会丢中间部分）。
     */
    private static final int INITIAL_TAIL_LINES = 100;

    /** 旋转屏幕后恢复所选账号的 key */
    private static final String STATE_ACCOUNT_ID = "state_server_log_account_id";

    private AccountManager accountManager;
    private ApiClient apiClient;

    private Spinner spAccount;
    private ServerLogAdapter adapter;
    private LinearLayoutManager layoutManager;
    private TextView tvStats;
    private TextView tvEmpty;
    private RecyclerView rvLogs;

    private ArrayAdapter<String> accountAdapter;

    /** 可用于查询日志的账号（URL 与 API Key 均非空） */
    private final List<Account> logAccounts = new ArrayList<>();
    private final List<String> accountLabels = new ArrayList<>();

    /** 级别过滤参数: null = 不过滤, 可选 "error" / "warn" / "info" / "debug" */
    private String levelFilter = null;

    private boolean autoRefresh = true;
    private boolean refreshing = false;
    private boolean suppressAccountListener = false;

    /**
     * 增量游标（原始日志缓冲区的行号）: 下一轮请求带的 after。
     * -1 表示下一轮做全量拉取，用于首次加载 / 切换账号 / 切换过滤器 /
     * 手动刷新 / 清空日志之后。
     */
    private int logCursor = -1;

    /**
     * 服务端是否支持 after 游标（响应里带 next）。
     * 旧版服务端不返回 next，此时不能带 after，否则游标永远不前进、
     * 每轮都拿到同样的行，必须退化为全量轮询。
     */
    private boolean cursorSupported = false;

    /**
     * 请求序号：切换账号 / 全量重载时自增，用于丢弃仍在路上的旧响应，
     * 否则慢响应会把新账号（或旧过滤器）的内容盖回来。
     */
    private int requestSeq = 0;

    private Handler handler;
    private Runnable autoRefreshRunnable;
    private MenuItem autoRefreshItem;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_server_log);

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle(R.string.title_server_log);
        }

        accountManager = AccountManager.getInstance(this);
        collectLogAccounts();

        if (logAccounts.isEmpty()) {
            // 没有任何配置完整的账号，无法查询服务端日志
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

        activateAccount(logAccounts.get(initialIndex));
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (spAccount != null && spAccount.getSelectedItemPosition() >= 0
                && spAccount.getSelectedItemPosition() < logAccounts.size()) {
            outState.putString(STATE_ACCOUNT_ID,
                    logAccounts.get(spAccount.getSelectedItemPosition()).getId());
        }
    }

    /** 绑定视图 + 事件监听 */
    private void initViews() {
        tvStats = findViewById(R.id.tv_server_log_stats);
        tvEmpty = findViewById(R.id.tv_server_log_empty);
        rvLogs = findViewById(R.id.rv_server_logs);
        spAccount = findViewById(R.id.sp_server_log_account);

        adapter = new ServerLogAdapter(this);
        layoutManager = new LinearLayoutManager(this);
        rvLogs.setLayoutManager(layoutManager);
        rvLogs.setAdapter(adapter);

        // 账号 Spinner：切换服务器后重建 ApiClient 并重新拉取
        // item 布局与设置页共用 item_selector_spinner / item_selector_dropdown，保证观感一致
        accountAdapter = new ArrayAdapter<>(this,
                R.layout.item_selector_spinner, accountLabels);
        accountAdapter.setDropDownViewResource(R.layout.item_selector_dropdown);
        spAccount.setAdapter(accountAdapter);
        spAccount.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (suppressAccountListener || position < 0 || position >= logAccounts.size()) {
                    return;
                }
                activateAccount(logAccounts.get(position));
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        // 级别筛选 Chip（单选）
        // 列表里已有的是旧过滤器的结果，必须全量重载一次。
        ChipGroup chipGroup = findViewById(R.id.cg_server_log_levels);
        chipGroup.setOnCheckedStateChangeListener((group, checkedIds) -> {
            levelFilter = levelFromChipId(checkedIds.isEmpty() ? 0 : checkedIds.get(0));
            requestFullReload(false);
        });

        handler = new Handler(Looper.getMainLooper());
        autoRefreshRunnable = new Runnable() {
            @Override
            public void run() {
                refreshLogs(true);
                if (autoRefresh) {
                    handler.postDelayed(this, AUTO_REFRESH_INTERVAL_MS);
                }
            }
        };
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 注意：屏幕上正在显示另一台服务器的日志时，不要在这里无条件刷新
        // 那个账号未初始化时 apiClient 为 null，refreshLogs 里已有判空保护
        refreshLogs(true);
        startAutoRefresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopAutoRefresh();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.server_log_menu, menu);
        autoRefreshItem = menu.findItem(R.id.action_auto_refresh);
        autoRefreshItem.setChecked(autoRefresh);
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
            // 手动刷新 = 全量重载（只有自动轮询才走增量游标）
            requestFullReload(false);
            return true;
        }
        if (id == R.id.action_auto_refresh) {
            autoRefresh = !autoRefresh;
            item.setChecked(autoRefresh);
            if (autoRefresh) {
                startAutoRefresh();
            } else {
                stopAutoRefresh();
            }
            return true;
        }
        if (id == R.id.action_copy_all) {
            copyToClipboard(adapter.getAllText());
            return true;
        }
        if (id == R.id.action_clear) {
            confirmClearLogs();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    // ------------------------------------------------------------------
    // 账号切换
    // ------------------------------------------------------------------

    /** 收集配置完整（URL 与 API Key 均非空）的账号，用于账号筛选 Spinner */
    private void collectLogAccounts() {
        logAccounts.clear();
        accountLabels.clear();
        for (Account account : accountManager.getAccounts()) {
            if (account.getUrl() == null || account.getUrl().isEmpty()) {
                continue;
            }
            if (account.getApiKey() == null || account.getApiKey().isEmpty()) {
                continue;
            }
            logAccounts.add(account);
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
            for (int i = 0; i < logAccounts.size(); i++) {
                if (accountId.equals(logAccounts.get(i).getId())) {
                    return i;
                }
            }
        }
        return 0;
    }

    /** 切换到指定账号：重建 ApiClient、清空列表并重新拉取日志 */
    private void activateAccount(Account account) {
        apiClient = new ApiClient(account.getUrl(), account.getApiKey());

        // 换了服务器，行号游标与游标能力都要重来
        logCursor = -1;
        cursorSupported = false;

        // 作废上一台服务器仍在路上的响应：序号自增 + 释放请求锁，
        // 否则慢响应会覆盖新账号的日志
        requestSeq++;
        refreshing = false;

        // 清空上一台服务器的日志，避免混淆
        adapter.setData(new ArrayList<>());
        tvEmpty.setVisibility(View.GONE);
        tvStats.setText(R.string.loading);

        refreshLogs(false);
    }

    // ------------------------------------------------------------------
    // 数据加载
    // ------------------------------------------------------------------

    /**
     * 请求一次全量重载（丢弃游标）
     *
     * 在途响应一并作废（requestSeq 自增 + 释放请求锁），否则那一轮用旧参数
     * 发出的结果会在重载之后才到达，把列表盖回旧内容、并把游标重新写回非 -1。
     */
    private void requestFullReload(boolean silent) {
        logCursor = -1;
        requestSeq++;
        refreshing = false;
        refreshLogs(silent);
    }

    /**
     * 刷新日志
     *
     * @param silent true 时不显示加载提示（用于自动轮询）
     */
    private void refreshLogs(boolean silent) {
        if (apiClient == null || refreshing) {
            return;
        }
        refreshing = true;
        final int seq = requestSeq;
        if (!silent) {
            tvStats.setText(R.string.loading);
        }
        // 游标可用且已对齐时只取新增行；首次加载 / 旧版服务端退化为全量
        final int after = cursorSupported ? logCursor : -1;
        // 全量请求（after < 0）只取末尾 INITIAL_TAIL_LINES 行，否则服务端会把
        // 整个日志缓冲区倒回来，手机上直接卡死；增量请求绝不能带 tail ——
        // 一次涌出超过 tail 行时中间部分会被无声丢掉。
        // next 恒等于原始总行数，所以带 tail 的首屏照样把游标对齐到缓冲区末尾。
        final int tail = after < 0 ? INITIAL_TAIL_LINES : 0;
        apiClient.getLogs(levelFilter, null, tail, after, new ApiClient.LogsCallback() {
            @Override
            public void onSuccess(LogsPage page) {
                runOnUiThread(() -> {
                    if (seq != requestSeq) {
                        // 已切换账号或已发起重载，丢弃这次迟到的响应
                        return;
                    }
                    refreshing = false;
                    boolean wasAtBottom = isAtBottom();
                    boolean changed = applyPage(page);
                    updateStats(null);
                    if (changed && wasAtBottom && adapter.getItemCount() > 0) {
                        rvLogs.scrollToPosition(adapter.getItemCount() - 1);
                    }
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    if (seq != requestSeq) {
                        return;
                    }
                    refreshing = false;
                    updateStats(error);
                });
            }
        });
    }

    /**
     * 把一次响应并入列表
     *
     * 全量替换的三种情况：首次加载 / 游标被服务端判定失效（reset）/ 服务端不支持游标。
     * 其余情况是增量追加，只插入新增的行。
     *
     * @return 列表内容是否发生变化
     */
    private boolean applyPage(LogsPage page) {
        cursorSupported = page.isCursorSupported();
        boolean fullReplace = !cursorSupported || page.isReset() || logCursor < 0;

        boolean changed = fullReplace
                ? adapter.setData(page.getLogs())
                : adapter.appendData(page.getLogs());

        // 游标始终对齐到服务端缓冲区末尾（next 恒等于原始总行数），
        // 与本次是否过滤、是否真的新增了行无关。
        logCursor = cursorSupported ? page.getNext() : -1;
        return changed;
    }

    /** 更新统计栏: 正常显示条数, 出错时显示错误信息 */
    private void updateStats(String error) {
        if (error != null) {
            tvStats.setText(getString(R.string.read_log_failed, error));
        } else {
            tvStats.setText(getString(R.string.server_log_stats_format, adapter.getItemCount()));
        }
        tvEmpty.setVisibility(
                adapter.getItemCount() == 0 && error == null ? View.VISIBLE : View.GONE);
    }

    /** 列表是否已滚动到底部（自动刷新时保持跟随） */
    private boolean isAtBottom() {
        int last = layoutManager.findLastVisibleItemPosition();
        int count = adapter.getItemCount();
        return count == 0 || last >= count - 2;
    }

    // ------------------------------------------------------------------
    // 自动刷新
    // ------------------------------------------------------------------

    private void startAutoRefresh() {
        if (handler == null || autoRefreshRunnable == null) {
            return;
        }
        handler.removeCallbacks(autoRefreshRunnable);
        if (autoRefresh) {
            handler.postDelayed(autoRefreshRunnable, AUTO_REFRESH_INTERVAL_MS);
        }
    }

    private void stopAutoRefresh() {
        if (handler != null && autoRefreshRunnable != null) {
            handler.removeCallbacks(autoRefreshRunnable);
        }
    }

    // ------------------------------------------------------------------
    // 清空服务端日志
    // ------------------------------------------------------------------

    private void confirmClearLogs() {
        if (apiClient == null) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.server_log_clear_title)
                .setMessage(R.string.server_log_clear_message)
                .setPositiveButton(R.string.clear, (dialog, which) -> clearServerLogs())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void clearServerLogs() {
        if (apiClient == null) {
            return;
        }
        apiClient.clearLogs(new ApiClient.ClearLogsCallback() {
            @Override
            public void onSuccess() {
                runOnUiThread(() -> {
                    Toast.makeText(ServerLogActivity.this,
                            R.string.server_log_cleared, Toast.LENGTH_SHORT).show();
                    // 清空后旧游标必然失效：直接丢弃游标并清屏，下一轮从零开始。
                    // 不依赖 reset 标记 —— 若清空后日志又长过旧游标，服务端只会当
                    // 它是有效游标，那样就只拿到半截内容。
                    adapter.setData(new ArrayList<>());
                    requestFullReload(true);
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() ->
                        Toast.makeText(ServerLogActivity.this,
                                getString(R.string.server_log_clear_failed, error),
                                Toast.LENGTH_SHORT).show());
            }
        });
    }

    // ------------------------------------------------------------------
    // 详情 / 复制
    // ------------------------------------------------------------------

    @Override
    public void onLogClick(String line) {
        TextView tv = new TextView(this);
        tv.setText(line);
        tv.setTextIsSelectable(true);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(12);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad / 2, pad, 0);

        new AlertDialog.Builder(this)
                .setTitle(R.string.log_detail_title)
                .setView(tv)
                .setPositiveButton(R.string.log_copy_entry,
                        (dialog, which) -> copyToClipboard(line))
                .setNegativeButton(R.string.close, null)
                .show();
    }

    private void copyToClipboard(String text) {
        if (text == null || text.isEmpty()) {
            Toast.makeText(this, R.string.log_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("NovaServerLog", text));
        }
        Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show();
    }

    /** Chip ID -> API level 参数 */
    private String levelFromChipId(int chipId) {
        if (chipId == R.id.chip_server_filter_error) {
            return "error";
        }
        if (chipId == R.id.chip_server_filter_warn) {
            return "warn";
        }
        if (chipId == R.id.chip_server_filter_info) {
            return "info";
        }
        if (chipId == R.id.chip_server_filter_debug) {
            return "debug";
        }
        return null; // 全部
    }
}

