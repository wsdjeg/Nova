package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import javafx.util.StringConverter;

import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.AsrCapabilities;
import net.wsdjeg.nova.AsrEngine;
import net.wsdjeg.nova.Provider;
import net.wsdjeg.nova.ProviderQuota;
import net.wsdjeg.nova.Session;

/**
 * 会话设置面板（桌面端）
 *
 * 对应 Android 端 SessionSettingsActivity，字段与规则逐条对齐：
 * - 标题 / cwd / 上传路径（上传路径是本地偏好，直接落盘，不走 API）
 * - provider + model：数据里存的是模块名，渲染换成 display_name；模型列表为空时
 *   显示占位项，此时保存只提交 provider，由服务端自动选模型，成功后再回读
 * - 思考强度：PUT /session/:id/reasoning，空串 = 清除（回落 provider 默认）
 * - 每会话 ASR 引擎：只在 GET /asr 的 engine_override=true 时显示整节；服务端回传的
 *   引擎不在清单里时追加到末尾并保留，不静默改成"默认"
 * - 订阅配额：进入页面按当前 provider 拉一次，切换 provider 强制重拉（force=true）
 *   并丢弃过期结果；supported=false / 404 整块隐藏，不报错
 * - 集成桥接：GET/PUT/DELETE /session/:id/bridge
 * - Token 用量：只读显示（总量为 0 时整块隐藏）
 *
 * 保存沿用 Android 的 pendingCalls 计数器：多个 PUT 并发，全部归零才收尾；
 * 404 / not supported 视为"旧版服务端不支持该端点"，不阻断其它设置。
 */
final class SessionSettingsPane extends VBox {

    /** 保存完成后的回调（DesktopApp 用它在会话列表里刷新这一行） */
    interface Listener {
        void onSaved(Session session);
    }

    /** 思考强度：UI 文案与 API 取值一一对应，顺序不能乱 */
    private static final String[] EFFORT_TOKENS = {"", "low", "medium", "high"};

    private static final String[] BRIDGE_PLATFORMS = {
            "discord", "dingtalk", "lark", "slack", "telegram", "wecom", "weixin"
    };

    /** Token 用量行文字色（与其它只读提示同一档灰） */
    private static final String USAGE_TEXT_COLOR = "#666666";

    private final DesktopApp app;
    private final Session session;
    private final Listener listener;

    /**
     * 思考强度的展示文案（下标与 EFFORT_TOKENS 一一对应）
     *
     * 只有第 0 项（清除 = 用 provider 默认深度）是给人看的字；low / medium / high
     * 是 PUT /session/:id/reasoning 的取值，不能翻译。放在实例字段里是因为
     * 静态字段可能早于 DesktopApp#start 的语言设置初始化。
     */
    private final String[] effortLabels = {
            t("默认"), "low", "medium", "high"
    };

    /** 模型列表延迟加载时的占位项（保存时视为"未指定 model"） */
    private final String modelsLoading = t("模型加载中…");

    private final TextField titleField = new TextField();
    private final TextField cwdField = new TextField();
    private final TextField uploadPathField = new TextField();

    private final ComboBox<String> providerBox = new ComboBox<>();
    private final ComboBox<String> modelBox = new ComboBox<>();
    private final ComboBox<String> effortBox = new ComboBox<>();
    private final ComboBox<String> asrEngineBox = new ComboBox<>();

    private final VBox asrEngineRow = new VBox(4);
    private final VBox quotaBox = new VBox(4);
    private final VBox bridgeBox = new VBox(4);
    private final QuotaCard quotaCard = new QuotaCard();

    /**
     * Token 用量行（只读）
     *
     * 用 TextFlow 而不是 Label：缓存命中那段要在文字中间插一个 SVG 闪电
     * （JavaFX 没有彩色 emoji 字体，`⚡` 会掉成黑白字形），Label 里塞不进节点。
     */
    private final javafx.scene.text.TextFlow usageLabel =
            new javafx.scene.text.TextFlow();
    private final Label statusLabel = new Label();
    private final Button saveButton = new Button(t("保存"));

    /** 配额手动刷新（force=true 跳过服务端 60s TTL） */
    private final Button quotaRefreshButton = new Button(t("刷新"));

    private ApiClient apiClient;

    // 服务端当前值（保存时与它们比较，判断哪些字段需要发请求）
    private String originalProvider = "";
    private String originalModel = "";
    private String originalCwd = "";
    private String originalTitle = "";
    private String originalUploadPath = "";
    private String originalEffort = "";
    private String originalAsrEngine = "";

    private final Map<String, List<String>> providerModels = new HashMap<>();
    private final List<String> providerNames = new ArrayList<>();
    private final List<String> modelNames = new ArrayList<>();

    /** ASR 引擎候选：下标 0 恒为 ""（跟随服务端默认），其余来自 GET /asr */
    private final List<String> asrEngineNames = new ArrayList<>();
    private AsrCapabilities asrCapabilities;

    private final List<String> bridges = new ArrayList<>();

    /** 当前正在查询配额的 provider（迟到的响应用它判过期） */
    private String quotaProvider;

    /**
     * refreshing 状态下的短延迟重试
     *
     * 服务端是异步拉上游的，首次请求经常回 refreshing=true 且 meters=null：
     * 这不是错误，稍后重试一次就能拿到数值。重试次数有上限（
     * QUOTA_RETRY_MAX），避免上游长期不可用时无限轮询。
     */
    private static final long QUOTA_RETRY_DELAY_MS = 1200L;
    private static final int QUOTA_RETRY_MAX = 4;
    private Timeline quotaRetryTimeline;
    private int quotaRetryCount;

    // 本次保存的目标值：5 个 PUT 并发，回调里统一从这些字段收尾
    private String pendingProvider = "";
    private String pendingModel = "";
    private boolean pendingModelAutoSelect = false;
    private String pendingCwd = "";
    private String pendingTitle = "";
    private String pendingEffort = "";
    private String pendingAsrEngine = "";

    private boolean initializingProvider = false;
    private boolean providerLoaded = false;
    private int pendingCalls = 0;
    private boolean saveFailed = false;

    SessionSettingsPane(DesktopApp app, Session session, Listener listener) {
        super(10);
        this.app = app;
        this.session = session;
        this.listener = listener;

        setPadding(new Insets(12));
        setPrefWidth(540);

        statusLabel.setWrapText(true);
        statusLabel.setStyle("-fx-text-fill: #666666;");

        saveButton.setOnAction(e -> save());

        // 配额区块：标题行（计量 + 刷新按钮）+ 卡片本体
        // 刷新按钮走 force=true 跳过服务端的 60s TTL，用户主动要求时才重取
        Label quotaTitle = new Label(t("账户计量"));
        quotaTitle.setStyle("-fx-font-weight: bold;");
        quotaRefreshButton.setText(t("刷新"));
        quotaRefreshButton.setStyle("-fx-font-size: 10px; -fx-padding: 0 6 0 6;");
        quotaRefreshButton.setOnAction(e -> {
            String provider = providerBox.getValue();
            if (provider == null || provider.isEmpty()) {
                return;
            }
            // 用户主动刷新：重置重试计数，并以 force=true 跳过服务端 TTL
            quotaRetryCount = 0;
            loadQuota(provider, true);
        });
        Region quotaSpacer = new Region();
        HBox.setHgrow(quotaSpacer, Priority.ALWAYS);
        HBox quotaHeader = new HBox(6, quotaTitle, quotaSpacer, quotaRefreshButton);
        quotaHeader.setAlignment(Pos.CENTER_LEFT);

        quotaBox.getChildren().addAll(quotaHeader, quotaCard);
        hide(quotaBox);
        hide(asrEngineRow);
        hide(usageLabel);

        getChildren().addAll(buildForm(), usageLabel, quotaBox, asrEngineRow, bridgeBox,
                new HBox(8, saveButton), statusLabel);

        if (session != null) {
            populateFromSession(session);
        }
    }

    // ==================== 布局 ====================

    private ScrollPane buildForm() {
        GridPane grid = new GridPane();
        grid.setHgap(8);
        grid.setVgap(8);

        titleField.setPromptText(t("会话标题"));
        cwdField.setPromptText(t("工作目录（cwd）"));
        uploadPathField.setPromptText(t("例如：images/"));

        providerBox.setMaxWidth(Double.MAX_VALUE);
        modelBox.setMaxWidth(Double.MAX_VALUE);
        effortBox.setMaxWidth(Double.MAX_VALUE);
        asrEngineBox.setMaxWidth(Double.MAX_VALUE);

        effortBox.getItems().setAll(Arrays.asList(effortLabels));
        effortBox.getSelectionModel().select(0);

        // provider 的数据是模块名，渲染换成 display_name（模块名始终是主键：
        // 它才是 PUT /session/:id/provider 与 GET /quota?provider= 的取值）
        providerBox.setConverter(new StringConverter<String>() {
            @Override
            public String toString(String name) {
                if (name == null || name.isEmpty()) {
                    return "";
                }
                if (app.settings() == null) {
                    return name;
                }
                return app.settings().getProviderDisplayName(accountId(), name);
            }

            @Override
            public String fromString(String label) {
                return label;
            }
        });
        providerBox.setOnAction(e -> {
            if (!providerLoaded || initializingProvider) {
                return;
            }
            String selected = providerBox.getValue();
            if (selected == null || selected.isEmpty()) {
                return;
            }
            // 用户手动切换 provider：model 列表跟着换，配额也按新 provider 强制重拉
            updateModelBox(selected, null);
            loadQuota(selected, true);
        });

        asrEngineBox.setConverter(new StringConverter<String>() {
            @Override
            public String toString(String name) {
                if (name == null || name.isEmpty()) {
                    return t("跟随服务端默认");
                }
                AsrEngine engine = asrCapabilities != null
                        ? asrCapabilities.findEngine(name) : null;
                if (engine == null) {
                    return name;
                }
                String label = engine.getDisplayName();
                return engine.isAvailable() ? label : label + t("（不可用）");
            }

            @Override
            public String fromString(String label) {
                return label;
            }
        });

        int row = 0;
        grid.add(new Label(t("会话 ID")), 0, row);
        Label idLabel = new Label(session != null ? session.getSessionId() : "");
        idLabel.setStyle("-fx-font-family: monospace; -fx-text-fill: #666666;");
        // 会话 ID 是请求其它接口 / 排障时要复制的值，给一个一键复制
        Button copyIdButton = new Button(t("复制"));
        copyIdButton.setStyle("-fx-font-size: 10px; -fx-padding: 0 6 0 6;");
        copyIdButton.setTooltip(new Tooltip(t("复制会话 ID")));
        copyIdButton.setOnAction(e -> {
            String id = session != null ? session.getSessionId() : "";
            if (id == null || id.isEmpty()) {
                statusLabel.setText(t("会话 ID 为空"));
                return;
            }
            ClipboardContent content = new ClipboardContent();
            content.putString(id);
            Clipboard.getSystemClipboard().setContent(content);
            statusLabel.setText(t("已复制会话 ID"));
        });
        HBox idRow = new HBox(6, idLabel, copyIdButton);
        idRow.setAlignment(Pos.CENTER_LEFT);
        grid.add(idRow, 1, row++);

        grid.add(new Label(t("标题")), 0, row);
        grid.add(titleField, 1, row++);

        grid.add(new Label("cwd"), 0, row);
        grid.add(cwdField, 1, row++);

        grid.add(new Label(t("上传路径")), 0, row);
        grid.add(uploadPathField, 1, row++);

        grid.add(new Label("Provider"), 0, row);
        grid.add(providerBox, 1, row++);

        grid.add(new Label("Model"), 0, row);
        grid.add(modelBox, 1, row++);

        grid.add(new Label(t("思考强度")), 0, row);
        grid.add(effortBox, 1, row++);

        GridPane.setHgrow(titleField, Priority.ALWAYS);
        GridPane.setHgrow(cwdField, Priority.ALWAYS);
        GridPane.setHgrow(uploadPathField, Priority.ALWAYS);
        GridPane.setHgrow(providerBox, Priority.ALWAYS);
        GridPane.setHgrow(modelBox, Priority.ALWAYS);
        GridPane.setHgrow(effortBox, Priority.ALWAYS);

        asrEngineRow.getChildren().addAll(new Label(t("ASR 引擎")), asrEngineBox);

        renderBridges();

        ScrollPane scroll = new ScrollPane(grid);
        scroll.setFitToWidth(true);
        scroll.setPrefHeight(300);
        return scroll;
    }

    private String accountId() {
        return session != null && session.getAccountId() != null ? session.getAccountId() : "";
    }

    private void populateFromSession(Session s) {
        originalProvider = s.getProvider() != null ? s.getProvider() : "";
        originalModel = s.getModel() != null ? s.getModel() : "";
        originalCwd = s.getCwd() != null ? s.getCwd() : "";
        originalTitle = s.getTitle() != null ? s.getTitle() : "";
        originalEffort = s.getReasoningEffort() != null ? s.getReasoningEffort() : "";
        originalAsrEngine = s.getAsrEngine() != null ? s.getAsrEngine() : "";

        titleField.setText(originalTitle);
        cwdField.setText(originalCwd);

        String uploadPath = app.settings() != null
                ? app.settings().getDefaultUploadPath(s.getSessionId()) : "";
        uploadPathField.setText(uploadPath != null ? uploadPath : "");
        originalUploadPath = uploadPath != null ? uploadPath : "";

        setEffortSelection(originalEffort);
        updateUsageLabel(s);
    }

    // ==================== 加载 ====================

    /** 拉取会话最新信息（服务器为准），随后加载 provider / bridge / ASR 能力 */
    void load() {
        apiClient = app.apiClient();
        if (apiClient == null || session == null
                || session.getSessionId() == null || session.getSessionId().isEmpty()) {
            statusLabel.setText(t("未配置账号或会话为空"));
            return;
        }
        statusLabel.setText(t("加载会话信息…"));
        apiClient.getSession(session.getSessionId(), accountId(), new ApiClient.SessionCallback() {
            @Override
            public void onSuccess(Session fresh) {
                originalProvider = fresh.getProvider() != null ? fresh.getProvider() : "";
                originalModel = fresh.getModel() != null ? fresh.getModel() : "";
                originalCwd = fresh.getCwd() != null ? fresh.getCwd() : "";
                originalTitle = fresh.getTitle() != null ? fresh.getTitle() : "";
                originalEffort = fresh.getReasoningEffort() != null
                        ? fresh.getReasoningEffort() : "";
                originalAsrEngine = fresh.getAsrEngine() != null ? fresh.getAsrEngine() : "";

                titleField.setText(originalTitle);
                cwdField.setText(originalCwd);
                setEffortSelection(originalEffort);
                updateUsageLabel(fresh);

                // 回写本地缓存，列表页能立刻看到最新值
                if (app.sessionStore() != null) {
                    Session cached = app.sessionStore().getSession(fresh.getSessionId());
                    if (cached != null) {
                        cached.setProvider(originalProvider);
                        cached.setModel(originalModel);
                        cached.setCwd(originalCwd);
                        cached.setTitle(originalTitle);
                        cached.setReasoningEffort(originalEffort);
                        cached.setAsrEngine(originalAsrEngine);
                        cached.setUsageTotalTokens(fresh.getUsageTotalTokens());
                        cached.setUsagePromptTokens(fresh.getUsagePromptTokens());
                        cached.setUsageCompletionTokens(fresh.getUsageCompletionTokens());
                        cached.setUsageCachedTokens(fresh.getUsageCachedTokens());
                        app.sessionStore().updateSession(cached);
                    }
                }
                statusLabel.setText("");
                loadProviders();
                loadBridges();
                loadAsrCapabilities();
            }

            @Override
            public void onError(String error) {
                statusLabel.setText(t("会话信息加载失败：{0}", error));
                loadProviders();
                loadBridges();
                loadAsrCapabilities();
            }
        });
    }

    /**
     * Token 用量（只读）
     *
     * 总量为 0 时整块隐藏（新会话或服务端未返回数据）；缓存命中为 0 时不显示
     * 命中率，不伪造数值。
     *
     * 这一行是 TextFlow：缓存命中那段要夹一个 SVG 闪电（{@link NovaIcons#BOLT}），
     * Label 里塞不进节点，而 `⚡` 字符在 JavaFX 上没有彩色字形。
     */
    private void updateUsageLabel(Session s) {
        usageLabel.getChildren().clear();
        if (s == null || s.getUsageTotalTokens() <= 0) {
            hide(usageLabel);
            return;
        }
        usageLabel.setLineSpacing(2);
        usageLabel.getChildren().add(NovaIcons.text(
                t("Token 用量：{0}（输入 {1} / 输出 {2}）",
                        Session.formatTokens(s.getUsageTotalTokens()),
                        Session.formatTokens(s.getUsagePromptTokens()),
                        Session.formatTokens(s.getUsageCompletionTokens())),
                11, USAGE_TEXT_COLOR));
        if (s.getUsageCachedTokens() > 0) {
            usageLabel.getChildren().add(NovaIcons.text("  ", 11, USAGE_TEXT_COLOR));
            usageLabel.getChildren().add(
                    NovaIcons.of(NovaIcons.BOLT, 11, NovaIcons.CACHE_BOLT_COLOR));
            usageLabel.getChildren().add(NovaIcons.text(
                    " " + t("缓存命中 {0}%", s.getUsageCacheHitPercent()),
                    11, USAGE_TEXT_COLOR));
        }
        usageLabel.setStyle("-fx-text-fill: " + USAGE_TEXT_COLOR + "; -fx-font-size: 11px;");
        usageLabel.setVisible(true);
        usageLabel.setManaged(true);
    }

    private void loadProviders() {
        statusLabel.setText(t("加载 provider 列表…"));
        apiClient.getProviders(new ApiClient.ProvidersCallback() {
            @Override
            public void onSuccess(List<Provider> providers) {
                statusLabel.setText("");
                providerNames.clear();
                providerModels.clear();
                for (Provider p : providers) {
                    providerNames.add(p.name);
                    providerModels.put(p.name, p.models);
                }
                // 顺手刷新该账号的展示名缓存（与 Android 端 SVSessionSettingsActivity 一致）
                if (app.settings() != null) {
                    app.settings().saveProviderDisplayNames(accountId(),
                            Provider.toDisplayNameMap(providers));
                }
                initializingProvider = true;
                if (!originalProvider.isEmpty() && !providerNames.contains(originalProvider)) {
                    providerNames.add(0, originalProvider);
                }
                providerBox.getItems().setAll(providerNames);
                if (!originalProvider.isEmpty()) {
                    providerBox.setValue(originalProvider);
                    updateModelBox(originalProvider, originalModel);
                } else if (!providerNames.isEmpty()) {
                    providerBox.setValue(providerNames.get(0));
                    updateModelBox(providerNames.get(0), null);
                }
                initializingProvider = false;
                providerLoaded = true;
                loadQuota(providerBox.getValue(), false);
            }

            @Override
            public void onError(String error) {
                statusLabel.setText(t("provider 列表加载失败：{0}", error));
                providerNames.clear();
                if (!originalProvider.isEmpty()) {
                    providerNames.add(originalProvider);
                }
                initializingProvider = true;
                providerBox.getItems().setAll(providerNames);
                if (!originalProvider.isEmpty()) {
                    providerBox.setValue(originalProvider);
                }
                initializingProvider = false;
                providerLoaded = true;
                // providers 加载失败不影响配额：配额只需要 provider 名字
                loadQuota(providerBox.getValue(), false);
            }
        });
    }

    /**
     * 更新 model 下拉框
     *
     * 服务端模型列表延迟加载：列表为空时显示占位项（不拦截保存，只是保存时
     * 不指定 model，由服务端选第一个可用模型，成功后再回读）。
     */
    private void updateModelBox(String provider, String selectModel) {
        modelNames.clear();
        List<String> models = providerModels.get(provider);
        if (models != null) {
            modelNames.addAll(models);
        }
        if (modelNames.isEmpty()) {
            if (selectModel != null && !selectModel.isEmpty()) {
                modelNames.add(selectModel);
                refreshModelItems(selectModel);
            } else {
                modelNames.add(modelsLoading);
                refreshModelItems(modelsLoading);
            }
            return;
        }
        if (selectModel != null && !selectModel.isEmpty() && !modelNames.contains(selectModel)) {
            modelNames.add(0, selectModel);
        }
        refreshModelItems(selectModel != null && !selectModel.isEmpty()
                ? selectModel : modelNames.get(0));
    }

    private void refreshModelItems(String select) {
        modelBox.getItems().setAll(modelNames);
        if (select != null && modelNames.contains(select)) {
            modelBox.setValue(select);
        } else if (!modelNames.isEmpty()) {
            modelBox.setValue(modelNames.get(0));
        }
    }

    // ==================== 订阅配额（GET /quota） ====================

    /**
     * 拉取并渲染某个 provider 的配额快照
     *
     * 三个时机调用：进入本页（当前 provider）、用户切换 provider、
     * 用户点「刷新」（那时 force=true 跳过服务端的 60s TTL）。
     * 响应迟到时按 quotaProvider 判过期，过期结果直接丢弃，不覆盖当前界面。
     */
    private void loadQuota(String provider, boolean force) {
        if (apiClient == null || provider == null || provider.isEmpty()) {
            hide(quotaBox);
            return;
        }
        // 换 provider（或用户手动刷新）时重置重试计数：
        // 否则上一个 provider 用掉的重试名额会让新 provider 一次都不重试
        if (force || !provider.equals(quotaProvider)) {
            quotaRetryCount = 0;
            cancelQuotaRetry();
        }
        quotaProvider = provider;
        quotaBox.setVisible(true);
        quotaBox.setManaged(true);
        quotaCard.showStatus(t("配额加载中…"));

        apiClient.getQuota(provider, force, new ApiClient.QuotaCallback() {
            @Override
            public void onSuccess(Map<String, ProviderQuota> quotas) {
                if (!provider.equals(quotaProvider)) {
                    return;
                }
                ProviderQuota quota = quotas.get(provider);
                if (quota == null || !quota.isSupported()) {
                    // 服务端未声明 usage / balance：整块隐藏，不当成错误
                    cancelQuotaRetry();
                    hide(quotaBox);
                    return;
                }
                // 服务端异步拉上游：首次常回 refreshing=true 且还没有数值，
                // 这不是错误 —— 短延迟再问一次（次数有上限，不无限轮询）
                if (quota.isRefreshing() && !quota.hasData()
                        && quotaRetryCount < QUOTA_RETRY_MAX) {
                    quotaRetryCount++;
                    quotaCard.showStatus(t("配额加载中…（服务端正在刷新）"));
                    scheduleQuotaRetry(provider);
                    return;
                }
                cancelQuotaRetry();
                quotaCard.render(quota);
            }

            @Override
            public void onError(String error) {
                if (!provider.equals(quotaProvider)) {
                    return;
                }
                cancelQuotaRetry();
                if (error != null && error.contains("404")) {
                    // 旧版服务端没有 /quota：不显示配额区块，避免误报错误
                    hide(quotaBox);
                    return;
                }
                quotaCard.showStatus(t("配额拉取失败"));
            }
        });
    }

    /**
     * 安排一次配额重试（refreshing 状态专用）
     *
     * 重试用 force=false：服务端 60s TTL 之内它自己会继续异步刷新，
     * 客户端不该每 1.2s 就强推上游一次（force=true 只留给用户手动点刷新）。
     */
    private void scheduleQuotaRetry(String provider) {
        cancelQuotaRetry();
        quotaRetryTimeline = new Timeline(new KeyFrame(
                Duration.millis(QUOTA_RETRY_DELAY_MS), e -> {
                    if (provider != null && provider.equals(quotaProvider)) {
                        loadQuota(provider, false);
                    }
                }));
        quotaRetryTimeline.setCycleCount(1);
        quotaRetryTimeline.play();
    }

    private void cancelQuotaRetry() {
        if (quotaRetryTimeline != null) {
            quotaRetryTimeline.stop();
            quotaRetryTimeline = null;
        }
    }

    // ==================== 集成桥接 ====================

    private void loadBridges() {
        if (apiClient == null) {
            renderBridges();
            return;
        }
        apiClient.getBridges(session.getSessionId(), new ApiClient.BridgesCallback() {
            @Override
            public void onSuccess(List<String> list) {
                bridges.clear();
                bridges.addAll(list);
                renderBridges();
            }

            @Override
            public void onError(String error) {
                renderBridges();
            }
        });
    }

    private void renderBridges() {
        bridgeBox.getChildren().clear();

        ComboBox<String> platformBox = new ComboBox<>();
        platformBox.getItems().setAll(Arrays.asList(BRIDGE_PLATFORMS));
        platformBox.getSelectionModel().select(0);

        Button addButton = new Button(t("绑定"));
        addButton.setOnAction(e -> {
            String platform = platformBox.getValue();
            if (platform == null || apiClient == null) {
                return;
            }
            if (bridges.contains(platform)) {
                statusLabel.setText(t("该平台已绑定：{0}", platform));
                return;
            }
            doBridge(platform);
        });

        Button clearButton = new Button(t("解绑全部"));
        clearButton.setDisable(bridges.isEmpty());
        clearButton.setOnAction(e -> doUnbridgeAll());

        bridgeBox.getChildren().addAll(
                new Label(t("集成桥接")),
                new HBox(8, platformBox, addButton, clearButton));

        for (String platform : bridges) {
            Label name = new Label(platform);
            Button remove = new Button(t("解绑"));
            remove.setOnAction(e -> doUnbridge(platform));
            HBox row = new HBox(8, name, remove);
            row.setAlignment(Pos.CENTER_LEFT);
            bridgeBox.getChildren().add(row);
        }
        if (bridges.isEmpty()) {
            Label empty = new Label(t("（尚无绑定）"));
            empty.setStyle("-fx-text-fill: #999999;");
            bridgeBox.getChildren().add(empty);
        }
    }

    private void doBridge(String platform) {
        if (apiClient == null) {
            return;
        }
        apiClient.bridgeIntegration(session.getSessionId(), platform,
                new ApiClient.BridgeCallback() {
                    @Override
                    public void onSuccess(String resultPlatform) {
                        if (!bridges.contains(resultPlatform)) {
                            bridges.add(resultPlatform);
                        }
                        renderBridges();
                        statusLabel.setText(t("已绑定：{0}", resultPlatform));
                    }

                    @Override
                    public void onError(String error) {
                        statusLabel.setText(t("绑定失败：{0}", error));
                    }
                });
    }

    private void doUnbridge(String platform) {
        if (apiClient == null) {
            return;
        }
        apiClient.unbridgeIntegration(session.getSessionId(), platform,
                new ApiClient.UpdateSessionCallback() {
                    @Override
                    public void onSuccess() {
                        bridges.remove(platform);
                        renderBridges();
                        statusLabel.setText(t("已解绑：{0}", platform));
                    }

                    @Override
                    public void onError(String error) {
                        statusLabel.setText(t("解绑失败：{0}", error));
                    }
                });
    }

    private void doUnbridgeAll() {
        if (apiClient == null || bridges.isEmpty()) {
            return;
        }
        apiClient.unbridgeAll(session.getSessionId(), new ApiClient.UpdateSessionCallback() {
            @Override
            public void onSuccess() {
                bridges.clear();
                renderBridges();
                statusLabel.setText(t("已解绑全部集成"));
            }

            @Override
            public void onError(String error) {
                statusLabel.setText(t("解绑失败：{0}", error));
            }
        });
    }

    // ==================== 每会话 ASR 引擎 ====================

    /**
     * 拉取服务端 ASR 能力清单，据 engine_override 决定是否显示选择器
     *
     * 旧版服务端没有该端点（404），或 engine_override=false（服务端忽略 ?engine=）时
     * 整节保持隐藏：选了也不生效，不该给用户假的控制力。
     */
    private void loadAsrCapabilities() {
        if (apiClient == null) {
            return;
        }
        apiClient.getAsrCapabilities(new ApiClient.AsrCapabilitiesCallback() {
            @Override
            public void onSuccess(AsrCapabilities capabilities) {
                asrCapabilities = capabilities;
                if (capabilities == null || !capabilities.isEngineOverride()) {
                    hide(asrEngineRow);
                    return;
                }
                rebuildAsrEngineBox();
                asrEngineRow.setVisible(true);
                asrEngineRow.setManaged(true);
            }

            @Override
            public void onError(int httpCode, String error) {
                // 404（旧服务端）/ 网络错误：不显示选择器，不影响其它设置
                hide(asrEngineRow);
            }
        });
    }

    /**
     * 用能力清单重建引擎下拉框
     *
     * 服务端回传的 asrEngine 不在清单里（引擎被卸载）时追加到末尾并保留，
     * 不静默改成"默认"，否则用户一保存就把服务端设置覆盖成默认。
     */
    private void rebuildAsrEngineBox() {
        asrEngineNames.clear();
        asrEngineNames.add("");
        if (asrCapabilities != null) {
            for (AsrEngine engine : asrCapabilities.getEngines()) {
                if (!engine.getName().isEmpty() && !asrEngineNames.contains(engine.getName())) {
                    asrEngineNames.add(engine.getName());
                }
            }
        }
        if (!originalAsrEngine.isEmpty() && !asrEngineNames.contains(originalAsrEngine)) {
            asrEngineNames.add(originalAsrEngine);
        }
        asrEngineBox.getItems().setAll(asrEngineNames);
        if (asrEngineNames.contains(originalAsrEngine)) {
            asrEngineBox.setValue(originalAsrEngine);
        } else {
            asrEngineBox.setValue("");
        }
    }

    // ==================== 思考强度 ====================

    /** 根据 reasoning_effort 取值同步下拉框；其他取值一律回落到"默认" */
    private void setEffortSelection(String effort) {
        String normalized = effort != null ? effort.trim().toLowerCase() : "";
        int index = 0;
        for (int i = 0; i < EFFORT_TOKENS.length; i++) {
            if (EFFORT_TOKENS[i].equals(normalized)) {
                index = i;
                break;
            }
        }
        effortBox.getSelectionModel().select(index);
    }

    private String selectedEffort() {
        int index = effortBox.getSelectionModel().getSelectedIndex();
        if (index < 0 || index >= EFFORT_TOKENS.length) {
            return "";
        }
        return EFFORT_TOKENS[index];
    }

    // ==================== 保存 ====================

    private void save() {
        if (!providerLoaded) {
            statusLabel.setText(t("数据尚未加载完成"));
            return;
        }
        String newProvider = providerBox.getValue();
        if (newProvider == null || newProvider.isEmpty()) {
            statusLabel.setText(t("请选择 provider"));
            return;
        }
        String selectedModel = modelBox.getValue();
        if (selectedModel == null) {
            statusLabel.setText(t("请选择 model"));
            return;
        }
        // 占位项表示服务端的模型列表尚未就绪：只提交 provider，由服务端自动选模型
        boolean modelAutoSelect = modelsLoading.equals(selectedModel);
        final String newModel = modelAutoSelect ? "" : selectedModel;

        final String newTitle = titleField.getText() != null
                ? titleField.getText().trim() : "";
        final String newCwd = cwdField.getText() != null ? cwdField.getText().trim() : "";
        String newUploadPath = uploadPathField.getText() != null
                ? uploadPathField.getText().trim() : "";
        final String newEffort = selectedEffort();
        final String newAsrEngine = asrEngineBox.getValue() != null
                ? asrEngineBox.getValue() : "";

        boolean providerChanged = !newProvider.equals(originalProvider);
        boolean modelChanged = !newModel.equals(originalModel);
        boolean cwdChanged = !newCwd.equals(originalCwd);
        boolean titleChanged = !newTitle.equals(originalTitle);
        boolean uploadChanged = !newUploadPath.equals(originalUploadPath);
        boolean effortChanged = !newEffort.equals(originalEffort);
        boolean asrChanged = !newAsrEngine.equals(originalAsrEngine);

        // 上传路径是本地偏好，立即落盘，不调 API
        if (uploadChanged && app.settings() != null) {
            if (newUploadPath.isEmpty()) {
                app.settings().clearDefaultUploadPath(session.getSessionId());
            } else {
                app.settings().setDefaultUploadPath(session.getSessionId(), newUploadPath);
            }
            originalUploadPath = newUploadPath;
        }

        int apiCalls = (providerChanged || modelChanged ? 1 : 0) + (cwdChanged ? 1 : 0)
                + (titleChanged ? 1 : 0) + (effortChanged ? 1 : 0) + (asrChanged ? 1 : 0);

        if (apiCalls == 0) {
            statusLabel.setText(t("设置已保存"));
            if (listener != null) {
                listener.onSaved(session);
            }
            return;
        }

        statusLabel.setText(t("保存中…"));
        saveButton.setDisable(true);
        pendingCalls = apiCalls;
        saveFailed = false;

        // 收尾时要用到的目标值：5 个回调并发，统一从这里收尾
        pendingProvider = newProvider;
        pendingModel = newModel;
        pendingModelAutoSelect = modelAutoSelect;
        pendingCwd = newCwd;
        pendingTitle = newTitle;
        pendingEffort = newEffort;
        pendingAsrEngine = newAsrEngine;

        final String fProvider = newProvider;

        if (providerChanged || modelChanged) {
            apiClient.updateSession(session.getSessionId(), fProvider, newModel,
                    new ApiClient.UpdateSessionCallback() {
                        @Override
                        public void onSuccess() {
                            done(false);
                        }

                        @Override
                        public void onError(String error) {
                            done(!ignorable(error));
                        }
                    });
        }
        if (cwdChanged) {
            apiClient.setSessionCwd(session.getSessionId(), newCwd,
                    new ApiClient.UpdateSessionCallback() {
                        @Override
                        public void onSuccess() {
                            done(false);
                        }

                        @Override
                        public void onError(String error) {
                            done(!ignorable(error));
                        }
                    });
        }
        if (titleChanged) {
            apiClient.setSessionTitle(session.getSessionId(), newTitle,
                    new ApiClient.UpdateSessionCallback() {
                        @Override
                        public void onSuccess() {
                            done(false);
                        }

                        @Override
                        public void onError(String error) {
                            done(!ignorable(error));
                        }
                    });
        }
        if (effortChanged) {
            apiClient.setSessionReasoningEffort(session.getSessionId(), newEffort,
                    new ApiClient.UpdateSessionCallback() {
                        @Override
                        public void onSuccess() {
                            done(false);
                        }

                        @Override
                        public void onError(String error) {
                            done(!ignorable(error));
                        }
                    });
        }
        if (asrChanged) {
            // PUT /session/:id/asr 没有 409：ASR 引擎只影响客户端上传音频时的选择，
            // 会话生成中也能改（与 reasoning effort 不同）
            apiClient.setSessionAsrEngine(session.getSessionId(), newAsrEngine,
                    new ApiClient.UpdateSessionCallback() {
                        @Override
                        public void onSuccess() {
                            done(false);
                        }

                        @Override
                        public void onError(String error) {
                            done(!ignorable(error));
                        }
                    });
        }

    }

    /** 404 / not supported = 旧版服务端不支持该端点，降级但不阻断其它设置 */
    private static boolean ignorable(String error) {
        if (error == null) {
            return false;
        }
        return error.contains("404") || error.contains("not supported");
    }

    private void done(boolean failed) {
        if (failed) {
            saveFailed = true;
        }
        pendingCalls--;
        if (pendingCalls > 0) {
            return;
        }
        if (saveFailed) {
            saveFailed = false;
            saveButton.setDisable(false);
            statusLabel.setText(t("保存失败"));
            return;
        }
        if (pendingModelAutoSelect) {
            // 占位项：回读会话取得服务端自动选定的 model，再写入本地
            apiClient.getSession(session.getSessionId(), accountId(),
                    new ApiClient.SessionCallback() {
                        @Override
                        public void onSuccess(Session fresh) {
                            String resolved = fresh.getModel();
                            if (resolved == null || resolved.isEmpty()) {
                                resolved = pendingModel;
                            }
                            String provider = fresh.getProvider();
                            if (provider == null || provider.isEmpty()) {
                                provider = pendingProvider;
                            }
                            finish(provider, resolved);
                        }

                        @Override
                        public void onError(String error) {
                            finish(pendingProvider, pendingModel);
                        }
                    });
            return;
        }
        finish(pendingProvider, pendingModel);
    }

    private void finish(String provider, String model) {
        saveButton.setDisable(false);
        statusLabel.setText(t("设置已保存"));

        originalProvider = provider;
        originalModel = model;
        originalCwd = pendingCwd;
        originalTitle = pendingTitle;
        originalEffort = pendingEffort;
        originalAsrEngine = pendingAsrEngine;

        if (app.sessionStore() != null) {
            Session cached = app.sessionStore().getSession(session.getSessionId());
            if (cached != null) {
                cached.setProvider(provider);
                cached.setModel(model);
                cached.setCwd(pendingCwd);
                cached.setTitle(pendingTitle);
                cached.setReasoningEffort(pendingEffort);
                cached.setAsrEngine(pendingAsrEngine);
                app.sessionStore().updateSession(cached);
            }
        }
        if (listener != null) {
            listener.onSaved(session);
        }
    }

    private static void hide(javafx.scene.Node node) {
        node.setVisible(false);
        node.setManaged(false);
    }
}

