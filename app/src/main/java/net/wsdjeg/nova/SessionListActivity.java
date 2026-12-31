package net.wsdjeg.nova;

import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SearchView;
import androidx.appcompat.widget.Toolbar;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.ItemTouchHelper;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.HashSet;

/**
 * 会话列表界面
 * 显示所有账号的会话（聚合视图）
 * 点击进入聊天界面
 * 支持会话置顶功能（左滑取消置顶，右滑置顶）
 * 支持按标题搜索会话
 */
public class SessionListActivity extends AppCompatActivity implements SessionAdapter.OnSessionClickListener {
    
    private static final int REFRESH_INTERVAL_MS = 5000; // 5秒刷新一次
    private static final int REQUEST_ACCOUNT_MANAGE = 1001;
    
    private RecyclerView rvSessions;
    private FloatingActionButton fabNewSession;
    private SessionAdapter adapter;
    private List<Session> sessions;       // 当前显示的会话（可能经过搜索过滤）
    private List<Session> allSessions;    // 全量会话列表（未过滤）
    private String searchQuery = "";      // 当前搜索关键词
    private SessionManager sessionManager;
    private SettingsManager settingsManager;
    private AccountManager accountManager;
    
    // 自动刷新相关
    private Handler refreshHandler;
    private Runnable refreshRunnable;
    private boolean isFirstRefreshDone = false;
    
    // 刷新在途标记（按账号）：同一个账号上一轮请求还没回来就不再发下一轮。
    // 服务器慢（读超时 30s）时 5 秒一次的自动刷新会把请求层层堆积，回调几乎同时
    // 返回，主线程被同步逻辑连续打满 —— 点击会话的触摸事件只能排队，表现出来的
    // 就是「点了没反应」。回调线程和 UI 线程都会碰这两个集合，用同步包装。
    private final Set<String> sessionsRefreshing =
            Collections.synchronizedSet(new HashSet<String>());
    private final Set<String> providerRefreshing =
            Collections.synchronizedSet(new HashSet<String>());
    
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_session_list);
        
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        
        sessionManager = new SessionManager(this);
        settingsManager = new SettingsManager(this);
        accountManager = AccountManager.getInstance(this);
        
        initViews();
        setupRecyclerView();
        setupAutoRefresh();
        
        // 先加载本地会话列表
        loadSessions();
        
        // 启动时刷新所有账号的会话列表
        refreshAllAccountsSessions();
    }
    
    @Override
    protected void onResume() {
        super.onResume();
        loadSessions();
        
        // 回到前台立刻同步一轮（startAutoRefresh 会马上 post 一次 refreshRunnable）。
        // 这里不再额外调 refreshAllAccountsSessions()：上一次是「onResume 直接跑一轮
        // + startAutoRefresh 又跑一轮」，等于每次回到列表就并发两轮同样的请求。
        if (accountManager.hasAccounts()) {
            startAutoRefresh();
        }
    }
    
    @Override
    protected void onPause() {
        super.onPause();
        stopAutoRefresh();
    }
    
    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopAutoRefresh();
    }
    
    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.session_list_menu, menu);
        
        // 配置搜索框
        MenuItem searchItem = menu.findItem(R.id.action_search);
        SearchView searchView = (SearchView) searchItem.getActionView();
        if (searchView != null) {
            searchView.setQueryHint(getString(R.string.search_session_hint));
            searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
                @Override
                public boolean onQueryTextSubmit(String query) {
                    return false;
                }
                
                @Override
                public boolean onQueryTextChange(String newText) {
                    searchQuery = newText != null ? newText.trim() : "";
                    applyFilter();
                    return true;
                }
            });
            
            // 收起搜索框时清空搜索词
            searchItem.setOnActionExpandListener(new MenuItem.OnActionExpandListener() {
                @Override
                public boolean onMenuItemActionExpand(MenuItem item) {
                    return true;
                }
                
                @Override
                public boolean onMenuItemActionCollapse(MenuItem item) {
                    searchQuery = "";
                    applyFilter();
                    return true;
                }
            });
        }
        
        return true;
    }
    
    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_settings) {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        } else if (id == R.id.action_accounts) {
            startActivityForResult(
                new Intent(this, AccountManagerActivity.class),
                REQUEST_ACCOUNT_MANAGE
            );
            return true;
        } else if (id == R.id.action_usage_stats) {
            startActivity(new Intent(this, UsageStatsActivity.class));
            return true;
        } else if (id == R.id.action_trash) {
            // 回收站：列出所有账号被删除的会话快照，可恢复或永久清除
            startActivity(new Intent(this, TrashActivity.class));
            return true;
        } else if (id == R.id.action_view_log) {
            startActivity(new Intent(this, LogViewerActivity.class));
            return true;
        } else if (id == R.id.action_server_log) {
            startActivity(new Intent(this, ServerLogActivity.class));
            return true;
        } else if (id == R.id.action_about) {
            startActivity(new Intent(this, AboutActivity.class));
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
    
    private void initViews() {
        rvSessions = findViewById(R.id.rv_sessions);
        fabNewSession = findViewById(R.id.fab_new_session);
        
        fabNewSession.setOnClickListener(v -> createNewSession());
    }
    
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        
        if (requestCode == REQUEST_ACCOUNT_MANAGE) {
            // 从账号管理返回后，更新显示和刷新会话
            loadSessions();
            refreshAllAccountsSessions();
        }
    }
    
    private void setupRecyclerView() {
        sessions = new ArrayList<>();
        allSessions = new ArrayList<>();
        adapter = new SessionAdapter(sessions, this);
        adapter.setAccountManager(accountManager);
        adapter.setSettingsManager(settingsManager);
        LinearLayoutManager layoutManager = new LinearLayoutManager(this);
        rvSessions.setLayoutManager(layoutManager);
        rvSessions.setAdapter(adapter);
        
        // 添加分割线，使每个会话项之间的间距相等
        androidx.recyclerview.widget.DividerItemDecoration divider = 
            new androidx.recyclerview.widget.DividerItemDecoration(
                this, 
                androidx.recyclerview.widget.DividerItemDecoration.VERTICAL
            );
        rvSessions.addItemDecoration(divider);
        
        // 禁用 change 动画，使滑动操作后 item 复位更流畅
        RecyclerView.ItemAnimator animator = rvSessions.getItemAnimator();
        if (animator instanceof androidx.recyclerview.widget.DefaultItemAnimator) {
            ((androidx.recyclerview.widget.DefaultItemAnimator) animator)
                .setSupportsChangeAnimations(false);
        }
        
        // 滑动置顶/取消置顶
        setupSwipeToPin();
    }
    
    /**
     * 设置滑动置顶/取消置顶
     * 右滑 -> 置顶（未置顶时可用）
     * 左滑 -> 取消置顶（已置顶时可用）
     */
    private void setupSwipeToPin() {
        ItemTouchHelper.SimpleCallback swipeCallback = new ItemTouchHelper.SimpleCallback(0,
                ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT) {
            
            @Override
            public int getMovementFlags(@NonNull RecyclerView recyclerView,
                                        @NonNull RecyclerView.ViewHolder viewHolder) {
                int position = viewHolder.getAdapterPosition();
                if (position < 0 || position >= sessions.size()) {
                    return 0;
                }
                Session session = sessions.get(position);
                int swipeFlags;
                if (session.isPinned()) {
                    // 已置顶：只允许左滑取消置顶
                    swipeFlags = ItemTouchHelper.LEFT;
                } else {
                    // 未置顶：只允许右滑置顶
                    swipeFlags = ItemTouchHelper.RIGHT;
                }
                return makeMovementFlags(0, swipeFlags);
            }
            
            @Override
            public boolean onMove(@NonNull RecyclerView recyclerView,
                                  @NonNull RecyclerView.ViewHolder viewHolder,
                                  @NonNull RecyclerView.ViewHolder target) {
                return false;
            }
            
            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
                int position = viewHolder.getAdapterPosition();
                if (position < 0 || position >= sessions.size()) {
                    return;
                }
                Session session = sessions.get(position);
                // 立即复位 view 位置，避免残留背景色
                viewHolder.itemView.setTranslationX(0);
                // 通知 adapter 重新绑定（change 动画已禁用，无闪烁）
                adapter.notifyItemChanged(position);
                // 执行置顶/取消置顶
                toggleSessionPin(session);
            }
            
            @Override
            public float getSwipeThreshold(@NonNull RecyclerView.ViewHolder viewHolder) {
                return 0.35f;
            }
            
            @Override
            public void onChildDraw(@NonNull Canvas c, @NonNull RecyclerView recyclerView,
                                    @NonNull RecyclerView.ViewHolder viewHolder,
                                    float dX, float dY, int actionState,
                                    boolean isCurrentlyActive) {
                View itemView = viewHolder.itemView;
                
                if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE) {
                    Paint paint = new Paint();
                    paint.setAntiAlias(true);
                    
                    if (dX > 0) {
                        // 右滑 -> 置顶：蓝色背景
                        paint.setColor(Color.parseColor("#2196F3"));
                        c.drawRect(itemView.getLeft(), itemView.getTop(),
                                itemView.getLeft() + dX, itemView.getBottom(), paint);
                        
                        // 绘制 "置顶" 文字
                        paint.setColor(Color.WHITE);
                        paint.setTextSize(40f);
                        paint.setTextAlign(Paint.Align.LEFT);
                        Paint.FontMetrics fm = paint.getFontMetrics();
                        float textY = itemView.getTop()
                                + (itemView.getHeight() - (fm.descent - fm.ascent)) / 2
                                - fm.ascent;
                        float textX = Math.min(itemView.getLeft() + 48f,
                                itemView.getLeft() + dX / 3);
                        c.drawText(getString(R.string.pin), textX, textY, paint);
                        
                    } else if (dX < 0) {
                        // 左滑 -> 取消置顶：橙色背景
                        paint.setColor(Color.parseColor("#FF9800"));
                        c.drawRect(itemView.getRight() + dX, itemView.getTop(),
                                itemView.getRight(), itemView.getBottom(), paint);
                        
                        // 绘制 "取消置顶" 文字
                        paint.setColor(Color.WHITE);
                        paint.setTextSize(40f);
                        paint.setTextAlign(Paint.Align.RIGHT);
                        Paint.FontMetrics fm = paint.getFontMetrics();
                        float textY = itemView.getTop()
                                + (itemView.getHeight() - (fm.descent - fm.ascent)) / 2
                                - fm.ascent;
                        float textX = Math.max(itemView.getRight() - 48f,
                                itemView.getRight() + dX / 3);
                        c.drawText(getString(R.string.unpin), textX, textY, paint);
                    }
                }
                
                super.onChildDraw(c, recyclerView, viewHolder, dX, dY,
                        actionState, isCurrentlyActive);
            }
        };
        
        new ItemTouchHelper(swipeCallback).attachToRecyclerView(rvSessions);
    }
    
    /**
     * 设置自动刷新
     */
    private void setupAutoRefresh() {
        refreshHandler = new Handler(Looper.getMainLooper());
        refreshRunnable = new Runnable() {
            @Override
            public void run() {
                if (accountManager.hasAccounts()) {
                    refreshAllAccountsSessions();
                }
                refreshHandler.postDelayed(this, REFRESH_INTERVAL_MS);
            }
        };
    }
    
    private void startAutoRefresh() {
        refreshHandler.removeCallbacks(refreshRunnable);
        refreshHandler.post(refreshRunnable);
    }
    
    private void stopAutoRefresh() {
        if (refreshHandler != null) {
            refreshHandler.removeCallbacks(refreshRunnable);
        }
    }
    
    /**
     * 从本地加载所有账号的会话列表（聚合视图）
     * 加载全量数据到 allSessions，再通过 applyFilter() 过滤显示
     */
    private void loadSessions() {
        loadSessions(true);
    }
    
    /**
     * 从本地加载所有账号的会话列表（聚合视图）
     * 加载前先清理账号已删除的残留会话，避免显示无效会话
     * @param showHints 是否显示提示（自动刷新触发时传 false，避免反复弹出提示）
     */
    private void loadSessions(boolean showHints) {
        allSessions.clear();
        
        if (!accountManager.hasAccounts()) {
            // 无任何账号：清理本地残留的无效会话
            sessionManager.deleteOrphanSessions(new HashSet<>());
            sessions.clear();
            adapter.notifyDataSetChanged();
            updateSubtitle();
            if (showHints) {
                Toast.makeText(this, getString(R.string.please_add_account), Toast.LENGTH_SHORT).show();
            }
            return;
        }
        
        // 清理账号已删除但本地残留的会话
        //
        // 这里用「全部账号」而不是「启用账号」：禁用的账号只是不参与显示，
        // 本地会话必须保留（禁用 ≠ 删除），否则重新启用就看不到原来的会话了。
        Set<String> accountIds = new HashSet<>();
        for (Account account : accountManager.getAccounts()) {
            accountIds.add(account.getId());
        }
        sessionManager.deleteOrphanSessions(accountIds);

        // 聚合视图只显示启用账号的会话
        Set<String> enabledAccountIds = new HashSet<>();
        for (Account account : accountManager.getEnabledAccounts()) {
            enabledAccountIds.add(account.getId());
        }
        
        // Load sessions from all accounts
        List<Session> loadedSessions = sessionManager.loadAllSessions();
        if (enabledAccountIds.isEmpty()) {
            loadedSessions.clear();
        } else {
            List<Session> visible = new ArrayList<>(loadedSessions.size());
            for (Session session : loadedSessions) {
                String sessionAccountId = session.getAccountId();
                if (sessionAccountId == null || sessionAccountId.isEmpty()) {
                    // 没打账号标记的历史会话照旧保留（下方会补上当前账号）
                    visible.add(session);
                } else if (enabledAccountIds.contains(sessionAccountId)) {
                    visible.add(session);
                }
            }
            loadedSessions = visible;
        }
        
        // 确保 accountId 正确设置
        for (Session session : loadedSessions) {
            if (session.getAccountId() == null || session.getAccountId().isEmpty()) {
                // 尝试从当前账号获取
                Account currentAccount = accountManager.getCurrentAccount();
                if (currentAccount != null) {
                    session.setAccountId(currentAccount.getId());
                }
            }
        }
        
        allSessions.addAll(loadedSessions);
        applyFilter();
        
        if (allSessions.isEmpty() && showHints) {
            Toast.makeText(this, getString(R.string.no_sessions_hint), Toast.LENGTH_SHORT).show();
        }
    }
    
    /**
     * 根据搜索关键词过滤会话列表
     * 搜索匹配标题（不区分大小写）
     * 排序规则：置顶会话优先，然后按最后消息时间降序
     */
    private void applyFilter() {
        sessions.clear();
        
        if (searchQuery.isEmpty()) {
            sessions.addAll(allSessions);
        } else {
            String queryLower = searchQuery.toLowerCase(Locale.getDefault());
            for (Session session : allSessions) {
                String title = session.getTitle();
                if (title != null && title.toLowerCase(Locale.getDefault()).contains(queryLower)) {
                    sessions.add(session);
                }
            }
        }
        
        // 排序规则：
        // 1. 置顶会话优先显示（pinned = true 的排在前面）
        // 2. 置顶会话之间按最后消息时间降序排序
        // 3. 未置顶会话之间按最后消息时间降序排序
        Collections.sort(sessions, new Comparator<Session>() {
            @Override
            public int compare(Session s1, Session s2) {
                // 先比较置顶状态
                if (s1.isPinned() && !s2.isPinned()) {
                    return -1; // s1 置顶，排在前面
                } else if (!s1.isPinned() && s2.isPinned()) {
                    return 1;  // s2 置顶，排在前面
                }
                // 同为置顶或同为非置顶，按最后消息时间降序排序
                return Long.compare(s2.getLastMessageTime(), s1.getLastMessageTime());
            }
        });
        
        adapter.notifyDataSetChanged();
        updateSubtitle();
    }
    
    /**
     * 更新 Toolbar 副标题，显示会话数量
     * 搜索时显示 "找到 M/N 个会话"，正常显示 "共 N 个会话"
     */
    private void updateSubtitle() {
        int total = allSessions.size();
        int shown = sessions.size();
        
        String subtitle;
        if (searchQuery.isEmpty()) {
            subtitle = getString(R.string.total_sessions, total);
        } else {
            subtitle = getString(R.string.found_sessions, shown, total);
        }
        getSupportActionBar().setSubtitle(subtitle);
    }
    
    /**
     * 刷新所有启用账号的会话列表
     *
     * 禁用账号不请求：5 秒一轮的自动刷新会一直去连一台已知连不上的服务器，
     * 每轮都要等读超时（30s），既占带宽也让主线程被同步逻辑打满。
     */
    private void refreshAllAccountsSessions() {
        List<Account> accounts = accountManager.getEnabledAccounts();
        if (accounts.isEmpty()) {
            return;
        }
        
        for (Account account : accounts) {
            refreshSessionsFromServer(account);
            refreshProviderDisplayNames(account);
        }
    }
    
    /**
     * 刷新某个账号的 provider 展示名缓存（GET /providers）
     *
     * 会话列表只能从 /sessions 拿到 provider 模块名，要显示展示名（display_name）
     * 就必须先拿到该账号的 provider 列表。缓存有 10 分钟 TTL，
     * isProviderDisplayNamesStale() 未过期时直接返回，因此 5 秒一次自动刷新
     * 不会造成请求风暴。拿到新映射后重绘列表，已渲染的行立刻换成展示名。
     *
     * 拉取失败时静默保留旧缓存：渲染层查不到展示名会回落模块名，
     * 不应该因为展示名拿不到就在会话列表上弹任何错误。
     */
    private void refreshProviderDisplayNames(Account account) {
        if (account == null || settingsManager == null) {
            return;
        }
        final String accountId = account.getId();
        if (!settingsManager.isProviderDisplayNamesStale(accountId)) {
            return;
        }
        String baseUrl = account.getUrl();
        String apiKey = account.getApiKey();
        if (baseUrl == null || baseUrl.isEmpty() || apiKey == null || apiKey.isEmpty()) {
            return;
        }
        // 在途保护：TTL 只在成功保存后才刷新时间戳，请求慢的时候 5 秒一轮的
        // 自动刷新会对同一个账号反复发 /providers
        if (!providerRefreshing.add(accountId)) {
            return;
        }
        
        ApiClient accountApiClient = new ApiClient(baseUrl, apiKey);
        accountApiClient.getProviders(new ApiClient.ProvidersCallback() {
            @Override
            public void onSuccess(List<Provider> providers) {
                providerRefreshing.remove(accountId);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    settingsManager.saveProviderDisplayNames(accountId,
                            Provider.toDisplayNameMap(providers));
                    adapter.notifyDataSetChanged();
                });
            }
            
            @Override
            public void onError(String error) {
                // 静默降级：没有展示名时第二行回落到模块名
                providerRefreshing.remove(accountId);
            }
        });
    }
    
    /**
     * 从服务器刷新指定账号的会话列表
     * 同步 pinned 状态
     */
    private void refreshSessionsFromServer(Account account) {
        if (account == null) {
            return;
        }
        
        String baseUrl = account.getUrl();
        String apiKey = account.getApiKey();
        
        if (baseUrl == null || baseUrl.isEmpty() || apiKey == null || apiKey.isEmpty()) {
            return;
        }
        
        ApiClient accountApiClient = new ApiClient(baseUrl, apiKey);
        String accountId = account.getId();
        
        // 在途保护：同一账号上一轮请求没回来就不再发下一轮。服务器慢（读超时 30s）
        // 时 5 秒一轮的自动刷新会把请求层层堆积，回调几乎同时返回，主线程被
        // 同步逻辑连续打满，点击会话的触摸事件只能排队 -> 表现为「点了没反应」。
        if (!sessionsRefreshing.add(accountId)) {
            return;
        }
        
        accountApiClient.getSessions(accountId, new ApiClient.SessionsCallback() {
            @Override
            public void onSuccess(List<Session> serverSessions) {
                sessionsRefreshing.remove(accountId);
                runOnUiThread(() -> {
                    // 批量同步：读一次 → 内存里改 N 条 → 写一次。
                    // 旧写法对每个会话各调一次 getSession + addOrUpdateSession，
                    // 两者内部都是「解析整份 sessions JSON + 序列化整份 JSON」，
                    // N 个会话即 O(N²) 次 JSON 操作，而这里每 5 秒才跑一轮。
                    int changed = sessionManager.syncSessionsFromServer(accountId, serverSessions);
                    
                    if (changed > 0) {
                        loadSessions(false);
                    }
                    
                    if (!isFirstRefreshDone) {
                        isFirstRefreshDone = true;
                        List<String> initialized = new ArrayList<>();
                        for (Session serverSession : serverSessions) {
                            if (serverSession.getSessionId() != null) {
                                initialized.add(serverSession.getSessionId());
                            }
                        }
                        sessionManager.addInitializedSessions(initialized);
                    }
                });
            }
            
            @Override
            public void onError(String error) {
                sessionsRefreshing.remove(accountId);
                runOnUiThread(() -> {
                    // 连接失败或服务器不可用时，清除该账号本地缓存的无效会话
                    // （保留草稿；服务器恢复后会话会随刷新自动重新同步）
                    int purged = sessionManager.purgeAccountSessions(accountId);
                    if (purged > 0) {
                        loadSessions(false);
                    }
                });
            }
        });
    }
    
    /**
     * 创建新会话
     * 使用默认账号创建
     */
    private void createNewSession() {
        Account defaultAccount = accountManager.getDefaultAccount();
        if (defaultAccount == null) {
            Toast.makeText(this, getString(R.string.please_add_account), Toast.LENGTH_SHORT).show();
            startActivityForResult(
                new Intent(this, AccountManagerActivity.class),
                REQUEST_ACCOUNT_MANAGE
            );
            return;
        }
        
        String baseUrl = defaultAccount.getUrl();
        String apiKey = defaultAccount.getApiKey();
        
        if (baseUrl == null || baseUrl.isEmpty() || apiKey == null || apiKey.isEmpty()) {
            Toast.makeText(this, getString(R.string.account_config_incomplete), Toast.LENGTH_SHORT).show();
            return;
        }
        
        ApiClient accountApiClient = new ApiClient(baseUrl, apiKey);
        
        // 从设置获取默认的 provider 和 model
        String defaultProvider = settingsManager.getDefaultProvider();
        String defaultModel = settingsManager.getDefaultModel();
        
        Toast.makeText(this, getString(R.string.creating_session), Toast.LENGTH_SHORT).show();
        
        accountApiClient.createSession(null, defaultProvider, defaultModel, defaultAccount.getId(), new ApiClient.CreateSessionCallback() {
            @Override
            public void onSuccess(Session session) {
                runOnUiThread(() -> {
                    String accountId = defaultAccount.getId();
                    
                    // API 返回完整会话信息，设置所有字段
                    session.setAccountId(accountId);
                    session.setLastMessageTime(System.currentTimeMillis());
                    
                    sessionManager.addOrUpdateSession(session, accountId);
                    sessionManager.saveCurrentSession(session.getSessionId());
                    sessionManager.addInitializedSession(session.getSessionId());
                    
                    loadSessions();
                    
                    // 传递完整的会话信息给 ChatActivity
                    openChatActivity(session);
                    
                    Toast.makeText(SessionListActivity.this, 
                        getString(R.string.session_created, session.getSessionId()), 
                        Toast.LENGTH_SHORT).show();
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    Toast.makeText(SessionListActivity.this, 
                        getString(R.string.create_session_failed, error), 
                        Toast.LENGTH_SHORT).show();
                });
            }
        });
    }
    
    /**
     * 打开聊天界面
     * 传递完整的会话信息，包括 provider, model, cwd, in_progress
     *
     * 点击路径做过瘦身：先 startActivity 把跳转发出去，再在主线程做本地记账。
     * 之前是「写已读 + 清未读 + 整份 loadSessions() 全列表重绑」都跑在
     * startActivity 之前，跳转动画要等这些同步 JSON 读写和 N 行 bind 干完才发生，
     * 用户感受就是点了半天没反应。
     */
    private void openChatActivity(Session session) {
        String sessionId = session.getSessionId();
        int currentMessageCount = session.getMessageCount();
        
        Intent intent = new Intent(this, ChatActivity.class);
        intent.putExtra("session_id", sessionId);
        intent.putExtra("session_title", session.getTitle());
        // 传递 API 返回的完整会话信息
        intent.putExtra("provider", session.getProvider());
        intent.putExtra("model", session.getModel());
        intent.putExtra("cwd", session.getCwd());
        intent.putExtra("in_progress", session.isInProgress());
        startActivity(intent);
        
        // 跳转之后再记账：已读数没变时 saveReadMessageCount 内部直接返回（不写盘）
        sessionManager.saveReadMessageCount(sessionId, currentMessageCount);
        sessionManager.saveCurrentSession(sessionId);
        
        // 未读本来就是 0 时不写盘、不重绘 —— 绝大多数点击都走这条路
        if (session.getUnreadCount() > 0) {
            session.setUnreadCount(0);
            sessionManager.clearUnreadCount(sessionId);
            refreshSessionRow(sessionId);
        }
    }
    
    /**
     * 局部刷新一行会话
     *
     * 只通知那一行重绑，不再走 applyFilter() 的 notifyDataSetChanged()
     * （整列表重绑，每行 bind 还要查 provider 展示名）。行已不在当前过滤结果里
     * （比如搜索词变了）时退回整表加载，保证列表与数据仍一致。
     */
    private void refreshSessionRow(String sessionId) {
        for (int i = 0; i < sessions.size(); i++) {
            if (sessionId.equals(sessions.get(i).getSessionId())) {
                adapter.notifyItemChanged(i);
                return;
            }
        }
        loadSessions(false);
    }
    
    @Override
    public void onSessionClick(Session session) {
        openChatActivity(session);
    }
    
    @Override
    public void onSessionLongClick(Session session) {
        // 显示菜单：删除、置顶（或取消置顶）
        String pinActionText = session.isPinned() ? getString(R.string.unpin) : getString(R.string.pin);
        
        new androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.session_actions))
            .setItems(new String[]{pinActionText, getString(R.string.delete)}, (dialog, which) -> {
                if (which == 0) {
                    // 置顶/取消置顶
                    toggleSessionPin(session);
                } else if (which == 1) {
                    // 删除 - 需要确认
                    confirmDeleteSession(session);
                }
            })
            .show();
    }
    
    /**
     * 确认删除会话
     */
    private void confirmDeleteSession(Session session) {
        new androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.delete_session_title))
            .setMessage(getString(R.string.delete_session_confirm, session.getTitle()))
            .setPositiveButton(getString(R.string.delete), (dialog, which) -> {
                deleteSession(session);
            })
            .setNegativeButton(getString(R.string.cancel), null)
            .show();
    }
    
    /**
     * 切换会话置顶状态
     */
    private void toggleSessionPin(Session session) {
        String accountId = session.getAccountId();
        Account account = null;
        
        if (accountId != null && !accountId.isEmpty()) {
            account = accountManager.getAccount(accountId);
        }
        
        // 如果找不到账号，尝试使用默认账号
        if (account == null) {
            account = accountManager.getDefaultAccount();
        }
        
        if (account == null) {
            // 没有账号，只更新本地状态
            session.setPinned(!session.isPinned());
            sessionManager.addOrUpdateSession(session);
            loadSessions();
            Toast.makeText(this, 
                session.isPinned() ? getString(R.string.pinned_local) : getString(R.string.unpinned_local), 
                Toast.LENGTH_SHORT).show();
            return;
        }
        
        String baseUrl = account.getUrl();
        String apiKey = account.getApiKey();
        
        if (baseUrl == null || baseUrl.isEmpty() || apiKey == null || apiKey.isEmpty()) {
            // 账号配置不完整，只更新本地状态
            session.setPinned(!session.isPinned());
            sessionManager.addOrUpdateSession(session);
            loadSessions();
            Toast.makeText(this, 
                session.isPinned() ? getString(R.string.pinned_local) : getString(R.string.unpinned_local), 
                Toast.LENGTH_SHORT).show();
            return;
        }
        
        ApiClient accountApiClient = new ApiClient(baseUrl, apiKey);
        boolean newPinnedState = !session.isPinned();
        
        Toast.makeText(this, 
            newPinnedState ? getString(R.string.pinning) : getString(R.string.unpinning), 
            Toast.LENGTH_SHORT).show();
        
        accountApiClient.setSessionPinned(session.getSessionId(), newPinnedState, new ApiClient.UpdateSessionCallback() {
            @Override
            public void onSuccess() {
                runOnUiThread(() -> {
                    // 更新本地状态
                    session.setPinned(newPinnedState);
                    sessionManager.addOrUpdateSession(session);
                    loadSessions();
                    Toast.makeText(SessionListActivity.this, 
                        newPinnedState ? getString(R.string.pinned) : getString(R.string.unpinned), 
                        Toast.LENGTH_SHORT).show();
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    Toast.makeText(SessionListActivity.this, 
                        (newPinnedState ? getString(R.string.pin_failed, error) : getString(R.string.unpin_failed, error)), 
                        Toast.LENGTH_SHORT).show();
                });
            }
        });
    }
    
    private void deleteSession(Session session) {
        String accountId = session.getAccountId();
        Account account = null;
        
        if (accountId != null && !accountId.isEmpty()) {
            account = accountManager.getAccount(accountId);
        }
        
        // 如果找不到账号，尝试使用默认账号
        if (account == null) {
            account = accountManager.getDefaultAccount();
        }
        
        if (account == null) {
            sessionManager.deleteSession(session.getSessionId());
            loadSessions();
            Toast.makeText(this, getString(R.string.deleted_local_session), Toast.LENGTH_SHORT).show();
            return;
        }
        
        String baseUrl = account.getUrl();
        String apiKey = account.getApiKey();
        
        if (baseUrl == null || baseUrl.isEmpty() || apiKey == null || apiKey.isEmpty()) {
            sessionManager.deleteSession(session.getSessionId());
            loadSessions();
            Toast.makeText(this, getString(R.string.deleted_local_session), Toast.LENGTH_SHORT).show();
            return;
        }
        
        ApiClient accountApiClient = new ApiClient(baseUrl, apiKey);
        
        Toast.makeText(this, getString(R.string.deleting_session), Toast.LENGTH_SHORT).show();
        
        accountApiClient.deleteSession(session.getSessionId(), new ApiClient.DeleteSessionCallback() {
            @Override
            public void onSuccess() {
                runOnUiThread(() -> {
                    sessionManager.deleteSession(session.getSessionId());
                    loadSessions();
                    Toast.makeText(SessionListActivity.this, 
                        getString(R.string.session_deleted_toast), Toast.LENGTH_SHORT).show();
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    if (error.contains("404") || error.contains("Not Found")) {
                        sessionManager.deleteSession(session.getSessionId());
                        loadSessions();
                        Toast.makeText(SessionListActivity.this, 
                            getString(R.string.deleted_local_session_not_on_server), Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(SessionListActivity.this, 
                            getString(R.string.delete_session_failed, error), Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }
}

