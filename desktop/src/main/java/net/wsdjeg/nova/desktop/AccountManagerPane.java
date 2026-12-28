package net.wsdjeg.nova.desktop;

import javafx.geometry.Insets;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import net.wsdjeg.nova.Account;

/**
 * 账号管理面板（桌面端）
 *
 * 左侧账号列表（名称 + 服务器地址 + 「当前」标记），右侧编辑表单。
 * 增删改与默认账号规则全部落在 core 的 AccountStore（由 DesktopAccountManager 继承），
 * 本类只负责界面与调用顺序：
 *   - 选中列表里的一行 -> 表单载入该账号
 *   - 「新建」 -> 清空表单，保存时 addAccount（第一个账号自动成为默认）
 *   - 「设为当前」 -> setDefaultAccount
 *   - 「删除」 -> deleteAccount（会经由 SessionHook 清掉该账号的本地会话）
 *
 * 保存后通过 {@link Listener} 通知 DesktopApp 重建 ApiClient 并刷新会话列表。
 */
final class AccountManagerPane extends BorderPane {

    /** 账号数据发生变化（保存 / 删除 / 切换默认）时的回调 */
    interface Listener {
        void onAccountsChanged();
    }

    private final DesktopAccountManager accountManager;
    private final Listener listener;

    private final ListView<Account> list = new ListView<>();
    private final AccountEditorPane editor = new AccountEditorPane();
    private final Button saveButton = new Button("保存");
    private final Button setDefaultButton = new Button("设为当前");
    private final Button deleteButton = new Button("删除");
    private final Button newButton = new Button("新建");
    private final Label formStatus = new Label();

    /** 当前正在编辑的账号；null 表示「新建」模式 */
    private Account editing;

    AccountManagerPane(DesktopAccountManager accountManager, Listener listener) {
        this.accountManager = accountManager;
        this.listener = listener;

        setPadding(new Insets(8));

        list.setCellFactory(view -> new AccountCell());
        list.setPrefWidth(280);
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

        HBox formActions = new HBox(8, saveButton, newButton, setDefaultButton, deleteButton);
        formStatus.setWrapText(true);
        formStatus.setStyle("-fx-text-fill: #666666;");

        VBox right = new VBox(8, editor, formActions, formStatus);
        VBox.setVgrow(editor, Priority.ALWAYS);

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
        afterChange(target.getId(), isNew ? "账号已添加" : "账号已更新");
    }

    private void setDefault() {
        Account selected = list.getSelectionModel().getSelectedItem();
        if (selected == null) {
            formStatus.setText("请先选择一个账号");
            return;
        }
        accountManager.setDefaultAccount(selected.getId());
        afterChange(selected.getId(), "已设为当前账号");
    }

    private void delete() {
        Account selected = list.getSelectionModel().getSelectedItem();
        if (selected == null) {
            formStatus.setText("请先选择一个账号");
            return;
        }
        // 删除不可撤销，且会连带清掉该账号的本地会话（AccountStore -> SessionHook）
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                "删除账号「" + selected.getDisplayName() + "」？该账号的本地会话也会一起删除。",
                ButtonType.OK, ButtonType.CANCEL);
        alert.setTitle("删除账号");
        alert.setHeaderText(null);
        java.util.Optional<ButtonType> result = alert.showAndWait();
        if (!result.isPresent() || result.get() != ButtonType.OK) {
            return;
        }
        accountManager.deleteAccount(selected.getId());
        editing = null;
        afterChange(null, "账号已删除");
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
    }

    /** 列表单元格：名称（加粗）+ 服务器地址；当前账号追加「· 当前」 */
    private final class AccountCell extends ListCell<Account> {

        @Override
        protected void updateItem(Account account, boolean empty) {
            super.updateItem(account, empty);
            if (empty || account == null) {
                setText(null);
                setGraphic(null);
                return;
            }

            Label name = new Label(account.getDisplayName()
                    + (account.isActive() ? "  · 当前" : ""));
            name.setStyle("-fx-font-weight: bold;");

            Label url = new Label(account.getUrl());
            url.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");

            VBox box = new VBox(2, name, url);
            box.setPadding(new Insets(4, 2, 4, 2));
            setText(null);
            setGraphic(box);
        }
    }
}

