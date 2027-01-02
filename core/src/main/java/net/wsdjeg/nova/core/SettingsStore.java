package net.wsdjeg.nova.core;

import java.util.HashMap;
import java.util.Map;
import net.wsdjeg.nova.ServerAddress;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * 应用设置（存储介质无关）
 *
 * 原本是 :app 的 SettingsManager，因为只依赖「按 key 读写」这一件事，
 * 所以在 core 里重写为对 {@link KeyValueStore} 的纯 Java 逻辑：
 * - Android 端：SettingsManager extends SettingsStore，底层是 SharedPreferences
 * - 桌面端：直接用 SettingsStore + 自己的 KeyValueStore 实现
 *
 * key 名、默认值、JSON 结构全部保持原样，Android 老用户升级后数据不变。
 *
 * 顺带实现 {@link ApiSettings}：ApiConfig 只需要 getFullUrl / getApiKey /
 * getSession 三个读取方法。
 *
 * 注意：各端独有的东西不进这里 ——
 * - Android 的 AppCompatDelegate.setApplicationLocales（语言切换）留在 :app
 * - 主题的实际应用（AppCompatDelegate.setDefaultNightMode）也留在 :app
 * 这里只负责「把用户的选择存下来 / 读出来」。
 */
public class SettingsStore implements ApiSettings {

    // ---- key（与 Android 端的旧 key 保持一致，改名会丢用户设置）----
    private static final String KEY_URL = "url";
    private static final String KEY_PORT = "port";
    private static final String KEY_API_KEY = "api_key";
    private static final String KEY_SESSION = "session";
    private static final String KEY_THEME_MODE = "theme_mode";
    private static final String KEY_LANGUAGE = "language";
    private static final String KEY_ACCOUNT_TAG_COLOR_INDEX = "account_tag_color_index";
    private static final String KEY_DEFAULT_PROVIDER = "default_provider";
    private static final String KEY_DEFAULT_MODEL = "default_model";
    private static final String KEY_UPLOAD_PATH_PREFIX = "upload_path_";
    private static final String KEY_VOICE_INPUT_MODE = "voice_input_mode";
    // 桌面端录音设备（Mixer 名）；空字符串 = 系统默认设备
    private static final String KEY_VOICE_INPUT_DEVICE = "voice_input_device";
    // provider 展示名缓存：provider_labels_<accountId> 存 JSON（模块名 -> 展示名），
    // provider_labels_ts_<accountId> 存最近一次拉取时间戳
    private static final String KEY_PROVIDER_LABELS_PREFIX = "provider_labels_";
    private static final String KEY_PROVIDER_LABELS_TS_PREFIX = "provider_labels_ts_";
    /** 展示名缓存有效期：provider 列表几乎不变，10 分钟内不重复拉取 */
    private static final long PROVIDER_LABELS_TTL_MS = 10 * 60 * 1000L;

    // 主题模式常量
    public static final int THEME_SYSTEM = 0;
    public static final int THEME_LIGHT = 1;
    public static final int THEME_DARK = 2;

    // 语言常量
    public static final int LANGUAGE_SYSTEM = 0;
    public static final int LANGUAGE_ENGLISH = 1;
    public static final int LANGUAGE_CHINESE = 2;

    // 语音识别方式常量（客户端偏好，与账号无关）
    // VOICE_AUTO：服务端 POST /asr 优先，服务端没有该端点（404）时静默回退本地
    // VOICE_SERVER：只用服务端，永不降级本地（404 提示用户改设置）
    // VOICE_LOCAL：只用本地（Vosk 离线模型 / 系统识别），完全不录音上传
    public static final int VOICE_AUTO = 0;
    public static final int VOICE_SERVER = 1;
    public static final int VOICE_LOCAL = 2;

    // 自动分配颜色模式（使用索引 -1 表示自动）
    public static final int AUTO_COLOR_INDEX = -1;

    // 账户标签颜色选项（全局设置与账号设置共用）
    public static final String[] ACCOUNT_TAG_COLORS = AccountTagColors.COLORS;

    private final KeyValueStore store;

    public SettingsStore(KeyValueStore store) {
        this.store = store;
    }

    // ==================== 连接设置 ====================

    public void saveSettings(String url, String port, String apiKey) {
        store.putString(KEY_URL, url);
        store.putString(KEY_PORT, port);
        store.putString(KEY_API_KEY, apiKey);
    }

    public void setSession(String session) {
        store.putString(KEY_SESSION, session);
    }

    // ==================== 语音识别方式 ====================

    /**
     * 设置语音识别方式（客户端偏好，与账号无关）
     *
     * @param mode {@link #VOICE_AUTO}、{@link #VOICE_SERVER} 或 {@link #VOICE_LOCAL}
     */
    public void setVoiceInputMode(int mode) {
        store.putInt(KEY_VOICE_INPUT_MODE, mode);
    }

    /**
     * 获取语音识别方式，默认 {@link #VOICE_AUTO}（服务端优先，404 静默回退本地）
     */
    public int getVoiceInputMode() {
        return store.getInt(KEY_VOICE_INPUT_MODE, VOICE_AUTO);
    }

    // ==================== 录音设备（桌面端）====================

    /**
     * 设置录音设备（桌面端的 Mixer 名）
     *
     * 客户端偏好，与账号无关：麦克风是本机硬件，换服务器地址不会换麦克风。
     * Android 端没有这一项（AudioRecord 由系统选路由），留空即为「系统默认」。
     *
     * @param deviceName Mixer 名；null 或空字符串表示系统默认设备
     */
    public void setVoiceInputDevice(String deviceName) {
        if (deviceName == null || deviceName.isEmpty()) {
            store.remove(KEY_VOICE_INPUT_DEVICE);
        } else {
            store.putString(KEY_VOICE_INPUT_DEVICE, deviceName);
        }
    }

    /**
     * 获取录音设备（Mixer 名）
     *
     * @return 设备名；未设置（或设备已被删除）时返回空字符串，由系统决定输入设备
     */
    public String getVoiceInputDevice() {
        String name = store.getString(KEY_VOICE_INPUT_DEVICE, "");
        return name != null ? name : "";
    }

    // ==================== Provider 展示名（display_name）====================

    /**
     * 保存某个账号的 provider 展示名映射（模块名 -> 展示名）
     *
     * 只写入真正有变化（展示名非空且与模块名不同）的条目：没有声明 display_name
     * 的 provider 不落盘，渲染时查不到就自然回退到模块名，缓存因此始终很小。
     */
    public void saveProviderDisplayNames(String accountId, Map<String, String> labels) {
        String key = KEY_PROVIDER_LABELS_PREFIX + safeAccountId(accountId);
        JSONObject json = new JSONObject();
        // 过滤后的映射顺便留一份：缓存直接用这份，不必再从刚写出的 JSON 里
        // 重新解析回来（写路径同样不该做多余的 JSON 解析）
        Map<String, String> stored = new HashMap<>();
        if (labels != null) {
            for (Map.Entry<String, String> entry : labels.entrySet()) {
                String name = entry.getKey();
                String label = entry.getValue();
                if (name == null || name.isEmpty() || label == null || label.isEmpty()
                        || label.equals(name)) {
                    continue;
                }
                try {
                    json.put(name, label);
                    stored.put(name, label);
                } catch (JSONException ignored) {
                }
            }
        }
        String raw = json.toString();
        store.putString(key, raw);
        store.putLong(KEY_PROVIDER_LABELS_TS_PREFIX + safeAccountId(accountId),
                System.currentTimeMillis());
        rememberLabels(safeAccountId(accountId), raw, stored);
    }

    /**
     * 取 provider 的展示名
     *
     * 该账号的缓存里有这条记录时返回展示名，否则原样返回模块名 —— 调用方拿到的
     * 永远是「可以显示的文字」，不需要自己兜底。模块名仍是所有接口的主键。
     *
     * 解析结果按账号缓存（见 {@link #labelsFor}）：会话列表每行都要查一次，
     * provider 选择器的每次下拉也都查一次，每次都 new JSONObject(raw) 重新解析
     * 一整份 JSON 是没必要的开销。
     *
     * @param accountId    provider 所属账号（不同服务器的 provider 列表互相独立）
     * @param providerName provider 模块名
     */
    public String getProviderDisplayName(String accountId, String providerName) {
        if (providerName == null || providerName.isEmpty()) {
            return providerName != null ? providerName : "";
        }
        Map<String, String> labels = labelsFor(safeAccountId(accountId));
        if (labels == null) {
            return providerName;
        }
        String label = labels.get(providerName);
        return label == null || label.isEmpty() ? providerName : label;
    }

    /**
     * 已解析的展示名映射缓存（accountId -> 解析结果）
     *
     * 命中判定与 {@link net.wsdjeg.nova.core.SessionStore} 一致：缓存里同时记住
     * 解析时的原始字符串，存储里的字符串没变就直接复用解析结果。其它进程/其它
     * SettingsStore 实例改写这份 JSON 时字符串会变，缓存自然失效，不需要额外机制。
     *
     * 账号数量很少（通常 1-3 个），但缓存不设上限也能被溢出的账号名撑大，
     * 所以超过 {@link #LABELS_CACHE_LIMIT} 条时直接清空重来。
     */
    private static final int LABELS_CACHE_LIMIT = 16;

    private static final class LabelsCacheEntry {
        final String raw;
        final Map<String, String> labels;

        LabelsCacheEntry(String raw, Map<String, String> labels) {
            this.raw = raw;
            this.labels = labels;
        }
    }

    private final Map<String, LabelsCacheEntry> labelsCache = new HashMap<>();

    /**
     * 取某个账号已解析的展示名映射；该账号没有缓存（或原始串是空）时返回 null
     */
    private synchronized Map<String, String> labelsFor(String accountId) {
        String raw = store.getString(KEY_PROVIDER_LABELS_PREFIX + accountId, "");
        if (raw == null || raw.isEmpty()) {
            labelsCache.remove(accountId);
            return null;
        }
        LabelsCacheEntry entry = labelsCache.get(accountId);
        if (entry != null && raw.equals(entry.raw)) {
            return entry.labels;
        }
        Map<String, String> parsed = parseLabels(raw);
        rememberLabels(accountId, raw, parsed);
        return parsed;
    }

    /**
     * 记下某账号刚解析（或刚保存）的展示名映射
     */
    private synchronized void rememberLabels(String accountId, String raw,
                                             Map<String, String> labels) {
        if (labelsCache.size() >= LABELS_CACHE_LIMIT && !labelsCache.containsKey(accountId)) {
            labelsCache.clear();
        }
        labelsCache.put(accountId, new LabelsCacheEntry(raw, labels));
    }

    /**
     * 解析「模块名 -> 展示名」JSON；坏数据按空映射处理（渲染回落到模块名）
     */
    private static Map<String, String> parseLabels(String raw) {
        Map<String, String> labels = new HashMap<>();
        try {
            JSONObject json = new JSONObject(raw);
            java.util.Iterator<String> keys = json.keys();
            while (keys.hasNext()) {
                String name = keys.next();
                String label = json.optString(name, "");
                if (!label.isEmpty()) {
                    labels.put(name, label);
                }
            }
        } catch (JSONException e) {
            // 坏数据：按空映射处理，调用方回落到模块名
        }
        return labels;
    }

    /**
     * 该账号的 provider 展示名缓存是否已经过期（从未拉取过也算过期）
     */
    public boolean isProviderDisplayNamesStale(String accountId) {
        long ts = store.getLong(
                KEY_PROVIDER_LABELS_TS_PREFIX + safeAccountId(accountId), 0L);
        return System.currentTimeMillis() - ts > PROVIDER_LABELS_TTL_MS;
    }

    private static String safeAccountId(String accountId) {
        return accountId != null ? accountId : "";
    }

    // ==================== 默认 Provider / Model ====================

    /**
     * 设置默认 Provider
     * @param provider AI Provider 名称（如 "openai", "anthropic"）
     */
    public void setDefaultProvider(String provider) {
        store.putString(KEY_DEFAULT_PROVIDER, provider);
    }

    /**
     * 获取默认 Provider
     * @return 默认 Provider 名称，未设置返回空字符串
     */
    public String getDefaultProvider() {
        return store.getString(KEY_DEFAULT_PROVIDER, "");
    }

    /**
     * 设置默认 Model
     * @param model Model 名称（如 "gpt-4o", "claude-3-5-sonnet-20241022"）
     */
    public void setDefaultModel(String model) {
        store.putString(KEY_DEFAULT_MODEL, model);
    }

    /**
     * 获取默认 Model
     * @return 默认 Model 名称，未设置返回空字符串
     */
    public String getDefaultModel() {
        return store.getString(KEY_DEFAULT_MODEL, "");
    }

    // ==================== 会话默认上传路径 ====================

    /**
     * 设置会话的默认上传路径（相对路径，如 "images/"）
     * @param sessionId 会话ID
     * @param path 默认上传路径（相对路径），null 或空字符串表示清除
     */
    public void setDefaultUploadPath(String sessionId, String path) {
        String key = KEY_UPLOAD_PATH_PREFIX + sessionId;
        if (path == null || path.isEmpty()) {
            store.remove(key);
        } else {
            // 确保以 / 结尾
            if (!path.endsWith("/")) {
                path = path + "/";
            }
            store.putString(key, path);
        }
    }

    /**
     * 获取会话的默认上传路径
     * @param sessionId 会话ID
     * @return 默认上传路径（如 "images/"），未设置返回空字符串
     */
    public String getDefaultUploadPath(String sessionId) {
        return store.getString(KEY_UPLOAD_PATH_PREFIX + sessionId, "");
    }

    /**
     * 清除会话的默认上传路径
     * @param sessionId 会话ID
     */
    public void clearDefaultUploadPath(String sessionId) {
        store.remove(KEY_UPLOAD_PATH_PREFIX + sessionId);
    }

    // ==================== 语言 ====================

    /**
     * 设置语言
     * @param language LANGUAGE_SYSTEM, LANGUAGE_ENGLISH, 或 LANGUAGE_CHINESE
     */
    public void setLanguage(int language) {
        store.putInt(KEY_LANGUAGE, language);
    }

    /**
     * 获取语言设置
     * @return LANGUAGE_SYSTEM, LANGUAGE_ENGLISH, 或 LANGUAGE_CHINESE
     */
    public int getLanguage() {
        return store.getInt(KEY_LANGUAGE, LANGUAGE_SYSTEM);
    }

    // ==================== 主题 ====================

    /**
     * 设置主题模式
     * @param mode THEME_SYSTEM, THEME_LIGHT, 或 THEME_DARK
     */
    public void setThemeMode(int mode) {
        store.putInt(KEY_THEME_MODE, mode);
    }

    /**
     * 获取主题模式
     * @return THEME_SYSTEM, THEME_LIGHT, 或 THEME_DARK
     */
    public int getThemeMode() {
        return store.getInt(KEY_THEME_MODE, THEME_SYSTEM);
    }

    // ==================== 账户标签颜色 ====================

    /**
     * 设置账户标签颜色索引
     * @param colorIndex 颜色索引 (0-4)，或 AUTO_COLOR_INDEX (-1) 表示自动分配
     */
    public void setAccountTagColorIndex(int colorIndex) {
        store.putInt(KEY_ACCOUNT_TAG_COLOR_INDEX, colorIndex);
    }

    /**
     * 获取账户标签颜色索引
     * @return 颜色索引 (0-4)，或 AUTO_COLOR_INDEX (-1) 表示自动分配
     */
    public int getAccountTagColorIndex() {
        return store.getInt(KEY_ACCOUNT_TAG_COLOR_INDEX, 2); // 默认蓝色
    }

    /**
     * 是否使用自动分配颜色模式
     */
    public boolean isAutoColorMode() {
        return getAccountTagColorIndex() == AUTO_COLOR_INDEX;
    }

    /**
     * 获取账户标签颜色
     * @return 颜色字符串 (如 "#45B7D1")，如果是自动模式返回 null
     */
    public String getAccountTagColor() {
        int index = getAccountTagColorIndex();
        if (index == AUTO_COLOR_INDEX) {
            return null; // 自动模式
        }
        if (index >= 0 && index < ACCOUNT_TAG_COLORS.length) {
            return ACCOUNT_TAG_COLORS[index];
        }
        return ACCOUNT_TAG_COLORS[2]; // 默认蓝色
    }

    /**
     * 根据账号ID自动分配颜色
     * 使用账号ID的哈希值映射到颜色数组
     * @param accountId 账号ID
     * @return 颜色字符串
     */
    public static String getAutoAssignedColor(String accountId) {
        if (accountId == null || accountId.isEmpty()) {
            return ACCOUNT_TAG_COLORS[2]; // 默认蓝色
        }
        int hash = Math.abs(accountId.hashCode());
        int index = hash % ACCOUNT_TAG_COLORS.length;
        return ACCOUNT_TAG_COLORS[index];
    }

    // ==================== 服务器地址 / 密钥（ApiSettings）====================

    public String getUrl() {
        return store.getString(KEY_URL, "");
    }

    public String getPort() {
        return store.getString(KEY_PORT, "");
    }

    @Override
    public String getApiKey() {
        return store.getString(KEY_API_KEY, "");
    }

    @Override
    public String getSession() {
        return store.getString(KEY_SESSION, "");
    }

    /**
     * 拼出请求用的 baseUrl
     *
     * 地址同样走 {@link ServerAddress}：用户填的 {@code https://host} 不会再补一次
     * 协议（{@code https://https://host}）。端口框留空时沿用历史行为 —— 裸主机按
     * 80（{@code http://host}），写了 {@code https://} 就是 443；只有真正填了端口
     * 才会出现在 URL 里。
     */
    @Override
    public String getFullUrl() {
        String url = getUrl();
        if (url.isEmpty()) {
            return "";
        }

        String port = getPort();
        try {
            if (port.isEmpty()) {
                return ServerAddress.parseUrl(url, ServerAddress.PORT_HTTP).getUrl();
            }
            return ServerAddress.parse(url, port).getUrl();
        } catch (IllegalArgumentException e) {
            // 端口不是数字（手工改过存储）：退回地址本身，至少还有主机可用
            return ServerAddress.parseUrl(url, ServerAddress.PORT_HTTP).getUrl();
        }
    }

    /**
     * 检查 API 设置是否有效（不检查 Session）
     */
    public boolean hasValidSettings() {
        return !getFullUrl().isEmpty() && !getApiKey().isEmpty();
    }

    /**
     * 检查 Session 是否已选择
     */
    public boolean hasSession() {
        String session = getSession();
        return session != null && !session.isEmpty();
    }
}

