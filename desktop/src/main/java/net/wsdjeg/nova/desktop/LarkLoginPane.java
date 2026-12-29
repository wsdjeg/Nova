package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.LarkLoginResult;
import net.wsdjeg.nova.core.Log;

/**
 * 桌面端飞书（Lark）用户授权面板（对应 Android 的 LarkLoginActivity）
 *
 * 与微信扫码登录的差别：飞书的同意动作发生在飞书站点上，服务端不返回二维码，
 * 而是返回一个 authorize_url。流程因此是「打开链接 → 同意 → 提交 code」：
 *
 *   1. GET  /lark/login/status   首次调用启动流程并返回 authorize_url
 *   2. 用户打开链接同意后，把重定向地址里的 code（或整条 URL）粘贴回来
 *   3. POST /lark/login/code     提交 code，服务端在后台换取 token（202）
 *   4. 继续轮询 GET /lark/login/status 直到 confirmed / failed
 *
 * 状态：wait → exchanging → confirmed，另有 failed（可重试）、connected
 * （服务端已存有 token，流程不会启动）、config_error（服务端缺 app_id）。
 *
 * 关键规则（见 AGENTS.md 的 "Lark User Authorization Entry"）：
 * - authorize_url 只有 5 分钟有效期（is_fresh）。is_fresh=false 时必须丢掉
 *   缓存并显示「链接已过期」，绝不提供一个过期链接给人打开；
 *   下一次 status 轮询会换发新的。
 * - POST /lark/login/code 的 202 只代表「已接受」：token 还在后台换，
 *   所以成功回调里要继续轮询（ensurePolling），不能直接宣布成功。
 * - code 输入框接受裸 code 或整条重定向 URL —— 服务端会自己抽 code= 参数，
 *   客户端不要尝试解析。
 * - DELETE /lark/credentials 只清用户授权；bot 的 tenant_access_token 由
 *   config 里的 app_id / app_secret 生成，不受影响 —— 所以文案是「清除授权」，
 *   不是「退出登录 bot」。
 */
final class LarkLoginPane extends VBox {

    private static final String TAG = "LarkLoginPane";

    private static final long POLL_INTERVAL_MS = 2000L;
    private static final int MAX_POLL_COUNT = 240;

    private final ApiClient apiClient;

    private final Label badge = new Label();
    private final Label status = new Label();
    private final Label subStatus = new Label();
    private final Label progress = new Label(t("轮询中…"));
    private final Label authorizeUrlLabel = new Label();
    private final TextField codeField = new TextField();
    private final Button openButton = new Button(t("打开授权链接"));
    private final Button copyButton = new Button(t("复制链接"));
    private final Button submitButton = new Button(t("提交授权码"));
    private final Button startButton = new Button(t("开始授权"));
    private final Label detail = new Label();
    private final VBox cardSteps = new VBox(6);
    private final VBox cardDetail = new VBox(6);

    private Timeline pollTimeline;
    private int pollCount;
    private String currentAuthorizeUrl = "";
    private boolean connected;
    private boolean polling;

    LarkLoginPane(ApiClient apiClient, String accountName) {
        super(10);
        this.apiClient = apiClient;
        setPadding(new Insets(14));
        setPrefWidth(460);

        Label title = new Label(accountName != null && !accountName.isEmpty()
                ? t("飞书用户授权 · {0}", accountName)
                : t("飞书用户授权"));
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

        // ── 授权步骤卡片 ──
        authorizeUrlLabel.setWrapText(true);
        authorizeUrlLabel.setStyle("-fx-font-family: monospace; -fx-font-size: 10px;"
                + " -fx-text-fill: #1565C0;");
        authorizeUrlLabel.setText(t("（尚未获取到授权链接）"));

        openButton.setOnAction(e -> openAuthorizeUrl());
        copyButton.setOnAction(e -> copyAuthorizeUrl());
        submitButton.setOnAction(e -> submitCode());

        codeField.setPromptText(t("粘贴重定向 URL 里的 code（或整条 URL）"));
        submitButton.disableProperty().bind(codeField.textProperty().isEmpty());

        HBox urlButtons = new HBox(8, openButton, copyButton);
        urlButtons.setAlignment(Pos.CENTER_LEFT);
        HBox codeRow = new HBox(8, codeField, submitButton);
        codeRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(codeField, javafx.scene.layout.Priority.ALWAYS);

        cardSteps.getChildren().addAll(
                new Label(t("授权链接")),
                authorizeUrlLabel,
                urlButtons,
                new Label(t("授权码")),
                codeRow,
                hint(t("在飞书里同意授权后，浏览器会跳到回调地址；"
                        + "把地址里的 code 参数（或整条地址）粘回来。")));
        cardSteps.setPadding(new Insets(10));
        cardSteps.setStyle("-fx-background-color: #FAFAFA; -fx-background-radius: 4;"
                + " -fx-border-color: #DDDDDD; -fx-border-radius: 4;");

        // ── 详细信息卡片 ──
        detail.setWrapText(true);
        detail.setStyle("-fx-text-fill: #333333; -fx-font-size: 11px;");
        cardDetail.getChildren().add(detail);
        cardDetail.setPadding(new Insets(10));
        cardDetail.setStyle("-fx-background-color: #FAFAFA; -fx-background-radius: 4;"
                + " -fx-border-color: #DDDDDD; -fx-border-radius: 4;");
        hide(cardDetail);

        startButton.setOnAction(e -> {
            if (polling) {
                stopPolling();
            } else if (connected) {
                // 已授权状态下点「重新授权」：先清除授权再重新开始
                relogin();
            } else {
                startLoginFlow();
            }
        });

        getChildren().addAll(title, cardStatus, cardSteps, cardDetail,
                new HBox(8, startButton));

        startLoginFlow();
    }

    private static Label hint(String text) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setStyle("-fx-text-fill: #999999; -fx-font-size: 10px;");
        return label;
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

    private static void hide(javafx.scene.Node node) {
        node.setVisible(false);
        node.setManaged(false);
    }

    // ==================== 流程 ====================

    /** 启动授权流程（第一次 status 调用会让服务端启动流程并返回 authorize_url） */
    private void startLoginFlow() {
        if (apiClient == null) {
            setBadge(t("未配置"), "#666666", "#EEEEEE");
            status.setText(t("请先保存账号（服务器地址 + API Key）"));
            subStatus.setText("");
            hide(cardSteps);
            setDetail("");
            startButton.setDisable(true);
            return;
        }
        stopPolling();
        pollCount = 0;
        currentAuthorizeUrl = "";
        connected = false;
        polling = true;
        startButton.setText(t("停止轮询"));
        startButton.setDisable(false);
        progress.setText(t("轮询中…"));
        cardSteps.setVisible(true);
        cardSteps.setManaged(true);
        authorizeUrlLabel.setText(t("（正在获取授权链接）"));
        setBadge(t("启动中"), "#666666", "#EEEEEE");
        status.setText(t("正在启动飞书授权流程…"));
        subStatus.setText("");
        setDetail("");
        pollLoginStatus();
    }

    private void stopPolling() {
        polling = false;
        if (pollTimeline != null) {
            pollTimeline.stop();
            pollTimeline = null;
        }
        progress.setText("");
        if (apiClient != null) {
            startButton.setText(connected ? t("重新授权") : t("开始授权"));
        }
    }

    /** 关闭窗口时调用：停掉轮询 */
    void stop() {
        polling = false;
        if (pollTimeline != null) {
            pollTimeline.stop();
            pollTimeline = null;
        }
    }

    /**
     * 恢复轮询（提交 code 之后调用）
     *
     * 服务端 202 只代表「授权码已接受」，token 还在后台换 —— 结果只能从
     * 下一次 status 轮询读到。在此之前绝不宣布成功。
     */
    private void ensurePolling() {
        if (polling) {
            return;
        }
        polling = true;
        pollCount = 0;
        startButton.setText(t("停止轮询"));
        progress.setText(t("轮询中…"));
        cardSteps.setVisible(true);
        cardSteps.setManaged(true);
        scheduleNextPoll();
    }

    /** 重新授权：先 DELETE /lark/credentials 清掉用户授权，再重新开始 */
    private void relogin() {
        if (apiClient == null) {
            return;
        }
        startButton.setDisable(true);
        progress.setText(t("清除授权中…"));
        setBadge(t("清除中"), "#666666", "#EEEEEE");
        status.setText(t("正在清除已保存的飞书用户授权…"));
        subStatus.setText("");
        setDetail("");

        apiClient.deleteLarkCredentials(new ApiClient.LarkCredentialsCallback() {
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
                status.setText(t("清除授权失败"));
                subStatus.setText(error);
                startButton.setText(t("重新授权"));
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
            startButton.setText(t("开始授权"));
            setBadge(t("失败"), "#B00020", "#FFEBEE");
            status.setText(t("轮询超时"));
            subStatus.setText(t("授权链接可能已经过期，请重新开始"));
            return;
        }
        pollCount++;
        apiClient.getLarkLoginStatus(new ApiClient.LarkLoginCallback() {
            @Override
            public void onSuccess(LarkLoginResult result) {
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
                setBadge(t("失败"), "#B00020", "#FFEBEE");
                status.setText(t("轮询出错：{0}", error));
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
     * 处理一次授权状态
     *
     * connected 与 confirmed 是两件不同的事：前者说明这次没走流程、用的是
     * 之前保存的授权；后者说明本次流程刚刚完成。
     */
    private void handleStatus(LarkLoginResult result) {
        if (result == null) {
            scheduleNextPoll();
            return;
        }
        if (result.isConnected()) {
            polling = false;
            connected = true;
            progress.setText("");
            startButton.setText(t("重新授权"));
            submitButton.setDisable(true);
            setBadge(t("已授权"), "#2E7D32", "#E8F5E9");
            status.setText(t("该账号已完成过飞书用户授权"));
            subStatus.setText(t("服务端已保存 token，无需重新走授权流程"));
            // 已有授权：没有要做的步骤
            hide(cardSteps);
            setDetail(buildConnectedDetail(result));

        } else if (result.isWaiting()) {
            setBadge(t("等待授权"), "#666666", "#EEEEEE");
            status.setText(t("请在浏览器里打开授权链接并同意授权"));
            subStatus.setText(t("授权链接 5 分钟内有效；过期后会自动换发新的"));
            progress.setText("");
            cardSteps.setVisible(true);
            cardSteps.setManaged(true);
            submitButton.setDisable(false);

            // authorize_url 只有 5 分钟有效期：is_fresh=false 时必须丢掉缓存，
            // 绝不提供一个已经过期的链接让人打开（下一次轮询会换发新的）
            if (!result.authorizeUrl.isEmpty() && result.isFresh) {
                currentAuthorizeUrl = result.authorizeUrl;
                authorizeUrlLabel.setText(result.authorizeUrl);
            } else if (!result.isFresh) {
                currentAuthorizeUrl = "";
                authorizeUrlLabel.setText(t("（授权链接已过期，正在等待换发新的链接…）"));
            }
            updateDetail(result);
            scheduleNextPoll();

        } else if (result.isExchanging()) {
            setBadge(t("换取中"), "#666666", "#EEEEEE");
            status.setText(t("已提交授权码，服务端正在换取 token…"));
            subStatus.setText(t("稍等片刻，本页会自动更新结果"));
            progress.setText(t("换取中…"));
            updateDetail(result);
            scheduleNextPoll();

        } else if (result.isConfirmed()) {
            polling = false;
            connected = true;
            progress.setText("");
            startButton.setText(t("重新授权"));
            submitButton.setDisable(true);
            setBadge(t("已授权"), "#2E7D32", "#E8F5E9");
            status.setText(t("飞书用户授权成功"));
            subStatus.setText(t("token 已保存到服务端"));
            hide(cardSteps);
            setDetail(buildConnectedDetail(result));

        } else if (result.isFailed()) {
            // failed 可重试，但这里停下让用户主动重试 ——
            // 继续轮询会静默开一条新的授权流程
            polling = false;
            progress.setText("");
            startButton.setText(t("开始授权"));
            submitButton.setDisable(false);
            setBadge(t("失败"), "#B00020", "#FFEBEE");
            status.setText(t("授权失败"));
            subStatus.setText(result.error != null ? result.error : result.message);
            setDetail("");

        } else if (result.isConfigError()) {
            polling = false;
            progress.setText("");
            startButton.setText(t("开始授权"));
            submitButton.setDisable(true);
            setBadge(t("配置错误"), "#B00020", "#FFEBEE");
            status.setText(t("服务端缺少飞书应用配置（app_id / app_secret）"));
            subStatus.setText(result.error != null ? result.error : "");
            setDetail("");

        } else {
            setBadge(t("未知"), "#666666", "#EEEEEE");
            status.setText(t("未识别的状态：{0}", result.status));
            subStatus.setText("");
            scheduleNextPoll();
        }
    }

    /** 已授权后的详细信息：有效期 / scope / 回调地址 */
    private static String buildConnectedDetail(LarkLoginResult result) {
        StringBuilder sb = new StringBuilder();
        if (result.expiresIn > 0) {
            sb.append(t("access_token 剩余 {0} 秒", result.expiresIn));
        }
        if (result.scope != null && !result.scope.isEmpty()) {
            appendLine(sb, "scope: " + result.scope);
        }
        if (result.path != null && !result.path.isEmpty()) {
            appendLine(sb, t("服务端文件: {0}", result.path));
        }
        return sb.toString();
    }

    /** 流程中的详细信息：scope 与回调地址（回调地址决定飞书后台要登记哪个 redirect URI） */
    private void updateDetail(LarkLoginResult result) {
        StringBuilder sb = new StringBuilder();
        if (result.scope != null && !result.scope.isEmpty()) {
            sb.append("scope: ").append(result.scope);
        }
        if (result.redirectUri != null && !result.redirectUri.isEmpty()) {
            appendLine(sb, t("回调地址: {0}", result.redirectUri));
            appendLine(sb, t("该地址必须在飞书后台「安全设置 → 重定向 URL」里登记，"
                    + "否则授权页会报 20029"));
        }
        setDetail(sb.toString());
    }

    private static void appendLine(StringBuilder sb, String line) {
        if (sb.length() > 0) {
            sb.append('\n');
        }
        sb.append(line);
    }

    /**
     * 提交授权码
     *
     * 输入框接受裸 code 或整条重定向 URL —— 服务端会自己抽 code=，
     * 客户端不做解析（免得破坏形如 xxxx?code=abc&state=... 的输入）。
     */
    private void submitCode() {
        if (apiClient == null) {
            return;
        }
        String code = codeField.getText() != null ? codeField.getText().trim() : "";
        if (code.isEmpty()) {
            subStatus.setText(t("请先粘贴授权码或重定向 URL"));
            return;
        }
        submitButton.setDisable(true);
        codeField.setDisable(true);
        setBadge(t("换取中"), "#666666", "#EEEEEE");
        status.setText(t("正在提交授权码…"));
        subStatus.setText("");
        progress.setText(t("提交中…"));

        apiClient.submitLarkCode(code, null, new ApiClient.LarkCodeCallback() {
            @Override
            public void onSuccess(String message) {
                submitButton.setDisable(false);
                codeField.setDisable(false);
                codeField.clear();
                status.setText(t("已提交授权码，服务端正在换取 token…"));
                subStatus.setText(t("稍等片刻，本页会自动更新结果"));
                // 202 只代表「已接受」：恢复轮询读取最终结果
                ensurePolling();
            }

            @Override
            public void onError(String error) {
                submitButton.setDisable(false);
                codeField.setDisable(false);
                progress.setText("");
                setBadge(t("失败"), "#B00020", "#FFEBEE");
                status.setText(t("提交授权码失败"));
                // 400 会带上服务端的原因（缺 app_secret / curl 不可用），原样显示
                subStatus.setText(error);
            }
        });
    }

    private void openAuthorizeUrl() {
        if (currentAuthorizeUrl == null || currentAuthorizeUrl.isEmpty()) {
            subStatus.setText(t("当前没有可用的授权链接（可能已过期，等待换发新的）"));
            return;
        }
        try {
            java.awt.Desktop.getDesktop().browse(java.net.URI.create(currentAuthorizeUrl));
        } catch (Exception e) {
            Log.e(TAG, "failed to open authorize url", e);
            subStatus.setText(t("打开浏览器失败：{0}", e.getMessage()));
        }
    }

    private void copyAuthorizeUrl() {
        if (currentAuthorizeUrl == null || currentAuthorizeUrl.isEmpty()) {
            subStatus.setText(t("当前没有可复制的授权链接"));
            return;
        }
        ClipboardContent content = new ClipboardContent();
        content.putString(currentAuthorizeUrl);
        Clipboard.getSystemClipboard().setContent(content);
        subStatus.setText(t("授权链接已复制到剪贴板"));
    }
}

