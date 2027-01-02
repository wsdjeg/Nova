package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import net.wsdjeg.nova.Provider;
import net.wsdjeg.nova.core.AccountTagColors;
import net.wsdjeg.nova.core.SettingsStore;

/**
 * 桌面端应用设置（对应 Android 的 SettingsActivity）
 *
 * 与 Android 端同一组设置项与同一个存储（SettingsStore）：
 * - 主题：system / light / dark（THEME_SYSTEM / _LIGHT / _DARK）
 * - 语言：system / english / chinese（文案表见 {@link DesktopStrings}；
 *   保存后提示「重启后生效」—— 已建好的 JavaFX 控件文本是创建时的快照）
 * - 语音识别方式：auto / server / local（客户端偏好，与账号无关）
 * - 麦克风：本机输入设备（桌面端独有；Android 的 AudioRecord 由系统选路由）
 * - 账号标签颜色：自动 + 5 色（AUTO_COLOR_INDEX = -1）
 * - 默认 provider / model：新建会话时带上，留空表示由服务端决定
 *
 * 偏好都**写穿**（改了立即落盘）：语音识别方式与麦克风这两项尤其重要 ——
 * DesktopVoiceHelper 每次开始语音输入都现读它们，所以改完不用重启就生效
 * （见 AGENTS.md 的 "Server-Side Speech Recognition"）。
 *
 * **麦克风这一行只影响桌面端录音链路，与识别方式无关**：识别方式决定「音频发到
 * 服务端还是走本地」，麦克风决定「音频从哪条输入线采集」。前者是「要不要上传」，
 * 后者是「上传什么」，互不替代 —— 上传了一条静音的音轨，服务端照样回空文本。
 * 设备名按 mixer 名存进 SettingsStore（不是序号：序号会随设备插拔变化）。
 *
 * 本页**没有**微信 / 飞书入口：那两个凭证存在服务端、跟账号走，入口在
 * 账号编辑页（见 AGENTS.md 的 "WeChat Login Entry (per account)"）。
 *
 * 文案数组是**实例字段**（不是 static final）：语言是 DesktopApp#start 里
 * 才定下来的，写成 static 会在类加载时就用当时的语言求值一次。
 */
final class AppSettingsPane extends VBox {

    private static final int[] THEME_VALUES = {
            SettingsStore.THEME_SYSTEM, SettingsStore.THEME_LIGHT, SettingsStore.THEME_DARK};

    private static final int[] LANGUAGE_VALUES = {
            SettingsStore.LANGUAGE_SYSTEM, SettingsStore.LANGUAGE_ENGLISH,
            SettingsStore.LANGUAGE_CHINESE};

    private static final int[] VOICE_VALUES = {
            SettingsStore.VOICE_AUTO, SettingsStore.VOICE_SERVER, SettingsStore.VOICE_LOCAL};

    private final String[] themeLabels = {
            t("跟随系统"), t("浅色"), t("深色")};
    private final String[] languageLabels = {
            t("跟随系统"), "English", "简体中文"};
    private final String[] voiceLabels = {
            t("自动（服务端优先）"), t("仅服务端"), t("仅本地")};

    /** 下拉框里的「服务端默认」占位项（对应存储里的空字符串） */
    private final String serverDefault = t("（服务端默认）");
    /** 麦克风下拉框的「系统默认设备」占位项（对应存储里的空字符串） */
    private final String systemDefaultDevice = t("系统默认设备");

    private final DesktopApp app;

    private final ComboBox<String> themeBox = new ComboBox<>();
    private final ComboBox<String> languageBox = new ComboBox<>();
    private final ComboBox<String> voiceBox = new ComboBox<>();
    private final ComboBox<String> micBox = new ComboBox<>();
    private final ComboBox<String> providerBox = new ComboBox<>();
    private final ComboBox<String> modelBox = new ComboBox<>();

    private final ToggleGroup colorGroup = new ToggleGroup();

    private final Label statusLabel = new Label();

    /** 控件初始化 / 程序化设值期间抑制写穿（避免读一次就触发一次写入） */
    private boolean initializing;

    /** provider -> models（来自 GET /providers） */
    private final java.util.Map<String, java.util.List<String>> providerModels =
            new java.util.HashMap<>();

    AppSettingsPane(DesktopApp app) {
        super(10);
        this.app = app;
        setPadding(new Insets(14));
        setPrefWidth(520);

        statusLabel.setWrapText(true);
        statusLabel.setStyle("-fx-text-fill: #666666;");

        buildControls();
        getChildren().addAll(buildForm(), statusLabel);
        load();
    }

    // ==================== 控件 ====================

    private void buildControls() {
        themeBox.getItems().setAll(themeLabels);
        themeBox.setMaxWidth(Double.MAX_VALUE);
        themeBox.setOnAction(e -> {
            if (initializing) {
                return;
            }
            int idx = themeBox.getSelectionModel().getSelectedIndex();
            if (idx < 0 || idx >= THEME_VALUES.length) {
                return;
            }
            settings().setThemeMode(THEME_VALUES[idx]);
            statusLabel.setText(t("主题已保存（桌面端重启后生效）"));
        });

        languageBox.getItems().setAll(languageLabels);
        languageBox.setMaxWidth(Double.MAX_VALUE);
        languageBox.setOnAction(e -> {
            if (initializing) {
                return;
            }
            int idx = languageBox.getSelectionModel().getSelectedIndex();
            if (idx < 0 || idx >= LANGUAGE_VALUES.length) {
                return;
            }
            settings().setLanguage(LANGUAGE_VALUES[idx]);
            statusLabel.setText(t("语言已保存（重启后生效）"));
        });

        voiceBox.getItems().setAll(voiceLabels);
        voiceBox.setMaxWidth(Double.MAX_VALUE);
        voiceBox.setOnAction(e -> {
            if (initializing) {
                return;
            }
            int idx = voiceBox.getSelectionModel().getSelectedIndex();
            if (idx < 0 || idx >= VOICE_VALUES.length) {
                return;
            }
            // 立即落盘：聊天页每次开始语音输入都现读该值，无需重启
            settings().setVoiceInputMode(VOICE_VALUES[idx]);
            statusLabel.setText(t("语音识别方式已保存，立即生效"));
        });

        micBox.setMaxWidth(Double.MAX_VALUE);
        micBox.setOnAction(e -> {
            if (initializing) {
                return;
            }
            String device = micBox.getValue();
            if (device == null || systemDefaultDevice.equals(device)) {
                // 「系统默认设备」= 存空字符串，交给系统决定输入线
                device = "";
            }
            // 立即落盘：录音前现读，换设备不用重启客户端
            settings().setVoiceInputDevice(device);
            statusLabel.setText(t("麦克风已保存，立即生效"));
        });

        providerBox.setMaxWidth(Double.MAX_VALUE);
        providerBox.setOnAction(e -> {
            if (initializing) {
                return;
            }
            String provider = providerBox.getValue();
            if (serverDefault.equals(provider)) {
                provider = "";
            }
            settings().setDefaultProvider(provider);
            if (provider == null || provider.isEmpty()) {
                // provider 清空时 model 也一并清空（否则会留下孤立的 model）
                settings().setDefaultModel("");
            }
            rebuildModelBox(provider);
            statusLabel.setText(t("默认 Provider 已保存"));
        });

        modelBox.setMaxWidth(Double.MAX_VALUE);
        modelBox.setOnAction(e -> {
            if (initializing) {
                return;
            }
            String model = modelBox.getValue();
            if (serverDefault.equals(model)) {
                model = "";
            }
            settings().setDefaultModel(model);
            statusLabel.setText(t("默认 Model 已保存"));
        });
    }

    private VBox buildForm() {
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);

        int row = 0;
        grid.add(new Label(t("主题")), 0, row);
        grid.add(themeBox, 1, row++);

        grid.add(new Label(t("语言")), 0, row);
        grid.add(languageBox, 1, row++);

        grid.add(new Label(t("语音识别方式")), 0, row);
        grid.add(voiceBox, 1, row++);

        grid.add(new Label(t("麦克风")), 0, row);
        grid.add(micBox, 1, row++);

        grid.add(new Label(t("账号标签颜色")), 0, row);
        grid.add(buildColorRow(), 1, row++);

        grid.add(new Label(t("默认 Provider")), 0, row);
        grid.add(providerBox, 1, row++);

        grid.add(new Label(t("默认 Model")), 0, row);
        grid.add(modelBox, 1, row++);

        GridPane.setHgrow(themeBox, Priority.ALWAYS);
        GridPane.setHgrow(languageBox, Priority.ALWAYS);
        GridPane.setHgrow(voiceBox, Priority.ALWAYS);
        GridPane.setHgrow(micBox, Priority.ALWAYS);
        GridPane.setHgrow(providerBox, Priority.ALWAYS);
        GridPane.setHgrow(modelBox, Priority.ALWAYS);

        Label hint = new Label(t("默认 Provider / Model 用于新建会话；留空表示由服务端决定。"));
        hint.setStyle("-fx-text-fill: #999999; -fx-font-size: 10px;");
        hint.setWrapText(true);

        Label micHint = new Label(t("麦克风决定桌面端录音从哪条输入线采集；选错设备会录到一片静音。"));
        micHint.setStyle("-fx-text-fill: #999999; -fx-font-size: 10px;");
        micHint.setWrapText(true);

        VBox box = new VBox(10, grid, hint, micHint);
        return box;
    }

    /** 账号标签颜色：自动（-1）+ 调色板 0..N-1 */
    private HBox buildColorRow() {
        HBox row = new HBox(6);
        row.setAlignment(Pos.CENTER_LEFT);

        addColorButton(row, t("自动"), SettingsStore.AUTO_COLOR_INDEX);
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
        button.setOnAction(e -> {
            if (initializing) {
                return;
            }
            settings().setAccountTagColorIndex(colorIndex);
            statusLabel.setText(t("标签颜色已保存"));
        });
        row.getChildren().add(button);
    }

    // ==================== 加载 / 保存 ====================

    private SettingsStore settings() {
        return app.settings();
    }

    private void load() {
        initializing = true;

        selectIndex(themeBox, indexOf(THEME_VALUES, settings().getThemeMode()));
        selectIndex(languageBox, indexOf(LANGUAGE_VALUES, settings().getLanguage()));
        selectIndex(voiceBox, indexOf(VOICE_VALUES, settings().getVoiceInputMode()));
        selectColor(settings().getAccountTagColorIndex());

        initializing = false;

        loadMicrophones();
        loadProviders();
    }

    /**
     * 填充麦克风下拉框
     *
     * 第一项恒为「系统默认设备」（存空字符串），后面是本机真正提供采集线的 mixer。
     * 已保存的设备名不在当前机器上（换了机器 / 拔了 USB 麦）时仍然显示出来并选中它，
     * 不静默改成默认值 —— 与 provider 下拉框同一个约定：用户看到的值就是他存的值。
     * 列表本身为空时保留「系统默认设备」一项，不显示错误弹窗。
     */
    private void loadMicrophones() {
        String saved = settings().getVoiceInputDevice();
        java.util.List<String> devices = DesktopVoiceRecorder.listInputDevices();

        initializing = true;
        micBox.getItems().setAll(systemDefaultDevice);
        micBox.getItems().addAll(devices);
        if (saved != null && !saved.isEmpty()) {
            if (!micBox.getItems().contains(saved)) {
                micBox.getItems().add(saved);
            }
            micBox.setValue(saved);
        } else {
            micBox.setValue(systemDefaultDevice);
        }
        initializing = false;
    }

    private static int indexOf(int[] values, int value) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] == value) {
                return i;
            }
        }
        return 0;
    }

    private static void selectIndex(ComboBox<String> box, int index) {
        box.getSelectionModel().select(Math.max(0, index));
    }

    private void selectColor(int colorIndex) {
        for (javafx.scene.control.Toggle toggle : colorGroup.getToggles()) {
            Object value = toggle.getUserData();
            if (value instanceof Integer && (Integer) value == colorIndex) {
                colorGroup.selectToggle(toggle);
                return;
            }
        }
        // 存储里是调色板范围外的值：回落到「自动」
        if (!colorGroup.getToggles().isEmpty()) {
            colorGroup.selectToggle(colorGroup.getToggles().get(0));
        }
    }

    /**
     * 从服务端拉 Provider 列表填充默认 Provider / Model 下拉框
     *
     * 拉到之后顺手刷新展示名缓存（与会话设置页同一个动作）。没有账号 / 拉取失败
     * 时仍然保留已保存的值，让用户能看到并修改它。
     */
    private void loadProviders() {
        String accountId = app.activeAccount() != null ? app.activeAccount().getId() : null;
        String savedProvider = settings().getDefaultProvider();
        String savedModel = settings().getDefaultModel();

        initializing = true;
        providerBox.getItems().setAll(serverDefault);
        modelBox.getItems().setAll(serverDefault);
        if (savedProvider != null && !savedProvider.isEmpty()) {
            providerBox.getItems().add(savedProvider);
            providerBox.setValue(savedProvider);
        } else {
            providerBox.setValue(serverDefault);
        }
        if (savedModel != null && !savedModel.isEmpty()) {
            modelBox.getItems().add(savedModel);
            modelBox.setValue(savedModel);
        } else {
            modelBox.setValue(serverDefault);
        }
        initializing = false;

        if (app.apiClient() == null) {
            return;
        }
        ProviderCache.load(app.apiClient(), settings(), accountId,
                new ProviderCache.Callback() {
                    @Override
                    public void onSuccess(java.util.List<Provider> providers) {
                        applyProviders(providers);
                    }

                    @Override
                    public void onError(String error) {
                        // 静默降级：没有 provider 列表时仍可手动保存已保存的值
                    }
                });
    }

    private void applyProviders(java.util.List<Provider> providers) {
        providerModels.clear();
        initializing = true;
        providerBox.getItems().setAll(serverDefault);
        for (Provider provider : providers) {
            providerBox.getItems().add(provider.name);
            providerModels.put(provider.name, provider.models);
        }
        String savedProvider = settings().getDefaultProvider();
        if (savedProvider != null && !savedProvider.isEmpty()) {
            if (!providerBox.getItems().contains(savedProvider)) {
                // 保存的 provider 不在服务端列表里：仍然显示出来，不静默丢掉
                providerBox.getItems().add(savedProvider);
            }
            providerBox.setValue(savedProvider);
        } else {
            providerBox.setValue(serverDefault);
        }
        initializing = false;
        rebuildModelBox(savedProvider);
    }

    /** 按 provider 重建 Model 下拉框；保留已保存的 model（不在列表里也加进去） */
    private void rebuildModelBox(String provider) {
        initializing = true;
        modelBox.getItems().setAll(serverDefault);
        if (provider != null && !provider.isEmpty()) {
            java.util.List<String> models = providerModels.get(provider);
            if (models != null) {
                modelBox.getItems().addAll(models);
            }
        }
        String savedModel = settings().getDefaultModel();
        if (savedModel != null && !savedModel.isEmpty()) {
            if (!modelBox.getItems().contains(savedModel)) {
                modelBox.getItems().add(savedModel);
            }
            modelBox.setValue(savedModel);
        } else {
            modelBox.setValue(serverDefault);
        }
        initializing = false;
    }

    // ==================== 供 ChatPane 读取默认值 ====================

    /**
     * 默认 provider（新建会话时带上；空串表示由服务端决定）
     *
     * 直接从 SettingsStore 读，不依赖本页是否打开过 —— 与 Android 端
     * 「设置页只负责写，使用方各自读」的分工一致。
     */
    static String defaultProvider(SettingsStore settings) {
        if (settings == null) {
            return "";
        }
        String p = settings.getDefaultProvider();
        return p != null ? p : "";
    }

    static String defaultModel(SettingsStore settings) {
        if (settings == null) {
            return "";
        }
        String m = settings.getDefaultModel();
        return m != null ? m : "";
    }
}

