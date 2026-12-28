package net.wsdjeg.nova;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;

import net.wsdjeg.nova.core.SettingsStore;

/**
 * 应用设置（Android 端）
 *
 * 读写逻辑（key 名、默认值、provider 展示名缓存、JSON 结构）已经全部上移到
 * :core 的 {@link SettingsStore}，底层换成 {@link net.wsdjeg.nova.core.KeyValueStore}
 * 接缝，桌面端可以直接复用同一套语义。
 *
 * 这里只保留 Android 独有的部分：
 * - 构造：拿到 SharedPreferences，包装成 SharedPrefsStore
 * - {@link #applyLanguage(int)}：调 AppCompatDelegate.setApplicationLocales
 *
 * 之所以做成「继承」而不是「包装」：:app 里有 12 处 new SettingsManager(context)
 * 以及大量 SettingsManager.THEME_* / VOICE_* / ACCOUNT_TAG_COLORS 常量引用，
 * 继承后这些调用点一行都不用改，也不改变它们的静态类型。
 */
public class SettingsManager extends SettingsStore {

    private static final String PREFS_NAME = "ChatAppSettings";

    public SettingsManager(Context context) {
        super(new SharedPrefsStore(
                context.getApplicationContext()
                        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)));
    }

    /**
     * 应用语言设置到 AppCompatDelegate（Android 独有：platform 的 locale 切换）
     *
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
}

