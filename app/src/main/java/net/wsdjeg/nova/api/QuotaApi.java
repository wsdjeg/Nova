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
import net.wsdjeg.nova.QuotaMeter;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 订阅配额 API
 *
 * - GET /quota               所有支持配额的 provider 快照
 * - GET /quota?provider=name 只查一个 provider
 * - GET /quota?...&refresh=true 跳过服务端 60s TTL 立即重取
 *
 * 响应格式:
 * { "providers": { "<name>": { "supported": true, "meters": [...],
 *                              "label": "...", "age_ms": 12400,
 *                              "refreshing": false, "failed": false } } }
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
     * 查询订阅配额快照
     *
     * @param provider 只查该 provider；null 或空串表示查询全部支持的 provider
     * @param force    true 时带 refresh=true 跳过服务端 TTL（仍为异步，本轮可能拿到旧值）
     * @param callback 回调，结果为 provider 名 -> 配额快照（保持服务端顺序）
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
     * 解析单个 provider 的配额对象
     */
    private static ProviderQuota parseQuota(JSONObject obj) {
        boolean supported = obj.optBoolean("supported", false);
        if (!supported) {
            return new ProviderQuota(false, null, null, -1, false, false);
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

        // age_ms 在首次拉取前不存在；服务端用 vim.NIL 表示，JSON 里即缺省
        long ageMs = obj.has("age_ms") && !obj.isNull("age_ms")
                ? obj.optLong("age_ms", -1) : -1;

        return new ProviderQuota(
                true,
                meters,
                obj.optString("label", ""),
                ageMs,
                obj.optBoolean("refreshing", false),
                obj.optBoolean("failed", false));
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

