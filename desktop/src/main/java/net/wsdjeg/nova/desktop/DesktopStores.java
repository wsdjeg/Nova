package net.wsdjeg.nova.desktop;

import java.nio.file.Path;

/**
 * 桌面端的三个键值存储
 *
 * 与 Android 端的三个 SharedPreferences 文件一一对应，
 * 这样两端的账号 / 会话 / 设置 JSON 结构完全一致（见 core 的
 * AccountStore / SessionStore / SettingsStore）。
 */
final class DesktopStores {

    final PropertiesStore accounts;
    final PropertiesStore sessions;
    final PropertiesStore settings;

    DesktopStores(Path dir) {
        this.accounts = new PropertiesStore(dir.resolve("nova_accounts.properties"));
        this.sessions = new PropertiesStore(dir.resolve("nova_sessions.properties"));
        this.settings = new PropertiesStore(dir.resolve("nova_settings.properties"));
    }

    /** 退出前把三份数据立即落盘 */
    void flushAll() {
        accounts.flushNow();
        sessions.flushNow();
        settings.flushNow();
    }
}

