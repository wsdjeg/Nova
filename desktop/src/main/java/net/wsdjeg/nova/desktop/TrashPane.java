package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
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
import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.TimeUtils;
import net.wsdjeg.nova.TrashEntry;
import net.wsdjeg.nova.api.TrashApi;

/**
 * 桌面端会话回收站（对应 Android 的 TrashActivity）
 *
 * 跨账号聚合：回收站是**每台服务器**各有一份（GET /trash 只返回那台服务器的），
 * 所以这里对每个已保存账号各拉一次，把结果合并成一个列表、并给每条标注
 * 归属账号（{@code TrashEntry#setAccountId}）；恢复 / 永久删除时再按归属账号
 * 取它的 ApiClient。
 *
 * 寻址规则（见 AGENTS.md / TrashEntry 注释）：恢复与永久删除统一使用
 * {@link TrashEntry#getTarget()}（**文件名**，不是会话 ID）—— 同一会话被删除
 * 多次会留下 id.json / id~1.json 多份快照，它们的 id 相同，只有文件名能区分。
 *
 * 错误语义（服务端状态码，TrashApi 原样回传）：
 * - 恢复：404 回收站没有该条目 / 409 同名活跃会话已存在（服务端拒绝覆盖）/
 *   400 文件存在但内容不可用 / {@link TrashApi#NETWORK_ERROR} 网络异常
 * - 清除：404 回收站没有该条目
 */
final class TrashPane extends BorderPane {

    private final DesktopApp app;

    private final ListView<TrashEntry> list = new ListView<>();
    private final Label statusLabel = new Label();
    private final Button refreshButton = new Button(t("刷新"));

    /** 打开面板时的那份账号快照（恢复 / 清除要用它取 ApiClient） */
    private final List<Account> accounts = new ArrayList<>();

    /** 操作进行中：挡住重复点击（同一份快照不会被恢复两次） */
    private boolean operating;

    TrashPane(DesktopApp app) {
        this.app = app;
        setPadding(new Insets(8));

        list.setCellFactory(view -> new TrashCell());
        setCenter(list);

        refreshButton.setOnAction(e -> load());
        statusLabel.setStyle("-fx-text-fill: #666666;");

        HBox top = new HBox(8, refreshButton, statusLabel);
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new Insets(0, 0, 6, 0));
        setTop(top);
    }

    /** 拉取所有账号的回收站条目并合并显示 */
    void load() {
        accounts.clear();
        accounts.addAll(app.accountManager().getAccounts());
        if (accounts.isEmpty()) {
            list.getItems().clear();
            statusLabel.setText(t("没有配置账号"));
            return;
        }
        statusLabel.setText(t("正在加载回收站…"));

        final List<TrashEntry> merged = new ArrayList<>();
        // 每台服务器各拉一次；谁先回来先显示（不等最慢的那台）
        for (final Account account : accounts) {
            new ApiClient(account.getUrl(), account.getApiKey())
                    .listTrash(new ApiClient.TrashCallback() {
                        @Override
                        public void onSuccess(List<TrashEntry> entries) {
                            for (TrashEntry entry : entries) {
                                // 标注归属：恢复 / 清除要知道该打哪台服务器
                                entry.setAccountId(account.getId());
                                merged.add(entry);
                            }
                            applyMerged(merged);
                        }

                        @Override
                        public void onError(String error) {
                            statusLabel.setText(t("回收站加载失败（{0}）：{1}",
                                    account.getDisplayName(), error));
                        }
                    });
        }
    }

    private void applyMerged(List<TrashEntry> merged) {
        merged.sort((a, b) -> Long.compare(b.getDeletedAtMillis(), a.getDeletedAtMillis()));
        list.getItems().setAll(merged);
        statusLabel.setText(t("回收站共 {0} 条", merged.size()));
    }

    private Account accountFor(TrashEntry entry) {
        if (entry == null) {
            return null;
        }
        String accountId = entry.getAccountId();
        for (Account account : accounts) {
            if (accountId != null && accountId.equals(account.getId())) {
                return account;
            }
        }
        return null;
    }

    // ==================== 恢复 / 永久删除 ====================

    /**
     * 恢复一条快照
     *
     * 用 fileName（getTarget）寻址 —— 同一会话的多份快照只有文件名不同。
     * 成功后先把条目从列表摘掉（即时可见），再回刷那一台服务器核对真实结果。
     */
    private void restore(TrashEntry entry) {
        if (operating) {
            return;
        }
        final Account account = accountFor(entry);
        if (account == null) {
            statusLabel.setText(t("找不到该条目所属的账号"));
            return;
        }
        operating = true;
        statusLabel.setText(t("正在恢复…"));
        new ApiClient(account.getUrl(), account.getApiKey())
                .restoreTrash(entry.getTarget(), new ApiClient.TrashRestoreCallback() {
                    @Override
                    public void onSuccess(String sessionId) {
                        operating = false;
                        statusLabel.setText(sessionId != null && !sessionId.isEmpty()
                                ? t("已恢复会话：{0}", sessionId)
                                : t("已恢复会话"));
                        list.getItems().remove(entry);
                        app.refreshSessions();
                    }

                    @Override
                    public void onError(int httpCode, String error) {
                        operating = false;
                        statusLabel.setText(describeRestoreError(httpCode, error));
                    }
                });
    }

    /** 永久删除一条快照（不可撤销，先确认） */
    private void confirmPurge(TrashEntry entry) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                t("永久删除「{0}」的这份快照？此操作不可撤销。", entry.getDisplayTitle()),
                ButtonType.OK, ButtonType.CANCEL);
        alert.setTitle(t("永久删除"));
        alert.setHeaderText(null);
        if (app.mainWindow() != null) {
            alert.initOwner(app.mainWindow());
        }
        Optional<ButtonType> result = alert.showAndWait();
        if (result.isPresent() && result.get() == ButtonType.OK) {
            purge(entry);
        }
    }

    private void purge(TrashEntry entry) {
        if (operating) {
            return;
        }
        final Account account = accountFor(entry);
        if (account == null) {
            statusLabel.setText(t("找不到该条目所属的账号"));
            return;
        }
        operating = true;
        statusLabel.setText(t("正在删除…"));
        new ApiClient(account.getUrl(), account.getApiKey())
                .purgeTrash(entry.getTarget(), new ApiClient.TrashPurgeCallback() {
                    @Override
                    public void onSuccess() {
                        operating = false;
                        statusLabel.setText(t("快照已永久删除"));
                        list.getItems().remove(entry);
                    }

                    @Override
                    public void onError(int httpCode, String error) {
                        operating = false;
                        statusLabel.setText(describePurgeError(httpCode, error));
                    }
                });
    }

    /**
     * 恢复失败文案
     *
     * 404 回收站里没这条、409 同名会话已存在（服务端拒绝覆盖）、
     * 400 文件存在但内容不可用 —— 这三个状态码有明确语义，其余透传服务端文本。
     */
    private static String describeRestoreError(int httpCode, String error) {
        if (httpCode == 404) {
            return t("回收站里已经没有这条快照");
        }
        if (httpCode == 409) {
            return t("同名会话已存在，服务端拒绝覆盖；请先处理那个会话再恢复");
        }
        if (httpCode == 400) {
            return t("快照文件存在但内容不可用");
        }
        return t("恢复失败：{0}", fallbackErrorText(httpCode, error));
    }

    private static String describePurgeError(int httpCode, String error) {
        if (httpCode == 404) {
            return t("回收站里已经没有这条快照");
        }
        return t("删除失败：{0}", fallbackErrorText(httpCode, error));
    }

    /** 服务端没给 error 文本时用状态码兜底，避免出现「失败: null」 */
    private static String fallbackErrorText(int httpCode, String error) {
        if (error != null && !error.trim().isEmpty()) {
            return error.trim();
        }
        if (httpCode == TrashApi.NETWORK_ERROR) {
            return t("网络异常");
        }
        return "HTTP " + httpCode;
    }

    /** 列表单元格：标题 + 账号标签 + 删除时间 + 消息数与快照标记 + 恢复/删除按钮 */
    private final class TrashCell extends ListCell<TrashEntry> {

        @Override
        protected void updateItem(TrashEntry entry, boolean empty) {
            super.updateItem(entry, empty);
            if (empty || entry == null) {
                setText(null);
                setGraphic(null);
                return;
            }

            Label title = new Label(entry.getDisplayTitle());
            title.setStyle("-fx-font-weight: bold;");

            // 账号标签：跨账号聚合后必须标出这条来自哪台服务器
            Label accountTag = new Label(accountLabel(entry));
            accountTag.setStyle("-fx-font-size: 9px; -fx-text-fill: #1565C0;"
                    + " -fx-background-color: #E3F2FD; -fx-background-radius: 3;"
                    + " -fx-padding: 0 4 0 4;");

            // 重复快照的区分符（"~1"、"~2" …）；首份快照为空
            String snapshot = entry.getSnapshotLabel();
            HBox line1 = new HBox(6, title, accountTag);
            line1.setAlignment(Pos.CENTER_LEFT);
            if (!snapshot.isEmpty()) {
                Label snapshotTag = new Label(snapshot);
                snapshotTag.setStyle("-fx-font-size: 9px; -fx-text-fill: #666666;"
                        + " -fx-background-color: #EEEEEE; -fx-background-radius: 3;"
                        + " -fx-padding: 0 4 0 4;");
                line1.getChildren().add(snapshotTag);
            }

            StringBuilder meta = new StringBuilder();
            meta.append(TimeUtils.formatTime(entry.getDeletedAtMillis()));
            if (entry.getMessageCount() > 0) {
                meta.append("  ·  ").append(t("{0} 条消息", entry.getMessageCount()));
            }
            Label metaLabel = new Label(meta.toString());
            metaLabel.setStyle("-fx-text-fill: #999999; -fx-font-size: 11px;");

            VBox texts = new VBox(2, line1, metaLabel);
            String preview = entry.getDisplayPreview();
            if (!preview.isEmpty()) {
                Label previewLabel = new Label(preview);
                previewLabel.setWrapText(true);
                previewLabel.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");
                texts.getChildren().add(previewLabel);
            }
            HBox.setHgrow(texts, Priority.ALWAYS);

            Button restore = new Button(t("恢复"));
            restore.setOnAction(e -> restore(entry));

            Button purge = new Button(t("永久删除"));
            purge.setOnAction(e -> confirmPurge(entry));

            VBox actions = new VBox(4, restore, purge);
            actions.setAlignment(Pos.CENTER_RIGHT);

            HBox row = new HBox(8, texts, actions);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(4, 2, 4, 2));

            setText(null);
            setGraphic(row);
        }

        private String accountLabel(TrashEntry entry) {
            Account account = accountFor(entry);
            return account != null ? account.getDisplayName() : t("未知账号");
        }
    }
}

