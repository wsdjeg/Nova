package net.wsdjeg.nova;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 飞书（Lark）用户授权 Activity
 *
 * 与微信扫码登录的差别：飞书的同意动作发生在飞书站点上，服务端不返回二维码，
 * 而是返回一个 authorize_url。流程因此是「打开链接 → 同意 → 提交 code」：
 * 1. GET  /lark/login/status  首次调用启动流程并返回 authorize_url
 * 2. 用户打开链接同意后，把重定向地址里的 code（或整条 URL）粘贴回来
 * 3. POST /lark/login/code    提交 code，服务端后台换取 token（202）
 * 4. 继续轮询 GET /lark/login/status 直到 confirmed / failed
 *
 * 页面分三张卡片：
 * - 授权状态：卡片头部的 Badge（短词 + 颜色）说当前处于哪个阶段，正文是一句完整的话，
 *   副标题只在能补足上下文时出现（等待提示 / 失败原因）。
 *   「已授权（connected）」与「授权成功（confirmed）」是两件不同的事：
 *   前者说明这次没有走流程、用的是之前保存的授权，后者说明本次流程刚刚完成。
 *   服务端的 message 在这两个状态下与本地正文同义，不再照抄成第二行。
 * - 授权步骤：授权链接 + 打开 / 复制 / 提交授权码；已授权时整张卡片隐藏。
 * - 详细信息：scope / 回调地址 / 有效期；没有内容时整张卡片隐藏。
 *
 * 用户授权保存在服务端，因此本页始终作用于「某一个账号」：
 * 入口在账号编辑页，通过 {@link #EXTRA_ACCOUNT_ID} 指定账号；
 * 未传 EXTRA_ACCOUNT_ID 时回退到当前活跃账号，兼容旧调用方。
 */
public class LarkLoginActivity extends AppCompatActivity {

    private static final String TAG = "LarkLoginActivity";
    private static final int POLL_INTERVAL_MS = 2000;
    private static final int MAX_POLL_COUNT = 240; // 约 8 分钟

    /** 目标账号 ID：飞书用户授权属于该账号对应的服务端（与其他账号通用同一 key） */
    public static final String EXTRA_ACCOUNT_ID = "account_id";

    private TextView tvStatusBadge;
    private TextView tvAuthorizeUrl;
    private TextView tvStatus;
    private TextView tvSubStatus;
    private TextView tvDetail;
    private ProgressBar progressBar;
    private Button btnOpenUrl;
    private Button btnCopyUrl;
    private Button btnSubmitCode;
    private Button btnStartLogin;
    private View cardSteps;
    private View cardDetail;

    private ApiClient apiClient;
    private AccountManager accountManager;
    private Handler pollHandler;
    private final AtomicBoolean isPolling = new AtomicBoolean(false);
    private int pollCount = 0;
    private String currentAuthorizeUrl = "";
    private boolean isConnected = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_lark_login);

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        accountManager = AccountManager.getInstance(this);
        pollHandler = new Handler(Looper.getMainLooper());

        initViews();

        Account account = resolveAccount();
        if (account != null) {
            if (!TextUtils.isEmpty(account.getName())) {
                getSupportActionBar().setSubtitle(account.getName());
            }
            apiClient = new ApiClient(account.getUrl(), account.getApiKey());
            startLoginFlow();
        } else {
            setStatusBadge(R.string.lark_badge_idle,
                    R.color.ai_status_disconnected_bg, R.color.ai_status_disconnected_text);
            tvStatus.setText(R.string.please_add_account);
            tvSubStatus.setText("");
            setDetail("");
            cardSteps.setVisibility(View.GONE);
            btnStartLogin.setEnabled(false);
            btnSubmitCode.setEnabled(false);
        }
    }

    /**
     * 解析本次授权的目标账号
     * Intent 带了 account_id 就用它；否则回退到当前活跃账号（兼容旧入口）
     */
    private Account resolveAccount() {
        Intent intent = getIntent();
        String accountId = intent != null ? intent.getStringExtra(EXTRA_ACCOUNT_ID) : null;
        if (!TextUtils.isEmpty(accountId)) {
            Account account = accountManager.getAccountById(accountId);
            if (account != null) {
                return account;
            }
            Log.w(TAG, "Account not found for id: " + accountId);
        }
        return accountManager.getActiveAccount();
    }

    private void initViews() {
        tvStatusBadge = findViewById(R.id.tv_status_badge);
        tvAuthorizeUrl = findViewById(R.id.tv_authorize_url);
        tvStatus = findViewById(R.id.tv_status);
        tvSubStatus = findViewById(R.id.tv_sub_status);
        tvDetail = findViewById(R.id.tv_detail);
        progressBar = findViewById(R.id.progress_bar);
        btnOpenUrl = findViewById(R.id.btn_open_url);
        btnCopyUrl = findViewById(R.id.btn_copy_url);
        btnSubmitCode = findViewById(R.id.btn_submit_code);
        btnStartLogin = findViewById(R.id.btn_start_login);
        cardSteps = findViewById(R.id.card_steps);
        cardDetail = findViewById(R.id.card_detail);

        btnOpenUrl.setOnClickListener(v -> openAuthorizeUrl());
        btnCopyUrl.setOnClickListener(v -> copyAuthorizeUrl());
        btnSubmitCode.setOnClickListener(v -> showSubmitCodeDialog());

        btnStartLogin.setOnClickListener(v -> {
            if (isPolling.get()) {
                stopPolling();
                btnStartLogin.setText(isConnected ? R.string.lark_relogin : R.string.lark_start_login);
            } else if (isConnected) {
                // 已授权状态下点击「重新授权」，先清除授权再重新开始
                reloginLark();
            } else {
                startLoginFlow();
            }
        });
    }

    /**
     * 渲染状态 Badge：同一个 drawable 用 tint 着色，短词由调用方给出
     * 完整句子留在 tv_status，两者不重复同一段文字。
     */
    private void setStatusBadge(int textRes, int bgColorRes, int textColorRes) {
        if (tvStatusBadge == null) {
            return;
        }
        tvStatusBadge.setText(textRes);
        tvStatusBadge.setBackgroundTintList(
                ColorStateList.valueOf(getColor(bgColorRes)));
        tvStatusBadge.setTextColor(getColor(textColorRes));
    }

    /**
     * 渲染详细信息：空内容时把整张卡片隐藏，不留一个大空白块
     */
    private void setDetail(CharSequence detail) {
        boolean hasDetail = detail != null && detail.length() > 0;
        tvDetail.setText(hasDetail ? detail : "");
        cardDetail.setVisibility(hasDetail ? View.VISIBLE : View.GONE);
    }

    /**
     * 启动授权流程
     * 第一次调用 GET /lark/login/status 会启动流程并返回 authorize_url；
     * 若服务端已有用户授权，直接返回 connected。
     */
    private void startLoginFlow() {
        if (apiClient == null) {
            Toast.makeText(this, R.string.please_add_account, Toast.LENGTH_SHORT).show();
            return;
        }

        pollCount = 0;
        currentAuthorizeUrl = "";
        isConnected = false;
        isPolling.set(true);
        btnStartLogin.setText(R.string.lark_stop_polling);
        progressBar.setVisibility(View.VISIBLE);
        cardSteps.setVisibility(View.VISIBLE);
        tvAuthorizeUrl.setText(R.string.lark_url_placeholder);
        setStatusBadge(R.string.lark_badge_starting,
                R.color.ai_status_checking_bg, R.color.ai_status_checking_text);
        tvStatus.setText(R.string.lark_status_starting);
        tvSubStatus.setText("");
        setDetail("");

        pollLoginStatus();
    }

    /**
     * 提交 code 之后恢复轮询（不清空已有状态，也不重新开始流程）
     * 服务端 202 之后在后台换取 token，结果只能从下一次 status 轮询读到。
     */
    private void ensurePolling() {
        if (isPolling.get()) {
            return;
        }
        isPolling.set(true);
        pollCount = 0;
        btnStartLogin.setText(R.string.lark_stop_polling);
        progressBar.setVisibility(View.VISIBLE);
        cardSteps.setVisibility(View.VISIBLE);
        pollHandler.postDelayed(this::pollLoginStatus, POLL_INTERVAL_MS);
    }

    private void stopPolling() {
        isPolling.set(false);
        pollHandler.removeCallbacksAndMessages(null);
        progressBar.setVisibility(View.GONE);
        btnSubmitCode.setEnabled(true);
        btnStartLogin.setText(isConnected ? R.string.lark_relogin : R.string.lark_start_login);
        if (isConnected) {
            setStatusBadge(R.string.lark_badge_connected,
                    R.color.ai_status_connected_bg, R.color.ai_status_connected_text);
        } else {
            setStatusBadge(R.string.lark_badge_idle,
                    R.color.ai_status_disconnected_bg, R.color.ai_status_disconnected_text);
        }
    }

    /**
     * 重新授权：先 DELETE /lark/credentials 清除已保存的用户授权，再重新开始
     */
    private void reloginLark() {
        if (apiClient == null) {
            Toast.makeText(this, R.string.please_add_account, Toast.LENGTH_SHORT).show();
            return;
        }

        btnStartLogin.setEnabled(false);
        progressBar.setVisibility(View.VISIBLE);
        setStatusBadge(R.string.lark_badge_clearing,
                R.color.ai_status_checking_bg, R.color.ai_status_checking_text);
        tvStatus.setText(R.string.lark_deleting_credentials);
        tvSubStatus.setText("");
        setDetail("");

        apiClient.deleteLarkCredentials(new ApiClient.LarkCredentialsCallback() {
            @Override
            public void onSuccess(String message) {
                btnStartLogin.setEnabled(true);
                Toast.makeText(LarkLoginActivity.this,
                        R.string.lark_delete_credentials_success, Toast.LENGTH_SHORT).show();
                startLoginFlow();
            }

            @Override
            public void onError(String error) {
                btnStartLogin.setEnabled(true);
                progressBar.setVisibility(View.GONE);
                setStatusBadge(R.string.lark_badge_failed,
                        R.color.ai_status_error_bg, R.color.ai_status_error_text);
                tvStatus.setText(R.string.lark_status_failed);
                tvSubStatus.setText(getString(R.string.lark_delete_credentials_failed, error));
                btnStartLogin.setText(R.string.lark_relogin);
            }
        });
    }

    private void pollLoginStatus() {
        if (!isPolling.get()) {
            return;
        }

        if (pollCount >= MAX_POLL_COUNT) {
            isPolling.set(false);
            progressBar.setVisibility(View.GONE);
            btnStartLogin.setText(R.string.lark_start_login);
            setStatusBadge(R.string.lark_badge_failed,
                    R.color.ai_status_error_bg, R.color.ai_status_error_text);
            tvStatus.setText(R.string.lark_status_failed);
            tvSubStatus.setText(R.string.lark_poll_timeout);
            return;
        }

        pollCount++;

        apiClient.getLarkLoginStatus(new ApiClient.LarkLoginCallback() {
            @Override
            public void onSuccess(LarkLoginResult result) {
                if (!isPolling.get()) {
                    return;
                }
                handleLoginStatus(result);
            }

            @Override
            public void onError(String error) {
                if (!isPolling.get()) {
                    return;
                }
                Log.e(TAG, "Poll error: " + error);
                setStatusBadge(R.string.lark_badge_failed,
                        R.color.ai_status_error_bg, R.color.ai_status_error_text);
                tvStatus.setText(getString(R.string.lark_poll_error, error));
                pollHandler.postDelayed(() -> pollLoginStatus(), POLL_INTERVAL_MS);
            }
        });
    }

    /**
     * 处理授权状态
     *
     * 副标题只在能补足上下文时出现：等待提示、失败原因、换取中的说明。
     * connected / confirmed 用本地补充说明，不照抄服务端同义的 message，
     * 否则 Badge + 正文 + 副标题会三次说同一件事。
     */
    private void handleLoginStatus(LarkLoginResult result) {
        if (result.isConnected()) {
            isPolling.set(false);
            isConnected = true;
            progressBar.setVisibility(View.GONE);
            btnSubmitCode.setEnabled(false);
            btnStartLogin.setText(R.string.lark_relogin);
            setStatusBadge(R.string.lark_badge_connected,
                    R.color.ai_status_connected_bg, R.color.ai_status_connected_text);
            tvStatus.setText(R.string.lark_status_connected);
            tvSubStatus.setText(R.string.lark_connected_hint);
            // 已有授权，没有要做的步骤
            cardSteps.setVisibility(View.GONE);

            StringBuilder detail = new StringBuilder();
            if (result.expiresIn > 0) {
                detail.append(getString(R.string.lark_connected_expires, result.expiresIn));
            }
            if (!TextUtils.isEmpty(result.scope)) {
                appendLine(detail, getString(R.string.lark_scope_format, result.scope));
            }
            setDetail(detail);

        } else if (result.isWaiting()) {
            setStatusBadge(R.string.lark_badge_wait,
                    R.color.ai_status_checking_bg, R.color.ai_status_checking_text);
            tvStatus.setText(R.string.lark_status_wait);
            // 等待阶段只讲「链接 5 分钟内有效」这件事；服务端 message 与本行同义
            tvSubStatus.setText(R.string.lark_wait_hint);
            // authorize_url 有 5 分钟有效期；过期后下一次轮询会换发新的链接
            if (!TextUtils.isEmpty(result.authorizeUrl) && result.isFresh) {
                currentAuthorizeUrl = result.authorizeUrl;
                tvAuthorizeUrl.setText(result.authorizeUrl);
            } else if (!result.isFresh) {
                currentAuthorizeUrl = "";
                tvAuthorizeUrl.setText(R.string.lark_url_expired);
            }
            progressBar.setVisibility(View.GONE);
            btnSubmitCode.setEnabled(true);
            updateDetail(result);
            pollHandler.postDelayed(() -> pollLoginStatus(), POLL_INTERVAL_MS);

        } else if (result.isExchanging()) {
            setStatusBadge(R.string.lark_badge_exchanging,
                    R.color.ai_status_checking_bg, R.color.ai_status_checking_text);
            tvStatus.setText(R.string.lark_status_exchanging);
            tvSubStatus.setText(R.string.lark_submit_code_success);
            progressBar.setVisibility(View.VISIBLE);
            updateDetail(result);
            pollHandler.postDelayed(() -> pollLoginStatus(), POLL_INTERVAL_MS);

        } else if (result.isConfirmed()) {
            isPolling.set(false);
            isConnected = true;
            progressBar.setVisibility(View.GONE);
            btnSubmitCode.setEnabled(false);
            btnStartLogin.setText(R.string.lark_relogin);
            setStatusBadge(R.string.lark_badge_connected,
                    R.color.ai_status_connected_bg, R.color.ai_status_connected_text);
            tvStatus.setText(R.string.lark_status_confirmed);
            tvSubStatus.setText(R.string.lark_confirmed_hint);
            cardSteps.setVisibility(View.GONE);
            Toast.makeText(this, R.string.lark_status_confirmed, Toast.LENGTH_LONG).show();

        } else if (result.isFailed()) {
            // failed 可重试，但这里停下让用户主动重试，避免下一次轮询静默开新流程
            isPolling.set(false);
            progressBar.setVisibility(View.GONE);
            btnSubmitCode.setEnabled(true);
            btnStartLogin.setText(R.string.lark_start_login);
            setStatusBadge(R.string.lark_badge_failed,
                    R.color.ai_status_error_bg, R.color.ai_status_error_text);
            tvStatus.setText(R.string.lark_status_failed);
            tvSubStatus.setText(result.error);
            setDetail("");

        } else if (result.isConfigError()) {
            isPolling.set(false);
            progressBar.setVisibility(View.GONE);
            btnSubmitCode.setEnabled(false);
            btnStartLogin.setText(R.string.lark_start_login);
            setStatusBadge(R.string.lark_badge_config_error,
                    R.color.ai_status_error_bg, R.color.ai_status_error_text);
            tvStatus.setText(R.string.lark_status_config_error);
            tvSubStatus.setText(result.error);
            setDetail("");

        } else {
            tvStatus.setText(getString(R.string.lark_status_unknown, result.status));
            pollHandler.postDelayed(() -> pollLoginStatus(), POLL_INTERVAL_MS);
        }
    }

    /**
     * 附加信息：授权范围与回调地址（回调地址决定飞书后台要登记哪个 redirect URI）
     */
    private void updateDetail(LarkLoginResult result) {
        StringBuilder detail = new StringBuilder();
        if (!TextUtils.isEmpty(result.scope)) {
            detail.append(getString(R.string.lark_scope_format, result.scope));
        }
        if (!TextUtils.isEmpty(result.redirectUri)) {
            appendLine(detail, getString(R.string.lark_redirect_uri_format, result.redirectUri));
            appendLine(detail, getString(R.string.lark_redirect_hint));
        }
        setDetail(detail);
    }

    private static void appendLine(StringBuilder sb, String line) {
        if (sb.length() > 0) {
            sb.append('\n');
        }
        sb.append(line);
    }

    private void openAuthorizeUrl() {
        if (TextUtils.isEmpty(currentAuthorizeUrl)) {
            Toast.makeText(this, R.string.lark_no_url, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(currentAuthorizeUrl)));
        } catch (Exception e) {
            Log.e(TAG, "Failed to open authorize url", e);
            Toast.makeText(this, e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void copyAuthorizeUrl() {
        if (TextUtils.isEmpty(currentAuthorizeUrl)) {
            Toast.makeText(this, R.string.lark_no_url, Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("authorize_url", currentAuthorizeUrl));
            Toast.makeText(this, R.string.lark_url_copied, Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 弹出输入框，粘贴 code 或整条重定向 URL
     * 服务端两种都接受：整条 URL 会自动抽取 code= 参数
     */
    private void showSubmitCodeDialog() {
        if (apiClient == null) {
            Toast.makeText(this, R.string.please_add_account, Toast.LENGTH_SHORT).show();
            return;
        }

        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint(R.string.lark_submit_code_hint);
        input.setMaxLines(3);

        new AlertDialog.Builder(this)
            .setTitle(R.string.lark_submit_code_title)
            .setView(input)
            .setPositiveButton(R.string.lark_submit_code, (dialog, which) -> {
                String code = input.getText().toString().trim();
                if (TextUtils.isEmpty(code)) {
                    Toast.makeText(this, R.string.lark_submit_code_required,
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                submitCode(code);
            })
            .setNegativeButton(R.string.cancel, null)
            .show();
    }

    private void submitCode(String code) {
        btnSubmitCode.setEnabled(false);
        setStatusBadge(R.string.lark_badge_exchanging,
                R.color.ai_status_checking_bg, R.color.ai_status_checking_text);
        tvStatus.setText(R.string.lark_status_exchanging);
        tvSubStatus.setText("");
        progressBar.setVisibility(View.VISIBLE);

        apiClient.submitLarkCode(code, null, new ApiClient.LarkCodeCallback() {
            @Override
            public void onSuccess(String message) {
                btnSubmitCode.setEnabled(true);
                tvStatus.setText(R.string.lark_status_exchanging);
                tvSubStatus.setText(R.string.lark_submit_code_success);
                // 服务端在后台换取 token：恢复轮询读取最终结果
                ensurePolling();
            }

            @Override
            public void onError(String error) {
                btnSubmitCode.setEnabled(true);
                progressBar.setVisibility(View.GONE);
                setStatusBadge(R.string.lark_badge_failed,
                        R.color.ai_status_error_bg, R.color.ai_status_error_text);
                tvStatus.setText(R.string.lark_status_failed);
                tvSubStatus.setText(getString(R.string.lark_submit_code_failed, error));
            }
        });
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopPolling();
    }
}

