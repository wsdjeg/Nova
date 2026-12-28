package net.wsdjeg.nova.desktop;

import net.wsdjeg.nova.core.AccountStore;
import net.wsdjeg.nova.core.KeyValueStore;

/**
 * 桌面端账号管理
 *
 * 增删改查、默认账号规则、导入导出全部在 core 的 {@link AccountStore} 里，
 * 这里只补上「删账号时顺带清掉它的本地会话」这个钩子 ——
 * 与 Android 的 AccountManager 一样，core 不能引用各端的会话存储。
 */
final class DesktopAccountManager extends AccountStore {

    private SessionHook sessionHook;

    /**
     * 会话清理钩子
     *
     * 单独抽成接口是因为 AccountStore 先于 SessionStore 构造
     * （SessionStore 的构造函数需要 AccountStore），
     * 删账号时再取用，构造期不形成循环依赖。
     */
    interface SessionHook {
        void deleteAccountSessions(String accountId);
    }

    DesktopAccountManager(KeyValueStore store) {
        super(store);
    }

    void setSessionHook(SessionHook hook) {
        this.sessionHook = hook;
    }

    @Override
    protected void onAccountDeleted(String accountId) {
        if (sessionHook != null) {
            sessionHook.deleteAccountSessions(accountId);
        }
    }
}

