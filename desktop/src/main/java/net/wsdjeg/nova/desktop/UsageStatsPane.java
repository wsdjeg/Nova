package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.Session;
import net.wsdjeg.nova.UsageRecord;
import net.wsdjeg.nova.UsageStats;

/**
 * 桌面端用量统计（对应 Android 的 UsageStatsActivity）
 *
 * 数据来源 GET /usage-stats，按 provider / model 两级聚合。界面分三块：
 * - 顶部：时间窗口（24h / 7d / 30d / 全部）+ 刷新 + 清空
 * - 概要：当前筛选后的汇总（请求数、总 tokens、输入 / 输出、缓存命中率）
 * - 列表：provider / model 一条，右侧是请求数与 token 明细
 *
 * 筛选（provider / model）在本地做，不重新请求服务端 —— 服务端只认时间窗口。
 * 窗口切到 24h 用 hours=24，7d / 30d 用 days=7 / 30，「全部」两者传 0。
 *
 * 概要里的缓存比例只算 prompt 中被前缀缓存服务的那部分；cached 为 0 时
 * 省略缓存段，避免出现没有信息量的「⚡0%」（与 Android 一致）。
 */
final class UsageStatsPane extends BorderPane {

    /** 时间窗口：与 Android 的 WINDOW_* 常量对应 */
    private static final int WINDOW_24H = 0;
    private static final int WINDOW_7D = 1;
    private static final int WINDOW_30D = 2;
    private static final int WINDOW_TOTAL = 3;

    /** 「全部」的协议侧占位值（不是文案，不翻译） */
    private static final String ALL = "*";

    /** 概要行字号与文字色（与原来的 Label 样式一致） */
    private static final double SUMMARY_FONT_SIZE = 12;
    private static final String SUMMARY_COLOR = "#333333";
    /** 列表第 2 行的文字色（token 明细 / 请求数） */
    private static final String DETAIL_COLOR = "#666666";

    private final DesktopApp app;

    private final ComboBox<String> windowBox = new ComboBox<>();
    private final ComboBox<String> providerBox = new ComboBox<>();
    private final ComboBox<String> modelBox = new ComboBox<>();
    private final Button refreshButton = new Button(t("刷新"));
    private final Button clearButton = new Button(t("清空统计"));
    /**
     * 概要行（TextFlow）
     *
     * 不用 Label 是因为缓存命中那段要在文字中间插一个 SVG 闪电
     * （{@link NovaIcons#BOLT}）—— `⚡` 字符在 JavaFX 上没有彩色 emoji 字形
     * （要么缺字、要么掉成黑白），和 Android 端的观感差太远。
     */
    private final javafx.scene.text.TextFlow summaryFlow =
            new javafx.scene.text.TextFlow();
    private final Label statusLabel = new Label();
    private final ListView<Entry> list = new ListView<>();
    private final Label emptyLabel = new Label(t("该窗口内没有用量记录"));

    /**
     * 窗口下拉框的展示文案（下标与 WINDOW_* 一一对应）
     *
     * 在构造时按当前语言算出来 —— 静态字段会在类第一次被碰到时初始化，
     * 万一早于 DesktopApp#start 的语言设置，文案就会是旧语言。放进实例字段就
     * 不可能早于面板创建。
     */
    private final String[] windowLabels = {
            t("最近 24 小时"), t("最近 7 天"), t("最近 30 天"), t("全部")
    };

    /** 下拉框里「全部」这一项的文案（也是判断是否选中的依据） */
    private final String allLabel = t("全部");

    private ApiClient apiClient;
    private UsageStats lastStats;
    private int currentWindow = WINDOW_TOTAL;
    private String currentProvider = ALL;
    private String currentModel = ALL;
    /** 重建下拉框时抑制监听器（否则每次 setAll 都会触发一次筛选 + 请求） */
    private boolean suppressSelection;

    /** 列表里的一行：provider / model / 记录 */
    private static final class Entry {
        final String title;
        final String provider;
        final String model;
        final UsageRecord record;

        Entry(String title, String provider, String model, UsageRecord record) {
            this.title = title;
            this.provider = provider;
            this.model = model;
            this.record = record;
        }
    }

    UsageStatsPane(DesktopApp app) {
        this.app = app;
        setPadding(new Insets(8));

        windowBox.getItems().setAll(windowLabels);
        windowBox.getSelectionModel().select(WINDOW_TOTAL);
        windowBox.setOnAction(e -> {
            if (suppressSelection) {
                return;
            }
            int idx = windowBox.getSelectionModel().getSelectedIndex();
            if (idx < 0 || idx == currentWindow) {
                return;
            }
            currentWindow = idx;
            load();
        });

        providerBox.getItems().setAll(allLabel);
        providerBox.getSelectionModel().select(0);
        providerBox.setOnAction(e -> {
            if (suppressSelection) {
                return;
            }
            currentProvider = allLabel.equals(providerBox.getValue())
                    ? ALL : providerBox.getValue();
            rebuildModelBox(lastStats, ALL.equals(currentProvider) ? null : currentProvider);
            applyFilter();
        });

        modelBox.getItems().setAll(allLabel);
        modelBox.getSelectionModel().select(0);
        modelBox.setOnAction(e -> {
            if (suppressSelection) {
                return;
            }
            currentModel = allLabel.equals(modelBox.getValue())
                    ? ALL : modelBox.getValue();
            applyFilter();
        });

        refreshButton.setOnAction(e -> load());
        clearButton.setOnAction(e -> confirmClear());

        HBox top = new HBox(8, new Label(t("窗口")), windowBox,
                new Label("Provider"), providerBox,
                new Label("Model"), modelBox, refreshButton, clearButton);
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new Insets(0, 0, 6, 0));

        summaryFlow.setLineSpacing(2);
        statusLabel.setStyle("-fx-text-fill: #666666;");
        emptyLabel.setStyle("-fx-text-fill: #999999;");

        VBox head = new VBox(4, top, summaryFlow, statusLabel);
        setTop(head);

        list.setCellFactory(view -> new EntryCell());
        list.setPlaceholder(emptyLabel);
        setCenter(list);
    }

    // ==================== 加载 ====================

    /** 按当前窗口拉取用量统计 */
    void load() {
        apiClient = app.apiClient();
        if (apiClient == null) {
            statusLabel.setText(t("未配置账号（服务器地址 + API Key）"));
            return;
        }
        int hours = 0;
        int days = 0;
        if (currentWindow == WINDOW_24H) {
            hours = 24;
        } else if (currentWindow == WINDOW_7D) {
            days = 7;
        } else if (currentWindow == WINDOW_30D) {
            days = 30;
        }
        statusLabel.setText(t("正在加载用量统计…"));
        apiClient.getUsageStats(hours, days, new ApiClient.UsageStatsCallback() {
            @Override
            public void onSuccess(UsageStats stats) {
                lastStats = stats;
                rebuildProviderBox(stats);
                applyFilter();
                statusLabel.setText("");
            }

            @Override
            public void onError(String error) {
                statusLabel.setText(t("加载失败：{0}", error));
            }
        });
    }

    /** 数据加载后重建 Provider 下拉框（"全部" + 所有 provider），并重置筛选 */
    private void rebuildProviderBox(UsageStats stats) {
        suppressSelection = true;
        currentProvider = ALL;
        currentModel = ALL;
        List<String> names = new ArrayList<>();
        names.add(allLabel);
        if (stats != null) {
            names.addAll(stats.getStats().keySet());
        }
        providerBox.getItems().setAll(names);
        providerBox.getSelectionModel().select(0);
        suppressSelection = false;
        rebuildModelBox(stats, null);
    }

    /**
     * 按 provider 筛选重建 Model 下拉框
     *
     * @param provider null 表示「全部」（把所有 provider 的 model 去重）
     */
    private void rebuildModelBox(UsageStats stats, String provider) {
        suppressSelection = true;
        currentModel = ALL;
        Map<String, Boolean> seen = new LinkedHashMap<>();
        if (stats != null) {
            for (Map.Entry<String, Map<String, UsageRecord>> entry
                    : stats.getStats().entrySet()) {
                if (provider != null && !provider.equals(entry.getKey())) {
                    continue;
                }
                for (String model : entry.getValue().keySet()) {
                    seen.put(model, Boolean.TRUE);
                }
            }
        }
        List<String> names = new ArrayList<>();
        names.add(allLabel);
        names.addAll(seen.keySet());
        modelBox.getItems().setAll(names);
        modelBox.getSelectionModel().select(0);
        suppressSelection = false;
    }

    // ==================== 本地筛选与展示 ====================

    /** 按当前 provider / model 筛选并刷新列表与概要 */
    private void applyFilter() {
        List<Entry> entries = new ArrayList<>();
        long totalRequests = 0;
        long totalTokens = 0;
        long totalPrompt = 0;
        long totalCompletion = 0;
        long totalCached = 0;

        if (lastStats != null) {
            for (Map.Entry<String, Map<String, UsageRecord>> providerEntry
                    : lastStats.getStats().entrySet()) {
                String provider = providerEntry.getKey();
                if (!ALL.equals(currentProvider) && !currentProvider.equals(provider)) {
                    continue;
                }
                for (Map.Entry<String, UsageRecord> modelEntry
                        : providerEntry.getValue().entrySet()) {
                    String model = modelEntry.getKey();
                    if (!ALL.equals(currentModel) && !currentModel.equals(model)) {
                        continue;
                    }
                    UsageRecord record = modelEntry.getValue();
                    // 未筛 provider 时显示 "provider / model"，筛了只显示 model
                    String title = ALL.equals(currentProvider) ? provider + " / " + model : model;
                    entries.add(new Entry(title, provider, model, record));
                    totalRequests += record.getRequests();
                    totalTokens += record.getTotalTokens();
                    totalPrompt += record.getPromptTokens();
                    totalCompletion += record.getCompletionTokens();
                    totalCached += record.getCachedTokens();
                }
            }
        }

        list.getItems().setAll(entries);
        emptyLabel.setVisible(entries.isEmpty());

        String windowLabel = windowLabels[
                Math.max(0, Math.min(currentWindow, windowLabels.length - 1))];
        summaryFlow.getChildren().clear();
        if (entries.isEmpty()) {
            summaryFlow.getChildren().add(NovaIcons.text(
                    t("{0}：没有用量记录", windowLabel), SUMMARY_FONT_SIZE,
                    SUMMARY_COLOR));
            return;
        }

        // 汇总用服务端 total_tokens 的累加值（= prompt + completion），
        // 不把输入输出再相加一遍，避免与服务器口径不一致时对不上
        StringBuilder sb = new StringBuilder();
        sb.append(windowLabel).append(" · ")
                .append(t("{0} 条记录", entries.size())).append(" · ")
                .append(t("{0} 次请求", Session.formatTokens(totalRequests))).append(" · ")
                .append(Session.formatTokens(totalTokens)).append(" tokens")
                .append(t("（输入 {0} / 输出 {1}）",
                        Session.formatTokens(totalPrompt),
                        Session.formatTokens(totalCompletion)));
        summaryFlow.getChildren().add(
                NovaIcons.text(sb.toString(), SUMMARY_FONT_SIZE, SUMMARY_COLOR));

        // cached 为 0（例如该 provider 不用前缀缓存）时省略缓存段，
        // 避免在概要里出现没有信息量的「⚡0%」。闪电是 SVG（NovaIcons.BOLT）——
        // JavaFX 没有彩色 emoji 字体，`⚡` 只会掉成黑白方块
        if (totalCached > 0) {
            summaryFlow.getChildren().add(
                    NovaIcons.text("  ", SUMMARY_FONT_SIZE, SUMMARY_COLOR));
            summaryFlow.getChildren().add(
                    NovaIcons.of(NovaIcons.BOLT, 12, NovaIcons.CACHE_BOLT_COLOR));
            summaryFlow.getChildren().add(NovaIcons.text(
                    " " + t("缓存命中 {0}%",
                            Session.cacheHitPercent(totalPrompt, totalCached)),
                    SUMMARY_FONT_SIZE, SUMMARY_COLOR));
        }
    }

    // ==================== 清空 ====================

    private void confirmClear() {
        if (apiClient == null) {
            apiClient = app.apiClient();
        }
        if (apiClient == null) {
            return;
        }
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                t("清空服务端的全部用量统计（total / hourly / daily 三层都会被删掉）？"),
                ButtonType.OK, ButtonType.CANCEL);
        alert.setTitle(t("清空用量统计"));
        alert.setHeaderText(null);
        if (app.mainWindow() != null) {
            alert.initOwner(app.mainWindow());
        }
        Optional<ButtonType> result = alert.showAndWait();
        if (result.isPresent() && result.get() == ButtonType.OK) {
            clearUsageStats();
        }
    }

    private void clearUsageStats() {
        apiClient.clearUsageStats(new ApiClient.ClearUsageStatsCallback() {
            @Override
            public void onSuccess() {
                statusLabel.setText(t("用量统计已清空"));
                load();
            }

            @Override
            public void onError(String error) {
                statusLabel.setText(t("清空失败：{0}", error));
            }
        });
    }

    // ==================== 列表单元格 ====================

    /** 一行：provider / model + 请求数 + token 明细（输入 / 输出 / 缓存命中） */
    private static final class EntryCell extends ListCell<Entry> {

        @Override
        protected void updateItem(Entry entry, boolean empty) {
            super.updateItem(entry, empty);
            if (empty || entry == null) {
                setText(null);
                setGraphic(null);
                return;
            }
            Label title = new Label(entry.title);
            title.setStyle("-fx-font-weight: bold;");

            Label requests = new Label(t("{0} 次请求", entry.record.getRequests()));
            requests.setStyle("-fx-text-fill: " + DETAIL_COLOR + "; -fx-font-size: 11px;");

            // 第 2 行是 TextFlow：缓存命中率前面要夹一个 SVG 闪电
            // （`⚡` 字符在 JavaFX 上没有彩色字形，见 NovaIcons）
            javafx.scene.text.TextFlow tokenFlow = new javafx.scene.text.TextFlow();
            tokenFlow.setLineSpacing(2);
            tokenFlow.getChildren().add(NovaIcons.text(
                    t("{0} tokens（输入 {1} / 输出 {2}）",
                            Session.formatTokens(entry.record.getTotalTokens()),
                            Session.formatTokens(entry.record.getPromptTokens()),
                            Session.formatTokens(entry.record.getCompletionTokens())),
                    11, DETAIL_COLOR));
            int hit = Session.cacheHitPercent(entry.record.getPromptTokens(),
                    entry.record.getCachedTokens());
            if (hit > 0) {
                tokenFlow.getChildren().add(NovaIcons.text("  ", 11, DETAIL_COLOR));
                tokenFlow.getChildren().add(
                        NovaIcons.of(NovaIcons.BOLT, 11, NovaIcons.CACHE_BOLT_COLOR));
                tokenFlow.getChildren().add(
                        NovaIcons.text(" " + hit + "%", 11, DETAIL_COLOR));
            }

            VBox texts = new VBox(2, title, tokenFlow);
            HBox.setHgrow(texts, Priority.ALWAYS);

            HBox row = new HBox(8, texts, requests);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(4, 2, 4, 2));

            setText(null);
            setGraphic(row);
        }
    }
}

