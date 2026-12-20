package net.wsdjeg.nova;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 单个 provider 的账户计量快照（订阅配额窗口 + 账户余额）
 *
 * 对应 GET /quota 响应中 providers.&lt;name&gt; 对象：
 * {
 *   "supported": true,
 *   "meters": [ { "label": "5h", "percent": 30 }, ... ],
 *   "balance": { "available": true, "currency": "CNY", "total": "110.00",
 *                "granted": "100.00", "topped_up": "10.00" },
 *   "label": "5h 30% · 7d 50% · 1m 62%",
 *   "age_ms": 12400,
 *   "refreshing": false,
 *   "failed": false
 * }
 *
 * 两类计量（与服务端 chat.quota 一致）：meters 是订阅的滚动窗口额度
 * （百分比），balance 是按量付费 key 的预付余额（带币种的金额）。一个
 * provider 可以只声明其一，也可以两者都声明 —— 因此两者都判空，而不是
 * 用 meters 的空否来代表「有没有数据」。
 *
 * 语义（与服务端一致）：
 * - supported=false          provider 未声明 usage / balance，UI 整块隐藏
 * - meters/balance 均为空 + refreshing 首次拉取在途，客户端可短延迟重试
 * - failed=true              端点失败；若值仍在则为上次成功的数据
 * - age_ms                   快照年龄，服务端未给出时为 -1
 * - refreshing / failed      是 provider 的，不是某一类的：两类一起拉，
 *                            客户端只判一个「还有东西在加载吗」更省事
 */
public class ProviderQuota {

    private final boolean supported;
    private final List<QuotaMeter> meters;
    private final QuotaBalance balance;
    private final String label;
    private final long ageMs;
    private final boolean refreshing;
    private final boolean failed;

    public ProviderQuota(boolean supported, List<QuotaMeter> meters, QuotaBalance balance,
                         String label, long ageMs, boolean refreshing, boolean failed) {
        this.supported = supported;
        this.meters = meters != null
                ? Collections.unmodifiableList(new ArrayList<>(meters))
                : Collections.emptyList();
        this.balance = balance;
        this.label = label != null ? label : "";
        this.ageMs = ageMs;
        this.refreshing = refreshing;
        this.failed = failed;
    }

    /** 该 provider 是否声明了计量端点（false 时 UI 隐藏整块） */
    public boolean isSupported() {
        return supported;
    }

    /** 各窗口的配额，可能为空（首次拉取中、拉取失败、或该 provider 只报余额） */
    public List<QuotaMeter> getMeters() {
        return meters;
    }

    /** 是否有可显示的窗口数值 */
    public boolean hasMeters() {
        return !meters.isEmpty();
    }

    /** 账户余额，null 表示该 provider 不报余额或尚无数据 */
    public QuotaBalance getBalance() {
        return balance;
    }

    public boolean hasBalance() {
        return balance != null;
    }

    /** 是否至少有一样可显示的东西（窗口或余额） */
    public boolean hasData() {
        return hasMeters() || hasBalance();
    }

    /** 服务端渲染好的文本，如 "5h 30% · 7d 50% · 1m 62%" / "¥110.00"（与 Neovim 标题一致） */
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

    /** 上一次拉取是否失败（数值可能仍是旧值） */
    public boolean isFailed() {
        return failed;
    }
}

