package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import javafx.geometry.Insets;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import net.wsdjeg.nova.Session;
import net.wsdjeg.nova.core.SettingsStore;

/**
 * 会话列表单元格
 *
 * 三行信息，与 Android 端 SessionAdapter 的行结构对齐：
 * - 第 1 行：标题（置顶会话在标题前加图钉标记）
 * - 第 2 行：provider · model
 * - 第 3 行：最后消息时间 + token 用量
 *
 * provider 走 SettingsStore 的展示名缓存（display_name 只影响渲染，
 * 模块名仍是主键 —— 见 AGENTS.md 的 "Provider Display Name"）。
 */
final class SessionListCell extends ListCell<Session> {

    private final DesktopAccountManager accountManager;
    private final SettingsStore settings;

    SessionListCell(DesktopAccountManager accountManager, SettingsStore settings) {
        this.accountManager = accountManager;
        this.settings = settings;
    }

    @Override
    protected void updateItem(Session session, boolean empty) {
        super.updateItem(session, empty);
        if (empty || session == null) {
            setText(null);
            setGraphic(null);
            return;
        }

        Label title = new Label(session.getTitle());
        title.setStyle("-fx-font-weight: bold;");
        HBox.setHgrow(title, Priority.ALWAYS);

        // 置顶标记：排序已把置顶会话排到最前面，这里再给一个可见的图钉，
        // 否则用户分不清「为什么这一条在最上面」（与 Android 的置顶标记一致）
        HBox titleRow = new HBox(4, title);
        if (session.isPinned()) {
            Label pin = new Label("📌");
            pin.setStyle("-fx-font-size: 11px;");
            titleRow.getChildren().add(0, pin);
        }

        String provider = session.getProvider();
        String accountId = session.getAccountId();
        if (accountId == null || accountId.isEmpty()) {
            accountId = accountManager.getActiveAccount() != null
                    ? accountManager.getActiveAccount().getId()
                    : "";
        }
        String providerLabel = (provider == null || provider.isEmpty())
                ? ""
                : settings.getProviderDisplayName(accountId, provider);

        String model = session.getModel() != null ? session.getModel() : "";
        String meta = providerLabel.isEmpty() ? model : providerLabel + " · " + model;

        Label metaLabel = new Label(meta);
        metaLabel.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");

        StringBuilder tail = new StringBuilder(session.getFormattedTime());
        String usage = session.getFormattedUsage();
        if (usage != null && !usage.isEmpty()) {
            tail.append("  ⚡ ").append(usage);
        }
        if (session.isInProgress()) {
            tail.append("  · ").append(t("生成中"));
        }
        Label tailLabel = new Label(tail.toString());
        tailLabel.setStyle("-fx-text-fill: #999999; -fx-font-size: 11px;");

        VBox box = new VBox(2, titleRow, metaLabel, tailLabel);
        box.setPadding(new Insets(6, 4, 6, 4));
        setText(null);
        setGraphic(box);
    }
}

