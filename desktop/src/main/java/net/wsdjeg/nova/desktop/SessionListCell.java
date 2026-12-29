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

import net.wsdjeg.nova.Account;
import net.wsdjeg.nova.Session;
import net.wsdjeg.nova.core.AccountStore;
import net.wsdjeg.nova.core.SettingsStore;

/**
 * 会话列表单元格
 *
 * 三行信息，与 Android 端 SessionAdapter 的行结构对齐：
 * - 第 1 行：置顶图标 + 账号标签 + 标题（置顶会话在标题前加图钉图标）
 * - 第 2 行：provider · model
 * - 第 3 行：最后消息时间 + token 用量（+ 生成中）
 *
 * 账号标签在第 1 行（与 Android item_session.xml 的 textAccount 一致），
 * 而不是在窗口工具栏里挂一个「账号：PC」的全局文字 —— 列表是跨账号聚合的，
 * 一行一个会话，账号名必须跟着那一行，否则多账号时分不清哪条属于谁。
 * 颜色优先级与 Android 一致：账号自定义颜色 > 全局设置
 * （{@link AccountStore#getAccountColor(Account, SettingsStore)}）。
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

        // 第 1 行依次是：置顶图钉 -> 账号标签 -> 标题（与 Android 的
        // item_session.xml 约束链一致：imagePin -> textAccount -> textSessionTitle）
        HBox titleRow = new HBox(4, title);
        titleRow.setAlignment(Pos.CENTER_LEFT);
        if (session.isPinned()) {
            Node pin = NovaIcons.of(NovaIcons.PIN, 13, PIN_COLOR);
            titleRow.getChildren().add(0, pin);
        }
        Node accountTag = buildAccountTag(session);
        if (accountTag != null) {
            // 插在图钉之后、标题之前
            titleRow.getChildren().add(session.isPinned() ? 1 : 0, accountTag);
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

    /**
     * 账号标签（对应 Android 的 textAccount）
     *
     * 会话找不到账号时返回 null（那一行就不画标签），与 Android
     * 把 textAccount 置 GONE 的行为一致 —— 不要退化成「未配置账号」之类的
     * 占位文字，那会把一行会话标成属于某个它其实不属于的账号。
     */
    private Node buildAccountTag(Session session) {
        String id = session.getAccountId();
        if (id == null || id.isEmpty() || accountManager == null) {
            return null;
        }
        Account account = accountManager.getAccountById(id);
        if (account == null) {
            return null;
        }
        String name = account.getDisplayName();
        if (name == null || name.isEmpty()) {
            return null;
        }
        String color = AccountStore.getAccountColor(account, settings);
        Label tag = new Label(name);
        tag.setStyle("-fx-font-size: 10px; -fx-font-weight: bold;"
                + " -fx-padding: 2 6 2 6;"
                + " -fx-background-radius: 12;"
                + " -fx-background-color: " + color + ";"
                + " -fx-text-fill: " + contrastColor(color) + ";");
        return tag;
    }

    /**
     * 按背景色挑黑 / 白文字（Android SessionAdapter#getContrastColor 的同一算法）
     *
     * 账号色来自调色板，有深有浅；写死白色文字在浅色（黄 / 浅绿）上看不清。
     */
    private static String contrastColor(String hexColor) {
        if (hexColor == null || !hexColor.startsWith("#") || hexColor.length() < 7) {
            return "#FFFFFF";
        }
        try {
            int rgb = Integer.parseInt(hexColor.substring(1, 7), 16);
            int r = (rgb >> 16) & 0xFF;
            int g = (rgb >> 8) & 0xFF;
            int b = rgb & 0xFF;
            double luminance = (0.299 * r + 0.587 * g + 0.114 * b) / 255;
            return luminance > 0.5 ? "#212121" : "#FFFFFF";
        } catch (NumberFormatException e) {
            return "#FFFFFF";
        }
    }
}

