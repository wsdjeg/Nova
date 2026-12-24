package net.wsdjeg.nova.api;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.wsdjeg.nova.ApiClient.ApiCallback;
import net.wsdjeg.nova.ApiClient.MessageCallback;
import net.wsdjeg.nova.ImageRef;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 消息发送 API
 * API 端点: POST /
 * 请求体: { "session": "...", "content": "...", "images": [{ "path": "..." }] }
 *
 * content 与 images 至少一项：
 * - 纯文本：只发 content
 * - 纯图片：content 可以为空，只发 images（必须先 POST /session/:id/upload 上传，
 *   再把返回的 path 放进 images —— 服务端只读本地文件，远程 URL 会被拒绝）
 * - 图文：两者同时发送
 *
 * 图片相关的服务端错误码：
 * - 400 图片引用不可用（缺 path 等）
 * - 403 图片路径在 allowed_path 之外（或位于 .git 内）
 * - 413 图片超过 image.max_bytes
 */
public class ChatApi {
    private static final String TAG = "ChatApi";

    private final ApiConfig config;

    public ChatApi(ApiConfig config) {
        this.config = config;
    }

    public void sendMessage(String sessionId, String content, ApiCallback callback) {
        sendMessage(sessionId, content, null, callback);
    }

    /**
     * 发送消息（可带图片引用）
     *
     * @param sessionId 会话 ID
     * @param content   消息正文，可为空（当 images 非空时）
     * @param images    图片引用列表（path 必须是上传接口返回的相对路径），可为 null
     */
    public void sendMessage(String sessionId, String content, List<ImageRef> images,
                            ApiCallback callback) {
        String baseUrl = config.getBaseUrl();
        String apiKey = config.getApiKey();

        if (baseUrl.isEmpty()) {
            callback.onError("Please configure API URL in settings");
            return;
        }

        if (apiKey.isEmpty()) {
            callback.onError("Please configure API Key in settings");
            return;
        }

        if (sessionId == null || sessionId.isEmpty()) {
            callback.onError("Session ID is required");
            return;
        }

        final boolean hasImages = images != null && !images.isEmpty();
        final String safeContent = content != null ? content : "";
        if (safeContent.trim().isEmpty() && !hasImages) {
            // 服务端要求 content（非空）或 images 至少一项
            callback.onError("Message content or images is required");
            return;
        }

        new Thread(() -> {
            HttpURLConnection conn = null;
            BufferedReader br = null;
            try {
                URL url = new URL(baseUrl + "/");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setRequestProperty("X-API-Key", apiKey);
                conn.setRequestProperty("Connection", "close");
                conn.setDoOutput(true);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                conn.setUseCaches(false);

                JSONObject requestBody = new JSONObject();
                requestBody.put("session", sessionId);
                if (!safeContent.isEmpty() || !hasImages) {
                    requestBody.put("content", safeContent);
                }
                if (hasImages) {
                    JSONArray imagesArray = new JSONArray();
                    for (ImageRef ref : images) {
                        if (ref == null || ref.getPath() == null || ref.getPath().isEmpty()) {
                            continue;
                        }
                        JSONObject item = new JSONObject();
                        item.put("path", ref.getPath());
                        imagesArray.put(item);
                    }
                    if (imagesArray.length() > 0) {
                        requestBody.put("images", imagesArray);
                    }
                }

                try (OutputStream os = conn.getOutputStream()) {
                    byte[] input = requestBody.toString().getBytes(StandardCharsets.UTF_8);
                    os.write(input, 0, input.length);
                }

                int responseCode = conn.getResponseCode();

                if (responseCode == 204) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onSuccess("Message sent successfully"));
                } else if (responseCode == 200 || responseCode == 201) {
                    br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder response = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) {
                        response.append(line);
                    }

                    String result = response.toString();
                    try {
                        JSONObject jsonResponse = new JSONObject(result);
                        result = jsonResponse.optString("response", result);
                    } catch (Exception e) {
                        // Ignore JSON parsing errors
                    }

                    final String finalResult = result;
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onSuccess(finalResult));
                } else {
                    String errorMessage;
                    if (responseCode == 401) {
                        errorMessage = "Unauthorized: Invalid API Key";
                    } else if (responseCode == 400) {
                        errorMessage = "Bad Request: Invalid message format or unusable image reference";
                    } else if (responseCode == 403) {
                        errorMessage = "Forbidden: image path outside allowed_path";
                    } else if (responseCode == 413) {
                        errorMessage = "Payload Too Large: image exceeds image.max_bytes";
                    } else if (responseCode == 404) {
                        errorMessage = "Not Found: Wrong endpoint or session not found";
                    } else {
                        errorMessage = "Error: " + responseCode;
                    }

                    final String errorMsg = errorMessage;
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError(errorMsg));
                }
            } catch (Exception e) {
                Log.e(TAG, "sendMessage failed", e);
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

    public void sendMessage(String content, ApiCallback callback) {
        String session = config.getSession();
        sendMessage(session, content, null, callback);
    }

    public void sendMessage(String sessionId, String content, MessageCallback callback) {
        sendMessage(sessionId, content, null, new ApiCallback() {
            @Override
            public void onSuccess(String response) {
                callback.onSuccess();
            }

            @Override
            public void onError(String error) {
                callback.onError(error);
            }
        });
    }

    /**
     * 发送消息（带图片引用）
     */
    public void sendMessage(String sessionId, String content, List<ImageRef> images,
                            MessageCallback callback) {
        sendMessage(sessionId, content, images, new ApiCallback() {
            @Override
            public void onSuccess(String response) {
                callback.onSuccess();
            }

            @Override
            public void onError(String error) {
                callback.onError(error);
            }
        });
    }
}

