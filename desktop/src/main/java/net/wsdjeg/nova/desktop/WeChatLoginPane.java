package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.WeChatLoginResult;
import net.wsdjeg.nova.core.Log;

/**
 * 桌面端微信扫码登录面板（对应 Android 的 WeChatLoginActivity）
 *
 * 微信凭证保存在**服务端**（POST /weixin/credentials），所以本页始终作用于
 * 「某一个账号」—— 入口在账号编辑页，由账号 ID 打开（见 AGENTS.md 的
 * "WeChat Login Entry (per account)"）。
 *
 * 流程：轮询 GET /weixin/login/status（2 秒一次，最多 240 次 ≈ 8 分钟），
 * 状态字面值与 Android 端一致：
 *
 *   init      流程已启动，等二维码
 *   wait      二维码就绪，等扫码（本地用 ZXing 画出 qrcode_url）
 *   scaned    已扫码，等手机确认 —— 此时**没有可扫的码**，二维码面板隐藏
 *   confirmed 登录成功，服务端已保存凭证
 *   expired   二维码过期，服务端会自动换新码 -> 清掉旧二维码继续轮询
 *   connected 服务端已有凭证，不再走流程（此时隐藏二维码面板，显示凭证信息）
 *
 * 状态徽标只放短词，正文是一句完整的话，副标题只在能补足上下文时出现
 * （下一步怎么做 / 失败原因）—— 三者不重复同一件事。
 *
 * 关闭窗口必须停掉轮询：本类提供 {@link #stop()}，由调用方在窗口关闭时调用。
 */
final class WeChatLoginPane extends VBox {

    private static final String TAG = "WeChatLoginPane";

    private static final long POLL_INTERVAL_MS = 2000L;
    private static final int MAX_POLL_COUNT = 240;
    private static final int QR_SIZE_PX = 220;

    private final ApiClient apiClient;

    private final Label badge = new Label();
    private final Label status = new Label();
    private final Label subStatus = new Label();
    private final Label qrPlaceholder = new Label();
    private final ImageView qrView = new ImageView();
    private final Label progress = new Label(t("轮询中…"));
    private final Button startButton = new Button(t("开始登录"));
    private final Label detail = new Label();
    private final VBox cardQr = new VBox(6);
    private final VBox cardDetail = new VBox(6);

    private Timeline pollTimeline;
    private int pollCount;
    private String currentQrUrl = "";
    /** 服务端已有凭证（connected / confirmed）：按钮变成「重新登录」 */
    private boolean connected;
    private boolean polling;

    /**
     * @param apiClient 该账号的客户端（凭证属于它的服务端）
     * @param accountName 账号名（副标题，标明本次登录作用于哪个账号）
     */
    WeChatLoginPane(ApiClient apiClient, String accountName) {
        super(10);
        this.apiClient = apiClient;
        setPadding(new Insets(14));
        setPrefWidth(420);

        Label title = new Label(accountName != null && !accountName.isEmpty()
                ? t("微信登录 · {0}", accountName)
                : t("微信登录"));
        title.setStyle("-fx-font-weight: bold; -fx-font-size: 14px;");

        // ── 状态卡片 ──
        badge.setStyle("-fx-font-size: 10px; -fx-padding: 1 6 1 6; -fx-background-radius: 3;");
        status.setWrapText(true);
        subStatus.setWrapText(true);
        subStatus.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");
        progress.setStyle("-fx-text-fill: #999999; -fx-font-size: 11px;");

        HBox statusHead = new HBox(8, badge, progress);
        statusHead.setAlignment(Pos.CENTER_LEFT);
        VBox cardStatus = new VBox(6, statusHead, status, subStatus);
        cardStatus.setPadding(new Insets(10));
        cardStatus.setStyle("-fx-background-color: #FAFAFA; -fx-background-radius: 4;"
                + " -fx-border-color: #DDDDDD; -fx-border-radius: 4;");

        // ── 二维码卡片 ──
        qrPlaceholder.setWrapText(true);
        qrPlaceholder.setStyle("-fx-text-fill: #999999; -fx-font-size: 11px;");
        qrView.setFitWidth(QR_SIZE_PX);
        qrView.setPreserveRatio(true);
        qrView.setVisible(false);

        cardQr.getChildren().addAll(qrPlaceholder, qrView);
        cardQr.setAlignment(Pos.CENTER);
        cardQr.setPadding(new Insets(12));
        // 二维码是「黑模块 + 白底」，必须落在白底上，深色主题下才不会失去对比度
        cardQr.setStyle("-fx-background-color: #FFFFFF; -fx-background-radius: 4;"
                + " -fx-border-color: #DDDDDD; -fx-border-radius: 4;");

        // ── 凭证卡片 ──
        detail.setWrapText(true);
        detail.setStyle("-fx-text-fill: #333333; -fx-font-size: 11px;");
        cardDetail.getChildren().addAll(new Label(t("已保存的凭证")), detail);
        cardDetail.setPadding(new Insets(10));
        cardDetail.setStyle("-fx-background-color: #FAFAFA; -fx-background-radius: 4;"
                + " -fx-border-color: #DDDDDD; -fx-border-radius: 4;");
        hide(cardDetail);

        startButton.setOnAction(e -> {
            if (polling) {
                stopPolling(false);
            } else if (connected) {
                // 已登录状态下点「重新登录」：先清除凭证再重新开始
                relogin();
            } else {
                startLoginFlow();
            }
        });

        HBox actions = new HBox(8, startButton);
        actions.setAlignment(Pos.CENTER_LEFT);

        getChildren().addAll(title, cardStatus, cardQr, cardDetail, actions);

        // 打开即开始：第一次 status 调用会自动启动流程（服务端行为）
        startLoginFlow();
    }

    // ==================== 状态渲染 ====================

    private void setBadge(String text, String fg, String bg) {
        badge.setText(text);
        badge.setStyle("-fx-font-size: 10px; -fx-padding: 1 6 1 6; -fx-background-radius: 3;"
                + " -fx-text-fill: " + fg + "; -fx-background-color: " + bg + ";");
    }

    private void setDetail(String text) {
        boolean hasDetail = text != null && !text.isEmpty();
        detail.setText(hasDetail ? text : "");
        cardDetail.setVisible(hasDetail);
        cardDetail.setManaged(hasDetail);
    }

    /** 二维码面板显示图片（拿到 qrcode_url 并画出来之后） */
    private void showQrImage(Image image) {
        cardQr.setVisible(true);
        cardQr.setManaged(true);
        qrPlaceholder.setVisible(false);
        qrPlaceholder.setManaged(false);
        qrView.setImage(image);
        qrView.setVisible(true);
    }

    /**
     * 二维码面板显示占位文字
     *
     * 还没拿到二维码 / 二维码过期刷新中时用它说明原因 —— 面板不留空白，
     * 也不把上一张已经作废的二维码留在屏幕上（那会被扫到）。
     */
    private void showQrPlaceholder(String text) {
        cardQr.setVisible(true);
        cardQr.setManaged(true);
        qrView.setVisible(false);
        qrView.setImage(null);
        qrPlaceholder.setText(text);
        qrPlaceholder.setVisible(true);
        qrPlaceholder.setManaged(true);
    }

    private static void hide(javafx.scene.Node node) {
        node.setVisible(false);
        node.setManaged(false);
    }

    // ==================== 流程 ====================

    /** 启动扫码登录流程（第一次 status 调用会让服务端启动流程） */
    private void startLoginFlow() {
        if (apiClient == null) {
            setBadge(t("未配置"), "#666666", "#EEEEEE");
            status.setText(t("请先保存账号（服务器地址 + API Key）"));
            subStatus.setText("");
            hide(cardQr);
            setDetail("");
            startButton.setDisable(true);
            return;
        }
        stopPolling(false);
        pollCount = 0;
        currentQrUrl = "";
        connected = false;
        polling = true;
        startButton.setText(t("停止轮询"));
        startButton.setDisable(false);
        progress.setText(t("轮询中…"));
        setBadge(t("启动中"), "#666666", "#EEEEEE");
        status.setText(t("正在启动微信登录流程…"));
        subStatus.setText("");
        showQrPlaceholder(t("正在获取二维码…"));
        setDetail("");
        pollLoginStatus();
    }

    /** 停止轮询（keepButtonText=false 时按 connected 恢复按钮文案） */
    private void stopPolling(boolean keepState) {
        polling = false;
        if (pollTimeline != null) {
            pollTimeline.stop();
            pollTimeline = null;
        }
        progress.setText("");
        if (!keepState) {
            startButton.setText(connected ? t("重新登录") : t("开始登录"));
        }
    }

    /** 关闭窗口时调用：停掉轮询，避免窗口关了还在打服务端 */
    void stop() {
        stopPolling(true);
        polling = false;
    }

    /** 重新登录：先 DELETE /weixin/credentials 清掉凭证，再重新开始 */
    private void relogin() {
        if (apiClient == null) {
            return;
        }
        startButton.setDisable(true);
        progress.setText(t("清除凭证中…"));
        setBadge(t("清除中"), "#666666", "#EEEEEE");
        status.setText(t("正在清除已保存的微信凭证…"));
        subStatus.setText("");
        setDetail("");

        apiClient.deleteWeChatCredentials(new ApiClient.WeChatCredentialsCallback() {
            @Override
            public void onSuccess(String message) {
                startButton.setDisable(false);
                startLoginFlow();
            }

            @Override
            public void onError(String error) {
                startButton.setDisable(false);
                progress.setText("");
                setBadge(t("失败"), "#B00020", "#FFEBEE");
                status.setText(t("清除凭证失败"));
                subStatus.setText(error);
                startButton.setText(t("重新登录"));
            }
        });
    }

    private void pollLoginStatus() {
        if (!polling) {
            return;
        }
        if (pollCount >= MAX_POLL_COUNT) {
            polling = false;
            progress.setText("");
            startButton.setText(t("开始登录"));
            setBadge(t("失败"), "#B00020", "#FFEBEE");
            status.setText(t("轮询超时，请重新开始"));
            subStatus.setText("");
            return;
        }
        pollCount++;
        apiClient.getWeChatLoginStatus(new ApiClient.WeChatLoginCallback() {
            @Override
            public void onSuccess(WeChatLoginResult result) {
                if (!polling) {
                    return;
                }
                handleStatus(result);
            }

            @Override
            public void onError(String error) {
                if (!polling) {
                    return;
                }
                Log.e(TAG, "poll error: " + error);
                // 出错不是终态：徽标标红、正文写原因，继续轮询等网络恢复
                setBadge(t("失败"), "#B00020", "#FFEBEE");
                status.setText(t("轮询出错"));
                subStatus.setText(error);
                scheduleNextPoll();
            }
        });
    }

    private void scheduleNextPoll() {
        if (!polling) {
            return;
        }
        if (pollTimeline != null) {
            pollTimeline.stop();
        }
        pollTimeline = new Timeline(new KeyFrame(Duration.millis(POLL_INTERVAL_MS),
                e -> pollLoginStatus()));
        pollTimeline.setCycleCount(1);
        pollTimeline.play();
    }

    /**
     * 处理一次状态
     *
     * 副标题只在能补足上下文时出现（扫码提示 / 确认提示 / 失败原因）；
     * connected / confirmed 不照抄服务端同义的 message，凭证信息落到 detail 卡片。
     */
    private void handleStatus(WeChatLoginResult result) {
        if (result == null) {
            scheduleNextPoll();
            return;
        }
        if (result.isConnected()) {
            polling = false;
            connected = true;
            progress.setText("");
            startButton.setText(t("重新登录"));
            setBadge(t("已连接"), "#2E7D32", "#E8F5E9");
            status.setText(t("该账号已经登录过微信"));
            subStatus.setText(t("凭证已保存在服务端，无需重新扫码"));
            // 已有凭证：没有要扫的码
            hide(cardQr);
            setDetail(buildDetail(result));

        } else if (result.isInit()) {
            setBadge(t("启动中"), "#666666", "#EEEEEE");
            status.setText(t("登录流程已启动，正在获取二维码"));
            subStatus.setText("");
            showQrPlaceholder(t("正在获取二维码…"));
            scheduleNextPoll();

        } else if (result.isWaiting()) {
            setBadge(t("等待扫码"), "#666666", "#EEEEEE");
            status.setText(t("请用手机微信扫描二维码"));
            subStatus.setText(t("扫码后在手机上确认登录"));
            progress.setText("");
            if (!result.qrcodeUrl.isEmpty() && !result.qrcodeUrl.equals(currentQrUrl)) {
                currentQrUrl = result.qrcodeUrl;
                loadQrImage(result.qrcodeUrl);
            } else if (currentQrUrl.isEmpty()) {
                showQrPlaceholder(t("正在获取二维码…"));
            }
            scheduleNextPoll();

        } else if (result.isScanned()) {
            // 已扫码、等确认：确认在手机上完成，二维码不用再显示
            setBadge(t("已扫码"), "#666666", "#EEEEEE");
            status.setText(t("已扫码，请在手机上确认登录"));
            subStatus.setText(t("确认后本页会自动刷新"));
            progress.setText(t("等待确认…"));
            hide(cardQr);
            scheduleNextPoll();

        } else if (result.isConfirmed()) {
            polling = false;
            connected = true;
            progress.setText("");
            startButton.setText(t("重新登录"));
            setBadge(t("已连接"), "#2E7D32", "#E8F5E9");
            status.setText(t("微信登录成功"));
            subStatus.setText(t("凭证已保存到服务端"));
            hide(cardQr);
            setDetail(buildDetail(result));

        } else if (result.isExpired()) {
            // 二维码过期，服务端自动换新码：清掉旧码继续轮询
            setBadge(t("刷新中"), "#666666", "#EEEEEE");
            status.setText(t("二维码已过期，正在换新码"));
            subStatus.setText(t("稍等片刻会看到新的二维码"));
            progress.setText(t("刷新中…"));
            currentQrUrl = "";
            showQrPlaceholder(t("二维码已过期，正在换新码…"));
            scheduleNextPoll();

        } else {
            setBadge(t("未知"), "#666666", "#EEEEEE");
            status.setText(t("未识别的状态：{0}", result.status));
            subStatus.setText("");
            scheduleNextPoll();
        }
    }

    /** 凭证信息：服务端回传的 Account ID / Base URL / User ID，空字段不占位 */
    private static String buildDetail(WeChatLoginResult result) {
        StringBuilder sb = new StringBuilder();
        if (!result.accountId.isEmpty()) {
            sb.append("Account ID: ").append(result.accountId);
        }
        if (!result.baseUrl.isEmpty()) {
            appendLine(sb, "Base URL: " + result.baseUrl);
        }
        if (!result.userId.isEmpty()) {
            appendLine(sb, "User ID: " + result.userId);
        }
        return sb.toString();
    }

    private static void appendLine(StringBuilder sb, String line) {
        if (sb.length() > 0) {
            sb.append('\n');
        }
        sb.append(line);
    }

    /**
     * 本地生成二维码图片（ZXing，无需下载图片）
     *
     * 生成在后台线程做（长 URL 编码要几毫秒到几十毫秒），回到 FX 线程再设图。
     */
    private void loadQrImage(String qrUrl) {
        new Thread(() -> {
            Image image = DesktopQrCode.generate(qrUrl, QR_SIZE_PX * 2);
            javafx.application.Platform.runLater(() -> {
                if (image != null) {
                    showQrImage(image);
                } else {
                    Log.e(TAG, "QR generation failed, length=" + qrUrl.length());
                    showQrPlaceholder(t("二维码生成失败，稍后会自动重试"));
                }
            });
        }, "NovaQrCode").start();
    }
}

