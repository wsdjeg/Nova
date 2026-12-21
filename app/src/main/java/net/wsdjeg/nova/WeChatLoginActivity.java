package net.wsdjeg.nova;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 微信登录 Activity
 *
 * 扫码登录：调用 GET /weixin/login/status 轮询状态，显示二维码图片
 * 二维码直接在应用内显示，无需跳转浏览器。
 * API 支持自动检测已登录状态（connected），避免重复扫码。
 *
 * 页面分三张卡片，结构与飞书授权页保持一致：
 * - 登录状态：卡片头部 Badge（短词 + 颜色）说当前处于哪个阶段，正文是一句完整的
 *   状态描述，副标题只在能补足上下文时出现（下一步怎么做 / 失败原因）。
 * - 扫码：二维码 + 白色面板。二维码是「黑模块 + 白底」的本地 Bitmap，
 *   必须落在固定白底上，深色主题下才不会失去对比度。
 *   已登录 / 已扫码等待确认时没有要扫的东西，整张卡片隐藏。
 *   面板中间的位置由二维码与占位文字共用：还没拿到二维码、二维码过期刷新中
 *   由占位文字说明原因，不留一块空白。
 * - 已保存的凭证：Account ID / Base URL / User ID，只在服务端回传了内容时显示。
 *
 * 微信凭证保存在服务端，因此本页始终作用于「某一个账号」（即该账号对应的服务端）：
 * 入口在账号编辑页，通过 {@link #EXTRA_ACCOUNT_ID} 指定账号。
 * 未传 EXTRA_ACCOUNT_ID 时回退到当前活跃账号，兼容旧调用方。
 */
public class WeChatLoginActivity extends AppCompatActivity {

    private static final String TAG = "WeChatLoginActivity";
    private static final int POLL_INTERVAL_MS = 2000; // 轮询间隔 2 秒
    private static final int MAX_POLL_COUNT = 240;   // 最大轮询次数（约 8 分钟）

    /** 目标账号 ID：微信凭证属于该账号对应的服务端 */
    public static final String EXTRA_ACCOUNT_ID = "account_id";

    private TextView tvStatusBadge;
    private TextView tvStatus;
    private TextView tvSubStatus;
    private TextView tvQrPlaceholder;
    private TextView tvDetail;
    private ImageView ivQrCode;
    private ProgressBar progressBar;
    private Button btnStartLogin;
    private View cardQr;
    private View cardDetail;

    private ApiClient apiClient;
    private AccountManager accountManager;
    private Handler pollHandler;
    private final AtomicBoolean isPolling = new AtomicBoolean(false);
    private int pollCount = 0;
    private String currentQrUrl = "";
    private boolean isConnected = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_weixin_login);

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        accountManager = AccountManager.getInstance(this);
        pollHandler = new Handler(Looper.getMainLooper());

        initViews();

        // 解析目标账号：优先 Intent 指定，其次回退当前活跃账号
        Account account = resolveAccount();

        if (account != null) {
            // 副标题标明本次登录作用于哪个账号，避免在多账号下误操作
            if (!TextUtils.isEmpty(account.getName())) {
                getSupportActionBar().setSubtitle(account.getName());
            }
            apiClient = new ApiClient(account.getUrl(), account.getApiKey());
            // 自动开始登录流程，API 会检测是否已登录
            startLoginFlow();
        } else {
            setStatusBadge(R.string.weixin_badge_idle,
                    R.color.ai_status_disconnected_bg, R.color.ai_status_disconnected_text);
            tvStatus.setText(R.string.please_add_account);
            tvSubStatus.setText("");
            // 没有账号就没有服务端可登录，也就没有二维码可扫
            cardQr.setVisibility(View.GONE);
            setDetail("");
            btnStartLogin.setEnabled(false);
        }
    }

    /**
     * 解析本次登录的目标账号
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
        tvStatus = findViewById(R.id.tv_status);
        tvSubStatus = findViewById(R.id.tv_sub_status);
        tvQrPlaceholder = findViewById(R.id.tv_qr_placeholder);
        tvDetail = findViewById(R.id.tv_detail);
        ivQrCode = findViewById(R.id.iv_qrcode);
        progressBar = findViewById(R.id.progress_bar);
        btnStartLogin = findViewById(R.id.btn_start_login);
        cardQr = findViewById(R.id.card_qr);
        cardDetail = findViewById(R.id.card_detail);

        btnStartLogin.setOnClickListener(v -> {
            if (isPolling.get()) {
                stopPolling();
                btnStartLogin.setText(isConnected ? R.string.weixin_relogin : R.string.weixin_start_login);
            } else if (isConnected) {
                // 已登录状态下点击"重新登录"，先清除凭证再重新登录
                reloginWeChat();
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
     * 渲染已保存的凭证：空内容时把整张卡片隐藏，不留一个大空白块
     */
    private void setDetail(CharSequence detail) {
        boolean hasDetail = detail != null && detail.length() > 0;
        tvDetail.setText(hasDetail ? detail : "");
        cardDetail.setVisibility(hasDetail ? View.VISIBLE : View.GONE);
    }

    /**
     * 二维码面板显示二维码图片
     */
    private void showQrImage() {
        cardQr.setVisibility(View.VISIBLE);
        ivQrCode.setVisibility(View.VISIBLE);
        tvQrPlaceholder.setVisibility(View.GONE);
    }

    /**
     * 二维码面板显示占位文字：还没拿到二维码、二维码过期刷新中时用它说明原因，
     * 面板不会空着，也不会把上一张已经失效的二维码留在屏幕上。
     */
    private void showQrPlaceholder(int textRes) {
        cardQr.setVisibility(View.VISIBLE);
        ivQrCode.setVisibility(View.GONE);
        ivQrCode.setImageDrawable(null);
        tvQrPlaceholder.setVisibility(View.VISIBLE);
        tvQrPlaceholder.setText(textRes);
    }

    /**
     * 启动微信扫码登录流程
     * 第一次调用 GET /weixin/login/status 会自动启动登录流程
     * 如果已登录，API 返回 connected 状态
     */
    private void startLoginFlow() {
        if (apiClient == null) {
            Toast.makeText(this, R.string.please_add_account, Toast.LENGTH_SHORT).show();
            return;
        }

        pollCount = 0;
        currentQrUrl = "";
        isPolling.set(true);
        isConnected = false;
        btnStartLogin.setText(R.string.weixin_stop_polling);
        progressBar.setVisibility(View.VISIBLE);
        setStatusBadge(R.string.weixin_badge_starting,
                R.color.ai_status_checking_bg, R.color.ai_status_checking_text);
        tvStatus.setText(R.string.weixin_starting);
        tvSubStatus.setText("");
        showQrPlaceholder(R.string.weixin_qr_placeholder);
        setDetail("");

        pollLoginStatus();
    }

    /**
     * 停止轮询
     */
    private void stopPolling() {
        isPolling.set(false);
        pollHandler.removeCallbacksAndMessages(null);
        progressBar.setVisibility(View.GONE);
        btnStartLogin.setText(isConnected ? R.string.weixin_relogin : R.string.weixin_start_login);
        if (isConnected) {
            setStatusBadge(R.string.weixin_badge_connected,
                    R.color.ai_status_connected_bg, R.color.ai_status_connected_text);
        } else {
            setStatusBadge(R.string.weixin_badge_idle,
                    R.color.ai_status_disconnected_bg, R.color.ai_status_disconnected_text);
        }
    }

    /**
     * 重新登录微信
     * 先调用 DELETE /weixin/credentials 清除凭证，再启动新的登录流程
     */
    private void reloginWeChat() {
        if (apiClient == null) {
            Toast.makeText(this, R.string.please_add_account, Toast.LENGTH_SHORT).show();
            return;
        }

        btnStartLogin.setEnabled(false);
        progressBar.setVisibility(View.VISIBLE);
        setStatusBadge(R.string.weixin_badge_clearing,
                R.color.ai_status_checking_bg, R.color.ai_status_checking_text);
        tvStatus.setText(R.string.weixin_deleting_credentials);
        tvSubStatus.setText("");
        setDetail("");

        apiClient.deleteWeChatCredentials(new ApiClient.WeChatCredentialsCallback() {
            @Override
            public void onSuccess(String message) {
                btnStartLogin.setEnabled(true);
                Toast.makeText(WeChatLoginActivity.this,
                    R.string.weixin_delete_credentials_success, Toast.LENGTH_SHORT).show();
                startLoginFlow();
            }

            @Override
            public void onError(String error) {
                btnStartLogin.setEnabled(true);
                progressBar.setVisibility(View.GONE);
                setStatusBadge(R.string.weixin_badge_failed,
                        R.color.ai_status_error_bg, R.color.ai_status_error_text);
                tvStatus.setText(R.string.weixin_clear_failed);
                tvSubStatus.setText(getString(R.string.weixin_delete_credentials_failed, error));
                btnStartLogin.setText(R.string.weixin_relogin);
            }
        });
    }

    /**
     * 轮询登录状态
     */
    private void pollLoginStatus() {
        if (!isPolling.get()) {
            return;
        }

        if (pollCount >= MAX_POLL_COUNT) {
            isPolling.set(false);
            progressBar.setVisibility(View.GONE);
            btnStartLogin.setText(R.string.weixin_start_login);
            setStatusBadge(R.string.weixin_badge_failed,
                    R.color.ai_status_error_bg, R.color.ai_status_error_text);
            tvStatus.setText(R.string.weixin_poll_timeout);
            tvSubStatus.setText("");
            return;
        }

        pollCount++;

        apiClient.getWeChatLoginStatus(new ApiClient.WeChatLoginCallback() {
            @Override
            public void onSuccess(WeChatLoginResult result) {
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
                // 出错不是终态：Badge 标红，正文写原因，继续轮询等网络恢复
                setStatusBadge(R.string.weixin_badge_failed,
                        R.color.ai_status_error_bg, R.color.ai_status_error_text);
                tvStatus.setText(R.string.weixin_poll_error_title);
                tvSubStatus.setText(getString(R.string.weixin_poll_error, error));
                pollHandler.postDelayed(() -> pollLoginStatus(), POLL_INTERVAL_MS);
            }
        });
    }

    /**
     * 处理登录状态
     *
     * 副标题只在能补足上下文时出现：扫码提示、确认提示、失败原因。
     * connected / confirmed 不照抄服务端同义的 message，否则 Badge + 正文 +
     * 副标题会三次说同一件事，凭证信息改为落到「已保存的凭证」卡片里。
     */
    private void handleLoginStatus(WeChatLoginResult result) {
        if (result.isConnected()) {
            // 已登录，无需扫码
            isPolling.set(false);
            isConnected = true;
            progressBar.setVisibility(View.GONE);
            btnStartLogin.setText(R.string.weixin_relogin);
            setStatusBadge(R.string.weixin_badge_connected,
                    R.color.ai_status_connected_bg, R.color.ai_status_connected_text);
            tvStatus.setText(R.string.weixin_already_connected);
            tvSubStatus.setText(R.string.weixin_connected_hint);
            // 已有凭证，没有要扫的码
            cardQr.setVisibility(View.GONE);
            setDetail(buildDetail(result));

        } else if (result.isInit()) {
            // 登录流程已启动，继续轮询获取二维码
            setStatusBadge(R.string.weixin_badge_starting,
                    R.color.ai_status_checking_bg, R.color.ai_status_checking_text);
            tvStatus.setText(R.string.weixin_status_init);
            tvSubStatus.setText("");
            showQrPlaceholder(R.string.weixin_qr_placeholder);
            pollHandler.postDelayed(() -> pollLoginStatus(), POLL_INTERVAL_MS);

        } else if (result.isWaiting()) {
            // 二维码已就绪，等待扫码
            setStatusBadge(R.string.weixin_badge_wait,
                    R.color.ai_status_checking_bg, R.color.ai_status_checking_text);
            tvStatus.setText(R.string.weixin_status_wait);
            tvSubStatus.setText(R.string.weixin_scan_hint);
            progressBar.setVisibility(View.GONE);

            // 加载二维码图片
            if (!result.qrcodeUrl.isEmpty() && !result.qrcodeUrl.equals(currentQrUrl)) {
                currentQrUrl = result.qrcodeUrl;
                loadQrCodeImage(result.qrcodeUrl);
            } else if (currentQrUrl.isEmpty()) {
                showQrPlaceholder(R.string.weixin_qr_placeholder);
            }
            pollHandler.postDelayed(() -> pollLoginStatus(), POLL_INTERVAL_MS);

        } else if (result.isScanned()) {
            // 已扫码，等待确认。确认在手机上完成，二维码不用再显示。
            setStatusBadge(R.string.weixin_badge_scanned,
                    R.color.ai_status_checking_bg, R.color.ai_status_checking_text);
            tvStatus.setText(R.string.weixin_status_scanned);
            tvSubStatus.setText(R.string.weixin_confirm_hint);
            progressBar.setVisibility(View.VISIBLE);
            cardQr.setVisibility(View.GONE);
            pollHandler.postDelayed(() -> pollLoginStatus(), POLL_INTERVAL_MS);

        } else if (result.isConfirmed()) {
            // 登录成功
            isPolling.set(false);
            isConnected = true;
            progressBar.setVisibility(View.GONE);
            btnStartLogin.setText(R.string.weixin_relogin);
            setStatusBadge(R.string.weixin_badge_connected,
                    R.color.ai_status_connected_bg, R.color.ai_status_connected_text);
            tvStatus.setText(R.string.weixin_login_success);
            tvSubStatus.setText(R.string.weixin_confirmed_hint);
            cardQr.setVisibility(View.GONE);
            setDetail(buildDetail(result));

            Toast.makeText(this, R.string.weixin_login_success, Toast.LENGTH_LONG).show();

        } else if (result.isExpired()) {
            // 二维码过期，服务器会自动刷新（最多3次），继续轮询
            setStatusBadge(R.string.weixin_badge_refreshing,
                    R.color.ai_status_checking_bg, R.color.ai_status_checking_text);
            tvStatus.setText(R.string.weixin_status_expired);
            tvSubStatus.setText(R.string.weixin_expired_hint);
            progressBar.setVisibility(View.VISIBLE);
            currentQrUrl = ""; // 重置二维码 URL，以便重新加载新的二维码
            // 旧二维码已失效，先撤下图片换成说明，避免扫到已经作废的码
            showQrPlaceholder(R.string.weixin_qr_expired_placeholder);
            pollHandler.postDelayed(() -> pollLoginStatus(), POLL_INTERVAL_MS);

        } else {
            // 未知状态
            setStatusBadge(R.string.weixin_badge_unknown,
                    R.color.ai_status_disconnected_bg, R.color.ai_status_disconnected_text);
            tvStatus.setText(getString(R.string.weixin_status_unknown, result.status));
            tvSubStatus.setText("");
            pollHandler.postDelayed(() -> pollLoginStatus(), POLL_INTERVAL_MS);
        }
    }

    /**
     * 凭证信息：服务端回传的 Account ID / Base URL / User ID
     * 一行一项，空字段不占位；一项都没有时返回空串，由 setDetail 隐藏整张卡片。
     */
    private CharSequence buildDetail(WeChatLoginResult result) {
        StringBuilder detail = new StringBuilder();
        if (!TextUtils.isEmpty(result.accountId)) {
            detail.append(getString(R.string.weixin_detail_account_id, result.accountId));
        }
        if (!TextUtils.isEmpty(result.baseUrl)) {
            appendLine(detail, getString(R.string.weixin_detail_base_url, result.baseUrl));
        }
        if (!TextUtils.isEmpty(result.userId)) {
            appendLine(detail, getString(R.string.weixin_detail_user_id, result.userId));
        }
        return detail;
    }

    private static void appendLine(StringBuilder sb, String line) {
        if (sb.length() > 0) {
            sb.append('\n');
        }
        sb.append(line);
    }

    /**
     * 本地生成二维码图片
     * 使用 ZXing 库将 qrcodeUrl 字符串直接生成为二维码 Bitmap，无需网络下载
     */
    private void loadQrCodeImage(String qrUrl) {
        new Thread(() -> {
            int size = 600;
            Log.d(TAG, "Generating QR code, content length: " + qrUrl.length());
            Bitmap bitmap = QRCodeUtils.generateQRCode(qrUrl, size);
            runOnUiThread(() -> {
                if (bitmap != null) {
                    ivQrCode.setImageBitmap(bitmap);
                    showQrImage();
                    progressBar.setVisibility(View.GONE);
                } else {
                    Log.e(TAG, "Failed to generate QR code bitmap, content length: " + qrUrl.length());
                    showQrPlaceholder(R.string.weixin_qr_load_failed);
                }
            });
        }).start();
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

