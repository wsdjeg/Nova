package net.wsdjeg.nova.api;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import net.wsdjeg.nova.ApiClient.LarkCodeCallback;
import net.wsdjeg.nova.ApiClient.LarkCredentialsCallback;
import net.wsdjeg.nova.ApiClient.LarkLoginCallback;
import net.wsdjeg.nova.LarkLoginResult;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 飞书（Lark）集成 API
 *
 * 对应 chat.nvim HTTP Server 的三个端点：
 * - GET    /lark/login/status   轮询用户授权状态（首次调用会启动流程并返回 authorize_url）
 * - POST   /lark/login/code     提交回调里拿到的 code（裸 code 或整条重定向 URL）
 * - DELETE /lark/credentials    清除已保存的用户授权
 *
 * 与微信登录的差别：飞书的授权确认发生在飞书站点上，服务端返回的是授权链接而不是二维码，
 * 所以客户端要先把 authorize_url 交给用户打开，再用第二个请求把 code 交回服务端。
 * code 提交后服务端在后台换取 token（202），结果从下一次 status 轮询读取。
 *
 * 状态含义：
 * - wait         流程已启动，等待用户在飞书站点上同意授权
 * - exchanging   授权码已提交，服务端正在换取 token
 * - confirmed    授权已保存
 * - failed       换取失败（可重试：下一次 status 轮询会开新流程）
 * - connected    已有用户授权，不启动新流程
 * - config_error 服务端缺少 integrations.lark.app_id
 *
 * authorize_url 有效期 5 分钟（is_fresh）：过期后下一次 status 轮询会换发新链接，
 * 而不是继续返回一个已作废的地址。
 */
public class LarkApi {
    private static final String TAG = "LarkApi";

    private final ApiConfig config;

    public LarkApi(ApiConfig config) {
        this.config = config;
    }

    /**
     * 轮询飞书用户授权状态
     * API 端点: GET /lark/login/status
     * 第一次调用自动启动授权流程并返回 authorize_url，后续调用返回当前状态。
     */
    public void getLarkLoginStatus(LarkLoginCallback callback) {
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
                URL url = new URL(baseUrl + "/lark/login/status");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("X-API-Key", apiKey);
                conn.setRequestProperty("Connection", "close");
                conn.setRequestProperty("Accept", "application/json");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                conn.setUseCaches(false);

                int responseCode = conn.getResponseCode();

                if (responseCode == 200) {
                    br = new BufferedReader(new InputStreamReader(
                            conn.getInputStream(), StandardCharsets.UTF_8));
                    StringBuilder response = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) {
                        response.append(line);
                    }

                    JSONObject json = new JSONObject(response.toString());
                    LarkLoginResult result = new LarkLoginResult();
                    result.status = json.optString("status", "");
                    result.message = json.optString("message", "");
                    result.authorizeUrl = json.optString("authorize_url", "");
                    result.scope = json.optString("scope", "");
                    result.redirectUri = json.optString("redirect_uri", "");
                    result.startedAt = json.optLong("started_at", 0);
                    result.isFresh = json.optBoolean("is_fresh", false);
                    result.hasAccessToken = json.optBoolean("has_access_token", false);
                    result.expiresIn = json.optLong("expires_in", 0);
                    result.refreshExpiresIn = json.optLong("refresh_expires_in", 0);
                    result.path = json.optString("path", "");
                    result.error = json.optString("error", "");

                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onSuccess(result));
                } else if (responseCode == 401) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Unauthorized: Invalid API Key"));
                } else {
                    final String message = readErrorMessage(conn);
                    final int code = responseCode;
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError(message != null && !message.isEmpty()
                                ? message : ("Error: " + code)));
                }
            } catch (Exception e) {
                Log.e(TAG, "getLarkLoginStatus failed", e);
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
     * 提交飞书授权码
     * API 端点: POST /lark/login/code
     *
     * @param code        裸 code，或整条重定向 URL（服务端会抽取 code= 参数）
     * @param redirectUri 覆盖服务端的 integrations.lark.user.redirect_uri；不需要时传 null
     * @param callback    成功（202）时服务端已在后台换取 token，结果从下一次 status 轮询读取
     */
    public void submitLarkCode(String code, String redirectUri, LarkCodeCallback callback) {
        String baseUrl = config.getBaseUrl();
        String apiKey = config.getApiKey();

        if (baseUrl.isEmpty() || apiKey.isEmpty()) {
            callback.onError("Please configure API settings");
            return;
        }

        if (code == null || code.trim().isEmpty()) {
            callback.onError("Authorization code is required");
            return;
        }

        new Thread(() -> {
            HttpURLConnection conn = null;
            BufferedReader br = null;
            try {
                URL url = new URL(baseUrl + "/lark/login/code");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setRequestProperty("X-API-Key", apiKey);
                conn.setRequestProperty("Connection", "close");
                conn.setDoOutput(true);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setUseCaches(false);

                JSONObject requestBody = new JSONObject();
                requestBody.put("code", code.trim());
                if (redirectUri != null && !redirectUri.isEmpty()) {
                    requestBody.put("redirect_uri", redirectUri);
                }

                try (OutputStream os = conn.getOutputStream()) {
                    byte[] input = requestBody.toString().getBytes(StandardCharsets.UTF_8);
                    os.write(input, 0, input.length);
                }

                int responseCode = conn.getResponseCode();

                if (responseCode == 202 || responseCode == 200) {
                    // 202 的响应体带一条 message；服务端也可能只发状态码，两种情况都接受
                    String message = "";
                    InputStream is = conn.getInputStream();
                    if (is != null) {
                        br = new BufferedReader(new InputStreamReader(
                                is, StandardCharsets.UTF_8));
                        StringBuilder response = new StringBuilder();
                        String line;
                        while ((line = br.readLine()) != null) {
                            response.append(line);
                        }
                        String body = response.toString().trim();
                        if (!body.isEmpty()) {
                            try {
                                JSONObject json = new JSONObject(body);
                                message = json.optString("message", "");
                            } catch (Exception e) {
                                Log.w(TAG, "submitLarkCode: unexpected body: " + body);
                            }
                        }
                    }
                    final String resultMessage = message;
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onSuccess(resultMessage));
                } else if (responseCode == 401) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Unauthorized: Invalid API Key"));
                } else {
                    // 400: JSON 无效、缺少 code，或交换无法启动（缺 app_secret / 没有 curl），
                    // 服务端会带上原因，直接展示给用户
                    // 局部变量不能叫 code —— 会遮蔽本方法的 String code 参数
                    final String message = readErrorMessage(conn);
                    final int statusCode = responseCode;
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError(message != null && !message.isEmpty()
                                ? message : ("Error: " + statusCode)));
                }
            } catch (Exception e) {
                Log.e(TAG, "submitLarkCode failed", e);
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
     * 清除飞书用户授权
     * API 端点: DELETE /lark/credentials
     *
     * 只清除用户授权（lark_user.json）；bot 自身的 tenant_access_token 由
     * config 里的 app_id / app_secret 生成，不受影响。
     */
    public void deleteLarkCredentials(LarkCredentialsCallback callback) {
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
                URL url = new URL(baseUrl + "/lark/credentials");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("DELETE");
                conn.setRequestProperty("X-API-Key", apiKey);
                conn.setRequestProperty("Connection", "close");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setUseCaches(false);

                int responseCode = conn.getResponseCode();

                if (responseCode == 200 || responseCode == 204) {
                    String message = "";
                    if (responseCode == 200) {
                        br = new BufferedReader(new InputStreamReader(
                                conn.getInputStream(), StandardCharsets.UTF_8));
                        StringBuilder response = new StringBuilder();
                        String line;
                        while ((line = br.readLine()) != null) {
                            response.append(line);
                        }
                        String body = response.toString().trim();
                        if (!body.isEmpty()) {
                            try {
                                JSONObject json = new JSONObject(body);
                                message = json.optString("message", "");
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    final String resultMessage = message;
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onSuccess(resultMessage));
                } else if (responseCode == 401) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Unauthorized: Invalid API Key"));
                } else {
                    final String message = readErrorMessage(conn);
                    final int code = responseCode;
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError(message != null && !message.isEmpty()
                                ? message : ("Error: " + code)));
                }
            } catch (Exception e) {
                Log.e(TAG, "deleteLarkCredentials failed", e);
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
     * 读取错误响应体中的 error 字段（服务端错误格式: {"error": "..."}），
     * 解析失败时返回响应体原文，无响应体时返回 null。
     */
    private static String readErrorMessage(HttpURLConnection conn) {
        BufferedReader br = null;
        try {
            InputStream es = conn.getErrorStream();
            if (es == null) {
                return null;
            }
            br = new BufferedReader(new InputStreamReader(es, StandardCharsets.UTF_8));
            StringBuilder response = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                response.append(line);
            }
            String body = response.toString().trim();
            if (body.isEmpty()) {
                return null;
            }
            try {
                JSONObject json = new JSONObject(body);
                String error = json.optString("error", "");
                if (!error.isEmpty()) {
                    return error;
                }
            } catch (Exception ignored) {
            }
            return body;
        } catch (Exception e) {
            return null;
        } finally {
            if (br != null) {
                try { br.close(); } catch (Exception ignored) {}
            }
        }
    }
}

