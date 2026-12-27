package net.wsdjeg.nova;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.text.Spanned;
import android.text.TextPaint;
import android.widget.TextView;

import androidx.annotation.NonNull;

import io.noties.markwon.AbstractMarkwonPlugin;
import io.noties.markwon.ext.tables.TableRowSpan;

/**
 * 表格预排版插件：在第一次测量之前把表格行的嵌套 Layout 建好。
 *
 * 为什么需要它（流式渲染时表格闪烁的根因）：
 * Markwon 4.6.2 的 {@link TableRowSpan} 只有在 draw() 里才拿得到画布宽度，
 * 因此 getSize() 在 layouts 建好之前直接返回 0 宽、且不写字体度量（fm）：
 *
 * <pre>
 * getSize()  if (layouts.size() > 0) { ... fm.ascent = -(max + padding); }
 *            return width;            // 首次测量 = 0，高度也只有普通单行
 *
 * draw()     spanWidth = SpanUtils.width(canvas, text);
 *            if (recreateLayouts(spanWidth)) { width = spanWidth; makeNewLayouts(); }
 *            ...
 *            if (height != maxHeight) invalidator.invalidate();
 *                                     // -> TableRowsScheduler -> view.setText(view.getText())
 * </pre>
 *
 * 于是每次 setMarkdown 之后必然多出一帧中间态：表格按"零宽 + 单行高"被测出来，
 * 气泡先塌下去，随后二次 setText 才把正确高度补回来。流式输出每 80ms 一次
 * setMarkdown，就是每秒十几次"气泡缩一下再弹回来"——即用户看到的闪烁。
 *
 * 本插件在 afterSetText 阶段主动跑一遍 TableRowSpan#draw（绘制结果丢弃，
 * 只借它内部的 makeNewLayouts() 把列宽 / 行高算出来），真正的这一帧测量
 * 就能直接拿到正确高度与宽度，不再有塌陷中间态。
 *
 * 注册顺序有讲究：必须排在 TablePlugin 之前。
 * TablePlugin#afterSetText 才会调用 TableRowsScheduler.schedule 给行 span
 * 挂上 invalidator —— 我们预排版时 invalidator 还是 null，
 * draw() 里那句 invalidator.invalidate() 就不会被触发，
 * 也就不会多出一次 view.setText(view.getText()) 的整表重排。
 */
public class TablePremeasurePlugin extends AbstractMarkwonPlugin {

    /** 1x1 临时画布：预排版只看宽度与布局，绘制结果全部丢弃 */
    private final Bitmap scratchBitmap;
    private final Canvas scratchCanvas;

    /** 预排版用画笔：每次按目标 TextView 的 paint 刷新（字号、颜色、密度） */
    private final TextPaint scratchPaint = new TextPaint();

    public TablePremeasurePlugin() {
        this.scratchBitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        this.scratchCanvas = new Canvas(scratchBitmap);
    }

    @Override
    public void afterSetText(@NonNull TextView textView) {
        premeasureTableRows(textView);
    }

    /**
     * 预先跑一遍每个表格行的绘制，把嵌套 Layout 建出来。
     *
     * 视图宽度还未知（首次绑定 / 宽度正在变化）时直接跳过：
     * 列宽只能来自 TextView 的可用宽度（见 Markwon SpanUtils#width），
     * 拿不到宽度就交给 invalidator 的既有二次测量路径，不做无效预排版。
     */
    private void premeasureTableRows(@NonNull TextView textView) {
        final CharSequence text = textView.getText();
        if (!(text instanceof Spanned)) {
            return;
        }
        final Spanned spanned = (Spanned) text;

        final TableRowSpan[] rows =
            spanned.getSpans(0, spanned.length(), TableRowSpan.class);
        if (rows == null || rows.length == 0) {
            return;
        }

        // 与 SpanUtils#width 完全一致的宽度口径：视图宽度减去左右内边距
        final int available = textView.getWidth()
            - textView.getPaddingLeft() - textView.getPaddingRight();
        if (available <= 0) {
            return;
        }

        // 单元格文字是相对基准字号缩放出来的，基准必须来自 TextView 自身
        scratchPaint.set(textView.getPaint());

        for (TableRowSpan row : rows) {
            final int start = spanned.getSpanStart(row);
            final int end = spanned.getSpanEnd(row);
            if (start < 0 || end <= start) {
                continue;
            }
            // top / y / bottom 传 0：预排版不关心绘制位置，
            // 只要 draw() 内部的 width / layouts / height 被算出来
            row.draw(scratchCanvas, spanned, start, end, 0f, 0, 0, 0, scratchPaint);
        }
    }
}

