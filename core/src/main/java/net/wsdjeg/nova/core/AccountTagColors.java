package net.wsdjeg.nova.core;

/**
 * 账号标签调色板（账号色条 / 颜色选择器 / 头像底色共用）
 *
 * 原本只存在于 :app 的 SettingsManager#ACCOUNT_TAG_COLORS，但 core 的
 * {@link net.wsdjeg.nova.Account#hasCustomColor()} 也要校验下标范围，
 * 所以把这份唯一的数据搬到 core，SettingsManager 的那个常量改为引用这里
 * （下标语义、颜色值、顺序完全不变）。
 *
 * 色值本身是 UI 概念，但它是纯字符串常量，不引入任何平台依赖。
 */
public final class AccountTagColors {

    /** 索引与账号的 colorIndex 一一对应；-1 表示沿用全局设置 */
    public static final String[] COLORS = {
            "#FF6B6B",  // 红色
            "#4ECDC4",  // 青色
            "#45B7D1",  // 蓝色
            "#96CEB4",  // 绿色
            "#FFEAA7",  // 黄色
    };

    private AccountTagColors() {
    }
}

