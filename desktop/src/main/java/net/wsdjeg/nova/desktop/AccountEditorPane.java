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
import net.wsdjeg.nova.core.AccountTagColors;

/**
 * 账号编辑表单（桌面端）
 *
 * 字段与 Android 端 AccountEditActivity 对应：名称 / 服务器 / 端口 / API Key / 标签颜色。
 * 颜色索引沿用存储语义：-1 = 跟随全局设置，0..COLORS.length-1 = 固定颜色。
 *
 * 校验规则与 Android 一致（名称与服务器必填、端口必须是数字、默认 8080）。
 * 测试连接直接调 {@code ApiClient.testConnection}，与 Android 端同一入口。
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
        hostField.setPromptText(t("例如：192.168.1.10 或 chat.example.com"));
        portField.setPromptText("8080");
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
            portField.setText("8080");
            apiKeyField.clear();
            selectColor(-1);
            statusLabel.setText("");
            // 新建账号没有 account_id，也还没保存服务器地址：没有可登录的目标
            hide(weixinSection);
            hide(larkSection);
            return;
        }
        nameField.setText(account.getName() != null ? account.getName() : "");
        hostField.setText(account.getHost() != null ? account.getHost() : "");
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
        int port = 8080;
        String portText = portField.getText() != null ? portField.getText().trim() : "";
        if (!portText.isEmpty()) {
            try {
                port = Integer.parseInt(portText);
            } catch (NumberFormatException e) {
                return t("端口必须是数字");
            }
        }
        account.setName(name);
        account.setHost(host);
        account.setPort(port);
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

