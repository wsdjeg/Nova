package net.wsdjeg.nova;

import java.util.HashMap;
import java.util.Map;

/**
 * 账户余额（按量付费 key 的预付余额）
 *
 * 对应 GET /quota 响应中 providers.&lt;name&gt;.balance 对象：
 * {
 *   "available": true,
 *   "currency": "CNY",
 *   "total": "110.00",
 *   "granted": "100.00",
 *   "topped_up": "10.00"
 * }
 *
 * 与 meters 的区别（与服务端一致）：meters 是订阅的滚动窗口额度（百分比，
 * 没有自身单位），balance 是账户里还剩多少钱（带币种的金额，可能为负）。
 * 两者互不为投影，一个 provider 可以声明其一或两者都声明。
 *
 * 金额字段一律保留服务端给的字符串：端点写的是 "110.00"，转成 double 会
 * 丢掉末尾的 0，界面宽度随数值变化而抖动，因此原样呈现。
 *
 * available 由 provider 直接给出（DeepSeek 用它表示「调用会返回 402」），
 * 不由金额推导 —— 充值金额仍然打印时该状态也必须能显示出来。
 */
public class QuotaBalance {

    /**
     * 常用币种符号：只做装饰。
     *
     * 表外的币种保留 ISO 代码前置（如 "HKD 110.00"），这样新出现的计费币种
     * 退化成一段可读文本，而不是一个画不出来的字形。
     * 取值与服务端 lua/chat/quota.lua 的 CURRENCY_SYMBOL 一一对应。
     */
    private static final Map<String, String> CURRENCY_SYMBOL = new HashMap<>();

    static {
        CURRENCY_SYMBOL.put("CNY", "\u00A5");  // ¥
        CURRENCY_SYMBOL.put("USD", "$");
        CURRENCY_SYMBOL.put("EUR", "\u20AC");  // €
        CURRENCY_SYMBOL.put("GBP", "\u00A3");  // £
        CURRENCY_SYMBOL.put("JPY", "\u00A5");  // ¥
    }

    private final boolean available;
    private final String currency;
    private final String total;
    private final String granted;
    private final String toppedUp;

    public QuotaBalance(boolean available, String currency, String total,
                        String granted, String toppedUp) {
        this.available = available;
        this.currency = currency != null ? currency : "";
        this.total = total != null ? total : "";
        this.granted = granted != null ? granted : "";
        this.toppedUp = toppedUp != null ? toppedUp : "";
    }

    /** 余额是否可消费（false 表示上游会拒绝请求，与金额大小无关） */
    public boolean isAvailable() {
        return available;
    }

    /** 币种，如 "CNY" / "USD" */
    public String getCurrency() {
        return currency;
    }

    /** 总余额，服务端原样字符串，如 "110.00" */
    public String getTotal() {
        return total;
    }

    /** 赠送金额（服务端未给出时为空串） */
    public String getGranted() {
        return granted;
    }

    public boolean hasGranted() {
        return !granted.isEmpty();
    }

    /** 充值金额（服务端未给出时为空串） */
    public String getToppedUp() {
        return toppedUp;
    }

    public boolean hasToppedUp() {
        return !toppedUp.isEmpty();
    }

    /**
     * 给金额配上币种，如 "¥110.00"；表外币种退化为 "HKD 110.00"。
     *
     * @param amount 金额字符串，空串时返回空串
     */
    public String formatAmount(String amount) {
        if (amount == null || amount.isEmpty()) {
            return "";
        }
        String symbol = CURRENCY_SYMBOL.get(currency);
        if (symbol != null) {
            return symbol + amount;
        }
        if (currency.isEmpty()) {
            return amount;
        }
        return currency + " " + amount;
    }

    /** 总余额的显示文本，如 "¥110.00"（与 Neovim 标题栏 pill 一致） */
    public String format() {
        return formatAmount(total);
    }
}

