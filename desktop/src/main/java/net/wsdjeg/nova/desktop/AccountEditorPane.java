package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import net.wsdjeg.nova.Account;
import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.ServerAddress;
import net.wsdjeg.nova.core.AccountTagColors;

/**
 * 账号编辑表单（桌面端）
 *
 * 字段与 Android 端 AccountEditActivity 对应：名称 / 服务器 / 端口 / API Key / 标签颜色。
 * 颜色索引沿用存储语义：-1 = 跟随全局设置，0..COLORS.length-1 = 固定颜色。
 *
 * 服务器地址的解析与 Android 端共用 {@link ServerAddress}（同一份代码，不各写一遍）：
 * 地址里的 scheme 被识别并保留，端口留空时按协议取默认（https -> 443 / http -> 80），
 * 裸主机才落回 8080；host 里只留裸域名 / IP。
 *
 * 测试连接直接调 {@code ApiClient.testConnection}，并用与保存完全一致的 URL ——
 * 否则会出现「测试通过、保存后连不上」（旧实现正是这样，测试那一步自己剥掉了 scheme）。
 *
 * 另外带两个「每账号」的登录入口（见 AGENTS.md 的 "WeChat Login Entry" /
 * "Lark User Authorization Entry"）：微信扫码登录与飞书用户授权。两者的凭证都
 * 保存在**服务端**、跟账号走，所以入口在账号编辑页而不是全局设置页 ——
 * 且只在**编辑已有账号**时可见：新建账号还没有 account_id，也还没保存服务器地址，
 * 没有可登录的目标。
 */
final class AccountEditorPane extends VBox {

    private final TextField nameField = new TextField();
    private final TextField hostField = new TextField();
    private final TextField portField = new TextField();
    private final TextField apiKeyField = new TextField();

    private final ToggleGroup colorGroup = new ToggleGroup();
    private final Label statusLabel = new Label();
    private final Button testButton = new Button(t("测试连接"));

    /** 每账号的集成登录入口（只在编辑模式可见） */
    private final VBox weixinSection = new VBox(6);
    private final VBox larkSection = new VBox(6);
    private final Button weixinButton = new Button(t("微信扫码登录…"));
    private final Button larkButton = new Button(t("飞书用户授权…"));

    /** 当前正在编辑的账号（null = 新建模式） */
    private Account editingAccount;

    AccountEditorPane() {
        super(10);
        setPadding(new Insets(12));
        setPrefWidth(360);

        nameField.setPromptText(t("例如：家里的服务器"));
        // 地址里带 scheme 现在是合法写法（解析后落到 scheme 字段），提示里直接给出来
        hostField.setPromptText(t("例如：192.168.1.10、chat.example.com 或 https://chat.example.com"));
        // 端口留空 = 用协议默认端口（https 443 / http 80），裸域名才是 8080
        portField.setPromptText(t("留空按协议默认"));
        apiKeyField.setPromptText(t("服务器的 API Key"));

        GridPane grid = new GridPane();
        grid.setHgap(8);
        grid.setVgap(8);
        grid.add(new Label(t("名称")), 0, 0);
        grid.add(nameField, 1, 0);
        grid.add(new Label(t("服务器")), 0, 1);
        grid.add(hostField, 1, 1);
        grid.add(new Label(t("端口")), 0, 2);
        grid.add(portField, 1, 2);
        grid.add(new Label("API Key"), 0, 3);
        grid.add(apiKeyField, 1, 3);
        grid.add(new Label(t("标签颜色")), 0, 4);
        grid.add(buildColorRow(), 1, 4);

        testButton.setOnAction(e -> testConnection());

        HBox actions = new HBox(8, testButton);
        actions.setPadding(new Insets(4, 0, 0, 0));

        statusLabel.setWrapText(true);
        statusLabel.setStyle("-fx-text-fill: #666666;");

        buildIntegrationSections();

        getChildren().addAll(grid, actions, statusLabel, weixinSection, larkSection);
    }

    /**
     * 微信 / 飞书入口：两张独立的小节，各自一个按钮
     *
     * 新建模式下整节隐藏（见类注释），由 {@link #load} 控制可见性。
     */
    private void buildIntegrationSections() {
        Label weixinTitle = new Label(t("微信登录"));
        weixinTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 11px;");
        Label weixinHint = new Label(t("凭证保存在服务端，按账号分别登录"));
        weixinHint.setStyle("-fx-text-fill: #999999; -fx-font-size: 10px;");
        weixinButton.setOnAction(e -> openWeChatLogin());
        weixinSection.getChildren().addAll(weixinTitle, weixinHint, weixinButton);
        weixinSection.setPadding(new Insets(8));
        weixinSection.setStyle("-fx-background-color: #FAFAFA; -fx-background-radius: 4;"
                + "-fx-border-color: #DDDDDD; -fx-border-radius: 4;");
        hide(weixinSection);

        Label larkTitle = new Label(t("飞书用户授权"));
        larkTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 11px;");
        Label larkHint = new Label(t("同意授权在飞书站点完成：打开链接 -> 交回授权码"));
        larkHint.setStyle("-fx-text-fill: #999999; -fx-font-size: 10px;");
        larkButton.setOnAction(e -> openLarkLogin());
        larkSection.getChildren().addAll(larkTitle, larkHint, larkButton);
        larkSection.setPadding(new Insets(8));
        larkSection.setStyle("-fx-background-color: #FAFAFA; -fx-background-radius: 4;"
                + "-fx-border-color: #DDDDDD; -fx-border-radius: 4;");
        hide(larkSection);
    }

    /** 颜色选择：第一个按钮是「跟随全局」（index -1），其余对应调色板下标 */
    private HBox buildColorRow() {
        HBox row = new HBox(6);
        addColorButton(row, t("跟随全局"), -1);
        for (int i = 0; i < AccountTagColors.COLORS.length; i++) {
            addColorButton(row, "", i);
        }
        return row;
    }

    private void addColorButton(HBox row, String text, int colorIndex) {
        ToggleButton button = new ToggleButton(text);
        button.setUserData(colorIndex);
        button.setToggleGroup(colorGroup);
        if (colorIndex >= 0) {
            button.setStyle("-fx-background-color: " + AccountTagColors.COLORS[colorIndex] + ";");
            button.setPrefWidth(28);
        }
        row.getChildren().add(button);
    }

    /** 把一个账号的数据填进表单（新建时传 null 表示清空） */
    void load(Account account) {
        this.editingAccount = account;
        if (account == null) {
            nameField.clear();
            hostField.clear();
            // 端口留空才是「没填」：填 8080 会把 https 的默认端口（443）挡住
            portField.clear();
            apiKeyField.clear();
            selectColor(-1);
            statusLabel.setText("");
            // 新建账号没有 account_id，也还没保存服务器地址：没有可登录的目标
            hide(weixinSection);
            hide(larkSection);
            return;
        }
        nameField.setText(account.getName() != null ? account.getName() : "");
        // 显式协议与端口反推出的协议不同（例如 https 跑在 8443）时才把 scheme
        // 显示回来，否则保持裸域名 —— 与 Android 的 AccountEditActivity 一致
        hostField.setText(ServerAddress.displayHost(
                account.getHost(), account.getScheme(), account.getPort()));
        portField.setText(String.valueOf(account.getPort()));
        apiKeyField.setText(account.getApiKey() != null ? account.getApiKey() : "");
        selectColor(account.getColorIndex());
        statusLabel.setText("");
        show(weixinSection);
        show(larkSection);
    }

    // ==================== 集成登录入口 ====================

    /**
     * 打开微信扫码登录窗口（针对当前正在编辑的账号）
     *
     * 用表单里的服务器地址 + API Key 现组一个 ApiClient —— 凭证存在那个服务端上，
     * 所以必须打到用户正在编辑的这台服务器，而不是当前活跃账号。
     */
    private void openWeChatLogin() {
        ApiClient client = clientForEditingAccount();
        if (client == null) {
            return;
        }
        WeChatLoginPane pane = new WeChatLoginPane(client, accountName());
        Stage stage = new Stage();
        stage.setTitle(t("微信登录"));
        NovaLogo.applyTo(stage);
        stage.initModality(Modality.WINDOW_MODAL);
        stage.initOwner(ownerWindow());
        stage.setScene(new Scene(pane, 420, 560));
        stage.setOnCloseRequest(e -> pane.stop());
        // 关闭时（无论走哪个关闭路径）都要停掉轮询
        stage.setOnHidden(e -> pane.stop());
        stage.show();
    }

    /** 打开飞书用户授权窗口（针对当前正在编辑的账号） */
    private void openLarkLogin() {
        ApiClient client = clientForEditingAccount();
        if (client == null) {
            return;
        }
        LarkLoginPane pane = new LarkLoginPane(client, accountName());
        Stage stage = new Stage();
        stage.setTitle(t("飞书用户授权"));
        NovaLogo.applyTo(stage);
        stage.initModality(Modality.WINDOW_MODAL);
        stage.initOwner(ownerWindow());
        stage.setScene(new Scene(pane, 480, 620));
        stage.setOnCloseRequest(e -> pane.stop());
        stage.setOnHidden(e -> pane.stop());
        stage.show();
    }

    /**
     * 按表单当前内容构造 ApiClient（与「测试连接」同一条校验路径）
     *
     * 表单不合法时把原因写到 statusLabel 并返回 null —— 绝不拿空的地址去请求。
     */
    private ApiClient clientForEditingAccount() {
        String host = hostField.getText() != null ? hostField.getText().trim() : "";
        if (host.isEmpty()) {
            statusLabel.setText(t("请填写服务器地址"));
            return null;
        }
        Account probe = new Account();
        String error = applyTo(probe);
        if (error != null) {
            statusLabel.setText(error);
            return null;
        }
        return new ApiClient(probe.getUrl(), probe.getApiKey());
    }

    private String accountName() {
        String name = nameField.getText() != null ? nameField.getText().trim() : "";
        return name;
    }

    private Window ownerWindow() {
        return getScene() != null ? getScene().getWindow() : null;
    }

    private static void show(javafx.scene.Node node) {
        node.setVisible(true);
        node.setManaged(true);
    }

    private static void hide(javafx.scene.Node node) {
        node.setVisible(false);
        node.setManaged(false);
    }

    private void selectColor(int colorIndex) {
        for (javafx.scene.control.Toggle toggle : colorGroup.getToggles()) {
            Object value = toggle.getUserData();
            if (value instanceof Integer && (Integer) value == colorIndex) {
                colorGroup.selectToggle(toggle);
                return;
            }
        }
        // 存储里出现了调色板范围外的值（旧数据）：回退到「跟随全局」
        if (!colorGroup.getToggles().isEmpty()) {
            colorGroup.selectToggle(colorGroup.getToggles().get(0));
        }
    }

    private int selectedColor() {
        javafx.scene.control.Toggle toggle = colorGroup.getSelectedToggle();
        if (toggle == null || !(toggle.getUserData() instanceof Integer)) {
            return -1;
        }
        return (Integer) toggle.getUserData();
    }

    /** 表单当前选中的颜色索引（-1 = 跟随全局） */
    int colorIndex() {
        return selectedColor();
    }

    /**
     * 把表单写回账号
     *
     * 地址解析走 {@link ServerAddress#parse}，与 Android 端同一条规则：
     * host 只留裸域名 / IP（scheme 与 :port 被剥出来），scheme 记进 scheme 字段，
     * 端口留空时按 scheme 取默认。
     *
     * @return 校验失败时返回错误文案，成功返回 null
     */
    String applyTo(Account account) {
        String name = nameField.getText() != null ? nameField.getText().trim() : "";
        if (name.isEmpty()) {
            return t("请填写账号名称");
        }
        String host = hostField.getText() != null ? hostField.getText().trim() : "";
        if (host.isEmpty()) {
            return t("请填写服务器地址");
        }
        String portText = portField.getText() != null ? portField.getText().trim() : "";
        ServerAddress address;
        try {
            address = ServerAddress.parse(host, portText);
        } catch (IllegalArgumentException e) {
            return t("端口必须是数字");
        }
        account.setName(name);
        account.setHost(address.getHost());
        account.setPort(address.getPort());
        account.setScheme(address.getScheme());
        account.setApiKey(apiKeyField.getText() != null ? apiKeyField.getText().trim() : "");
        account.setColorIndex(selectedColor());
        return null;
    }

    /** 用当前表单内容探测服务器连接（不影响任何已保存账号） */
    void testConnection() {
        String host = hostField.getText() != null ? hostField.getText().trim() : "";
        if (host.isEmpty()) {
            statusLabel.setText(t("请填写服务器地址"));
            return;
        }
        Account probe = new Account();
        String error = applyTo(probe);
        if (error != null) {
            statusLabel.setText(error);
            return;
        }

        testButton.setDisable(true);
        statusLabel.setText(t("正在连接 {0} …", probe.getUrl()));
        ApiClient.testConnection(probe.getUrl(), probe.getApiKey(), new ApiClient.ApiCallback() {
            @Override
            public void onSuccess(String response) {
                testButton.setDisable(false);
                statusLabel.setText(t("连接成功"));
            }

            @Override
            public void onError(String message) {
                testButton.setDisable(false);
                statusLabel.setText(t("连接失败：{0}", message));
            }
        });
    }
}

