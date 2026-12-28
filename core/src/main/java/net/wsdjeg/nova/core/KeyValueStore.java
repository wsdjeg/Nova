package net.wsdjeg.nova.core;

/**
 * 键值存储接缝（KeyValueStore seam）
 *
 * Android 端的实现是 SharedPreferences（见 :app 的 SharedPrefsStore），
 * 桌面端可以用 Properties / JSON 文件 / Preferences API，语义完全一致：
 * 按 key 存 string / int / long / boolean，读取时带默认值。
 *
 * 与 Android 的 SharedPreferences 对齐的两点约定：
 * - put / remove 立即返回，但落盘是异步的（对应 apply() 而不是 commit()），
 *   调用方不得假设「写完马上断电也在」
 * - 不提供 getAll / keys，避免 core 逻辑依赖存储层的遍历能力
 *   （桌面端若用 Properties 文件，实现这层过滤也行，但当前没有需求）
 */
public interface KeyValueStore {

    String getString(String key, String defValue);

    int getInt(String key, int defValue);

    long getLong(String key, long defValue);

    boolean getBoolean(String key, boolean defValue);

    void putString(String key, String value);

    void putInt(String key, int value);

    void putLong(String key, long value);

    void putBoolean(String key, boolean value);

    void remove(String key);
}

