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
 * - GET /logs: 获取运行时日志（after 正向游标 + before 反向游标 + level 过滤）
 * - DELETE /logs: 清空服务端日志
 *
 * 两个游标方向互不相关：
 * - **正向**（after）用于自动轮询追新：每轮带上上一轮响应里的 next 作为 after。
 *   `next` 恒等于原始缓冲区总行数，level / name / tail 只影响返回哪些行，
 *   绝不移动游标，所以开着级别过滤也能一直推进。
 * - **反向**（before）用于向顶部翻页：首屏 `tail=100` 拿最后 100 行，同时拿到
 *   `prev`（本次第一行的原始行号）；滚到顶部时用 `before=prev&tail=100` 再往
 *   前取一页并**前置**到列表头部。`prev == 0` 表示已经到顶，必须停止请求。
 *
 * 三条判定顺序（与服务端 handler 一致）：
 * 1. 响应带 `reset: true` → 服务端日志被清空 / 缓冲区被截断，本地游标全部失效：
 *    清空已显示内容，用本次返回的内容重新开始，并按新的 prev 更新游标；
 * 2. 否则 `prev == 0` → 到顶，提示并停止继续请求（空 logs + prev==0 同样按到顶，
 *    否则过滤条件下一窗口没命中行就会陷入死循环请求）；
 * 3. 否则继续用 prev 作为下一次的 before。
 *
 * 功能:
 * - 账号选择 Spinner: 每台服务器各自暴露 /logs，日志互不相同，切换账号即切换数据源
 * - 级别筛选 Chip: 全部 / 错误 / 警告及以上 / 信息及以上 / 调试及以上
 * - 自动刷新（默认开启，3 秒轮询，可在菜单中开关）
 * - 滚到顶部向上翻页加载更早的日志
 * - 点击日志行查看完整内容并复制
 * - 复制全部日志 / 清空服务端日志（需确认）
 */
public class ServerLogActivity extends AppCompatActivity implements ServerLogAdapter.OnLogClickListener {

    private static final long AUTO_REFRESH_INTERVAL_MS = 3000;

    /** 向上翻页的节流间隔：滚动事件很密，不节流会把同一页反复请求多次 */
    private static final long MIN_LOAD_OLDER_INTERVAL_MS = 300;

    /**
     * 页大小（同时也是首次 / 全量请求的行数上限）。
     * 服务端日志缓冲区可以长得很大（几万行），全量拉回手机会直接卡死；
     * 游标对齐之后的增量轮询不带 tail（否则一次涌出超过该行数会丢中间部分），
     * 而向上翻页则把同一个值当作 before 窗口的大小。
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
     * 正向游标（原始日志缓冲区的行号）: 下一轮增量请求带的 after。
     * -1 表示下一轮做全量拉取，用于首次加载 / 切换账号 / 切换过滤器 /
     * 手动刷新 / 清空日志之后。
     */
    private int logCursor = -1;

    /**
     * 反向游标（原始日志缓冲区的行号）: 下一次向上翻页带的 before。
     * <= 0 表示没有更早的日志可翻（-1 = 尚未拿到 / 旧版服务端，0 = 已到顶）。
     */
    private int prevCursor = -1;

    /** 服务端当前日志缓冲区总行数（响应里的 total），用于统计栏显示 */
    private int serverTotal = -1;

    /** 是否正在拉取更早的一页 */
    private boolean loadingOlder = false;

    /** 上一次触发向上翻页的时间（节流用） */
    private long lastLoadOlderTime = 0L;

    /**
     * 服务端是否支持 after 游标（响应里带 next）。
     * 旧版服务端不返回 next，此时不能带 after，否则游标永远不前进、
     * 每轮都拿到同样的行，必须退化为全量轮询。旧版也没有 prev，
     * 向上翻页能力一并不存在。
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

        // 滚到顶部时向上翻一页更早的日志（before 游标）
        // 只在用户向上滚（dy < 0）时判断，向下滚到底不触发
        rvLogs.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (dy >= 0) {
                    return;
                }
                maybeLoadOlderLogs();
            }

            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    maybeLoadOlderLogs();
                }
            }
        });

        // 账号 Spinner：切换服务器后重建 ApiClient 并重新拉取
        // item 布局与设置页共用 item_selector_spinner / item_selector_dropdown，保证观感一致
        accountAdapter = new ArrayAdapter<>(this,
                R.layout.item_selector_spinner, accountLabels);
        accountAdapter.setDropDownViewResource(R.layout.item_selector_dropdown);
        spAccount.setAdapter(accountAdapter);

        // 下拉箭头：点击等同点击 Spinner（与设置页 / 会话设置页一致）
        findViewById(R.id.iv_server_log_account_arrow)
                .setOnClickListener(v -> spAccount.performClick());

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
        resetCursors();

        // 作废上一台服务器仍在路上的响应：序号自增 + 释放请求锁，
        // 否则慢响应会覆盖新账号的日志
        requestSeq++;
        refreshing = false;
        loadingOlder = false;

        // 清空上一台服务器的日志，避免混淆
        adapter.setData(new ArrayList<>());
        tvEmpty.setVisibility(View.GONE);
        tvStats.setText(R.string.loading);

        refreshLogs(false);
    }

    /** 丢弃两个方向的游标与统计信息（换账号 / 换过滤器 / 清空之后） */
    private void resetCursors() {
        logCursor = -1;
        prevCursor = -1;
        cursorSupported = false;
        serverTotal = -1;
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
        prevCursor = -1;
        requestSeq++;
        refreshing = false;
        loadingOlder = false;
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
     * 把一次响应并入列表（正向：追加新行 / 全量替换）
     *
     * 全量替换的三种情况：首次加载 / 游标被服务端判定失效（reset）/ 服务端不支持游标。
     * 其余情况是增量追加，只插入新增的行。
     *
     * 反向游标只在这三种「首屏 / 全量」情况下被写入：增量追加的响应里 prev 是
     * 本次新增窗口的第一行，跟已加载的历史头部毫无关系，写进去会把向上翻页
     * 的游标指到错误的位置。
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
        serverTotal = page.getTotal();

        if (fullReplace) {
            // 首屏 / 全量重载 / reset：反向游标重新播种。
            // 增量追加时刻意不动 prevCursor —— 那个响应的 prev 只是本次新增窗口
            // 的起点，跟已加载的历史头部毫无关系（改了就会把向上翻页指错位置）。
            prevCursor = page.getPrev();
        }
        return changed;
    }

    // ------------------------------------------------------------------
    // 反向翻页（向顶部加载更早的日志）
    // ------------------------------------------------------------------

    /**
     * 判断是否该向上翻页：列表顶端可见、还有更早的游标、且未在请求中
     *
     * 滚动事件很密（每帧都来），所以带 MIN_LOAD_OLDER_INTERVAL_MS 节流。
     */
    private void maybeLoadOlderLogs() {
        // 注意：不检查 refreshing —— 自动轮询（after 方向，追加到尾部）与
        // 向上翻页（before 方向，前置到头部）互不干扰，两个方向的请求可以并存。
        // 若在这里挡住，用户滚到顶正好撞上 3 秒一次的轮询就会丢触发。
        if (apiClient == null || loadingOlder) {
            return;
        }
        if (prevCursor <= 0) {
            // -1 = 还没有游标（首屏未回来 / 旧版服务端），0 = 已经到顶
            return;
        }
        if (adapter.getItemCount() == 0) {
            return;
        }
        // 必须确实是「第 0 行在视口里」才算滚到顶（-1 = 列表还没布局完，
        // 那种时候不该抢跑发请求）
        if (layoutManager.findFirstVisibleItemPosition() != 0) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastLoadOlderTime < MIN_LOAD_OLDER_INTERVAL_MS) {
            return;
        }
        lastLoadOlderTime = now;
        loadOlderLogs();
    }

    /**
     * 向上翻一页：before=prevCursor & tail=页大小，把结果前置到列表头部
     *
     * 判定顺序（与服务端 handler 一致）:
     * 1. reset=true → 服务端日志被清空 / 缓冲区被截断，本地游标全部失效：
     *    清空已显示内容，用本次返回的内容重新开始；
     * 2. prev == 0 → 到顶，提示并停止继续请求；
     * 3. 否则继续用新的 prev 作为下一次的 before。
     */
    private void loadOlderLogs() {
        if (apiClient == null || loadingOlder) {
            return;
        }
        loadingOlder = true;
        final int seq = requestSeq;
        final int before = prevCursor;

        // 前置插入前先记住视口里的第一条：插入后按「插入的行数」补偿，
        // 否则用户正在看的那一行会被顶下去
        final int anchorPos = layoutManager.findFirstVisibleItemPosition();
        final View anchorView = anchorPos >= 0
                ? layoutManager.findViewByPosition(anchorPos) : null;
        final int anchorOffset = anchorView != null ? anchorView.getTop() : 0;

        // 向上翻页绝不带 after（那是向新的增量轮询）
        apiClient.getLogs(levelFilter, null, INITIAL_TAIL_LINES, -1, before,
                new ApiClient.LogsCallback() {
            @Override
            public void onSuccess(LogsPage page) {
                runOnUiThread(() -> {
                    if (seq != requestSeq) {
                        // 已切换账号或发起全量重载：丢弃这次迟到的响应
                        return;
                    }
                    loadingOlder = false;
                    serverTotal = page.getTotal();

                    if (page.isReset()) {
                        // 3-1. 游标失效：服务端缓冲区被清空 / 截断。
                        // 本次返回的是最新的一段，本地旧内容与新内容已经无法拼接，
                        // 只能整体替换并重新播种两个游标。
                        resetCursors();
                        adapter.setData(page.getLogs());
                        cursorSupported = page.isCursorSupported();
                        logCursor = page.isCursorSupported() ? page.getNext() : -1;
                        prevCursor = page.getPrev();
                        updateStats(null);
                        if (adapter.getItemCount() > 0) {
                            rvLogs.scrollToPosition(adapter.getItemCount() - 1);
                        }
                        return;
                    }

                    int inserted = page.getLogs().size();
                    boolean changed = adapter.prependData(page.getLogs());
                    prevCursor = page.getPrev();
                    updateStats(null);

                    // 锚点补偿与「还能不能继续补」都要等布局跑完再判：
                    // 刚 notifyItemRangeInserted 完，位置与可滚动状态都还是旧的
                    final int newPos = anchorPos >= 0 ? anchorPos + inserted : -1;
                    rvLogs.post(() -> {
                        if (seq != requestSeq) {
                            return;
                        }
                        if (changed && inserted > 0 && newPos >= 0) {
                            layoutManager.scrollToPositionWithOffset(newPos, anchorOffset);
                        }
                        if (prevCursor <= 0) {
                            // 3-2. 到顶（空 logs + prev == 0 也算）：提示并停止继续请求
                            Toast.makeText(ServerLogActivity.this,
                                    R.string.server_log_top_reached, Toast.LENGTH_SHORT).show();
                        } else if (!rvLogs.canScrollVertically(-1)) {
                            // 3-3. 还有更早的日志，而列表还是滚不动（内容不足一屏，
                            // 或这一页被过滤得几乎没有行 —— count < 页大小时 prev
                            // 依然有效，继续翻即可）：延后自动再补一页。
                            // prev 单调递减，所以这个循环必然终止。
                            lastLoadOlderTime = 0L;
                            rvLogs.postDelayed(() -> maybeLoadOlderLogs(), 200);
                        }
                    });
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    if (seq != requestSeq) {
                        return;
                    }
                    loadingOlder = false;
                    Toast.makeText(ServerLogActivity.this,
                            getString(R.string.load_failed, error), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    /** 拼接统计栏文字（本地已加载行数 + 服务端缓冲区总行数） */
    private String buildStatsText() {
        if (serverTotal >= 0) {
            return getString(R.string.server_log_stats_with_total,
                    adapter.getItemCount(), serverTotal);
        }
        return getString(R.string.server_log_stats_format, adapter.getItemCount());
    }

    /** 更新统计栏: 正常显示条数, 出错时显示错误信息 */
    private void updateStats(String error) {
        if (error != null) {
            tvStats.setText(getString(R.string.read_log_failed, error));
        } else {
            tvStats.setText(buildStatsText());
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
                    resetCursors();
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

