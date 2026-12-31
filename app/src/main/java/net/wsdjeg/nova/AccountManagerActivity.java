package net.wsdjeg.nova;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import net.wsdjeg.nova.api.ServerApi;

/**
 * 账号管理页面
 * 显示所有账号列表，支持添加、编辑、删除账号
 * 添加功能通过右下角 FAB 按钮实现
 *
 * 每一张账号卡片（见 item_account.xml）上的操作：
 *   启用开关 → 启用 / 禁用该账号（禁用只影响会话聚合与后台刷新，不删数据）
 *   星标 → 设为当前账号（已是当前账号时实心并禁用；账号禁用时同样禁用）
 *   铅笔 → 编辑账号
 *   垃圾桶 → 删除账号（须确认，见 confirmDeleteAccount）
 *
 * 连接状态：进入页面 / 账号列表变化时对每个**启用**账号探测一次
 * （ServerApi#testConnection，GET /sessions），结果写到适配器的徽标上。
 * 禁用账号不探测（那正是禁用它的原因），徽标改显示「已禁用」。
 */
public class AccountManagerActivity extends AppCompatActivity implements AccountAdapter.OnAccountClickListener {

    public static final String EXTRA_ACCOUNT_ID = "account_id";
    private static final int REQUEST_ADD_ACCOUNT = 1;
    private static final int REQUEST_EDIT_ACCOUNT = 2;

    private RecyclerView recyclerView;
    private AccountAdapter adapter;
    private LinearLayout emptyView;
    private AccountManager accountManager;

    // 导出文件选择器
    private ActivityResultLauncher<String> exportLauncher;
    // 导入文件选择器
    private ActivityResultLauncher<String[]> importLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_account_manager);

        accountManager = AccountManager.getInstance(this);

        initLaunchers();
        initViews();
        loadAccounts();
    }

    /**
     * 初始化文件选择器
     */
    private void initLaunchers() {
        // 导出文件选择器
        exportLauncher = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/json"),
            uri -> {
                if (uri != null) {
                    exportAccountsToFile(uri);
                }
            }
        );

        // 导入文件选择器
        importLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(),
            uri -> {
                if (uri != null) {
                    importAccountsFromFile(uri);
                }
            }
        );
    }

    private void initViews() {
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        getSupportActionBar().setTitle(R.string.title_account_manager);

        recyclerView = findViewById(R.id.recycler_accounts);
        emptyView = findViewById(R.id.empty_view);

        adapter = new AccountAdapter(this);
        adapter.setOnAccountClickListener(this);
        adapter.setAccounts(new ArrayList<>());
        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        recyclerView.setAdapter(adapter);

        // FAB 添加按钮
        findViewById(R.id.fab_add_account).setOnClickListener(v -> {
            Intent intent = new Intent(this, AccountEditActivity.class);
            startActivityForResult(intent, REQUEST_ADD_ACCOUNT);
        });
    }

    private void loadAccounts() {
        List<Account> accounts = accountManager.getAccounts();
        adapter.setAccounts(accounts);

        if (accounts.isEmpty()) {
            emptyView.setVisibility(View.VISIBLE);
            recyclerView.setVisibility(View.GONE);
        } else {
            emptyView.setVisibility(View.GONE);
            recyclerView.setVisibility(View.VISIBLE);
            checkAllConnections(accounts);
        }
    }

    /**
     * 对列表里尚未探测过的**启用**账号发起连接探测
     * 已在探测中 / 已出结果的账号不重复请求
     *
     * 禁用账号刻意不探测：禁用它的原因往往就是服务器连不上（离线 / 已下线），
     * 每进一次页面又去连一次既没意义，也会让那份「连接异常」的徽标盖掉
     * 真正想表达的「已禁用」。
     */
    private void checkAllConnections(List<Account> accounts) {
        for (Account account : accounts) {
            if (account == null || !account.isEnabled()) {
                continue;
            }
            String id = account.getId();
            if (id == null || !adapter.isStatusUnknown(id)) {
                continue;
            }
            checkConnection(account);
        }
    }

    /**
     * 探测单个账号的连接状态
     * GET /sessions 成功 → 已连接；失败 → 连接异常
     */
    private void checkConnection(Account account) {
        final String accountId = account.getId();
        adapter.setConnectionStatus(accountId, AccountAdapter.STATUS_CHECKING);

        String url = account.getUrl();
        ServerApi.testConnection(url, account.getApiKey(), new ApiClient.ApiCallback() {
            @Override
            public void onSuccess(String response) {
                adapter.setConnectionStatus(accountId, AccountAdapter.STATUS_CONNECTED);
            }

            @Override
            public void onError(String error) {
                adapter.setConnectionStatus(accountId, AccountAdapter.STATUS_ERROR);
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadAccounts();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode == RESULT_OK) {
            loadAccounts();
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.account_manager_menu, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == android.R.id.home) {
            finish();
            return true;
        } else if (id == R.id.action_export) {
            exportAccounts();
            return true;
        } else if (id == R.id.action_import) {
            importAccounts();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /**
     * 导出账号到 JSON 文件
     */
    private void exportAccounts() {
        List<Account> accounts = accountManager.getAccounts();
        if (accounts.isEmpty()) {
            Toast.makeText(this, getString(R.string.no_accounts_to_export), Toast.LENGTH_SHORT).show();
            return;
        }

        // 使用 Storage Access Framework 让用户选择保存位置
        String fileName = "nova_accounts_" + System.currentTimeMillis() + ".json";
        exportLauncher.launch(fileName);
    }

    /**
     * 将账号导出到指定文件
     */
    private void exportAccountsToFile(Uri uri) {
        try {
            String json = accountManager.toJson();

            if (json == null) {
                Toast.makeText(this, getString(R.string.export_failed_no_data), Toast.LENGTH_SHORT).show();
                return;
            }

            try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                if (os != null) {
                    os.write(json.getBytes("UTF-8"));
                    os.flush();
                    Toast.makeText(this, getString(R.string.export_success), Toast.LENGTH_SHORT).show();
                }
            }
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.export_failed, e.getMessage()), Toast.LENGTH_SHORT).show();
            e.printStackTrace();
        }
    }

    /**
     * 从 JSON 文件导入账号
     */
    private void importAccounts() {
        // 使用 Storage Access Framework 让用户选择文件
        importLauncher.launch(new String[]{"application/json", "text/*"});
    }

    /**
     * 从指定文件导入账号
     */
    private void importAccountsFromFile(Uri uri) {
        try {
            StringBuilder sb = new StringBuilder();
            try (InputStream is = getContentResolver().openInputStream(uri)) {
                if (is != null) {
                    byte[] buffer = new byte[1024];
                    int len;
                    while ((len = is.read(buffer)) != -1) {
                        sb.append(new String(buffer, 0, len, "UTF-8"));
                    }
                }
            }

            String json = sb.toString();
            int importedCount = accountManager.importFromJson(json);

            loadAccounts();
            Toast.makeText(this, getString(R.string.import_success, importedCount), Toast.LENGTH_SHORT).show();

        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.import_failed, e.getMessage()), Toast.LENGTH_SHORT).show();
            e.printStackTrace();
        }
    }

    // ========== AccountAdapter.OnAccountClickListener ==========

    @Override
    public void onAccountClick(Account account) {
        // 点击账号，设为当前账号
        setAsCurrentAccount(account);
    }

    @Override
    public void onDefaultClick(Account account) {
        // 星标按钮，设为当前账号
        setAsCurrentAccount(account);
    }

    /**
     * 启用开关键切换
     *
     * 规则全部在 AccountStore#setAccountEnabled 里（最后一个启用账号拒绝禁用、
     * 禁用当前账号时把默认身份交给第一个仍启用的账号），这里只负责提示与刷新。
     * 禁用不删任何本地数据；重新启用后会话列表会立刻把它接回来。
     */
    @Override
    public void onEnabledChanged(Account account, boolean enabled) {
        if (account == null) {
            return;
        }
        boolean applied = accountManager.setAccountEnabled(account.getId(), enabled);
        if (!applied) {
            // 拒绝：最后一个启用账号不允许禁用（列表里的开关要退回原位）
            Toast.makeText(this, R.string.account_keep_one_enabled, Toast.LENGTH_SHORT).show();
            adapter.notifyDataSetChanged();
            return;
        }
        if (!enabled) {
            // 禁用的账号不再探测，旧的连接状态结果也没有意义了
            adapter.clearConnectionStatus(account.getId());
        }
        loadAccounts();
        Toast.makeText(this,
                getString(enabled ? R.string.account_enabled_toast : R.string.account_disabled_toast,
                        account.getDisplayName()),
                Toast.LENGTH_SHORT).show();
    }

    /**
     * 将账号设为当前（默认）账号并提示
     *
     * 禁用账号不能当当前账号（默认账号必须是启用状态，与
     * AccountStore#setAccountEnabled 的交接规则一致）：点它只提示，不切换。
     */
    private void setAsCurrentAccount(Account account) {
        if (account.isDefault()) {
            return;
        }
        if (!account.isEnabled()) {
            Toast.makeText(this, R.string.account_enable_first, Toast.LENGTH_SHORT).show();
            return;
        }
        accountManager.setDefaultAccount(account.getId());
        loadAccounts();
        Toast.makeText(this, getString(R.string.set_as_default, account.getDisplayName()), Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onAccountLongClick(Account account) {
        // 长按账号，编辑
        Intent intent = new Intent(this, AccountEditActivity.class);
        intent.putExtra(EXTRA_ACCOUNT_ID, account.getId());
        startActivityForResult(intent, REQUEST_EDIT_ACCOUNT);
    }

    @Override
    public void onEditClick(Account account) {
        // 编辑按钮，编辑账号
        Intent intent = new Intent(this, AccountEditActivity.class);
        intent.putExtra(EXTRA_ACCOUNT_ID, account.getId());
        startActivityForResult(intent, REQUEST_EDIT_ACCOUNT);
    }

    /**
     * 垃圾桶按钮：删除账号前必须确认
     *
     * 删除账号不可撤销，而且会连带清掉该账号的本地会话（AccountStore ->
     * onAccountDeleted -> SessionHook），因此这里不能直接删：先弹确认框，
     * 文案里点名账号并说明本地会话一起删除（delete_account_confirm_message）。
     * 与编辑页的 showDeleteConfirmDialog、桌面 AccountManagerPane#delete 一致。
     */
    @Override
    public void onDeleteClick(Account account) {
        if (account == null) {
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle(getString(R.string.delete_account_title))
            .setMessage(getString(R.string.delete_account_confirm_message, account.getDisplayName()))
            .setPositiveButton(getString(R.string.delete), (dialog, which) -> deleteAccount(account))
            .setNegativeButton(getString(R.string.cancel), null)
            .show();
    }

    /**
     * 真正执行删除（确认之后才会走到这里）
     */
    private void deleteAccount(Account account) {
        String accountId = account.getId();
        accountManager.deleteAccount(accountId);
        // 连接状态是页面级的临时状态：账号没了就把它的探测结果一起丢掉，
        // 否则重新导入同 id 的账号会继承上一轮的「连接异常」徽标
        adapter.clearConnectionStatus(accountId);
        loadAccounts();
        Toast.makeText(this, getString(R.string.account_deleted), Toast.LENGTH_SHORT).show();
    }
}

