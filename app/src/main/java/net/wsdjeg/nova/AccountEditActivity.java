package net.wsdjeg.nova;

import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import com.google.android.material.card.MaterialCardView;

/**
 * 账号编辑界面
 * 用于添加新账号或编辑现有账号
 *
 * 服务器地址的解析统一走 {@link ServerAddress}，与桌面端 AccountEditorPane
 * 同一条规则：
 * - 地址里写了 scheme（https://host）会被识别，而不是原样存进 host 再补一次
 *   协议（那会拼出 https://https://host，一直连不上）；
 * - 端口留空时按 scheme 取默认（https -> 443 / http -> 80），裸主机才落回 8080；
 * - 「测试连接」与「保存」用同一份解析结果，不会出现测试通过、保存后连不上。
 *
 * 微信集成的入口也在本页：微信凭证保存在账号对应的服务端上，
 * 因此不同账号的微信登录状态彼此独立，放在全局设置页会让人误以为整机一份。
 * 新建账号时还没有 account_id（也还没有已保存的服务端地址），本区块隐藏，
 * 保存账号后重新进入编辑页即可登录。
 *
 * 布局为卡片式（账号信息 / 微信集成 / 飞书集成），风格与活动设置页、
 * 会话设置页一致；本页的两张集成卡片本身就是 MaterialCardView，
 * 隐藏即整张卡片不再占位。
 */
public class AccountEditActivity extends AppCompatActivity {
    
    public static final String EXTRA_ACCOUNT_ID = "account_id";
    public static final String EXTRA_ACCOUNT_NAME = "account_name";
    public static final String EXTRA_ACCOUNT_HOST = "account_host";
    public static final String EXTRA_ACCOUNT_PORT = "account_port";
    public static final String EXTRA_ACCOUNT_API_KEY = "account_api_key";
    public static final String EXTRA_ACCOUNT_COLOR_INDEX = "account_color_index";
    
    private Toolbar toolbar;
    private EditText etName;
    private EditText etHost;
    private EditText etPort;
    private EditText etApiKey;
    private Button btnSave;
    private Button btnTest;
    private Button btnDelete;
    private MaterialCardView cardWeixinSection;
    private Button btnWeixinLogin;
    private MaterialCardView cardLarkSection;
    private Button btnLarkLogin;
    
    private AccountManager accountManager;
    private String accountId;  // 如果是编辑模式，保存账号ID
    private boolean isEditMode = false;
    
    private TagColorPicker tagColorPicker;
    
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_account_edit);
        
        accountManager = AccountManager.getInstance(this);
        
        initViews();
        initColorPicker();
        loadAccountData();
        setupListeners();
    }
    
    private void initViews() {
        toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        getSupportActionBar().setTitle(R.string.title_account_add);
        
        etName = findViewById(R.id.et_account_name);
        etHost = findViewById(R.id.et_host);
        etPort = findViewById(R.id.et_port);
        etApiKey = findViewById(R.id.et_api_key);
        btnSave = findViewById(R.id.btn_save);
        btnTest = findViewById(R.id.btn_test_connection);
        btnDelete = findViewById(R.id.btn_delete);
        cardWeixinSection = findViewById(R.id.ll_weixin_section);
        btnWeixinLogin = findViewById(R.id.btn_weixin_login);
        cardLarkSection = findViewById(R.id.ll_lark_section);
        btnLarkLogin = findViewById(R.id.btn_lark_login);
    }
    
    /**
     * 初始化标签颜色取色器
     * 颜色索引使用存储语义：-1 = 跟随全局设置，0-4 = 固定颜色
     * （与 SettingsManager.ACCOUNT_TAG_COLORS 的下标一致）
     */
    private void initColorPicker() {
        LinearLayout container = findViewById(R.id.color_picker_container);
        // 保存时通过 tagColorPicker.getSelected() 取值，无需监听回调
        tagColorPicker = new TagColorPicker(this, container, null, 36, 6, null);
    }
    
    private void loadAccountData() {
        Intent intent = getIntent();
        accountId = intent.getStringExtra(EXTRA_ACCOUNT_ID);
        
        if (accountId != null && !accountId.isEmpty()) {
            // 根据 accountId 从 AccountManager 获取账号信息
            Account account = accountManager.getAccountById(accountId);
            
            if (account != null) {
                isEditMode = true;
                getSupportActionBar().setTitle(R.string.title_account_edit);
                
                etName.setText(account.getName());
                // https 跑在非 443 端口（或 http 跑在 443）时把 scheme 显示回来，
                // 否则保存一轮会把显式协议丢掉
                etHost.setText(ServerAddress.displayHost(
                        account.getHost(), account.getScheme(), account.getPort()));
                
                int port = account.getPort();
                if (port > 0) {
                    etPort.setText(String.valueOf(port));
                }
                
                etApiKey.setText(account.getApiKey());
                tagColorPicker.setSelected(account.getColorIndex());
                
                btnDelete.setVisibility(View.VISIBLE);
            } else {
                // 账号不存在，回退到 Intent 数据（兼容旧方式）
                isEditMode = true;
                getSupportActionBar().setTitle(R.string.title_account_edit);
                
                etName.setText(intent.getStringExtra(EXTRA_ACCOUNT_NAME));
                etHost.setText(intent.getStringExtra(EXTRA_ACCOUNT_HOST));
                
                int port = intent.getIntExtra(EXTRA_ACCOUNT_PORT, 0);
                if (port > 0) {
                    etPort.setText(String.valueOf(port));
                }
                
                etApiKey.setText(intent.getStringExtra(EXTRA_ACCOUNT_API_KEY));
                
                tagColorPicker.setSelected(intent.getIntExtra(EXTRA_ACCOUNT_COLOR_INDEX, -1));
                
                btnDelete.setVisibility(View.VISIBLE);
            }
        }
        
        // 微信登录需要已保存的 account_id：新建账号保存后才显示入口
        cardWeixinSection.setVisibility(isEditMode ? View.VISIBLE : View.GONE);
        // 飞书用户授权同理：授权保存在本账号对应的服务端上，新建时无处可授权
        cardLarkSection.setVisibility(isEditMode ? View.VISIBLE : View.GONE);
    }
    
    private void setupListeners() {
        btnSave.setOnClickListener(v -> saveAccount());
        btnTest.setOnClickListener(v -> testConnection());
        btnDelete.setOnClickListener(v -> showDeleteConfirmDialog());
        btnWeixinLogin.setOnClickListener(v -> openWeChatLogin());
        btnLarkLogin.setOnClickListener(v -> openLarkLogin());
    }
    
    /**
     * 打开微信登录页（按当前账号）
     * 明确传入 account_id，让微信凭证作用于本账号对应的服务端，
     * 而不是「当前活跃账号」——编辑非活跃账号时后者是错的。
     */
    private void openWeChatLogin() {
        if (TextUtils.isEmpty(accountId)) {
            // 防御：入口在新建模式下是 GONE，正常不会走到这里
            Toast.makeText(this, getString(R.string.please_add_account),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(this, WeChatLoginActivity.class);
        intent.putExtra(WeChatLoginActivity.EXTRA_ACCOUNT_ID, accountId);
        startActivity(intent);
    }
    
    /**
     * 打开飞书用户授权页（按当前账号）
     * 同样明确传入 account_id：飞书用户授权保存在本账号对应的服务端上，
     * 放在全局设置里会指向恰好处于活跃状态的那个账号，多账号下是错的。
     */
    private void openLarkLogin() {
        if (TextUtils.isEmpty(accountId)) {
            // 防御：入口在新建模式下是 GONE，正常不会走到这里
            Toast.makeText(this, getString(R.string.please_add_account),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(this, LarkLoginActivity.class);
        intent.putExtra(LarkLoginActivity.EXTRA_ACCOUNT_ID, accountId);
        startActivity(intent);
    }
    
    private void saveAccount() {
        String name = etName.getText().toString().trim();
        String host = etHost.getText().toString().trim();
        String portStr = etPort.getText().toString().trim();
        String apiKey = etApiKey.getText().toString().trim();
        
        if (TextUtils.isEmpty(name)) {
            Toast.makeText(this, getString(R.string.please_enter_name), Toast.LENGTH_SHORT).show();
            return;
        }
        
        if (TextUtils.isEmpty(host)) {
            Toast.makeText(this, getString(R.string.please_enter_server), Toast.LENGTH_SHORT).show();
            return;
        }
        
        ServerAddress address = parseAddress(host, portStr);
        if (address == null) {
            return;
        }
        
        // 取色器返回的已归一化颜色索引：-1（跟随全局）或 0-4
        int colorIndex = tagColorPicker.getSelected();
        
        if (isEditMode) {
            // 编辑模式：更新现有账号
            Account account = accountManager.getAccountById(accountId);
            if (account != null) {
                account.setName(name);
                account.setHost(address.getHost());
                account.setPort(address.getPort());
                account.setScheme(address.getScheme());
                account.setApiKey(apiKey);
                account.setColorIndex(colorIndex);
                accountManager.updateAccount(account);
                Toast.makeText(this, getString(R.string.account_updated), Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, getString(R.string.account_not_exist), Toast.LENGTH_SHORT).show();
            }
        } else {
            // 新增模式：创建新账号
            Account account = new Account();
            account.setName(name);
            account.setHost(address.getHost());
            account.setPort(address.getPort());
            account.setScheme(address.getScheme());
            account.setApiKey(apiKey);
            account.setColorIndex(colorIndex);
            accountManager.addAccount(account);
            
            // addAccount 已经会自动处理第一个账号为默认的情况
            Toast.makeText(this, getString(R.string.account_added), Toast.LENGTH_SHORT).show();
        }
        
        setResult(RESULT_OK);
        finish();
    }
    
    /**
     * 解析「服务器地址 + 端口」两个输入框
     *
     * 保存与测试连接共用同一条解析路径（{@link ServerAddress#parse}），
     * 避免出现「测试连接能过、保存后连不上」这种只有地址写法不同的差异。
     *
     * @return 解析结果；端口非法时提示并返回 null
     */
    private ServerAddress parseAddress(String host, String portStr) {
        try {
            return ServerAddress.parse(host, portStr);
        } catch (IllegalArgumentException e) {
            Toast.makeText(this, getString(R.string.port_format_error), Toast.LENGTH_SHORT).show();
            return null;
        }
    }
    
    private void testConnection() {
        String host = etHost.getText().toString().trim();
        String portStr = etPort.getText().toString().trim();
        String apiKey = etApiKey.getText().toString().trim();
        
        if (TextUtils.isEmpty(host)) {
            Toast.makeText(this, getString(R.string.please_enter_server), Toast.LENGTH_SHORT).show();
            return;
        }
        
        ServerAddress address = parseAddress(host, portStr);
        if (address == null) {
            return;
        }
        
        // 用与保存完全一致的 URL（含协议与端口）去探测
        String url = address.getUrl();

        // 使用 ApiCallback 而不是 TestConnectionCallback
        ApiClient.testConnection(url, apiKey, new ApiClient.ApiCallback() {
            @Override
            public void onSuccess(String message) {
                runOnUiThread(() -> {
                    btnTest.setEnabled(true);
                    btnTest.setText(getString(R.string.test_connection));
                    Toast.makeText(AccountEditActivity.this, 
                        getString(R.string.connection_success, message), Toast.LENGTH_SHORT).show();
                });
            }
            
            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    btnTest.setEnabled(true);
                    btnTest.setText(getString(R.string.test_connection));
                    Toast.makeText(AccountEditActivity.this, 
                        getString(R.string.connection_failed, error), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }
    
    /**
     * 删除确认
     *
     * 删除不可撤销，且会连带清掉该账号的本地会话（AccountStore ->
     * onAccountDeleted -> SessionHook），所以文案里点名账号并说明这一点
     * （delete_account_confirm_message）。与账号列表页的 onDeleteClick、
     * 桌面 AccountManagerPane#delete 用的是同一句文案。
     */
    private void showDeleteConfirmDialog() {
        new AlertDialog.Builder(this)
            .setTitle(getString(R.string.delete_account_title))
            .setMessage(getString(R.string.delete_account_confirm_message, resolveDeleteTargetName()))
            .setPositiveButton(getString(R.string.delete), (dialog, which) -> {
                accountManager.removeAccount(accountId);
                Toast.makeText(this, getString(R.string.account_deleted), Toast.LENGTH_SHORT).show();
                setResult(RESULT_OK);
                finish();
            })
            .setNegativeButton(getString(R.string.cancel), null)
            .show();
    }

    /**
     * 确认框里点名的账号名
     *
     * 优先用已保存的账号（含 host:port 兜底），账号已被删或没有 account_id 时
     * 退回输入框里的名字，再不行退回 host，避免对话框里出现空的书名号。
     */
    private String resolveDeleteTargetName() {
        if (!TextUtils.isEmpty(accountId)) {
            Account account = accountManager.getAccountById(accountId);
            if (account != null) {
                return account.getDisplayName();
            }
        }
        String name = etName != null ? etName.getText().toString().trim() : "";
        if (!name.isEmpty()) {
            return name;
        }
        return etHost != null ? etHost.getText().toString().trim() : "";
    }
    
    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.account_edit_menu, menu);
        return true;
    }
    
    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        
        if (id == android.R.id.home) {
            onBackPressed();
            return true;
        }
        
        return super.onOptionsItemSelected(item);
    }
}

