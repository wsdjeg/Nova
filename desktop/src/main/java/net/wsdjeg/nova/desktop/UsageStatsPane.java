package net.wsdjeg.nova.desktop;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    private static final String[] WINDOW_LABELS = {"最近 24 小时", "最近 7 天", "最近 30 天", "全部"};
    private static final String ALL = "*";
    private static final String ALL_LABEL = "全部";

    private final DesktopApp app;

    private final ComboBox<String> windowBox = new ComboBox<>();
    private final ComboBox<String> providerBox = new ComboBox<>();
    private final ComboBox<String> modelBox = new ComboBox<>();
    private final Button refreshButton = new Button("刷新");
    private final Button clearButton = new Button("清空统计");
    private final Label summaryLabel = new Label();
    private final Label statusLabel = new Label();
    private final ListView<Entry> list = new ListView<>();
    private final Label emptyLabel = new Label("该窗口内没有用量记录");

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

        windowBox.getItems().setAll(WINDOW_LABELS);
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

        providerBox.getItems().setAll(ALL_LABEL);
        providerBox.getSelectionModel().select(0);
        providerBox.setOnAction(e -> {
            if (suppressSelection) {
                return;
            }
            currentProvider = ALL_LABEL.equals(providerBox.getValue())
                    ? ALL : providerBox.getValue();
            rebuildModelBox(lastStats, ALL.equals(currentProvider) ? null : currentProvider);
            applyFilter();
        });

        modelBox.getItems().setAll(ALL_LABEL);
        modelBox.getSelectionModel().select(0);
        modelBox.setOnAction(e -> {
            if (suppressSelection) {
                return;
            }
            currentModel = ALL_LABEL.equals(modelBox.getValue())
                    ? ALL : modelBox.getValue();
            applyFilter();
        });

        refreshButton.setOnAction(e -> load());
        clearButton.setOnAction(e -> confirmClear());

        HBox top = new HBox(8, new Label("窗口"), windowBox, new Label("Provider"), providerBox,
                new Label("Model"), modelBox, refreshButton, clearButton);
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new Insets(0, 0, 6, 0));

        summaryLabel.setStyle("-fx-text-fill: #333333;");
        summaryLabel.setWrapText(true);
        statusLabel.setStyle("-fx-text-fill: #666666;");
        emptyLabel.setStyle("-fx-text-fill: #999999;");

        VBox head = new VBox(4, top, summaryLabel, statusLabel);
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
            statusLabel.setText("未配置账号（服务器地址 + API Key）");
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
        statusLabel.setText("正在加载用量统计…");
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
                statusLabel.setText("加载失败：" + error);
            }
        });
    }

    /** 数据加载后重建 Provider 下拉框（"全部" + 所有 provider），并重置筛选 */
    private void rebuildProviderBox(UsageStats stats) {
        suppressSelection = true;
        currentProvider = ALL;
        currentModel = ALL;
        List<String> names = new ArrayList<>();
        names.add(ALL_LABEL);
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
        names.add(ALL_LABEL);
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

        String windowLabel = WINDOW_LABELS[Math.max(0, Math.min(currentWindow, WINDOW_LABELS.length - 1))];
        if (entries.isEmpty()) {
            summaryLabel.setText(windowLabel + "：没有用量记录");
            return;
        }

        // 汇总用服务端 total_tokens 的累加值（= prompt + completion），
        // 不把输入输出再相加一遍，避免与服务器口径不一致时对不上
        StringBuilder sb = new StringBuilder();
        sb.append(windowLabel).append(" · ").append(entries.size()).append(" 条记录")
                .append(" · ").append(Session.formatTokens(totalRequests)).append(" 次请求")
                .append(" · ").append(Session.formatTokens(totalTokens)).append(" tokens")
                .append("（输入 ").append(Session.formatTokens(totalPrompt))
                .append(" / 输出 ").append(Session.formatTokens(totalCompletion)).append("）");
        // cached 为 0（例如该 provider 不用前缀缓存）时省略缓存段，
        // 避免在概要里出现没有信息量的 ⚡0%
        if (totalCached > 0) {
            sb.append("  ⚡ 缓存命中 ")
                    .append(Session.cacheHitPercent(totalPrompt, totalCached)).append("%");
        }
        summaryLabel.setText(sb.toString());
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
                "清空服务端的全部用量统计（total / hourly / daily 三层都会被删掉）？",
                ButtonType.OK, ButtonType.CANCEL);
        alert.setTitle("清空用量统计");
        alert.setHeaderText(null);
        if (app.mainWindow() != null) {
            alert.initOwner(app.mainWindow());
        }
        java.util.Optional<ButtonType> result = alert.showAndWait();
        if (result.isPresent() && result.get() == ButtonType.OK) {
            clearUsageStats();
        }
    }

    private void clearUsageStats() {
        apiClient.clearUsageStats(new ApiClient.ClearUsageStatsCallback() {
            @Override
            public void onSuccess() {
                statusLabel.setText("用量统计已清空");
                load();
            }

            @Override
            public void onError(String error) {
                statusLabel.setText("清空失败：" + error);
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

            Label requests = new Label(entry.record.getRequests() + " 次请求");
            requests.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");

            String tokens = Session.formatTokens(entry.record.getTotalTokens()) + " tokens";
            StringBuilder detail = new StringBuilder();
            detail.append("输入 ").append(Session.formatTokens(entry.record.getPromptTokens()))
                    .append(" / 输出 ").append(Session.formatTokens(entry.record.getCompletionTokens()));
            int hit = Session.cacheHitPercent(entry.record.getPromptTokens(),
                    entry.record.getCachedTokens());
            if (hit > 0) {
                detail.append("  ⚡ ").append(hit).append("%");
            }
            Label tokenLabel = new Label(tokens + "（" + detail + "）");
            tokenLabel.setStyle("-fx-text-fill: #666666; -fx-font-size: 11px;");

            VBox texts = new VBox(2, title, tokenLabel);
            HBox.setHgrow(texts, Priority.ALWAYS);

            HBox row = new HBox(8, texts, requests);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(4, 2, 4, 2));

            setText(null);
            setGraphic(row);
        }
    }
}

