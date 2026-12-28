package net.wsdjeg.nova;

/**
 * 订阅配额窗口（单个 meter）
 *
 * 对应 GET /quota 响应中 providers.&lt;name&gt;.meters[] 的元素：
 * { "label": "5h", "percent": 30 }
 *
 * label 是窗口名称（5h / 7d / 1m 等，由 provider 自己声明），percent 为 0..100
 * 的整数，方向（已用 / 剩余）由 provider 语义决定，客户端不做假设，
 * 与 Neovim 标题栏里的 pill 保持完全一致的呈现。
 */
public class QuotaMeter {

    private final String label;
    private final int percent;

    public QuotaMeter(String label, int percent) {
        this.label = label != null ? label : "";
        this.percent = Math.max(0, Math.min(100, percent));
    }

    /** 窗口名称，如 "5h" / "7d" */
    public String getLabel() {
        return label;
    }

    /** 百分比 0..100 */
    public int getPercent() {
        return percent;
    }

    /** 与 Neovim pill 一致的文本形式，如 "5h 30%" */
    public String format() {
        return label + " " + percent + "%";
    }
}

