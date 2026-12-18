package net.wsdjeg.nova;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 单个 provider 的订阅配额快照
 *
 * 对应 GET /quota 响应中 providers.&lt;name&gt; 对象：
 * {
 *   "supported": true,
 *   "meters": [ { "label": "5h", "percent": 30 }, ... ],
 *   "label": "5h 30% · 7d 50%",
 *   "age_ms": 12400,
 *   "refreshing": false,
 *   "failed": false
 * }
 *
 * 语义（与服务端一致）：
 * - supported=false          provider 未声明 usage，UI 整块隐藏
 * - meters 为空 + refreshing 首次拉取在途，客户端可短延迟重试
 * - failed=true              端点失败；若 meters 仍有值则为上次成功的数据
 * - age_ms                   快照年龄，服务端未给出时为 -1
 */
public class ProviderQuota {

    private final boolean supported;
    private final List<QuotaMeter> meters;
    private final String label;
    private final long ageMs;
    private final boolean refreshing;
    private final boolean failed;

    public ProviderQuota(boolean supported, List<QuotaMeter> meters, String label,
                         long ageMs, boolean refreshing, boolean failed) {
        this.supported = supported;
        this.meters = meters != null
                ? Collections.unmodifiableList(new ArrayList<>(meters))
                : Collections.emptyList();
        this.label = label != null ? label : "";
        this.ageMs = ageMs;
        this.refreshing = refreshing;
        this.failed = failed;
    }

    /** 该 provider 是否声明了配额端点（false 时 UI 隐藏整块） */
    public boolean isSupported() {
        return supported;
    }

    /** 各窗口的配额，可能为空（首次拉取中或拉取失败） */
    public List<QuotaMeter> getMeters() {
        return meters;
    }

    /** 是否有可显示的数值 */
    public boolean hasMeters() {
        return !meters.isEmpty();
    }

    /** 服务端渲染好的文本，如 "5h 30% · 7d 50%"（与 Neovim 标题一致） */
    public String getLabel() {
        return label;
    }

    /** 快照年龄（毫秒），-1 表示服务端未给出 */
    public long getAgeMs() {
        return ageMs;
    }

    /** 是否有拉取正在进行 */
    public boolean isRefreshing() {
        return refreshing;
    }

    /** 上一次拉取是否失败（meters 可能仍是旧值） */
    public boolean isFailed() {
        return failed;
    }
}

