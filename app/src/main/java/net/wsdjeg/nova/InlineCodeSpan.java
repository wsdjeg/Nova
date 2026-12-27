package net.wsdjeg.nova;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Paint.FontMetricsInt;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.LeadingMarginSpan;
import android.text.style.LineBackgroundSpan;
import android.text.style.MetricAffectingSpan;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.noties.markwon.core.spans.TextLayoutSpan;

/**
 * 自定义行内代码 Span。
 *
 * 一个类实现两个接口，协同完成行内代码的渲染：
 *
 * 1. MetricAffectingSpan —— 修改文本测量属性（等宽字体、0.87 倍字号）。
 *    ⚠️ 不能改用 ReplacementSpan：ReplacementSpan 在 StaticLayout 中被视为
 *    不可分割的原子单元，无法在其内部断行，表格单元格中的长代码标识符
 *    会溢出列宽。MetricAffectingSpan 仅修改 TextPaint 属性，不影响断行。
 *
 * 2. LineBackgroundSpan —— 自绘代码背景（圆角矩形）。
 *
 * 为什么不再使用 TextPaint.bgColor 绘制背景？
 *    AOSP 的 TextLine 绘制 bgColor 的矩形是
 *        drawRect(leftX, lineTop(n), rightX, lineTop(n + 1))
 *    即完整的行高（含 lineSpacingExtra），且相邻行边界连续
 *    （lineBottom(n) == lineTop(n + 1)）。当段落中上下两行都含行内代码时，
 *    两块背景零间隙垂直粘连，连成一大块；而且无法做圆角。
 *
 * 垂直范围为什么以 baseline（基线）为准，而不是 top / bottom？
 *    Layout#drawBackground 传给 LineBackgroundSpan 的 top / bottom 是**行盒**
 *    边界，行盒高度取决于该段排版的 lineSpacingExtra：
 *      - 正文 TextView 设了 lineSpacingExtra="4dp"，行盒比字体框高 4dp；
 *      - 表格单元格是 TableRowSpan 内部新建的嵌套 StaticLayout，行距为 0。
 *    同一份 Span 在两处就会画出高度不同的背景 —— 这正是「表格里的行内代码
 *    和正文的行内代码样式不一样」的根因。
 *    因此纵向范围改为：以 baseline 为锚点，取**代码文字自身字体度量**
 *    （apply() 后的 ascent / descent）上下各外扩 VERTICAL_PADDING_DP。
 *    该口径与 lineSpacingExtra 无关，正文与表格单元格必然一致；同时字体框
 *    比行盒小，相邻两行的代码背景之间自然留出间隙，不会粘连。
 *
 * 但外扩量必须被**行盒**截断（见下方 clamp）：
 *    上面「行盒比字体框高」这个前提只在正文（有 lineSpacingExtra）成立。
 *    表格单元格的行距为 0，一旦某一行整行都是行内代码，该行行盒高度就恰好
 *    等于 code 字体框 —— 上下各 1.5dp 的外扩无处安放，会溢到相邻行：
 *    下一行背景向上溢出 1.5dp、上一行背景向下溢出 1.5dp，两块背景互相
 *    压叠 3dp（约行高的 1/4），看起来就是「下一行 inline code 的背景盖住
 *    了上一行底部」。
 *    因此背景再做一次 clamp：绝不越出本行行盒的 top / bottom。正文里行盒
 *    本来就放得下外扩（4dp 行距），clamp 是空操作，观感不变；只有行盒过紧
 *    （表格单元格整行代码）时才把外扩收掉，从而不可能与相邻行压叠。
 *    注意 clamp 同时不能缩进 code 字体框以内，否则会裁掉字形。
 *
 * 水平定位策略：
 * - 表格单元格（Markwon TableRowSpan 使用嵌套 StaticLayout 绘制单元格）：
 *   通过 TextLayoutSpan.layoutOf() 拿到嵌套 Layout，用 getPrimaryHorizontal()
 *   精确查询文本坐标，自动处理单元格对齐（ALIGN_CENTER 等）。
 * - 普通段落：本应用所有渲染 Markdown 的 TextView 均未设置 gravity
 *   （即 ALIGN_NORMAL + LTR），行首 x = left + LeadingMarginSpan 累计缩进
 *   （列表、引用块等），再按文本测量推进到代码片段的起点。
 */
public class InlineCodeSpan extends MetricAffectingSpan implements LineBackgroundSpan {

    private static final float TEXT_SIZE_RATIO = 0.87f;

    /** 背景圆角半径（dp）：柔和的小圆角 */
    private static final float CORNER_RADIUS_DP = 3f;

    /**
     * 背景在代码字体框上下各外扩的量（dp）。
     * 既给代码留出呼吸空间，也让表格单元格（行距为 0）里上下相邻两行的
     * 代码背景之间保留间隙，不与正文出现差异。
     */
    private static final float VERTICAL_PADDING_DP = 1.5f;

    private final int backgroundColor;
    private final float density;

    /** 背景画笔（成员复用，避免绘制期频繁分配） */
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** 背景矩形（成员复用） */
    private final RectF bgRect = new RectF();

    /** 度量工作画笔：以基准画笔为底套用 apply()，取代码文字自身的 ascent / descent */
    private final TextPaint metricsPaint = new TextPaint();

    /** 度量结果（成员复用） */
    private final FontMetricsInt metrics = new FontMetricsInt();

    /** 测量工作画笔：以行的 TextPaint 为基准，逐段应用 MetricAffectingSpan 后测量 */
    private final TextPaint workPaint = new TextPaint();

    /**
     * @param backgroundColor 行内代码背景色，传 0 则在绘制时根据文字颜色自动计算（alpha=25）
     * @param density         屏幕密度，用于把圆角半径 / 纵向外扩量换算成像素
     */
    public InlineCodeSpan(int backgroundColor, float density) {
        this.backgroundColor = backgroundColor;
        this.density = density;
    }

    @Override
    public void updateMeasureState(@NonNull TextPaint paint) {
        apply(paint);
    }

    @Override
    public void updateDrawState(@NonNull TextPaint paint) {
        apply(paint);
    }

    private void apply(@NonNull TextPaint paint) {
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setTextSize(paint.getTextSize() * TEXT_SIZE_RATIO);

        // 注意：这里刻意不设置 paint.bgColor。
        // bgColor 由系统按整行高矩形绘制，相邻行背景必然粘连（见类注释），
        // 背景改由 drawBackground() 自绘以控制垂直范围与圆角。
    }

    /**
     * 自绘行内代码背景（圆角矩形）。
     *
     * 每一个与代码相交的显示行都会调用一次本方法（代码跨行时，
     * 每行各自绘制一块背景）。
     */
    @Override
    public void drawBackground(@NonNull Canvas canvas, @NonNull Paint paint,
                               int left, int right, int top, int baseline, int bottom,
                               @NonNull CharSequence text, int start, int end, int lnum) {
        if (!(text instanceof Spanned)) return;
        Spanned spanned = (Spanned) text;

        int spanStart = spanned.getSpanStart(this);
        int spanEnd = spanned.getSpanEnd(this);
        if (spanStart < 0 || spanEnd <= spanStart) return;

        // 本行与代码 span 的交集
        int codeStart = Math.max(spanStart, start);
        int codeEnd = Math.min(spanEnd, end);
        if (codeEnd <= codeStart) return;

        // drawBackground 传入的是未套用本 span 的基准画笔（Layout 的 mPaint）
        if (!(paint instanceof TextPaint)) return;
        TextPaint base = (TextPaint) paint;

        float x0;
        float x1;

        Layout layout = TextLayoutSpan.layoutOf(spanned);
        if (layout != null) {
            // 表格单元格：代码渲染在嵌套 Layout 中，
            // 直接查询精确坐标（自动处理对齐、缩进）
            float a = layout.getPrimaryHorizontal(codeStart);
            float b = layout.getPrimaryHorizontal(codeEnd);
            x0 = Math.min(a, b);
            x1 = Math.max(a, b);
        } else {
            // 普通段落：需要行基准画笔做文本测量
            float lineX = left + resolveLeadingMargin(spanned, start);
            x0 = lineX + measureSpannedWidth(base, spanned, start, codeStart);
            x1 = x0 + measureSpannedWidth(base, spanned, codeStart, codeEnd);
        }

        if (x1 <= x0) return;

        // 纵向：以基线为锚点 + 代码文字自身字体度量。
        // 不能用 top / bottom 直接当范围 —— 那是行盒边界，正文被
        // lineSpacingExtra 撑高、表格单元格行距为 0，两处高度会不一致。
        metricsPaint.set(base);
        apply(metricsPaint);
        metricsPaint.getFontMetricsInt(metrics);

        final float codeTop = baseline + metrics.ascent;
        final float codeBottom = baseline + metrics.descent;

        float padding = VERTICAL_PADDING_DP * density;
        float bgTop = codeTop - padding;
        float bgBottom = codeBottom + padding;

        // 外扩量不得越出本行行盒：表格单元格行距为 0，整行都是代码时行盒
        // 高度就等于 code 字体框，外扩会溢到相邻行，让下一行的背景盖住上一行
        // 底部约 1/4。正文的行盒（含 4dp 行距）本来就放得下，这里不会触发。
        // 下限是 code 字体框：宁可贴到行盒边，也不裁掉字形。
        if (bgTop < top) {
            bgTop = Math.min(top, codeTop);
        }
        if (bgBottom > bottom) {
            bgBottom = Math.max(bottom, codeBottom);
        }
        if (bgBottom <= bgTop) return;

        bgRect.set(x0, bgTop, x1, bgBottom);

        float radius = CORNER_RADIUS_DP * density;
        radius = Math.min(radius, (bgBottom - bgTop) / 2f);
        radius = Math.min(radius, (x1 - x0) / 2f);

        bgPaint.setColor(resolveBackgroundColor(base));
        bgPaint.setStyle(Paint.Style.FILL);
        canvas.drawRoundRect(bgRect, radius, radius, bgPaint);
    }

    private int resolveBackgroundColor(Paint paint) {
        return backgroundColor != 0
                ? backgroundColor
                : (paint.getColor() & 0x00FFFFFF) | (25 << 24);
    }

    /**
     * 计算覆盖本行的 LeadingMarginSpan 的累计缩进（列表、引用块等）。
     * 段落首行判定与 Layout 一致：行首 offset 为 0，或前置字符是 '\n'。
     */
    private static float resolveLeadingMargin(Spanned spanned, int lineStart) {
        int queryEnd = Math.min(lineStart + 1, spanned.length());
        if (queryEnd <= lineStart) return 0f;

        LeadingMarginSpan[] spans =
                spanned.getSpans(lineStart, queryEnd, LeadingMarginSpan.class);
        if (spans == null || spans.length == 0) return 0f;

        boolean firstLine = lineStart == 0
                || spanned.charAt(lineStart - 1) == '\n';

        float margin = 0f;
        for (LeadingMarginSpan span : spans) {
            margin += span.getLeadingMargin(firstLine);
        }
        return margin;
    }

    /**
     * 测量 spanned 文本 [from, to) 的水平宽度。
     *
     * 按 MetricAffectingSpan 的边界把区间切成若干段，逐段应用该段上生效的
     * span 属性后测量，与系统 TextLine 的绘制行为保持一致。这样同一行内
     * "普通文字 + 代码" 混排（或一行内出现多个行内代码）时，背景的水平
     * 定位依然准确。
     */
    private float measureSpannedWidth(TextPaint base, Spanned spanned, int from, int to) {
        if (from >= to) return 0f;

        MetricAffectingSpan[] spans =
                spanned.getSpans(from, to, MetricAffectingSpan.class);
        if (spans == null || spans.length == 0) {
            return base.measureText(spanned, from, to);
        }

        // 收集段边界点：from、to 以及落在区间内的各 span 起止点
        int[] spanStarts = new int[spans.length];
        int[] spanEnds = new int[spans.length];
        List<Integer> points = new ArrayList<>(spans.length * 2 + 2);
        points.add(from);
        points.add(to);
        for (int i = 0; i < spans.length; i++) {
            int ss = spanned.getSpanStart(spans[i]);
            int se = spanned.getSpanEnd(spans[i]);
            spanStarts[i] = ss;
            spanEnds[i] = se;
            if (se > ss) {
                if (ss > from && ss < to) points.add(ss);
                if (se > from && se < to) points.add(se);
            }
        }
        Collections.sort(points);

        float width = 0f;
        for (int i = 0; i < points.size() - 1; i++) {
            int segStart = points.get(i);
            int segEnd = points.get(i + 1);
            if (segEnd <= segStart) continue;

            workPaint.set(base);
            for (int j = 0; j < spans.length; j++) {
                // 段被该 span 完全覆盖时才应用其属性
                if (spanStarts[j] <= segStart && spanEnds[j] >= segEnd) {
                    spans[j].updateMeasureState(workPaint);
                }
            }
            width += workPaint.measureText(spanned, segStart, segEnd);
        }
        return width;
    }
}

