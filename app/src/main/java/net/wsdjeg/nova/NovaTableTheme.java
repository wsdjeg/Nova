package net.wsdjeg.nova;

import android.content.Context;

import androidx.annotation.NonNull;

import io.noties.markwon.ext.tables.TablePlugin;
import io.noties.markwon.ext.tables.TableTheme;

/**
 * 表格主题（所有 Markwon 实例共用一份，见 MessageAdapter / AboutActivity）。
 *
 * 为什么要把奇数行背景关掉：
 *   Markwon 默认给奇数行刷一层"文字色 × alpha 22"的斑马纹（TableTheme
 *   TABLE_ODD_ROW_DEF_ALPHA = 22）。在 AI 气泡底色 #E0E0E0 上压出来的结果
 *   正好是 #CCCCCC，与行内代码底色 code_block_bg（#CCCCCC）**完全相等** ——
 *   表格第 3 行（header 算第 1 行之后的第一个奇数数据行）的行内代码背景
 *   与行底色融为一体，inline code 直接"消失"。
 *   只要两者都用"中性灰 + 低透明度覆盖"取值，数值迟早还会再撞一次，
 *   所以这里不去微调颜色，而是**干脆不要斑马纹**：所有行背景一致（全透明），
 *   行内代码成为表格里唯一的浅灰底块，层次不再依赖数值差。
 *
 * 注意 TableTheme 的 0 是"使用默认值"的哨兵（见 TableTheme#applyTableOddRowStyle），
 * 传 0 反而会退回默认斑马纹，所以这里用一个 alpha = 0 但整数非零的透明色：
 *   TableRowSpan#draw 里 `if (paint.getColor() != 0)` 判断通过 -> 画一个
 *   alpha 0 的矩形 -> 视觉上无任何变化。
 */
public final class NovaTableTheme {

    private NovaTableTheme() {}

    /**
     * "没有背景"的透明色。必须非 0，否则会命中 TableTheme 的默认斑马纹哨兵。
     */
    private static final int NO_BACKGROUND = 0x00FFFFFF;

    /**
     * 创建表格插件：默认 theme（4dp 单元格内边距 / 1dp 边框）+
     * 奇数行不刷斑马纹。
     *
     * 不能用 {@code TablePlugin.create(ThemeConfigure)}：那个工厂方法用
     * {@code new TableTheme.Builder()} 起手（不走 buildWithDefaults），
     * 会把 tableCellPadding 变成 0、边框宽度退回描边宽度，
     * 表格外观整体变样。因此这里显式用 {@code buildWithDefaults}。
     */
    @NonNull
    public static TablePlugin createPlugin(@NonNull Context context) {
        final TableTheme theme = TableTheme.buildWithDefaults(context)
            .tableOddRowBackgroundColor(NO_BACKGROUND)
            .build();
        return TablePlugin.create(theme);
    }
}

