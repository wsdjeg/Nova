package net.wsdjeg.nova;

import android.content.SharedPreferences;

import net.wsdjeg.nova.core.KeyValueStore;

/**
 * Android 端的 KeyValueStore 实现（SharedPreferences）
 *
 * 与旧代码完全等价：getXxx 带默认值，putXxx 走 apply() 异步落盘。
 * core 里的 {@link net.wsdjeg.nova.core.SettingsStore} 只认这个接口，
 * 桌面端换成自己的实现即可。
 */
public final class SharedPrefsStore implements KeyValueStore {

    private final SharedPreferences prefs;

    public SharedPrefsStore(SharedPreferences prefs) {
        this.prefs = prefs;
    }

    @Override
    public String getString(String key, String defValue) {
        return prefs.getString(key, defValue);
    }

    @Override
    public int getInt(String key, int defValue) {
        return prefs.getInt(key, defValue);
    }

    @Override
    public long getLong(String key, long defValue) {
        return prefs.getLong(key, defValue);
    }

    @Override
    public boolean getBoolean(String key, boolean defValue) {
        return prefs.getBoolean(key, defValue);
    }

    @Override
    public void putString(String key, String value) {
        prefs.edit().putString(key, value).apply();
    }

    @Override
    public void putInt(String key, int value) {
        prefs.edit().putInt(key, value).apply();
    }

    @Override
    public void putLong(String key, long value) {
        prefs.edit().putLong(key, value).apply();
    }

    @Override
    public void putBoolean(String key, boolean value) {
        prefs.edit().putBoolean(key, value).apply();
    }

    @Override
    public void remove(String key) {
        prefs.edit().remove(key).apply();
    }
}

