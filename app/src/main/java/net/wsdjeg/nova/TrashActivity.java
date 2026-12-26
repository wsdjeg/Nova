package net.wsdjeg.nova;

import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.recyclerview.widget.DividerItemDecoration;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import net.wsdjeg.nova.api.TrashApi;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 回收站界面
 *
 * 对接 chat.nvim HTTP Server 的三个端点：
 * - GET    /trash                  列出回收站条目（裸数组）
 * - POST   /trash/{target}/restore  恢复会话，返回 {"id": "..."}
 * - DELETE /trash/{target}          永久清除快照，返回 204
 *
 * 与会话列表一致，回收站也是**跨账号聚合视图**：每台服务器各自维护
 * 一份回收站，这里并行拉取所有配置完整的账号后合并展示，条目上标注
 * 账号标签；恢复 / 永久删除时按条目的 accountId 回到对应服务器执行。
 *
 * **渐进式渲染**：列表按账号分片保存（{@link #entriesByAccount}），
 * 任意一个账号的应答到达就立刻重排并刷新界面，绝不等待全部账号返回。
 * 一台服务器慢或连不上，只会让「其余账号加载中 / 部分账号加载失败」
 * 出现在统计栏，其它账号的条目照常可见可操作。
 *
 * 寻址使用回收站文件名而不是会话 ID：
 * 同一会话被删除多次会留下多份快照（id.json、id~1.json …），
 * 它们的 id 完全相同，只有文件名能唯一确定要恢复 / 删除哪一份。
 * 见 {@link TrashEntry#getTarget()}。
 */
public class TrashActivity extends AppCompatActivity implements TrashAdapter.OnTrashActionListener {

    /** 旋转屏幕后恢复上次滚动位置不必处理：列表数据每次都重新拉取，回到顶部可接受 */

    private AccountManager accountManager;
    private SettingsManager settingsManager;

    private TrashAdapter adapter;
    private RecyclerView rvTrash;
    private TextView tvStats;
    private TextView tvEmpty;

    /**
     * 按账号分片保存的回收站数据（key = 账号 ID）。
     *
     * 分片而不是一个大列表：每个账号的应答只替换自己那一片，
     * 于是任意时刻都能把「已到达的部分」立即渲染出来。
     */
    private final Map<String, List<TrashEntry>> entriesByAccount = new LinkedHashMap<>();
    /** 按账号保存的拉取失败信息（成功应答会移除该账号的记录） */
    private final Map<String, String> errorsByAccount = new LinkedHashMap<>();
    /** 仍在等待应答的账号 ID（空 = 没有进行中的请求） */
    private final Set<String> pendingAccounts = new LinkedHashSet<>();

    /**
     * 全量刷新的世代号：refresh() 递增，迟到的旧应答直接被丢弃，
     * 避免上一轮的结果污染新一轮的列表 / 统计。
     */
    private int requestSeq = 0;
    /** 每个账号的请求世代号（按账号单独刷新时用） */
    private final Map<String, Integer> accountEpochs = new HashMap<>();
    private int epochCounter = 0;

    /** 是否有恢复 / 删除操作尚未完成（避免重复点击） */
    private boolean operating = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_trash);

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle(R.string.title_trash);
        }

        accountManager = AccountManager.getInstance(this);
        settingsManager = new SettingsManager(this);

        if (!accountManager.hasAccounts()) {
            Toast.makeText(this, R.string.trash_no_account, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        initViews();
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从聊天页返回时服务端回收站可能已经变化（例如又删了一个会话），
        // 重新拉取一次保证列表与服务器一致。
        if (adapter != null && pendingAccounts.isEmpty()) {
            refresh();
        }
    }

    private void initViews() {
        rvTrash = findViewById(R.id.rv_trash);
        tvStats = findViewById(R.id.tv_trash_stats);
        tvEmpty = findViewById(R.id.tv_trash_empty);

        adapter = new TrashAdapter(this);
        adapter.setAccountManager(accountManager);
        adapter.setSettingsManager(settingsManager);

        rvTrash.setLayoutManager(new LinearLayoutManager(this));
        rvTrash.setAdapter(adapter);

        // 与主会话列表保持一致：条目之间用 DividerItemDecoration 分割
        rvTrash.addItemDecoration(
                new DividerItemDecoration(this, DividerItemDecoration.VERTICAL));
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.trash_menu, menu);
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
        return super.onOptionsItemSelected(item);
    }

    // ------------------------------------------------------------------
    // 数据加载（跨账号聚合，渐进式渲染）
    // ------------------------------------------------------------------

    /**
     * 配置完整的账号（URL 与 API Key 均非空），只有这些账号才能访问回收站
     */
    private List<Account> usableAccounts() {
        List<Account> accounts = new ArrayList<>();
        for (Account account : accountManager.getAccounts()) {
            if (account.getUrl() == null || account.getUrl().isEmpty()) {
                continue;
            }
            if (account.getApiKey() == null || account.getApiKey().isEmpty()) {
                continue;
            }
            accounts.add(account);
        }
        return accounts;
    }

    /**
     * 并行拉取所有账号的回收站，**每个账号返回就立刻渲染**。
     *
     * 上一轮的条目不会先清空：整页先保留旧数据，各账号的应答陆续替换
     * 自己那一片，界面因此不会出现「整页空白 -> 全部出现」的跳变。
     * 单个账号失败只影响它自己那一片：移除该账号旧数据、记一条错误，
     * 其它账号的条目照常显示 —— 一台服务器连不上不应该让另外几台的
     * 回收站也看不见。
     */
    private void refresh() {
        List<Account> accounts = usableAccounts();
        if (accounts.isEmpty()) {
            Toast.makeText(this, R.string.account_config_incomplete, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        final int seq = ++requestSeq;

        // 账号列表可能已变化（账号被删掉），清掉不再存在的账号分片
        Set<String> ids = new LinkedHashSet<>();
        for (Account account : accounts) {
            ids.add(account.getId());
        }
        entriesByAccount.keySet().retainAll(ids);
        errorsByAccount.keySet().retainAll(ids);

        // 先登记所有待返回账号，再发请求：应答到达前统计栏就能显示「加载中」
        // （上一轮的失败信息一并清掉：本轮重新拉取，失败时会被重新记录，
        //  否则旧错误会和「加载中」同时挂在统计栏上）
        pendingAccounts.clear();
        pendingAccounts.addAll(ids);
        errorsByAccount.clear();
        applyState();

        for (Account account : accounts) {
            fetchAccount(account, seq);
        }
    }

    /**
     * 只重新拉取一个账号的回收站（恢复 / 永久删除成功后使用）。
     *
     * 全量刷新会重发 N 个请求，而一次操作只影响一台服务器；
     * 其它账号的条目保持原位，界面不抖动。
     */
    private void refreshAccount(Account account) {
        if (account == null) {
            return;
        }
        pendingAccounts.add(account.getId());
        applyState();
        fetchAccount(account, requestSeq);
    }

    /**
     * 发出单个账号的 GET /trash 请求。
     *
     * @param seq 发起时的全量世代号；应答返回时若世代号已变化则丢弃
     */
    private void fetchAccount(final Account account, final int seq) {
        final String accountId = account.getId();
        final String accountName = account.getDisplayName();
        final int epoch = ++epochCounter;
        accountEpochs.put(accountId, epoch);

        new ApiClient(account.getUrl(), account.getApiKey())
                .listTrash(new ApiClient.TrashCallback() {
                    @Override
                    public void onSuccess(List<TrashEntry> entries) {
                        runOnUiThread(() -> {
                            if (isStale(accountId, seq, epoch)) {
                                return;
                            }
                            List<TrashEntry> slice = new ArrayList<>();
                            for (TrashEntry entry : entries) {
                                // 标注归属，界面显示账号标签，操作时按此回到对应服务器
                                entry.setAccountId(accountId);
                                slice.add(entry);
                            }
                            entriesByAccount.put(accountId, slice);
                            errorsByAccount.remove(accountId);
                            pendingAccounts.remove(accountId);
                            applyState();
                        });
                    }

                    @Override
                    public void onError(String error) {
                        runOnUiThread(() -> {
                            if (isStale(accountId, seq, epoch)) {
                                return;
                            }
                            // 失败账号不保留旧数据（服务端可能已经连不上），
                            // 由统计栏说明原因
                            entriesByAccount.remove(accountId);
                            errorsByAccount.put(accountId, accountName + ": " + error);
                            pendingAccounts.remove(accountId);
                            applyState();
                        });
                    }
                });
    }

    /**
     * 应答是否已经过期：全量刷新被重新发起，或该账号又发了一次请求
     */
    private boolean isStale(String accountId, int seq, int epoch) {
        if (seq != requestSeq) {
            return true;
        }
        Integer current = accountEpochs.get(accountId);
        return current == null || current != epoch;
    }

    /**
     * 把当前已到达的分片合并、排序后刷到界面（必须在主线程调用）。
     */
    private void applyState() {
        List<TrashEntry> merged = new ArrayList<>();
        for (List<TrashEntry> slice : entriesByAccount.values()) {
            merged.addAll(slice);
        }
        // 最近删除的排在前面；删除时间缺失（0）的条目自然沉底
        Collections.sort(merged, (a, b) ->
                Long.compare(b.getDeletedAtMillis(), a.getDeletedAtMillis()));

        adapter.setData(merged);

        int count = merged.size();
        int pending = pendingAccounts.size();

        // 还有账号没回来时不要显示「回收站是空的」，否则加载中会闪一下空态
        tvEmpty.setVisibility(count == 0 && pending == 0 && errorsByAccount.isEmpty()
                ? View.VISIBLE : View.GONE);

        tvStats.setText(buildStatsText(count, pending));
    }

    /**
     * 统计栏文案：条目数 + 仍在加载的账号数 + 失败账号说明
     *
     * 三种信息都可能同时成立，因此逐段拼接，而不是互斥分支。
     */
    private String buildStatsText(int count, int pending) {
        if (count == 0) {
            if (pending > 0) {
                return getString(R.string.trash_loading);
            }
            if (!errorsByAccount.isEmpty()) {
                return getString(R.string.trash_load_failed, joinErrors());
            }
            return getString(R.string.trash_count_format, 0);
        }

        StringBuilder sb = new StringBuilder(getString(R.string.trash_count_format, count));
        if (pending > 0) {
            sb.append(" · ").append(getString(R.string.trash_loading_remaining, pending));
        }
        if (!errorsByAccount.isEmpty()) {
            sb.append(" · ").append(getString(R.string.trash_load_partial, joinErrors()));
        }
        return sb.toString();
    }

    /** 多条失败信息合成一行（按账号添加顺序） */
    private String joinErrors() {
        StringBuilder sb = new StringBuilder();
        for (String message : errorsByAccount.values()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(message);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // 条目操作
    // ------------------------------------------------------------------

    /**
     * 根据条目的 accountId 找到对应账号；账号已被删除时返回 null
     */
    private Account accountFor(TrashEntry entry) {
        String accountId = entry.getAccountId();
        if (!accountId.isEmpty()) {
            Account account = accountManager.getAccount(accountId);
            if (account != null) {
                return account;
            }
        }
        return null;
    }

    /**
     * 从本地分片里移除一个条目（恢复 / 永久删除成功后立即生效，不等网络）
     */
    private void removeEntryLocally(TrashEntry entry) {
        List<TrashEntry> slice = entriesByAccount.get(entry.getAccountId());
        if (slice == null) {
            return;
        }
        for (int i = 0; i < slice.size(); i++) {
            if (slice.get(i).getTarget().equals(entry.getTarget())) {
                slice.remove(i);
                break;
            }
        }
        applyState();
    }

    @Override
    public void onEntryClick(TrashEntry entry) {
        if (entry == null) {
            return;
        }
        Account account = accountFor(entry);
        String accountName = account != null
                ? account.getDisplayName()
                : getString(R.string.account_not_exist);

        String deletedTime = TimeUtils.formatTime(entry.getDeletedAtMillis());
        if (deletedTime.isEmpty()) {
            deletedTime = getString(R.string.trash_deleted_never);
        }

        String preview = entry.getDisplayPreview();
        if (preview.isEmpty()) {
            preview = getString(R.string.trash_detail_preview_empty);
        }

        String detail = getString(R.string.trash_detail_file, entry.getTarget()) + "\n"
                + getString(R.string.trash_detail_session_id, entry.getId()) + "\n"
                + getString(R.string.trash_detail_deleted_at, deletedTime) + "\n"
                + getString(R.string.trash_detail_messages, entry.getMessageCount()) + "\n"
                + getString(R.string.trash_detail_account, accountName) + "\n\n"
                + getString(R.string.trash_detail_preview, preview);

        new AlertDialog.Builder(this)
                .setTitle(entry.getDisplayTitle())
                .setMessage(detail)
                .setPositiveButton(R.string.trash_restore, (dialog, which) -> restore(entry))
                .setNeutralButton(R.string.trash_purge, (dialog, which) -> confirmPurge(entry))
                .setNegativeButton(R.string.close, null)
                .show();
    }

    @Override
    public void onRestore(TrashEntry entry) {
        restore(entry);
    }

    /**
     * 恢复快照
     *
     * 服务端只把会话写回缓存并载入内存，随后会出现在 GET /sessions；
     * 它不会打开任何编辑器窗口，也不需要客户端再补一次会话创建。
     */
    private void restore(TrashEntry entry) {
        if (operating) {
            return;
        }
        final Account account = accountFor(entry);
        if (account == null) {
            Toast.makeText(this, R.string.account_not_exist, Toast.LENGTH_SHORT).show();
            return;
        }

        operating = true;
        Toast.makeText(this, R.string.trash_restoring, Toast.LENGTH_SHORT).show();

        new ApiClient(account.getUrl(), account.getApiKey())
                .restoreTrash(entry.getTarget(), new ApiClient.TrashRestoreCallback() {
                    @Override
                    public void onSuccess(String sessionId) {
                        runOnUiThread(() -> {
                            operating = false;
                            String message = (sessionId != null && !sessionId.isEmpty())
                                    ? getString(R.string.trash_restored, sessionId)
                                    : getString(R.string.trash_restored_unknown_id);
                            Toast.makeText(TrashActivity.this, message, Toast.LENGTH_SHORT).show();
                            // 该条目已离开回收站：先从本地分片摘掉（即时可见），
                            // 再只回刷这一台服务器核对真实结果
                            removeEntryLocally(entry);
                            refreshAccount(account);
                        });
                    }

                    @Override
                    public void onError(int httpCode, String error) {
                        runOnUiThread(() -> {
                            operating = false;
                            Toast.makeText(TrashActivity.this,
                                    describeRestoreError(httpCode, error),
                                    Toast.LENGTH_LONG).show();
                        });
                    }
                });
    }

    @Override
    public void onPurge(TrashEntry entry) {
        confirmPurge(entry);
    }

    /**
     * 永久删除前二次确认：快照删掉之后无法再恢复
     */
    private void confirmPurge(TrashEntry entry) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.trash_purge_title)
                .setMessage(getString(R.string.trash_purge_message, entry.getDisplayTitle()))
                .setPositiveButton(R.string.trash_purge, (dialog, which) -> purge(entry))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void purge(TrashEntry entry) {
        if (operating) {
            return;
        }
        final Account account = accountFor(entry);
        if (account == null) {
            Toast.makeText(this, R.string.account_not_exist, Toast.LENGTH_SHORT).show();
            return;
        }

        operating = true;
        Toast.makeText(this, R.string.trash_purging, Toast.LENGTH_SHORT).show();

        new ApiClient(account.getUrl(), account.getApiKey())
                .purgeTrash(entry.getTarget(), new ApiClient.TrashPurgeCallback() {
                    @Override
                    public void onSuccess() {
                        runOnUiThread(() -> {
                            operating = false;
                            Toast.makeText(TrashActivity.this,
                                    R.string.trash_purged, Toast.LENGTH_SHORT).show();
                            removeEntryLocally(entry);
                            refreshAccount(account);
                        });
                    }

                    @Override
                    public void onError(int httpCode, String error) {
                        runOnUiThread(() -> {
                            operating = false;
                            Toast.makeText(TrashActivity.this,
                                    describePurgeError(httpCode, error),
                                    Toast.LENGTH_LONG).show();
                        });
                    }
                });
    }

    // ------------------------------------------------------------------
    // 错误文案映射
    // ------------------------------------------------------------------

    /**
     * 恢复失败文案
     *
     * 服务端按错误语义映射状态码：
     * 404 回收站里没这条，409 同名会话已存在（不覆盖），
     * 400 文件存在但内容不可用。其余状态码（含网络异常）透传服务端文本。
     */
    private String describeRestoreError(int httpCode, String error) {
        if (httpCode == 404) {
            return getString(R.string.trash_restore_not_found);
        }
        if (httpCode == 409) {
            return getString(R.string.trash_restore_conflict);
        }
        if (httpCode == 400) {
            return getString(R.string.trash_restore_unusable);
        }
        return getString(R.string.trash_restore_failed, fallbackErrorText(httpCode, error));
    }

    /**
     * 永久删除失败文案
     */
    private String describePurgeError(int httpCode, String error) {
        if (httpCode == 404) {
            return getString(R.string.trash_purge_not_found);
        }
        return getString(R.string.trash_purge_failed, fallbackErrorText(httpCode, error));
    }

    /**
     * 服务端没有给出 error 文本时，用状态码兜底，避免出现「失败: null」
     */
    private String fallbackErrorText(int httpCode, String error) {
        if (error != null && !error.trim().isEmpty()) {
            return error.trim();
        }
        if (httpCode == TrashApi.NETWORK_ERROR) {
            return "Network error";
        }
        return "HTTP " + httpCode;
    }
}

