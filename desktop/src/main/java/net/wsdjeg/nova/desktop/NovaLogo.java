package net.wsdjeg.nova.desktop;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.stage.Stage;

/**
 * Nova 的 "N" logo（与 Android 端 {@code drawable/ic_launcher_about.xml} 同一套几何）
 *
 * Android 端 logo 是矢量图（vector drawable），桌面端没有 AAPT 去解析它，
 * 所以这里把同一份坐标用 Java2D 画出来：
 *
 * <pre>
 * 200 x 200 viewport（Android 端的 viewportWidth/Height）
 *   圆角矩形背景  radius 16，左上 #0D1117 -> 右下 #1F2937
 *   左竖线        x -43.75..-25   y -50..50   #00C2FF -> #4DB8E8（纵向渐变）
 *   右竖线        x  25..43.75    y -50..50   #9B6EF6 -> #6C5CE7（纵向渐变）
 *   斜线          (-25,-50) (-8.33,-50) (25,50) (8.33,50)  #00C2FF -> #6C5CE7
 * </pre>
 *
 * 用 AWT 画（不是 Canvas + snapshot）有两个原因：
 *   1. 同一段代码既能生成 JavaFX 的窗口图标（{@link #image}），也能在构建期
 *      写成 jpackage 需要的 png / ico / icns 文件（{@link NovaLogoWriter}），
 *      不用把一份 png 二进制塞进仓库、也不会和矢量源走形；
 *   2. AWT 绘制不要求 FX 线程，构建期那个 main 可以直接调用。
 *
 * 坐标与颜色必须和 Android 的 vector 保持一致 —— 两端是同一个产品，
 * 改一边记得改另一边（{@code ic_launcher_about.xml} / {@code ic_launcher.xml}）。
 */
final class NovaLogo {

    /** Android 矢量图的设计尺寸（viewportWidth / viewportHeight） */
    private static final double VIEWPORT = 200.0;
    /** 背景圆角半径（Android 端 16dp / 200dp） */
    private static final double CORNER_RADIUS = 16.0;

    // Android vector 里的 N 字母坐标（已相对中心点 100,100）
    private static final double BAR_TOP = -50.0;
    private static final double BAR_BOTTOM = 50.0;
    private static final double LEFT_BAR_LEFT = -43.75;
    private static final double LEFT_BAR_RIGHT = -25.0;
    private static final double RIGHT_BAR_LEFT = 25.0;
    private static final double RIGHT_BAR_RIGHT = 43.75;
    private static final double DIAGONAL_TOP_RIGHT = -8.33;
    private static final double DIAGONAL_BOTTOM_LEFT = 8.33;

    private static final Color BG_START = new Color(0x0D1117);
    private static final Color BG_END = new Color(0x1F2937);
    private static final Color BLUE_TOP = new Color(0x00C2FF);
    private static final Color BLUE_BOTTOM = new Color(0x4DB8E8);
    private static final Color PURPLE_TOP = new Color(0x9B6EF6);
    private static final Color PURPLE_BOTTOM = new Color(0x6C5CE7);

    /** 窗口图标用的几档尺寸：16px 标题栏到 256px 任务栏 / Dock */
    private static final int[] ICON_SIZES = {16, 32, 48, 64, 128, 256};

    /** 窗口图标缓存（FX 线程上懒建一次，之后每个 Stage 复用同一批 Image） */
    private static List<Image> cachedIcons;

    private NovaLogo() {
    }

    // ==================== 绘制 ====================

    /**
     * 把 logo 画进一张 ARGB 位图（任意尺寸，按 viewport 等比缩放）
     *
     * @param size 边长（像素）；输出为带 alpha 的方形图，圆角外透明
     */
    static BufferedImage render(int size) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL,
                    RenderingHints.VALUE_STROKE_PURE);

            g.scale(size / VIEWPORT, size / VIEWPORT);

            // 背景：圆角矩形 + 左上到右下的深色渐变
            g.setPaint(gradient(new Point2D.Double(0, 0),
                    new Point2D.Double(VIEWPORT, VIEWPORT), BG_START, BG_END));
            g.fill(new RoundRectangle2D.Double(0, 0, VIEWPORT, VIEWPORT,
                    CORNER_RADIUS * 2, CORNER_RADIUS * 2));

            // N 字母相对中心点 (100,100) 的坐标
            g.translate(VIEWPORT / 2, VIEWPORT / 2);

            // 左竖线（纵向渐变）
            g.setPaint(gradient(
                    new Point2D.Double(LEFT_BAR_LEFT, BAR_TOP),
                    new Point2D.Double(LEFT_BAR_LEFT, BAR_BOTTOM),
                    BLUE_TOP, BLUE_BOTTOM));
            g.fill(bar(LEFT_BAR_LEFT, LEFT_BAR_RIGHT));

            // 右竖线（纵向渐变）
            g.setPaint(gradient(
                    new Point2D.Double(RIGHT_BAR_LEFT, BAR_TOP),
                    new Point2D.Double(RIGHT_BAR_LEFT, BAR_BOTTOM),
                    PURPLE_TOP, PURPLE_BOTTOM));
            g.fill(bar(RIGHT_BAR_LEFT, RIGHT_BAR_RIGHT));

            // 斜线（左上到右下渐变），最后画：与 vector 里的书写顺序一致，盖在两根竖线上
            g.setPaint(gradient(
                    new Point2D.Double(LEFT_BAR_RIGHT, BAR_TOP),
                    new Point2D.Double(RIGHT_BAR_LEFT, BAR_BOTTOM),
                    BLUE_TOP, PURPLE_BOTTOM));
            g.fill(diagonal());
        } finally {
            g.dispose();
        }
        return image;
    }

    private static Rectangle2D bar(double left, double right) {
        return new Rectangle2D.Double(left, BAR_TOP, right - left, BAR_BOTTOM - BAR_TOP);
    }

    private static Path2D diagonal() {
        Path2D path = new Path2D.Double();
        path.moveTo(LEFT_BAR_RIGHT, BAR_TOP);
        path.lineTo(DIAGONAL_TOP_RIGHT, BAR_TOP);
        path.lineTo(RIGHT_BAR_LEFT, BAR_BOTTOM);
        path.lineTo(DIAGONAL_BOTTOM_LEFT, BAR_BOTTOM);
        path.closePath();
        return path;
    }

    private static LinearGradientPaint gradient(Point2D from, Point2D to,
                                                Color start, Color end) {
        return new LinearGradientPaint(from, to, new float[]{0f, 1f},
                new Color[]{start, end});
    }

    // ==================== JavaFX 侧 ====================

    /**
     * 生成 JavaFX 图片（关于页用）
     *
     * 不缓存：关于页每次打开都自己持有，尺寸固定 64px，没必要留着一份强引用。
     */
    static Image image(int size) {
        BufferedImage src = render(size);
        int width = src.getWidth();
        int height = src.getHeight();
        int[] pixels = src.getRGB(0, 0, width, height, null, 0, width);
        WritableImage image = new WritableImage(width, height);
        image.getPixelWriter().setPixels(0, 0, width, height,
                PixelFormat.getIntArgbInstance(), pixels, 0, width);
        return image;
    }

    /**
     * 给一个 Stage 挂上窗口 / 任务栏图标
     *
     * 多档尺寸一起给：JavaFX 会按目标平台挑最合适的那一张，只有一档时
     * 16px 标题栏或 256px 任务栏都会被缩放成糊的。
     *
     * 必须在 FX 线程调用（JavaFX 的 Image 构造有线程约束）。
     */
    static void applyTo(Stage stage) {
        if (stage == null) {
            return;
        }
        stage.getIcons().setAll(icons());
    }

    private static List<Image> icons() {
        if (cachedIcons == null) {
            List<Image> list = new ArrayList<>(ICON_SIZES.length);
            for (int size : ICON_SIZES) {
                list.add(image(size));
            }
            cachedIcons = list;
        }
        return cachedIcons;
    }
}

