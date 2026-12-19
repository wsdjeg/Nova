package net.wsdjeg.nova.api;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.wsdjeg.nova.ApiClient.QuotaCallback;
import net.wsdjeg.nova.ProviderQuota;
import net.wsdjeg.nova.QuotaBalance;
import net.wsdjeg.nova.QuotaMeter;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 账户计量 API（订阅配额窗口 + 账户余额）
 *
 * - GET /quota               所有支持计量的 provider 快照
 * - GET /quota?provider=name 只查一个 provider
 * - GET /quota?...&refresh=true 跳过服务端 60s TTL 立即重取
 *
 * 响应格式:
 * { "providers": { "<name>": { "supported": true,
 *                              "meters": [ { "label": "5h", "percent": 30 } ],
 *                              "balance": { "available": true, "currency": "CNY",
 *                                           "total": "110.00", "granted": "100.00",
 *                                           "topped_up": "10.00" },
 *                              "label": "...", "age_ms": 12400,
 *                              "refreshing": false, "failed": false } } }
 *
 * 两类计量互斥也可共存：订阅型 provider 只给 meters，按量付费的 key 只给
 * balance（DeepSeek），一个 provider 也可以两者都声明。因此 `supported` 的
 * 含义是「至少声明了一类」，两个字段各自独立判空。
 *
 * 注意服务端是异步拉取上游的：首次请求通常拿到
 * `meters: null` + `refreshing: true`，需要调用方稍后重试一次。
 */
public class QuotaApi {
    private static final String TAG = "QuotaApi";

    private final ApiConfig config;

    public QuotaApi(ApiConfig config) {
        this.config = config;
    }

    /**
     * 查询账户计量快照
     *
     * @param provider 只查该 provider；null 或空串表示查询全部支持的 provider
     * @param force    true 时带 refresh=true 跳过服务端 TTL（仍为异步，本轮可能拿到旧值）
     * @param callback 回调，结果为 provider 名 -> 计量快照（保持服务端顺序）
     */
    public void getQuota(String provider, boolean force, QuotaCallback callback) {
        String baseUrl = config.getBaseUrl();
        String apiKey = config.getApiKey();

        if (baseUrl.isEmpty() || apiKey.isEmpty()) {
            callback.onError("Please configure API settings");
            return;
        }

        new Thread(() -> {
            HttpURLConnection conn = null;
            BufferedReader br = null;
            try {
                StringBuilder urlBuilder = new StringBuilder(baseUrl + "/quota");
                List<String> params = new ArrayList<>();
                if (provider != null && !provider.isEmpty()) {
                    params.add("provider=" + encodeValue(provider));
                }
                if (force) {
                    params.add("refresh=true");
                }
                if (!params.isEmpty()) {
                    urlBuilder.append("?");
                    for (int i = 0; i < params.size(); i++) {
                        if (i > 0) {
                            urlBuilder.append("&");
                        }
                        urlBuilder.append(params.get(i));
                    }
                }

                URL url = new URL(urlBuilder.toString());
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("X-API-Key", apiKey);
                conn.setRequestProperty("Connection", "close");
                conn.setRequestProperty("Accept", "application/json");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setUseCaches(false);

                int responseCode = conn.getResponseCode();

                if (responseCode == 200) {
                    br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                    StringBuilder response = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) {
                        response.append(line);
                    }

                    JSONObject json = new JSONObject(response.toString());
                    JSONObject providersObj = json.optJSONObject("providers");

                    Map<String, ProviderQuota> result = new LinkedHashMap<>();
                    if (providersObj != null) {
                        Iterator<String> it = providersObj.keys();
                        while (it.hasNext()) {
                            String name = it.next();
                            JSONObject quotaObj = providersObj.optJSONObject(name);
                            if (quotaObj == null) {
                                continue;
                            }
                            result.put(name, parseQuota(quotaObj));
                        }
                    }

                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onSuccess(result));
                } else if (responseCode == 401) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Unauthorized: Invalid API Key"));
                } else if (responseCode == 404) {
                    // 旧版服务端没有 /quota：调用方据此隐藏配额区块
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Error: 404"));
                } else {
                    final int code = responseCode;
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Error: " + code));
                }
            } catch (Exception e) {
                Log.e(TAG, "getQuota failed", e);
                new Handler(Looper.getMainLooper()).post(() ->
                    callback.onError("Network error: " + e.getMessage()));
            } finally {
                if (br != null) {
                    try { br.close(); } catch (Exception ignored) {}
                }
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }).start();
    }

    /**
     * 解析单个 provider 的计量对象（窗口列表 + 余额 + 元信息）
     */
    private static ProviderQuota parseQuota(JSONObject obj) {
        boolean supported = obj.optBoolean("supported", false);
        if (!supported) {
            return new ProviderQuota(false, null, null, null, -1, false, false);
        }

        List<QuotaMeter> meters = new ArrayList<>();
        JSONArray metersArray = obj.optJSONArray("meters");
        if (metersArray != null) {
            for (int i = 0; i < metersArray.length(); i++) {
                JSONObject meterObj = metersArray.optJSONObject(i);
                if (meterObj == null) {
                    continue;
                }
                String label = meterObj.optString("label", "");
                if (label.isEmpty()) {
                    continue;
                }
                meters.add(new QuotaMeter(label, meterObj.optInt("percent", 0)));
            }
        }

        QuotaBalance balance = parseBalance(obj.optJSONObject("balance"));

        // age_ms 在首次拉取前不存在；服务端用 vim.NIL 表示，JSON 里即缺省
        long ageMs = obj.has("age_ms") && !obj.isNull("age_ms")
                ? obj.optLong("age_ms", -1) : -1;

        return new ProviderQuota(
                true,
                meters,
                balance,
                obj.optString("label", ""),
                ageMs,
                obj.optBoolean("refreshing", false),
                obj.optBoolean("failed", false));
    }

    /**
     * 解析账户余额；字段不全（没有币种或没有金额）时返回 null，
     * 与服务端 parse_balance 的校验口径一致 —— 半成形对象不进 UI。
     *
     * 金额保持服务端给的字符串（"110.00"），不解析成数值，
     * 否则末尾的 0 会丢，行的宽度会随数值变化而抖动。
     */
    private static QuotaBalance parseBalance(JSONObject obj) {
        if (obj == null) {
            return null;
        }
        String currency = obj.optString("currency", "");
        String total = str(obj, "total");
        if (currency.isEmpty() || total.isEmpty()) {
            return null;
        }
        // available 缺省视为可用（与 lua 侧 `raw.available ~= false` 一致），
        // 从不根据金额正负推导 —— DeepSeek 用它表示「调用会被 402 拒绝」。
        boolean available = obj.optBoolean("available", true);
        return new QuotaBalance(available, currency, total,
                str(obj, "granted"), str(obj, "topped_up"));
    }

    /**
     * 读取字符串字段：JSON 里可能写成数字（"110.00" 被写成 110.00），
     * optString 会把它转成文本，null/缺省一律得到空串。
     */
    private static String str(JSONObject obj, String key) {
        if (!obj.has(key) || obj.isNull(key)) {
            return "";
        }
        String value = obj.optString(key, "");
        return value != null ? value.trim() : "";
    }

    /**
     * 查询参数值编码。
     * URLEncoder 面向表单（空格转 "+"），这里换成 %20，与服务端 url_decode 一致。
     */
    private static String encodeValue(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return value;
        }
    }
}

