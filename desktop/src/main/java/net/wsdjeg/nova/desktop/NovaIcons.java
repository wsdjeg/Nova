package net.wsdjeg.nova.desktop;

import javafx.geometry.Bounds;
import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.scene.text.Font;
import javafx.scene.text.Text;

/**
 * 桌面端图标（SVG path -> JavaFX 节点）
 *
 * 为什么不用 emoji 字形：JavaFX 不像 Android 那样自带彩色 emoji 字体，
 * `🧠` / `⚡` / `🔧` / `✅` 这类字符在各平台上不是缺字（豆腐块）、就是被
 * 降级成黑白单色，在卡片里比图标还刺眼。所以桌面端一律用 SVG 图标，
 * Android 端继续用 emoji（那边有系统 emoji 字体，不是同一个问题）。
 *
 * 图形坐标与 Android 端一一对应 —— 能用 vector drawable 的就照抄它的
 * {@code pathData}（见 {@code app/src/main/res/drawable/ic_*.xml}），
 * 不能的就取同一套 Material Design 图标。这样两端是同一个产品的观感，
 * 改了图标记得两边一起改（同 {@link NovaLogo} 的约定）。
 *
 * 用法（图标是装饰，鼠标事件保持穿透，点击落在父容器上）：
 *
 *     NovaIcons.of(NovaIcons.BOLT, 11, "#999999")
 *     NovaIcons.button(NovaIcons.STAR, 16, "#2196F3", "设为当前账号")
 *     icon.setPath(NovaIcons.CHEVRON_UP)   // 需要切换图形时（展开 / 收起箭头）
 */
final class NovaIcons {

    /** 缓存命中闪电图标的填充色（Android colors.xml 的 warning） */
    static final String CACHE_BOLT_COLOR = "#FF9800";

    /** 思考过程卡片标题（Material: psychology） */
    static final String BRAIN = "M13 8.57a1.43 1.43 0 1 0 0 2.86 1.43 1.43 0 0 0 0-2.86z"
            + "M13 3C9.25 3 6.2 5.94 6.02 9.64L4.1 12.2a.5.5 0 0 0 .4.8H6v3c0 1.1.9 2 2 2h1v3h7v-4.68"
            + "A6.999 6.999 0 0 0 13 3zm3 7c0 .13-.01.26-.02.39l.83.66c.08.06.1.16.05.25l-.8 1.39"
            + "c-.05.09-.16.12-.24.09l-.99-.4c-.21.16-.43.29-.67.39L14 13.83c-.01.1-.1.17-.2.17h-1.6"
            + "c-.1 0-.18-.07-.2-.17l-.15-1.06c-.25-.1-.47-.23-.68-.39l-.99.4c-.09.03-.2 0-.25-.09"
            + "l-.8-1.39a.19.19 0 0 1 .05-.25l.84-.66c-.01-.13-.02-.26-.02-.39s.02-.27.04-.39"
            + "l-.85-.66c-.08-.06-.1-.16-.05-.26l.8-1.38c.05-.09.15-.12.24-.09l1 .4"
            + "c.2-.15.43-.29.67-.39L12 6.17c.02-.1.1-.17.2-.17h1.6c.1 0 .18.07.2.17l.15 1.06"
            + "c.24.1.46.23.67.39l1-.4c.09-.03.2 0 .24.09l.8 1.38a.2.2 0 0 1-.05.26l-.85.66"
            + "c.03.12.04.25.04.39z";

    /** 工具调用卡片状态图标（Material: build / 扳手） */
    static final String TOOL = "M22.7 19l-9.1-9.1c.9-2.3.4-5-1.5-6.9-2-2-5-2.4-7.4-1.3L9 6 6 9 1.6 4.7"
            + "C.4 7.1.9 10.1 2.9 12.1c1.9 1.9 4.6 2.4 6.9 1.5l9.1 9.1c.4.4 1 .4 1.4 0l2.3-2.3"
            + "c.5-.4.5-1.1.1-1.4z";

    /** 工具执行成功（Material: check_circle） */
    static final String CHECK = "M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2z"
            + "m-2 15l-5-5 1.41-1.41L10 14.17l7.59-7.59L19 8l-9 9z";

    /**
     * 工具执行失败（Material: cancel）
     *
     * 注意这两段拼接处必须有空格：`... 12 10.59` + `" 15.59 7 ..."`。
     * 少了那个空格会拼成 `10.5915.59`，SVG 解析器把 `10.5915` 读成单个坐标，
     * 叉号的右半边整块被拉成一条斜线（卡片左上角看起来就不像叉叉）。
     */
    static final String ERROR = "M12 2C6.47 2 2 6.47 2 12s4.47 10 10 10 10-4.47 10-10S17.53 2 12 2z"
            + "m5 13.59L15.59 17 12 13.41 8.41 17 7 15.59 10.59 12 7 8.41 8.41 7 12 10.59"
            + " 15.59 7 17 8.41 13.41 12 17 15.59z";

    /** 缓存命中（Material: bolt） */
    static final String BOLT = "M11 21h-1l1-7H7.5c-.58 0-.57-.32-.38-.66.19-.34.05-.08.07-.12"
            + "C8.48 10.94 10.42 7.54 13 3h1l-1 7h3.5c.49 0 .56.33.47.51l-.07.15"
            + "C12.96 17.55 11 21 11 21z";

    /** token 用量徽章的「输入」箭头（Material: arrow_upward） */
    static final String ARROW_UP = "m4 12 1.41 1.41L11 7.83V20h2V7.83l5.58 5.59L20 12l-8-8-8 8z";

    /** token 用量徽章的「输出」箭头（Material: arrow_downward） */
    static final String ARROW_DOWN = "m20 12-1.41-1.41L13 16.17V4h-2v12.17l-5.58-5.59L4 12l8 8 8-8z";

    /** 置顶标记（Android ic_pin.xml，同一个 viewport 与 pathData） */
    static final String PIN = "M16,9V4l1,0c0.55,0 1,-0.45 1,-1s-0.45,-1 -1,-1H7c-0.55,0 -1,0.45 -1,1"
            + "s0.45,1 1,1l1,0v5c0,1.66 -1.34,3 -3,3v2h5.97v7l1,1l1,-1v-7H19v-2"
            + "c-1.66,0 -3,-1.34 -3,-3z";

    /** 实心星标（Android ic_account_star.xml） */
    static final String STAR = "M12,17.27L18.18,21l-1.64,-7.03L22,9.24l-7.19,-0.61L12,2 9.19,8.63 2,9.24"
            + "l5.46,4.73L5.82,21z";

    /** 空心星标（Android ic_account_star_border.xml） */
    static final String STAR_BORDER = "M22,9.24l-7.19,-0.62L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21 "
            + "12,17.27 18.18,21l-1.63,-7.03L22,9.24zM12,15.4l-3.76,2.27 1,-4.28 -3.32,-2.88 "
            + "4.38,-0.38L12,6.1l1.71,4.04 4.38,0.38 -3.32,2.88 1,4.28L12,15.4z";

    /** 编辑（Android ic_account_edit.xml，铅笔） */
    static final String EDIT = "M3,17.25V21h3.75L17.81,9.94l-3.75,-3.75L3,17.25zM20.71,7.04"
            + "c0.39,-0.39 0.39,-1.02 0,-1.41l-2.34,-2.34c-0.39,-0.39 -1.02,-0.39 -1.41,0"
            + "l-1.83,1.83 3.75,3.75 1.83,-1.83z";

    /** 删除（Android ic_account_delete.xml，垃圾桶） */
    static final String DELETE = "M6,19c0,1.1 0.9,2 2,2h8c1.1,0 2,-0.9 2,-2L18,7L6,7v12zM19,4h-3.5l-1,-1"
            + "h-5l-1,1L5,4v2h14L19,4z";

    /** 展开 / 收起提示的上箭头（Android ic_arrow_up.xml） */
    static final String CHEVRON_UP = "M7.41,15.41L12,10.83l4.59,4.58L18,14l-6,-6 -6,6 1.41,1.41z";

    /** 展开 / 收起提示的下箭头（Android ic_arrow_down.xml） */
    static final String CHEVRON_DOWN = "M7.41,8.59L12,13.17l4.59,-4.58L18,10l-6,6 -6,-6 1.41,-1.41z";

    /** 关闭 / 移除（Android ic_close.xml） */
    static final String CLOSE = "M19,6.41L17.59,5 12,10.59 6.41,5 5,6.41 10.59,12 5,17.59 6.41,19 "
            + "12,13.41 17.59,19 19,17.59 13.41,12z";

    private NovaIcons() {
    }

    /**
     * 生成一个固定尺寸的图标节点
     *
     * 返回的容器 min / pref / max 都是 {@code size}，放进 HBox / VBox 里不会
     * 因为图形本身的 bbox 大小不同把行高撑歪（图标 bbox 不统一：圆形图标满
     * 24，闪电只有 17 宽）。
     *
     * 缩放按「缩放后最长边 = size」算，而不是直接拿 viewport(24) 去除 ——
     * 细长的图标（闪电、上/下箭头）按 viewport 缩会看起来小一圈，和圆形
     * 图标并排时高矮不齐。缩放以 layoutBounds 中心为轴，再把中心平移到
     * size/2，所以缩完的图标在容器里是居中的。
     *
     * 用 Pane 而不是 StackPane 装：Pane 不会重新排布子节点，位置完全由
     * 这里算好的 translate 决定；StackPane 按 layoutBounds（未缩放、且
     * minX/minY 未必是 0）居中，缩放后的位置会再被它挪一次。
     *
     * @param path  SVG path data（24 viewport，本类的常量）
     * @param size  期望的边长（像素）
     * @param color 填充色（#RRGGBB）
     */
    static Icon of(String path, double size, String color) {
        return new Icon(path, size, color);
    }

    /**
     * TextFlow 里的一段文字（颜色 / 字号显式给）
     *
     * 长文本要跟着容器宽度折行时用 TextFlow（Label 的 wrapText 里塞不进图标），
     * 图标作为嵌入节点跟文字共用同一条基线（见 {@link Icon#getBaselineOffset}）。
     */
    static Text text(String s, double fontSize, String color) {
        Text text = new Text(s == null ? "" : s);
        text.setFont(Font.font(fontSize));
        text.setFill(Color.web(color));
        return text;
    }

    /**
     * 纯图标按钮（无文字、无边框，只有图标 + 提示语）
     *
     * 与 Android 的 ImageButton + contentDescription 同一个意思：图标本身不带
     * 文字，可读性全靠 tooltip（对应 contentDescription）。
     */
    static Button button(String path, double size, String color, String tooltip) {
        Button button = new Button();
        button.setGraphic(of(path, size, color));
        button.setStyle("-fx-background-color: transparent; -fx-padding: 1 4 1 4;"
                + " -fx-cursor: hand;");
        if (tooltip != null && !tooltip.isEmpty()) {
            button.setTooltip(new Tooltip(tooltip));
        }
        return button;
    }

    /**
     * 图标节点：一个定尺寸的 Pane + 一条 SVGPath
     *
     * 需要切换图形的地方（展开 / 收起箭头）持有这个类型，用 {@link #setPath}
     * 换形状，而不是重建节点 —— 折叠状态是在卡片上闭包改的，节点换了闭包就
     * 指向旧节点了。
     */
    static final class Icon extends Pane {

        private final SVGPath shape = new SVGPath();
        private final double size;

        private Icon(String path, double size, String color) {
            this.size = size;
            shape.setFill(Color.web(color));
            getChildren().add(shape);
            setMinSize(size, size);
            setPrefSize(size, size);
            setMaxSize(size, size);
            // 图标是装饰：鼠标事件必须落到父容器（卡片 / 提示行 / 按钮）上
            setMouseTransparent(true);
            setPath(path);
        }

        /**
         * TextFlow 把非 Text 子节点当「嵌入对象」，按各自的 baselineOffset 对齐
         * 到文字基线。{@code Node} 上没有 setter（setBaselineOffset 并不存在），
         * 唯一的口子就是重写 {@code Parent#getBaselineOffset()} —— 默认实现返回
         * {@link #BASELINE_OFFSET_SAME_AS_HEIGHT}，那样图标会整个沉到基线下方。
         *
         * 取 0.8 * size 让图标大致以文字中线居中（与文字混排时最不突兀）。
         */
        @Override
        public double getBaselineOffset() {
            return size * 0.8;
        }

        /** 换成另一条路径（同一 viewport），尺寸与居中自动重算 */
        void setPath(String path) {
            shape.setContent(path == null ? "" : path);
            Bounds bounds = shape.getBoundsInLocal();
            double longest = Math.max(bounds.getWidth(), bounds.getHeight());
            double scale = longest > 0 ? size / longest : 1;
            shape.setScaleX(scale);
            shape.setScaleY(scale);
            shape.setTranslateX(size / 2 - (bounds.getMinX() + bounds.getWidth() / 2));
            shape.setTranslateY(size / 2 - (bounds.getMinY() + bounds.getHeight() / 2));
        }
    }
}

