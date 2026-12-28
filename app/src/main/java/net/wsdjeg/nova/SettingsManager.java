package net.wsdjeg.nova;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;

import net.wsdjeg.nova.core.AccountTagColors;
import net.wsdjeg.nova.core.ApiSettings;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Map;

/**
 * 应用设置（SharedPreferences）
 *
 * 顺带实现 :core 的 {@link ApiSettings}：ApiConfig 只需要 getFullUrl / getApiKey /
 * getSession 三个读取方法，实现接口后 {@code new ApiConfig(settingsManager)}
 * 的调用点不需要任何改动。
 */
public class SettingsManager implements ApiSettings {
    private static final String PREFS_NAME = "ChatAppSettings";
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
    // VOICE_LOCAL：只用本地（Vosk 离线模型 -> 系统 RecognizerIntent），完全不录音上传
    public static final int VOICE_AUTO = 0;
    public static final int VOICE_SERVER = 1;
    public static final int VOICE_LOCAL = 2;
    
    // 自动分配颜色模式（使用索引 -1 表示自动）
    public static final int AUTO_COLOR_INDEX = -1;
    
    // 账户标签颜色选项（全局设置与账号设置共用，统一为 5 色）
    // 数据本体在 core 的 AccountTagColors —— Account#hasCustomColor 也要校验下标，
    // 这里保留同名常量只是为了让 :app 里既有的 SettingsManager.ACCOUNT_TAG_COLORS 引用不用改。
    public static final String[] ACCOUNT_TAG_COLORS = AccountTagColors.COLORS;
    
    private SharedPreferences prefs;

    public SettingsManager(Context context) {
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public void saveSettings(String url, String port, String apiKey) {
        prefs.edit()
            .putString(KEY_URL, url)
            .putString(KEY_PORT, port)
            .putString(KEY_API_KEY, apiKey)
            .apply();
    }
    
    public void setSession(String session) {
        prefs.edit()
            .putString(KEY_SESSION, session)
            .apply();
    }

    // ==================== 语音识别方式 ====================

    /**
     * 设置语音识别方式（客户端偏好，与账号无关）
     *
     * @param mode {@link #VOICE_AUTO}、{@link #VOICE_SERVER} 或 {@link #VOICE_LOCAL}
     */
    public void setVoiceInputMode(int mode) {
        prefs.edit()
            .putInt(KEY_VOICE_INPUT_MODE, mode)
            .apply();
    }

    /**
     * 获取语音识别方式，默认 {@link #VOICE_AUTO}（服务端优先，404 静默回退本地）
     */
    public int getVoiceInputMode() {
        return prefs.getInt(KEY_VOICE_INPUT_MODE, VOICE_AUTO);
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
                } catch (JSONException ignored) {
                }
            }
        }
        prefs.edit()
            .putString(key, json.toString())
            .putLong(KEY_PROVIDER_LABELS_TS_PREFIX + safeAccountId(accountId),
                    System.currentTimeMillis())
            .apply();
    }

    /**
     * 取 provider 的展示名
     *
     * 该账号的缓存里有这条记录时返回展示名，否则原样返回模块名 —— 调用方拿到的
     * 永远是"可以显示的文字"，不需要自己兜底。模块名仍是所有接口的主键。
     *
     * @param accountId    provider 所属账号（不同服务器的 provider 列表互相独立）
     * @param providerName provider 模块名
     */
    public String getProviderDisplayName(String accountId, String providerName) {
        if (providerName == null || providerName.isEmpty()) {
            return providerName != null ? providerName : "";
        }
        String raw = prefs.getString(KEY_PROVIDER_LABELS_PREFIX + safeAccountId(accountId), "");
        if (raw == null || raw.isEmpty()) {
            return providerName;
        }
        try {
            String label = new JSONObject(raw).optString(providerName, "");
            return label.isEmpty() ? providerName : label;
        } catch (JSONException e) {
            return providerName;
        }
    }

    /**
     * 该账号的 provider 展示名缓存是否已经过期（从未拉取过也算过期）
     */
    public boolean isProviderDisplayNamesStale(String accountId) {
        long ts = prefs.getLong(KEY_PROVIDER_LABELS_TS_PREFIX + safeAccountId(accountId), 0L);
        return System.currentTimeMillis() - ts > PROVIDER_LABELS_TTL_MS;
    }

    private static String safeAccountId(String accountId) {
        return accountId != null ? accountId : "";
    }
    
    /**
     * 设置默认 Provider
     * @param provider AI Provider 名称（如 "openai", "anthropic"）
     */
    public void setDefaultProvider(String provider) {
        prefs.edit()
            .putString(KEY_DEFAULT_PROVIDER, provider)
            .apply();
    }
    
    /**
     * 获取默认 Provider
     * @return 默认 Provider 名称，未设置返回空字符串
     */
    public String getDefaultProvider() {
        return prefs.getString(KEY_DEFAULT_PROVIDER, "");
    }
    
    /**
     * 设置默认 Model
     * @param model Model 名称（如 "gpt-4o", "claude-3-5-sonnet-20241022"）
     */
    public void setDefaultModel(String model) {
        prefs.edit()
            .putString(KEY_DEFAULT_MODEL, model)
            .apply();
    }
    
    /**
     * 获取默认 Model
     * @return 默认 Model 名称，未设置返回空字符串
     */
    public String getDefaultModel() {
        return prefs.getString(KEY_DEFAULT_MODEL, "");
    }
    
    /**
     * 设置会话的默认上传路径（相对路径，如 "images/"）
     * @param sessionId 会话ID
     * @param path 默认上传路径（相对路径），null 或空字符串表示清除
     */
    public void setDefaultUploadPath(String sessionId, String path) {
        String key = KEY_UPLOAD_PATH_PREFIX + sessionId;
        if (path == null || path.isEmpty()) {
            prefs.edit().remove(key).apply();
        } else {
            // 确保以 / 结尾
            if (!path.endsWith("/")) {
                path = path + "/";
            }
            prefs.edit().putString(key, path).apply();
        }
    }
    
    /**
     * 获取会话的默认上传路径
     * @param sessionId 会话ID
     * @return 默认上传路径（如 "images/"），未设置返回空字符串
     */
    public String getDefaultUploadPath(String sessionId) {
        return prefs.getString(KEY_UPLOAD_PATH_PREFIX + sessionId, "");
    }
    
    /**
     * 清除会话的默认上传路径
     * @param sessionId 会话ID
     */
    public void clearDefaultUploadPath(String sessionId) {
        prefs.edit().remove(KEY_UPLOAD_PATH_PREFIX + sessionId).apply();
    }
    
    /**
     * 设置语言
     * @param language LANGUAGE_SYSTEM, LANGUAGE_ENGLISH, 或 LANGUAGE_CHINESE
     */
    public void setLanguage(int language) {
        prefs.edit()
            .putInt(KEY_LANGUAGE, language)
            .apply();
    }
    
    /**
     * 获取语言设置
     * @return LANGUAGE_SYSTEM, LANGUAGE_ENGLISH, 或 LANGUAGE_CHINESE
     */
    public int getLanguage() {
        return prefs.getInt(KEY_LANGUAGE, LANGUAGE_SYSTEM);
    }
    
    /**
     * 应用语言设置到 AppCompatDelegate
     * @param language 语言常量
     */
    public static void applyLanguage(int language) {
        switch (language) {
            case LANGUAGE_ENGLISH:
                AppCompatDelegate.setApplicationLocales(
                    LocaleListCompat.forLanguageTags("en"));
                break;
            case LANGUAGE_CHINESE:
                AppCompatDelegate.setApplicationLocales(
                    LocaleListCompat.forLanguageTags("zh"));
                break;
            case LANGUAGE_SYSTEM:
            default:
                AppCompatDelegate.setApplicationLocales(
                    LocaleListCompat.getEmptyLocaleList());
                break;
        }
    }
    
    /**
     * 设置主题模式
     * @param mode THEME_SYSTEM, THEME_LIGHT, 或 THEME_DARK
     */
    public void setThemeMode(int mode) {
        prefs.edit()
            .putInt(KEY_THEME_MODE, mode)
            .apply();
    }
    
    /**
     * 获取主题模式
     * @return THEME_SYSTEM, THEME_LIGHT, 或 THEME_DARK
     */
    public int getThemeMode() {
        return prefs.getInt(KEY_THEME_MODE, THEME_SYSTEM);
    }
    
    /**
     * 设置账户标签颜色索引
     * @param colorIndex 颜色索引 (0-4)，或 AUTO_COLOR_INDEX (-1) 表示自动分配
     */
    public void setAccountTagColorIndex(int colorIndex) {
        prefs.edit()
            .putInt(KEY_ACCOUNT_TAG_COLOR_INDEX, colorIndex)
            .apply();
    }
    
    /**
     * 获取账户标签颜色索引
     * @return 颜色索引 (0-4)，或 AUTO_COLOR_INDEX (-1) 表示自动分配
     */
    public int getAccountTagColorIndex() {
        return prefs.getInt(KEY_ACCOUNT_TAG_COLOR_INDEX, 2); // 默认蓝色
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

    public String getUrl() {
        return prefs.getString(KEY_URL, "");
    }

    public String getPort() {
        return prefs.getString(KEY_PORT, "");
    }

    public String getApiKey() {
        return prefs.getString(KEY_API_KEY, "");
    }

    public String getSession() {
        return prefs.getString(KEY_SESSION, "");
    }

    public String getFullUrl() {
        String url = getUrl();
        String port = getPort();
        
        if (url.isEmpty()) {
            return "";
        }
        
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "http://" + url;
        }
        
        // Remove trailing slash
        if (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        
        if (!port.isEmpty()) {
            url = url + ":" + port;
        }
        
        return url;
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

