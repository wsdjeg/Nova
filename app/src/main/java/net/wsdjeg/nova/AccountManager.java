package net.wsdjeg.nova;

import android.content.Context;
import android.content.SharedPreferences;

import net.wsdjeg.nova.core.AccountStore;

/**
 * 账号管理（Android 端）
 *
 * 账号的增删改查、默认账号规则、导入导出、颜色索引迁移等逻辑已经全部上移到
 * :core 的 {@link AccountStore}；底层存储换成 {@link net.wsdjeg.nova.core.KeyValueStore}
 * 接缝，桌面端可以直接复用同一套语义。
 *
 * 这里只保留 Android 独有的部分：
 * - 单例（旧调用点大量使用 {@link #getInstance(Context)}）
 * - 用 Context 里的 SharedPreferences 组装 AccountStore
 * - {@link #onAccountDeleted(String)}：删账号时顺带清掉该账号的本地会话
 *   （旧实现是 new SessionManager(appContext).deleteAccountSessions(...)）
 */
public class AccountManager extends AccountStore {

    private static final String PREF_NAME = "nova_accounts";

    private static AccountManager instance;
    private final Context appContext;

    private AccountManager(Context context) {
        super(newSharedPrefs(context));
        appContext = context.getApplicationContext();
    }

    private static SharedPrefsStore newSharedPrefs(Context context) {
        SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        return new SharedPrefsStore(prefs);
    }

    public static synchronized AccountManager getInstance(Context context) {
        if (instance == null) {
            instance = new AccountManager(context);
        }
        return instance;
    }

    /**
     * 删除账号后清理该账号的本地会话（含草稿、初始化标记）
     *
     * 旧实现里这一步写在 AccountManager#deleteAccount 的末尾；上移到 core 之后
     * 通过这个钩子回到 :app —— 因为 SessionManager 属于各端的存储实现。
     */
    @Override
    protected void onAccountDeleted(String accountId) {
        new SessionManager(appContext).deleteAccountSessions(accountId);
    }
}

