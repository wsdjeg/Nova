package net.wsdjeg.nova.core;

/**
 * core 需要的界面文案
 *
 * 模型层有一处必须显示给用户的文字：{@link net.wsdjeg.nova.Session#getTitle()}
 * 在既没有 title 也没有首条消息时，要回退成一个「新会话」占位标题。
 * 这句文案在 Android 端是 R.string.new_session（中英两套），而 core 没有 R。
 *
 * 所以这里只留一个取值点，Android 端在 NovaApplication#onCreate 注册
 * SharedPreferences 之外的这份字符串资源；未注册时用英文兜底
 * （桌面端可以直接用默认值，也可以注册自己的实现）。
 */
public interface Labels {

    /** 空会话的占位标题（Android: R.string.new_session） */
    String newSessionLabel();

    /** 文案注册表，与 {@link Platforms} 同样式的静态持有 */
    final class Holder {

        private static volatile Labels instance = defaultLabels();

        private Holder() {
        }

        public static Labels get() {
            Labels l = instance;
            return l != null ? l : defaultLabels();
        }

        public static void set(Labels labels) {
            instance = labels;
        }

        private static Labels defaultLabels() {
            return () -> "New Session";
        }
    }
}

