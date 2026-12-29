package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import java.util.List;

import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.Provider;
import net.wsdjeg.nova.core.SettingsStore;

/**
 * provider 列表的拉取与展示名缓存
 *
 * 与 Android 端 SessionSettingsActivity#loadProviders 的落盘动作对齐：
 * 拿到 GET /providers 之后立刻把 display_name 映射写进 SettingsStore
 * （{@code provider_labels_<accountId>}），这样会话列表与聊天页顶部
 * 直接用 getProviderDisplayName 渲染，不必各自再请求一次。
 *
 * 注意：display_name 只影响渲染，模块名仍是所有接口的主键 ——
 * 写进缓存的是「模块名 -> 展示名」的映射，会话里存的 provider 始终是模块名。
 */
final class ProviderCache {

    interface Callback {
        void onSuccess(List<Provider> providers);
        void onError(String error);
    }

    private ProviderCache() {
    }

    /**
     * 拉取 provider 列表并刷新该账号的展示名缓存
     *
     * 失败时不做任何重试也不打扰用户：调用方拿到 onError 后按「只有模块名」降级，
     * 与 Android 端的静默降级一致。
     */
    static void load(ApiClient apiClient, SettingsStore settings, String accountId,
                     Callback callback) {
        if (apiClient == null) {
            callback.onError(t("未配置账号"));
            return;
        }
        apiClient.getProviders(new ApiClient.ProvidersCallback() {
            @Override
            public void onSuccess(List<Provider> providers) {
                if (settings != null) {
                    settings.saveProviderDisplayNames(accountId,
                            Provider.toDisplayNameMap(providers));
                }
                callback.onSuccess(providers);
            }

            @Override
            public void onError(String error) {
                callback.onError(error);
            }
        });
    }

    /** 该账号的展示名缓存是否已过期（从未拉取过也算过期） */
    static boolean isStale(SettingsStore settings, String accountId) {
        return settings == null || settings.isProviderDisplayNamesStale(accountId);
    }
}

