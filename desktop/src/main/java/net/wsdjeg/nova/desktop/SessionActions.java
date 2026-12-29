package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import java.util.Optional;

import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.TextInputDialog;

import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.Session;

/**
 * 会话操作（重命名 / 置顶 / 删除）
 *
 * 与 Android 端 SessionListActivity 的行为对齐：
 * - 重命名：PUT /session/:id/title，成功后写本地 SessionStore
 * - 置顶：PUT /session/:id/pin（服务端字段名是 pin），成功后写本地
 * - 删除：DELETE /session/:id；404 视为「服务端已经没有」，照样删本地
 * - 没有可用 ApiClient（未配置账号）时退化为只改本地
 */
final class SessionActions {

    private final DesktopApp app;

    SessionActions(DesktopApp app) {
        this.app = app;
    }

    /** 重命名会话 */
    void rename(Session session) {
        if (session == null) {
            return;
        }
        TextInputDialog dialog = new TextInputDialog(session.getTitle());
        dialog.setTitle(t("重命名会话"));
        dialog.setHeaderText(null);
        dialog.setContentText(t("标题："));
        Optional<String> result = dialog.showAndWait();
        if (!result.isPresent()) {
            return;
        }
        String newTitle = result.get().trim();
        if (newTitle.isEmpty() || newTitle.equals(session.getTitle())) {
            return;
        }

        ApiClient apiClient = app.apiClient();
        if (apiClient == null) {
            applyTitle(session, newTitle);
            app.setStatus(t("已重命名（仅本地）"));
            return;
        }
        apiClient.setSessionTitle(session.getSessionId(), newTitle,
                new ApiClient.UpdateSessionCallback() {
                    @Override
                    public void onSuccess() {
                        applyTitle(session, newTitle);
                        app.setStatus(t("已重命名"));
                    }

                    @Override
                    public void onError(String error) {
                        app.setStatus(t("重命名失败：{0}", error));
                    }
                });
    }

    private void applyTitle(Session session, String newTitle) {
        session.setTitle(newTitle);
        app.sessionStore().addOrUpdateSession(session, session.getAccountId());
        app.refreshSessions();
    }

    /** 切换置顶状态 */
    void togglePin(Session session) {
        if (session == null) {
            return;
        }
        boolean newPinned = !session.isPinned();

        ApiClient apiClient = app.apiClient();
        if (apiClient == null) {
            applyPinned(session, newPinned);
            app.setStatus(newPinned ? t("已置顶（仅本地）") : t("已取消置顶（仅本地）"));
            return;
        }
        apiClient.setSessionPinned(session.getSessionId(), newPinned,
                new ApiClient.UpdateSessionCallback() {
                    @Override
                    public void onSuccess() {
                        applyPinned(session, newPinned);
                        app.setStatus(newPinned ? t("已置顶") : t("已取消置顶"));
                    }

                    @Override
                    public void onError(String error) {
                        app.setStatus(t("置顶操作失败：{0}", error));
                    }
                });
    }

    private void applyPinned(Session session, boolean pinned) {
        session.setPinned(pinned);
        app.sessionStore().addOrUpdateSession(session, session.getAccountId());
        app.refreshSessions();
    }

    /** 删除会话（需确认） */
    void delete(Session session) {
        if (session == null) {
            return;
        }
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                t("删除会话「{0}」？", session.getTitle()),
                ButtonType.OK, ButtonType.CANCEL);
        alert.setTitle(t("删除会话"));
        alert.setHeaderText(null);
        Optional<ButtonType> result = alert.showAndWait();
        if (!result.isPresent() || result.get() != ButtonType.OK) {
            return;
        }

        ApiClient apiClient = app.apiClient();
        if (apiClient == null) {
            removeLocal(session);
            app.setStatus(t("已删除本地会话"));
            return;
        }
        app.setStatus(t("正在删除会话…"));
        apiClient.deleteSession(session.getSessionId(), new ApiClient.DeleteSessionCallback() {
            @Override
            public void onSuccess() {
                removeLocal(session);
                app.setStatus(t("会话已删除"));
            }

            @Override
            public void onError(String error) {
                if (error != null && (error.contains("404") || error.contains("Not Found"))) {
                    // 服务端已经没有这条会话，本地也一并删掉
                    removeLocal(session);
                    app.setStatus(t("会话已删除（服务端已不存在）"));
                } else {
                    app.setStatus(t("删除失败：{0}", error));
                }
            }
        });
    }

    private void removeLocal(Session session) {
        app.sessionStore().deleteSession(session.getSessionId());
        app.refreshSessions();
    }
}

