package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import java.util.ArrayList;
import java.util.List;

import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.Skill;

/**
 * 斜杠命令（skill）自动补全（对应 Android 端 SkillAdapter + ChatActivity 的弹窗逻辑）
 *
 * 触发规则（与 Android 一致）：
 * - 输入以 / 开头且不含空格时显示弹窗（如 "/"、"/cl"）
 * - 关键词取 / 之后的部分，实时按 name / description 过滤（忽略大小写）
 * - 其它情况隐藏
 *
 * 输入法可能输出各种 Unicode 斜杠变体，统一规范化成半角 "/" 再匹配。
 *
 * 数据来自 GET /skills，懒加载并缓存 5 分钟（SKILLS_CACHE_TTL_MS）。
 * 弹窗在任何情况下都有可见内容：加载中 / 加载失败 / 无匹配 都渲染成一行状态文字，
 * 否则空列表会让弹窗高度塌成 0（Android 端同样为此加了 StatusViewHolder）。
 *
 * 本类只管「弹窗内容 + 过滤」，点击后做什么（把命令写回输入框）由上层回调决定。
 *
 * skill 的 name / description / ``/name`` 命令本身都不是文案：它们来自服务端，
 * 原样渲染，只有「内置」这种界面标签走 {@link DesktopStrings}。
 */
final class SkillCompleter {

    /** skills 列表缓存有效期（与 Android 的 SKILLS_CACHE_TTL_MS 一致） */
    private static final long SKILLS_CACHE_TTL_MS = 5L * 60 * 1000;

    /** 弹窗最大高度（px）：条目多时内部滚动，条目少时自适应 */
    private static final double POPUP_MAX_HEIGHT = 180;

    interface Listener {
        /** 用户点了某条 skill，返回值已经带上 "/name " 尾巴 */
        void onSkillPicked(String command);
    }

    private final Listener listener;
    private final VBox listBox = new VBox(2);
    private final ScrollPane scroll = new ScrollPane(listBox);
    private final VBox root = new VBox();

    private ApiClient apiClient;
    private final List<Skill> allSkills = new ArrayList<>();
    private final List<Skill> filteredSkills = new ArrayList<>();

    private boolean loaded;
    private boolean loading;
    private boolean loadFailed;
    private String lastError = "";
    private long lastLoadTime;

    /** 当前过滤关键词（"/" 之后的部分） */
    private String keyword = "";

    SkillCompleter(Listener listener) {
        this.listener = listener;

        scroll.setFitToWidth(true);
        scroll.setPrefHeight(POPUP_MAX_HEIGHT);
        scroll.setStyle("-fx-background-color: transparent;");

        root.setStyle("-fx-background-color: #FAFAFA; -fx-border-color: #DDDDDD;"
                + " -fx-border-radius: 4; -fx-background-radius: 4; -fx-padding: 4;");
        root.getChildren().add(scroll);
        hide();
    }

    Node node() {
        return root;
    }

    /** 换会话 / 换账号时更新客户端（skills 列表与账号相关） */
    void setApiClient(ApiClient apiClient) {
        this.apiClient = apiClient;
    }

    /**
     * 输入内容变化时调用
     *
     * @param text 输入框当前全文
     */
    void handleInput(String text) {
        String normalized = normalizeSlashVariants(text);
        if (normalized != null && normalized.startsWith("/") && !normalized.contains(" ")) {
            keyword = normalized.substring(1);
            ensureLoaded();
            rebuild();
            show();
        } else {
            hide();
        }
    }

    /** 隐藏弹窗（发消息 / 切会话时也要调，避免弹窗悬在输入框上方） */
    void hide() {
        root.setVisible(false);
        root.setManaged(false);
    }

    private void show() {
        root.setVisible(true);
        root.setManaged(true);
    }

    /**
     * 把全角 / 分数 / 除号斜杠统一成半角 "/"
     *
     * 中文输入法全角标点模式下敲出来的是 ／(U+FF0F)，
     * 不归一化的话用户看不到补全弹窗，还以为功能坏了。
     */
    private static String normalizeSlashVariants(String text) {
        if (text == null) {
            return null;
        }
        return text
                .replace('\uFF0F', '/')
                .replace('\u2044', '/')
                .replace('\u2215', '/');
    }

    /** 懒加载 skills（缓存 5 分钟，失败后下次输入会重试） */
    private void ensureLoaded() {
        if (loading) {
            return;
        }
        if (loaded && !loadFailed
                && System.currentTimeMillis() - lastLoadTime < SKILLS_CACHE_TTL_MS) {
            return;
        }
        if (apiClient == null) {
            loadFailed = true;
            lastError = t("未配置账号");
            return;
        }
        loading = true;
        loadFailed = false;
        lastError = "";
        rebuild();

        apiClient.getSkills(new ApiClient.SkillsCallback() {
            @Override
            public void onSuccess(List<Skill> skills) {
                loading = false;
                loaded = true;
                loadFailed = false;
                lastLoadTime = System.currentTimeMillis();
                allSkills.clear();
                if (skills != null) {
                    allSkills.addAll(skills);
                }
                rebuild();
            }

            @Override
            public void onError(String error) {
                loading = false;
                loadFailed = true;
                lastError = error != null ? error : "";
                rebuild();
            }
        });
    }

    /** 重新过滤并重建弹窗内容 */
    private void rebuild() {
        filteredSkills.clear();
        for (Skill skill : allSkills) {
            if (skill.matches(keyword)) {
                filteredSkills.add(skill);
            }
        }

        listBox.getChildren().clear();
        if (!filteredSkills.isEmpty()) {
            for (final Skill skill : filteredSkills) {
                listBox.getChildren().add(buildRow(skill));
            }
            return;
        }
        listBox.getChildren().add(statusRow(statusText()));
    }

    /**
     * 无匹配时的状态行文案
     *
     * 与 Android 的 updateSkillsStatus 同顺序：加载中 → 失败（带原因）→
     * 服务端没有 skills → 有数据但过滤无匹配。
     */
    private String statusText() {
        if (loading) {
            return t("正在加载 skills…");
        }
        if (loadFailed) {
            return t("加载失败：{0}", lastError);
        }
        if (allSkills.isEmpty()) {
            return loaded ? t("服务端没有可用的 skill") : t("正在加载 skills…");
        }
        return t("没有匹配的 skill");
    }

    private Node buildRow(final Skill skill) {
        Label name = new Label(skill.getCommand());
        name.setStyle("-fx-font-family: monospace; -fx-font-weight: bold;"
                + " -fx-text-fill: #1565C0; -fx-font-size: 12px;");

        HBox row = new HBox(8, name);
        if (skill.builtin) {
            Label builtin = new Label(t("内置"));
            builtin.setStyle("-fx-text-fill: #888888; -fx-font-size: 10px;"
                    + " -fx-background-color: #E8E8E8; -fx-background-radius: 3;"
                    + " -fx-padding: 0 4 0 4;");
            row.getChildren().add(builtin);
        }
        if (!skill.description.isEmpty()) {
            Label desc = new Label(skill.description);
            desc.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");
            HBox.setHgrow(desc, Priority.ALWAYS);
            row.getChildren().add(desc);
        }
        row.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        row.setPadding(new Insets(2, 4, 2, 4));
        row.setStyle("-fx-cursor: hand;");
        row.setOnMouseClicked(e -> {
            hide();
            if (listener != null) {
                // 末尾留一个空格：写完命令即可继续输入参数，
                // 同时让输入框不再以 "/" 结尾，弹窗不会立刻又弹出来
                listener.onSkillPicked(skill.getCommand() + " ");
            }
        });
        return row;
    }

    private Node statusRow(String text) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setStyle("-fx-text-fill: #999999; -fx-font-size: 11px; -fx-padding: 4;");
        VBox box = new VBox(label);
        return box;
    }
}

