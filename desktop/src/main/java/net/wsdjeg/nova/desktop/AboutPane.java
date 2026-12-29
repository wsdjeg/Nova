package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Scanner;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import org.json.JSONArray;
import org.json.JSONObject;

import net.wsdjeg.nova.core.Log;

/**
 * 桌面端关于页（对应 Android 的 AboutActivity）
 *
 * 只显示不可变的构建信息 + 一个「检查更新」按钮：
 * - 版本号取自 {@link NovaVersion#VERSION}（与 app/build.gradle 的 versionName 同步）
 * - 项目主页来自 NovaVersion.REPO_URL
 * - 「检查更新」走 GitHub Releases API（与 Android 端同一个仓库），
 *   失败静默降级成一句说明 —— 关于页不该因为网络问题卡住或报错弹窗
 *
 * 顶部 logo 用 {@link NovaLogo} 现画（与 Android 端 ic_launcher_about 同一套
 * 坐标和配色），尺寸也和 activity_about.xml 里的 ImageView 一样是 64px。
 *
 * 更新检查没有自动执行：它是一次外网请求，只有用户主动点了才发。
 */
final class AboutPane extends VBox {

    private static final String TAG = "AboutPane";
    /** 与 Android 端 activity_about.xml 的 ImageView 同尺寸（64dp） */
    private static final int LOGO_SIZE = 64;

    private final Label updateLabel = new Label();
    private final Button checkButton = new Button(t("检查更新"));

    AboutPane(DesktopApp app) {
        super(12);
        setPadding(new Insets(18));
        setPrefWidth(460);

        // logo 居中（与 Android 关于页一致）
        ImageView logo = new ImageView(NovaLogo.image(LOGO_SIZE));
        logo.setFitWidth(LOGO_SIZE);
        logo.setFitHeight(LOGO_SIZE);
        logo.setPreserveRatio(true);
        HBox logoRow = new HBox(logo);
        logoRow.setAlignment(Pos.CENTER);

        Label title = new Label("Nova");
        title.setStyle("-fx-font-family: serif; -fx-font-size: 30px; -fx-font-weight: bold;");
        HBox titleRow = new HBox(title);
        titleRow.setAlignment(Pos.CENTER);

        Label subtitle = new Label(t("桌面端（JavaFX）"));
        subtitle.setStyle("-fx-text-fill: #666666;");
        HBox subtitleRow = new HBox(subtitle);
        subtitleRow.setAlignment(Pos.CENTER);

        Label version = new Label(t("版本 {0}", NovaVersion.VERSION));
        version.setStyle("-fx-text-fill: #333333;");
        HBox versionRow = new HBox(version);
        versionRow.setAlignment(Pos.CENTER);

        Label repo = new Label(NovaVersion.REPO_URL);
        repo.setStyle("-fx-text-fill: #1565C0; -fx-font-family: monospace;"
                + " -fx-font-size: 11px;");

        Button copyVersion = new Button(t("复制版本信息"));
        copyVersion.setOnAction(e -> {
            ClipboardContent content = new ClipboardContent();
            content.putString("Nova " + NovaVersion.VERSION + " (desktop)");
            Clipboard.getSystemClipboard().setContent(content);
            updateLabel.setText(t("版本信息已复制到剪贴板"));
        });

        updateLabel.setWrapText(true);
        updateLabel.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");

        checkButton.setOnAction(e -> checkForUpdates());

        HBox actions = new HBox(8, checkButton, copyVersion);
        actions.setAlignment(Pos.CENTER_LEFT);

        Label note = new Label(t("Nova 与 Neovim 的 chat.nvim 配合使用；"
                + "所有会话数据保存在服务端，本机只缓存列表与图片。"));
        note.setWrapText(true);
        note.setStyle("-fx-text-fill: #999999; -fx-font-size: 11px;");

        getChildren().addAll(logoRow, titleRow, subtitleRow, versionRow, repo,
                actions, updateLabel, note);
    }

    // ==================== 检查更新 ====================

    private void checkForUpdates() {
        checkButton.setDisable(true);
        updateLabel.setText(t("正在检查更新…"));
        new Thread(() -> {
            String message;
            try {
                message = fetchLatestRelease();
            } catch (Exception e) {
                Log.w(TAG, "update check failed", e);
                message = t("检查更新失败：{0}", e.getMessage());
            }
            final String text = message;
            javafx.application.Platform.runLater(() -> {
                checkButton.setDisable(false);
                updateLabel.setText(text);
            });
        }, "NovaUpdateCheck").start();
    }

    /** 读 GitHub Releases API，取最新一条的名字；与当前版本一致就说明已是最新 */
    private String fetchLatestRelease() throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(NovaVersion.RELEASES_API).openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            int code = conn.getResponseCode();
            if (code != 200) {
                return t("检查更新失败：HTTP {0}", code);
            }
            try (InputStream in = conn.getInputStream();
                 Scanner scanner = new Scanner(in, "UTF-8").useDelimiter("\\A")) {
                if (!scanner.hasNext()) {
                    return t("检查更新失败：响应为空");
                }
                JSONArray releases = new JSONArray(scanner.next());
                if (releases.length() == 0) {
                    return t("该仓库还没有发布任何版本");
                }
                JSONObject latest = releases.getJSONObject(0);
                String tag = latest.optString("tag_name", "");
                String name = latest.optString("name", "");
                String label = !tag.isEmpty() ? tag : name;
                if (label.isEmpty()) {
                    return t("检查更新失败：响应里没有版本号");
                }
                return label.equals(NovaVersion.VERSION)
                        ? t("已是最新版本（{0}）", label)
                        : t("发现新版本：{0}（当前 {1}）", label, NovaVersion.VERSION);
            }
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}

