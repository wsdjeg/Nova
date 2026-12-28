package net.wsdjeg.nova.desktop;

import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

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
 */
final class AccountEditorPane extends VBox {

    private final TextField nameField = new TextField();
    private final TextField hostField = new TextField();
    private final TextField portField = new TextField();
    private final TextField apiKeyField = new TextField();

    private final ToggleGroup colorGroup = new ToggleGroup();
    private final Label statusLabel = new Label();
    private final Button testButton = new Button("测试连接");

    AccountEditorPane() {
        super(10);
        setPadding(new Insets(12));
        setPrefWidth(360);

        nameField.setPromptText("例如：家里的服务器");
        hostField.setPromptText("例如：192.168.1.10 或 chat.example.com");
        portField.setPromptText("8080");
        apiKeyField.setPromptText("服务器的 API Key");

        GridPane grid = new GridPane();
        grid.setHgap(8);
        grid.setVgap(8);
        grid.add(new Label("名称"), 0, 0);
        grid.add(nameField, 1, 0);
        grid.add(new Label("服务器"), 0, 1);
        grid.add(hostField, 1, 1);
        grid.add(new Label("端口"), 0, 2);
        grid.add(portField, 1, 2);
        grid.add(new Label("API Key"), 0, 3);
        grid.add(apiKeyField, 1, 3);
        grid.add(new Label("标签颜色"), 0, 4);
        grid.add(buildColorRow(), 1, 4);

        testButton.setOnAction(e -> testConnection());

        HBox actions = new HBox(8, testButton);
        actions.setPadding(new Insets(4, 0, 0, 0));

        statusLabel.setWrapText(true);
        statusLabel.setStyle("-fx-text-fill: #666666;");

        getChildren().addAll(grid, actions, statusLabel);
    }

    /** 颜色选择：第一个按钮是「跟随全局」（index -1），其余对应调色板下标 */
    private HBox buildColorRow() {
        HBox row = new HBox(6);
        addColorButton(row, "跟随全局", -1);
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
        if (account == null) {
            nameField.clear();
            hostField.clear();
            portField.setText("8080");
            apiKeyField.clear();
            selectColor(-1);
            statusLabel.setText("");
            return;
        }
        nameField.setText(account.getName() != null ? account.getName() : "");
        hostField.setText(account.getHost() != null ? account.getHost() : "");
        portField.setText(String.valueOf(account.getPort()));
        apiKeyField.setText(account.getApiKey() != null ? account.getApiKey() : "");
        selectColor(account.getColorIndex());
        statusLabel.setText("");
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
            return "请填写账号名称";
        }
        String host = hostField.getText() != null ? hostField.getText().trim() : "";
        if (host.isEmpty()) {
            return "请填写服务器地址";
        }
        int port = 8080;
        String portText = portField.getText() != null ? portField.getText().trim() : "";
        if (!portText.isEmpty()) {
            try {
                port = Integer.parseInt(portText);
            } catch (NumberFormatException e) {
                return "端口必须是数字";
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
            statusLabel.setText("请填写服务器地址");
            return;
        }
        Account probe = new Account();
        String error = applyTo(probe);
        if (error != null) {
            statusLabel.setText(error);
            return;
        }

        testButton.setDisable(true);
        statusLabel.setText("正在连接 " + probe.getUrl() + " …");
        ApiClient.testConnection(probe.getUrl(), probe.getApiKey(), new ApiClient.ApiCallback() {
            @Override
            public void onSuccess(String response) {
                testButton.setDisable(false);
                statusLabel.setText("连接成功");
            }

            @Override
            public void onError(String message) {
                testButton.setDisable(false);
                statusLabel.setText("连接失败：" + message);
            }
        });
    }
}

