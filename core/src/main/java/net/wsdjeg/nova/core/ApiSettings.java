package net.wsdjeg.nova.core;

/**
 * ApiConfig 需要的设置来源
 *
 * core 里的 ApiConfig 原本直接依赖 :app 的 SettingsManager（SharedPreferences +
 * AppCompatDelegate，纯 Android）。这里只抽出 API 层真正用到的三个读取方法，
 * Android 端的 SettingsManager 直接 implements 本接口，因此
 * {@code new ApiConfig(settingsManager)} 的调用点无需改动。
 */
public interface ApiSettings {

    /** 服务器地址（含协议与端口），未配置时返回空串 */
    String getFullUrl();

    /** X-API-Key，未配置时返回空串 */
    String getApiKey();

    /** 默认会话 ID，未设置时返回空串 */
    String getSession();
}

