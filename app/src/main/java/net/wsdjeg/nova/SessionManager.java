package net.wsdjeg.nova;

import android.content.Context;
import android.content.SharedPreferences;

import net.wsdjeg.nova.core.SessionStore;

/**
 * 会话管理（Android 端）
 *
 * 会话列表的存取、已初始化标记、已读消息数、草稿、当前会话、账号过滤与
 * 孤儿清理等逻辑已经全部上移到 :core 的 {@link SessionStore}；底层存储换成
 * {@link net.wsdjeg.nova.core.KeyValueStore} 接缝，桌面端可以直接复用同一套语义。
 *
 * 这里只保留 Android 独有的部分：
 * - 用 Context 里的 SharedPreferences 组装 SessionStore
 * - 把 AccountManager 单例交给 SessionStore（loadSessions 需要「当前账号是谁」）
 */
public class SessionManager extends SessionStore {

    private static final String PREFS_NAME = "ChatAppSessions";

    public SessionManager(Context context) {
        super(newSharedPrefs(context), AccountManager.getInstance(context));
    }

    private static SharedPrefsStore newSharedPrefs(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return new SharedPrefsStore(prefs);
    }
}

