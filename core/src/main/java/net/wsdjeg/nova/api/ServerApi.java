package net.wsdjeg.nova.api;

import net.wsdjeg.nova.core.Log;
import net.wsdjeg.nova.core.Platforms;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import net.wsdjeg.nova.ApiClient.ApiCallback;
import net.wsdjeg.nova.ApiClient.ClearLogsCallback;
import net.wsdjeg.nova.ApiClient.LogsCallback;
import net.wsdjeg.nova.LogsPage;
import net.wsdjeg.nova.ServerAddress;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 服务器相关 API
 * 包含:
 * - GET /logs 服务端运行时日志查询（after 正向增量游标 + before 反向翻页游标）
 * - DELETE /logs 清空日志
 * - GET /sessions 连接测试
 * - GET /session?id=:id 会话预览（HTML）
 */
public class ServerApi {
    private static final String TAG = "ServerApi";

    private final ApiConfig config;

    public ServerApi(ApiConfig config) {
        this.config = config;
    }

    /**
     * 获取服务端运行时日志
     * API 端点: GET /logs
     * 响应格式: { "logs": [...], "count": 2, "total": 120, "next": 120,
     *             "prev": 21 }
     *           游标落到被清空/截断的缓冲区之外时额外带 "reset": true
     *
     * 两个游标是互不相关的两个方向：
     * - `after` 正向增量轮询：只返回第 N 行**之后**的行（next 恒等于 total）；
     * - `before` 反向翻页：只保留第 N 行**之前**的行，配合 tail 就是
     *   「再往前取一页」，下一次用响应里的 prev 作为 before。
     * 两者都按 raw 行号计数，所以日志在翻页期间继续增长也不会漏行或重复。
     *
     * @param level    级别过滤: "error" / "warn" / "info" / "debug"（保留 >= 该级别），null 表示不过滤
     * @param name     logger 名称子串过滤（如 "chat.nvim"），null 表示不过滤
     * @param tail     仅返回最后 N 行，<= 0 表示返回全部
     * @param after    正向游标：只返回第 N 行之后的行；< 0 表示不带该参数
     * @param before   反向游标：只保留第 N 行之前的行；<= 0 表示不带该参数
     * @param callback 回调
     */
    public void getLogs(String level, String name, int tail, int after, int before,
                        LogsCallback callback) {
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
                StringBuilder urlBuilder = new StringBuilder(baseUrl + "/logs");
                StringBuilder query = new StringBuilder();
                if (after >= 0) {
                    query.append("after=").append(after);
                }
                if (before > 0) {
                    if (query.length() > 0) {
                        query.append("&");
                    }
                    query.append("before=").append(before);
                }
                if (level != null && !level.isEmpty()) {
                    if (query.length() > 0) {
                        query.append("&");
                    }
                    query.append("level=").append(URLEncoder.encode(level, "UTF-8"));
                }
                if (name != null && !name.isEmpty()) {
                    if (query.length() > 0) {
                        query.append("&");
                    }
                    query.append("name=").append(URLEncoder.encode(name, "UTF-8"));
                }
                if (tail > 0) {
                    if (query.length() > 0) {
                        query.append("&");
                    }
                    query.append("tail=").append(tail);
                }
                if (query.length() > 0) {
                    urlBuilder.append("?").append(query);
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
                    JSONArray logsArray = json.optJSONArray("logs");
                    List<String> logs = new ArrayList<>();
                    if (logsArray != null) {
                        for (int i = 0; i < logsArray.length(); i++) {
                            logs.add(logsArray.getString(i));
                        }
                    }

                    int count = json.optInt("count", logs.size());
                    // 旧版服务端不返回 total/next：cursorSupported=false，
                    // 调用方据此退化为全量拉取，否则游标会停在原地。
                    boolean cursorSupported = json.has("next");
                    int total = json.optInt("total", logs.size());
                    int next = json.optInt("next", -1);
                    // prev 是反向游标（本次第一行在原始缓冲区里的行号）；
                    // 旧版服务端没有这个字段 -> 保持 -1（没有向上翻页能力）
                    int prev = json.optInt("prev", -1);
                    boolean reset = json.optBoolean("reset", false);

                    final LogsPage page = new LogsPage(
                            logs, count, total, next, prev, reset, cursorSupported);

                    Platforms.get().post(() ->
                        callback.onSuccess(page));
                } else if (responseCode == 400) {
                    Platforms.get().post(() ->
                        callback.onError("Bad Request: Invalid level parameter"));
                } else if (responseCode == 401) {
                    Platforms.get().post(() ->
                        callback.onError("Unauthorized: Invalid API Key"));
                } else {
                    final int code = responseCode;
                    Platforms.get().post(() ->
                        callback.onError("Error: " + code));
                }
            } catch (Exception e) {
                Log.e(TAG, "getLogs failed", e);
                Platforms.get().post(() ->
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
     * 获取服务端运行时日志（增量游标模式，不带反向游标）
     */
    public void getLogs(String level, String name, int tail, int after, LogsCallback callback) {
        getLogs(level, name, tail, after, 0, callback);
    }

    /**
     * 全量获取服务端运行时日志（不带游标）
     */
    public void getLogs(String level, String name, int tail, LogsCallback callback) {
        getLogs(level, name, tail, -1, 0, callback);
    }

    /**
     * 清空服务端运行时日志
     * API 端点: DELETE /logs
     *
     * 清空会让客户端手里的游标失效：下一次带 after 的查询会拿到 reset=true。
     */
    public void clearLogs(ClearLogsCallback callback) {
        String baseUrl = config.getBaseUrl();
        String apiKey = config.getApiKey();

        if (baseUrl.isEmpty() || apiKey.isEmpty()) {
            callback.onError("Please configure API settings");
            return;
        }

        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(baseUrl + "/logs");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("DELETE");
                conn.setRequestProperty("X-API-Key", apiKey);
                conn.setRequestProperty("Connection", "close");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setUseCaches(false);

                int responseCode = conn.getResponseCode();

                if (responseCode == 204 || responseCode == 200) {
                    Platforms.get().post(() ->
                        callback.onSuccess());
                } else if (responseCode == 401) {
                    Platforms.get().post(() ->
                        callback.onError("Unauthorized: Invalid API Key"));
                } else {
                    final int code = responseCode;
                    Platforms.get().post(() ->
                        callback.onError("Error: " + code));
                }
            } catch (Exception e) {
                Log.e(TAG, "clearLogs failed", e);
                Platforms.get().post(() ->
                    callback.onError("Network error: " + e.getMessage()));
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }).start();
    }

    /**
     * 静态方法：测试服务器连接
     * 用于账号编辑等未创建 ApiClient 实例的场景
     */
    public static void testConnection(String serverUrl, String apiKey, ApiCallback callback) {
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                // 与实际请求走同一条规范化（补协议 / 去尾斜杠 / 收敛重复 scheme），
                // 否则会出现「测试能过、保存后连不上」
                String url = ServerAddress.normalizeBaseUrl(serverUrl);
                if (url.isEmpty()) {
                    Platforms.get().post(() ->
                        callback.onError("Please configure server URL"));
                    return;
                }

                URL testUrl = new URL(url + "/sessions");
                conn = (HttpURLConnection) testUrl.openConnection();
                conn.setRequestMethod("GET");
                if (apiKey != null && !apiKey.isEmpty()) {
                    conn.setRequestProperty("X-API-Key", apiKey);
                }
                conn.setRequestProperty("Connection", "close");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                conn.setUseCaches(false);

                int responseCode = conn.getResponseCode();

                if (responseCode == 200 || responseCode == 204) {
                    Platforms.get().post(() ->
                        callback.onSuccess("Connection successful"));
                } else if (responseCode == 401) {
                    Platforms.get().post(() ->
                        callback.onError("Unauthorized: Invalid API Key"));
                } else {
                    final int code = responseCode;
                    Platforms.get().post(() ->
                        callback.onError("Error: HTTP " + code));
                }
            } catch (Exception e) {
                Log.e(TAG, "testConnection failed", e);
                Platforms.get().post(() ->
                    callback.onError("Network error: " + e.getMessage()));
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }).start();
    }

    /**
     * 实例方法：使用当前配置测试服务器连接
     */
    public void testConnection(ApiCallback callback) {
        String baseUrl = config.getBaseUrl();
        String apiKey = config.getApiKey();

        if (baseUrl.isEmpty()) {
            callback.onError("Please configure server URL");
            return;
        }

        testConnection(baseUrl, apiKey, callback);
    }

    /**
     * 获取会话预览（HTML 格式）
     * API 端点: GET /session?id=:id
     */
    public void getSessionPreview(String sessionId, ApiCallback callback) {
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
                URL url = new URL(baseUrl + "/session?id=" + sessionId);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("X-API-Key", apiKey);
                conn.setRequestProperty("Connection", "close");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setUseCaches(false);

                int responseCode = conn.getResponseCode();

                if (responseCode == 200) {
                    br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder response = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) {
                        response.append(line);
                    }

                    final String html = response.toString();
                    Platforms.get().post(() ->
                        callback.onSuccess(html));
                } else if (responseCode == 401) {
                    Platforms.get().post(() ->
                        callback.onError("Unauthorized: Invalid API Key"));
                } else if (responseCode == 400) {
                    Platforms.get().post(() ->
                        callback.onError("Bad Request: Missing session ID"));
                } else {
                    final int code = responseCode;
                    Platforms.get().post(() ->
                        callback.onError("Error: " + code));
                }
            } catch (Exception e) {
                Log.e(TAG, "getSessionPreview failed", e);
                Platforms.get().post(() ->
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
}

