package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import net.wsdjeg.nova.Account;
import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.core.AccountStore;
import net.wsdjeg.nova.core.Log;
import net.wsdjeg.nova.core.SettingsStore;

/**
 * 账号管理面板（桌面端）
 *
 * 左侧账号列表（名称 + 连接/当前徽标 + 服务器地址 + 最后使用时间），右侧编辑表单。
 * 增删改与默认账号规则全部落在 core 的 AccountStore（由 DesktopAccountManager 继承），
 * 本类只负责界面与调用顺序：
 *   - 选中列表里的一行 -> 表单载入该账号
 *   - 「新建」 -> 清空表单，保存时 addAccount（第一个账号自动成为默认）
 *   - 「设为当前」 -> setDefaultAccount
 *   - 「删除」 -> deleteAccount（会经由 SessionHook 清掉该账号的本地会话）
 *
 * 行结构对齐 Android 端 AccountAdapter（见 AGENTS.md 的 "Account Card Layout"）：
 * - 左缘 4dp 色条（账号颜色 > 全局设置，色值取自 AccountStore#getAccountColor）
 * - 第 1 行：名称 + 徽标组（当前账号徽标、连接状态徽标）+ 启用开关
 * - 第 2 行：服务器地址
 * - 第 3 行：最后使用时间（24h 内用相对时间，之后 MM-dd）
 * - 右侧：星标（设为当前）、铅笔（编辑）、垃圾桶（删除）
 *
 * 启用 / 禁用：规则全部在 AccountStore#setAccountEnabled（最后一个启用账号拒绝
 * 禁用、禁用当前账号时交接默认身份）。禁用后该账号不参与会话聚合、也不被自动
 * 刷新请求，但本地会话不删（禁用 ≠ 删除）。
 *
 * 连接状态不持久化：每次载入列表都用 ServerApi#testConnection 探一遍（禁用账号
 * 跳过），结果推回 {@link #setConnectionStatus}。UNKNOWN 不显示徽标，徽标组全隐藏时
 * 整组 GONE，让名称独占整行。
 */
final class AccountManagerPane extends BorderPane {

    /** 账号数据发生变化（保存 / 删除 / 切换默认 / 导入）时的回调 */
    interface Listener {
        void onAccountsChanged();
    }

    // 连接状态（与 Android 的 STATUS_* 常量一一对应）
    static final int STATUS_UNKNOWN = 0;
    static final int STATUS_CHECKING = 1;
    static final int STATUS_CONNECTED = 2;
    static final int STATUS_ERROR = 3;

    // 右侧三个动作按钮的图标色，对应 Android 的 item_account.xml：
    // 星标 primary（#2196F3）、铅笔 text_secondary（#757575）、垃圾桶 error（#F44336）
    private static final String ACTION_STAR_COLOR = "#2196F3";
    private static final String ACTION_EDIT_COLOR = "#757575";
    private static final String ACTION_DELETE_COLOR = "#F44336";

    private final DesktopAccountManager accountManager;
    /** 全局设置：色条的「跟随全局」与自动配色都要读它（不能传 null） */
    private final SettingsStore settings;
    private final Listener listener;

    private final ListView<Account> list = new ListView<>();
    private final AccountEditorPane editor = new AccountEditorPane();
    private final Button saveButton = new Button(t("保存"));
    private final Button setDefaultButton = new Button(t("设为当前"));
    private final Button deleteButton = new Button(t("删除"));
    private final Button newButton = new Button(t("新建"));
    private final Button exportButton = new Button(t("导出 JSON"));
    private final Button importButton = new Button(t("导入 JSON"));
    private final Label formStatus = new Label();

    /** 当前正在编辑的账号；null 表示「新建」模式 */
    private Account editing;

    /** 连接状态：accountId -> STATUS_*（不持久化，载入列表时重新探测） */
    private final Map<String, Integer> connectionStatus = new HashMap<>();

    AccountManagerPane(DesktopAccountManager accountManager, SettingsStore settings,
                       Listener listener) {
        this.accountManager = accountManager;
        this.settings = settings;
        this.listener = listener;

        setPadding(new Insets(8));

        list.setCellFactory(view -> new AccountCell());
        list.setPrefWidth(340);
        list.getSelectionModel().selectedItemProperty().addListener((obs, old, sel) -> {
            if (sel != null) {
                editing = sel;
                editor.load(sel);
            }
        });

        saveButton.setOnAction(e -> save());
        setDefaultButton.setOnAction(e -> setDefault());
        deleteButton.setOnAction(e -> delete());
        newButton.setOnAction(e -> startNew());
        exportButton.setOnAction(e -> exportJson());
        importButton.setOnAction(e -> importJson());

        HBox formActions = new HBox(8, saveButton, newButton, setDefaultButton, deleteButton);
        HBox ioActions = new HBox(8, exportButton, importButton);
        formStatus.setWrapText(true);
        formStatus.setStyle("-fx-text-fill: #666666;");

        // 编辑器放进滚动容器：编辑模式多出「微信登录 / 飞书用户授权」两节，
        // 窗口高度有限时不能把下面的内容裁掉
        ScrollPane editorScroll = new ScrollPane(editor);
        editorScroll.setFitToWidth(true);
        editorScroll.setStyle("-fx-background-color: transparent;");
        VBox.setVgrow(editorScroll, Priority.ALWAYS);

        VBox right = new VBox(8, editorScroll, formActions, ioActions, formStatus);

        setLeft(list);
        setCenter(right);
        BorderPane.setMargin(right, new Insets(0, 0, 0, 12));

        reload(null);
    }

    /** 重新载入账号列表；preferId 不为空时选中该账号 */
    void reload(String preferId) {
        list.getItems().setAll(accountManager.getAccounts());
        Account target = null;
        if (preferId != null) {
            for (Account account : list.getItems()) {
                if (preferId.equals(account.getId())) {
                    target = account;
                    break;
                }
            }
        }
        if (target == null && editing != null) {
            for (Account account : list.getItems()) {
                if (editing.getId() != null && editing.getId().equals(account.getId())) {
                    target = account;
                    break;
                }
            }
        }
        if (target == null && !list.getItems().isEmpty()) {
            target = list.getItems().get(0);
        }
        if (target != null) {
            list.getSelectionModel().select(target);
            editing = target;
            editor.load(target);
        } else {
            startNew();
        }
        updateButtonState();
        probeAllConnections();
    }

    /**
     * 探测每个**启用**账号的连接状态（GET /sessions）
     *
     * 连接状态不落盘：只反映「这一次打开面板时能不能连上」。
     * 探测前先置 CHECKING，让列表立刻显示「连接中…」而不是上一轮的结果。
     *
     * 禁用账号不探测：禁用它的原因往往就是服务器连不上，反复去连既没意义，
     * 也会把「已禁用」徽标盖成「连接失败」。
     */
    private void probeAllConnections() {
        for (Account account : list.getItems()) {
            final String id = account.getId();
            if (id == null || id.isEmpty() || !account.isEnabled()) {
                continue;
            }
            setConnectionStatus(id, STATUS_CHECKING);
            ApiClient.testConnection(account.getUrl(), account.getApiKey(),
                    new ApiClient.ApiCallback() {
                        @Override
                        public void onSuccess(String response) {
                            setConnectionStatus(id, STATUS_CONNECTED);
                        }

                        @Override
                        public void onError(String error) {
                            setConnectionStatus(id, STATUS_ERROR);
                        }
                    });
        }
    }

    /** 更新某账号的连接状态并重画那一行 */
    private void setConnectionStatus(String accountId, int status) {
        if (accountId == null) {
            return;
        }
        connectionStatus.put(accountId, status);
        list.refresh();
    }

    private void startNew() {
        editing = null;
        list.getSelectionModel().clearSelection();
        editor.load(null);
        updateButtonState();
    }

    private void save() {
        boolean isNew = editing == null;
        Account target = isNew ? new Account() : editing;
        String error = editor.applyTo(target);
        if (error != null) {
            formStatus.setText(error);
            return;
        }
        if (isNew) {
            accountManager.addAccount(target);
        } else {
            accountManager.updateAccount(target);
        }
        editing = target;
        afterChange(target.getId(), isNew ? t("账号已添加") : t("账号已更新"));
    }

    private void setDefault() {
        Account selected = list.getSelectionModel().getSelectedItem();
        if (selected == null) {
            formStatus.setText(t("请先选择一个账号"));
            return;
        }
        if (!selected.isEnabled()) {
            formStatus.setText(t("请先启用该账号，再设为当前账号"));
            return;
        }
        accountManager.setDefaultAccount(selected.getId());
        afterChange(selected.getId(), t("已设为当前账号"));
    }

    /**
     * 启用 / 禁用账号（对应 Android 的开关回调 onEnabledChanged）
     *
     * 规则在 AccountStore#setAccountEnabled 里：最后一个启用账号不允许禁用，
     * 禁用当前账号时默认身份交给第一个仍启用的账号。拒绝时提示并重画，
     * 让开关回到原位。
     */
    private void setAccountEnabled(Account account, boolean enabled) {
        if (account == null) {
            return;
        }
        if (!accountManager.setAccountEnabled(account.getId(), enabled)) {
            formStatus.setText(t("至少需要保留一个启用的账号"));
            list.refresh();
            return;
        }
        if (!enabled) {
            // 禁用后不再探测，旧的连接状态结果也就没有意义了
            connectionStatus.remove(account.getId());
        }
        afterChange(account.getId(),
                enabled ? t("已启用账号：{0}", account.getDisplayName())
                        : t("已禁用账号：{0}", account.getDisplayName()));
    }

    private void delete() {
        Account selected = list.getSelectionModel().getSelectedItem();
        if (selected == null) {
            formStatus.setText(t("请先选择一个账号"));
            return;
        }
        // 删除不可撤销，且会连带清掉该账号的本地会话（AccountStore -> SessionHook）
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                t("删除账号「{0}」？该账号的本地会话也会一起删除。", selected.getDisplayName()),
                ButtonType.OK, ButtonType.CANCEL);
        alert.setTitle(t("删除账号"));
        alert.setHeaderText(null);
        Optional<ButtonType> result = alert.showAndWait();
        if (!result.isPresent() || result.get() != ButtonType.OK) {
            return;
        }
        accountManager.deleteAccount(selected.getId());
        editing = null;
        afterChange(null, t("账号已删除"));
    }

    // ==================== JSON 导入 / 导出 ====================

    /**
     * 导出全部账号为 JSON 文件（AccountStore#toJson）
     *
     * 文件里带 apiKey，界面上要明确提示这一点 —— 用户常常会把导出文件
     * 随手丢进网盘或贴进聊天窗口。
     */
    private void exportJson() {
        String json = accountManager.toJson();
        if (json == null || json.isEmpty()) {
            formStatus.setText(t("导出失败：没有可导出的账号数据"));
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle(t("导出账号"));
        chooser.setInitialFileName("nova-accounts.json");
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter("JSON", "*.json"));
        File file = chooser.showSaveDialog(window());
        if (file == null) {
            return;
        }
        try {
            Files.write(file.toPath(), json.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            Log.e("AccountManagerPane", "export failed", e);
            formStatus.setText(t("导出失败：{0}", e.getMessage()));
            return;
        }
        Alert alert = new Alert(Alert.AlertType.INFORMATION,
                t("已导出 {0} 个账号到：\n{1}\n\n注意：文件里包含 API Key，请勿随意分享。",
                        list.getItems().size(), file.getAbsolutePath()),
                ButtonType.OK);
        alert.setTitle(t("导出成功"));
        alert.setHeaderText(null);
        alert.showAndWait();
        formStatus.setText(t("已导出账号到 {0}", file.getName()));
    }

    /**
     * 从 JSON 文件导入账号（追加模式，host 已存在的账号会被跳过）
     *
     * 追加而不是覆盖：导入不该悄悄改掉现有账号的 API Key。
     */
    private void importJson() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(t("导入账号"));
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter("JSON", "*.json"));
        File file = chooser.showOpenDialog(window());
        if (file == null) {
            return;
        }
        String json;
        try {
            json = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (Exception e) {
            Log.e("AccountManagerPane", "import read failed", e);
            formStatus.setText(t("读取文件失败：{0}", e.getMessage()));
            return;
        }
        int imported;
        try {
            imported = accountManager.importFromJson(json);
        } catch (Exception e) {
            Log.e("AccountManagerPane", "import parse failed", e);
            formStatus.setText(t("导入失败：{0}", e.getMessage()));
            return;
        }
        if (imported <= 0) {
            formStatus.setText(t("没有导入任何账号（可能 host 已存在）"));
            return;
        }
        afterChange(null, t("已导入 {0} 个账号", imported));
    }

    private javafx.stage.Window window() {
        return list != null && list.getScene() != null ? list.getScene().getWindow() : null;
    }

    private void afterChange(String preferId, String message) {
        reload(preferId);
        formStatus.setText(message != null ? message : "");
        if (listener != null) {
            listener.onAccountsChanged();
        }
    }

    private void updateButtonState() {
        boolean isNew = editing == null;
        setDefaultButton.setDisable(isNew);
        deleteButton.setDisable(isNew);
        exportButton.setDisable(list.getItems().isEmpty());
    }

    /**
     * 列表单元格：左缘色条 + 三行信息 + 右侧动作按钮
     *
     * 与 Android 的 AccountAdapter / item_account.xml 一一对应：
     * 当前账号只是打了徽标，行结构完全一样（不换布局）。
     */
    private final class AccountCell extends ListCell<Account> {

        @Override
        protected void updateItem(Account account, boolean empty) {
            super.updateItem(account, empty);
            if (empty || account == null) {
                setText(null);
                setGraphic(null);
                return;
            }

            // 左缘 4dp 色条：账号自己的颜色 > 全局设置（与 Android 同一条规则）
            Region colorBar = new Region();
            colorBar.setPrefWidth(4);
            colorBar.setMinWidth(4);
            colorBar.setMinHeight(44);
            String color = AccountStore.getAccountColor(account, settings);
            if (color != null && !color.isEmpty()) {
                colorBar.setStyle("-fx-background-color: " + color + "; -fx-background-radius: 2;");
            }

            // 第 1 行：名称 + 徽标组
            boolean enabled = account.isEnabled();
            Label name = new Label(account.getDisplayName());
            name.setStyle("-fx-font-weight: bold;");
            HBox badges = new HBox(4);
            badges.setAlignment(Pos.CENTER_LEFT);
            if (account.isActive()) {
                badges.getChildren().add(badge(t("当前"), "#1976D2", "#E3F2FD"));
            }
            if (!enabled) {
                // 禁用账号不探测连接状态，徽标改为「已禁用」
                badges.getChildren().add(badge(t("已禁用"), "#607D8B", "#ECEFF1"));
            } else {
                int status = statusOf(account.getId());
                if (status == STATUS_CHECKING) {
                    badges.getChildren().add(badge(t("连接中"), "#666666", "#EEEEEE"));
                } else if (status == STATUS_CONNECTED) {
                    badges.getChildren().add(badge(t("已连接"), "#2E7D32", "#E8F5E9"));
                } else if (status == STATUS_ERROR) {
                    badges.getChildren().add(badge(t("连接失败"), "#B00020", "#FFEBEE"));
                }
            }
            boolean hasBadges = !badges.getChildren().isEmpty();
            badges.setVisible(hasBadges);
            badges.setManaged(hasBadges);

            HBox line1 = new HBox(6, name, badges);
            line1.setAlignment(Pos.CENTER_LEFT);

            // 第 2 行：服务器地址
            Label url = new Label(account.getUrl());
            url.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");

            // 第 3 行：最后使用时间
            Label lastUsed = new Label(formatLastUsed(account.getLastUsedAt()));
            lastUsed.setStyle("-fx-text-fill: #999999; -fx-font-size: 11px;");

            VBox texts = new VBox(1, line1, url, lastUsed);
            HBox.setHgrow(texts, Priority.ALWAYS);
            // 禁用态整块内容变淡（对应 Android 的 alpha 0.45），色条与开关不变
            texts.setOpacity(enabled ? 1 : 0.45);

            // 启用 / 禁用切换（对应 Android 的 MaterialSwitch）
            ToggleButton enabledToggle = new ToggleButton(t("启用"));
            enabledToggle.setSelected(enabled);
            enabledToggle.setStyle("-fx-font-size: 10px;");
            enabledToggle.setTooltip(new Tooltip(t("启用 / 禁用该账号")));
            enabledToggle.setOnAction(e -> setAccountEnabled(account, enabledToggle.isSelected()));

            // 右侧动作：星标（设为当前）/ 铅笔（编辑）/ 垃圾桶（删除）
            // 图标与着色对应 Android 的 item_account.xml：星标 primary、
            // 铅笔 text_secondary、垃圾桶 error
            Button star = NovaIcons.button(
                    account.isActive() ? NovaIcons.STAR : NovaIcons.STAR_BORDER,
                    16, ACTION_STAR_COLOR,
                    account.isActive() ? t("当前账号") : t("设为当前账号"));
            // 当前账号 / 禁用账号都不能再被设为当前
            star.setDisable(account.isActive() || !enabled);
            star.setOnAction(e -> {
                if (!account.isEnabled()) {
                    formStatus.setText(t("请先启用该账号，再设为当前账号"));
                    return;
                }
                accountManager.setDefaultAccount(account.getId());
                afterChange(account.getId(), t("已设为当前账号"));
            });

            Button edit = NovaIcons.button(NovaIcons.EDIT, 16, ACTION_EDIT_COLOR,
                    t("编辑这个账号"));
            edit.setOnAction(e -> {
                list.getSelectionModel().select(account);
                editing = account;
                editor.load(account);
                updateButtonState();
            });

            Button remove = NovaIcons.button(NovaIcons.DELETE, 16, ACTION_DELETE_COLOR,
                    t("删除这个账号"));
            remove.setOnAction(e -> {
                list.getSelectionModel().select(account);
                delete();
            });

            HBox actions = new HBox(2, enabledToggle, star, edit, remove);
            actions.setAlignment(Pos.CENTER_RIGHT);

            HBox row = new HBox(6, colorBar, texts, actions);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(4, 2, 4, 2));

            setText(null);
            setGraphic(row);
        }

        private int statusOf(String accountId) {
            Integer status = accountId != null ? connectionStatus.get(accountId) : null;
            return status != null ? status : STATUS_UNKNOWN;
        }
    }

    private static Label badge(String text, String fg, String bg) {
        Label label = new Label(text);
        label.setStyle("-fx-font-size: 9px; -fx-text-fill: " + fg
                + "; -fx-background-color: " + bg + "; -fx-background-radius: 3;"
                + " -fx-padding: 0 4 0 4;");
        return label;
    }

    /**
     * 最后使用时间：24 小时内显示相对时间，更早显示 MM-dd
     *
     * 与 Android 端 AccountAdapter 的显示规则一致 —— 列表里「两天前」比
     * 一串完整日期时间更好读，而超过一天后相对时间会变得含糊。
     */
    private static String formatLastUsed(long lastUsedAt) {
        if (lastUsedAt <= 0) {
            return t("从未使用");
        }
        long diff = System.currentTimeMillis() - lastUsedAt;
        if (diff < 0) {
            diff = 0;
        }
        long minutes = diff / 60000L;
        if (minutes < 1) {
            return t("刚刚使用");
        }
        if (minutes < 60) {
            return t("{0} 分钟前", minutes);
        }
        long hours = minutes / 60;
        if (hours < 24) {
            return t("{0} 小时前", hours);
        }
        Calendar cal = Calendar.getInstance();
        cal.setTime(new Date(lastUsedAt));
        int year = cal.get(Calendar.YEAR);
        int month = cal.get(Calendar.MONTH) + 1;
        int day = cal.get(Calendar.DAY_OF_MONTH);
        String md = (month < 10 ? "0" : "") + month + "-" + (day < 10 ? "0" : "") + day;
        int nowYear = Calendar.getInstance().get(Calendar.YEAR);
        return year == nowYear ? md : year + "-" + md;
    }
}

