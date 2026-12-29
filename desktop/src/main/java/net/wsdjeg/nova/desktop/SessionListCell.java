package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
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
 * - 第 1 行：标题（置顶会话在标题前加图钉图标）
 * - 第 2 行：provider · model
 * - 第 3 行：最后消息时间 + token 用量（+ 生成中）
 *
 * 图钉与闪电都是 SVG（{@link NovaIcons}）而不是 emoji 字符：JavaFX 没有
 * 彩色 emoji 字体，`📌` / `⚡` 在多数平台上缺字或掉成黑白字形。
 *
 * provider 走 SettingsStore 的展示名缓存（display_name 只影响渲染，
 * 模块名仍是主键 —— 见 AGENTS.md 的 "Provider Display Name"）。
 */
final class SessionListCell extends ListCell<Session> {

    /** 置顶图钉色（Android ic_pin.xml 的 fillColor） */
    private static final String PIN_COLOR = "#F44336";
    /** 第 3 行（时间 / 用量）的文字色（Android text_hint） */
    private static final String TAIL_COLOR = "#999999";
    private static final String SECONDARY_COLOR = "#666666";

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
        titleRow.setAlignment(Pos.CENTER_LEFT);
        if (session.isPinned()) {
            Node pin = NovaIcons.of(NovaIcons.PIN, 13, PIN_COLOR);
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
        metaLabel.setStyle("-fx-text-fill: " + SECONDARY_COLOR + "; -fx-font-size: 11px;");

        // 第 3 行：时间 + 闪电（token 用量）+ 生成中
        Label timeLabel = new Label(session.getFormattedTime());
        timeLabel.setStyle("-fx-text-fill: " + TAIL_COLOR + "; -fx-font-size: 11px;");
        HBox tailRow = new HBox(3, timeLabel);
        tailRow.setAlignment(Pos.CENTER_LEFT);

        String usage = session.getFormattedUsage();
        if (usage != null && !usage.isEmpty()) {
            Node bolt = NovaIcons.of(NovaIcons.BOLT, 10, NovaIcons.CACHE_BOLT_COLOR);
            HBox.setMargin(bolt, new Insets(0, 0, 0, 4));
            Label usageLabel = new Label(usage);
            usageLabel.setStyle("-fx-text-fill: " + TAIL_COLOR + "; -fx-font-size: 11px;");
            tailRow.getChildren().addAll(bolt, usageLabel);
        }
        if (session.isInProgress()) {
            Label generating = new Label("· " + t("生成中"));
            generating.setStyle("-fx-text-fill: " + TAIL_COLOR + "; -fx-font-size: 11px;");
            HBox.setMargin(generating, new Insets(0, 0, 0, 4));
            tailRow.getChildren().add(generating);
        }

        VBox box = new VBox(2, titleRow, metaLabel, tailRow);
        box.setPadding(new Insets(6, 4, 6, 4));
        setText(null);
        setGraphic(box);
    }
}

