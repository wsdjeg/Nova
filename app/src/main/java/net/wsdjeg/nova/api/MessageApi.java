package net.wsdjeg.nova.api;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.wsdjeg.nova.ApiClient.DeleteMessageCallback;
import net.wsdjeg.nova.ApiClient.MessagesCallback;
import net.wsdjeg.nova.ApiClient.SearchCallback;
import net.wsdjeg.nova.ChatMessage;
import net.wsdjeg.nova.ImageRef;
import net.wsdjeg.nova.MessageUsage;
import net.wsdjeg.nova.ToolCall;
import net.wsdjeg.nova.ToolCallFunction;
import net.wsdjeg.nova.ToolCallState;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 消息查询与解析 API
 * 包含:
 * - GET /messages?session=:id 获取会话消息
 * - GET /messages?since=&limit=&last= 分页/增量查询
 * - GET /session/:id/search?q= 会话内搜索
 * - DELETE /session/:id/messages/:index 删除消息
 */
public class MessageApi {
    private static final String TAG = "MessageApi";

    private final ApiConfig config;

    public MessageApi(ApiConfig config) {
        this.config = config;
    }

    /**
     * 解析消息 JSON 对象
     * 支持正常消息（role + content）、错误消息（error）、通知消息（notice）、
     * 工具调用（tool_calls）、工具结果（role=tool）、on_complete 标记（携带该次请求的 usage）
     */
    private ChatMessage parseMessage(JSONObject msg) {
        String role = msg.optString("role", "");
        String content = msg.optString("content", "");
        String error = msg.optString("error", "");
        String notice = msg.optString("notice", "");
        long created = msg.optLong("created", System.currentTimeMillis() / 1000);
        String toolCallId = msg.optString("tool_call_id", "");
        // thinking 模型的思考过程（服务端在 assistant 消息上给出的 reasoning_content）
        String reasoning = msg.optString("reasoning_content", "");

        // 图片引用（{path, media_type}，服务端只保存路径，不含 base64 数据）
        List<ImageRef> images = ImageRef.fromJsonArray(msg.optJSONArray("images"));

        // 解析消息级 usage（provider 原始形状，含缓存字段归一化）
        MessageUsage usage = MessageUsage.fromJson(msg.optJSONObject("usage"));

        // on_complete 标记：UI-only，无 role/content，携带该次 LLM 请求的 usage
        if (msg.optBoolean("on_complete", false)) {
            return ChatMessage.createOnComplete(created, usage);
        }

        // 解析 tool_calls
        List<ToolCall> toolCalls = null;
        JSONArray toolCallsArray = msg.optJSONArray("tool_calls");
        if (toolCallsArray != null && toolCallsArray.length() > 0) {
            toolCalls = new ArrayList<>();
            Log.d(TAG, "parseMessage: found tool_calls array, length=" + toolCallsArray.length() + ", role=" + role);
            for (int i = 0; i < toolCallsArray.length(); i++) {
                try {
                    JSONObject tc = toolCallsArray.getJSONObject(i);
                    String id = tc.optString("id", "");
                    String type = tc.optString("type", "function");

                    JSONObject funcObj = tc.optJSONObject("function");
                    if (funcObj != null) {
                        String name = funcObj.optString("name", "");
                        String args = funcObj.optString("arguments", "");
                        toolCalls.add(new ToolCall(id, type, new ToolCallFunction(name, args)));
                        Log.d(TAG, "parseMessage: parsed tool_call[" + i + "] id=" + id + ", name=" + name);
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Failed to parse tool_call: " + e.getMessage());
                }
            }
        }

        // 解析 tool_call_state (用于 role=tool 的消息)
        ToolCallState toolCallState = null;
        JSONObject stateObj = msg.optJSONObject("tool_call_state");
        if (stateObj != null) {
            String name = stateObj.optString("name", "");
            String stateError = stateObj.optString("error", "");
            toolCallState = new ToolCallState(name, stateError);
        }

        // 如果有 error 字段，创建错误消息
        if (!error.isEmpty()) {
            return new ChatMessage(error, created);
        }

        // 如果有 notice 字段，创建 UI-only 通知消息（无 role，不发送给模型）
        if (!notice.isEmpty()) {
            return ChatMessage.createNotice(notice, created);
        }

        // 如果是工具结果消息
        if ("tool".equals(role) && toolCallState != null) {
            return ChatMessage.createToolResult(content, created, toolCallState,
                    toolCallId.isEmpty() ? null : toolCallId);
        }

        // 如果有工具调用
        if (toolCalls != null && !toolCalls.isEmpty()) {
            Log.d(TAG, "parseMessage: creating ChatMessage with toolCalls, role=" + role + ", content=" + (content.isEmpty() ? "(empty)" : content.substring(0, Math.min(50, content.length()))));
            ChatMessage cm = new ChatMessage(role, content, created, toolCalls);
            cm.usage = usage;
            cm.reasoningContent = reasoning.isEmpty() ? null : reasoning;
            if (!images.isEmpty()) {
                cm.images = images;
            }
            return cm;
        }

        // 否则创建正常消息
        // 注意：
        // - thinking 模型在"纯思考"阶段 content 为空、只有 reasoning_content，
        //   这类消息必须保留，否则思考过程完全不可见。
        // - 纯图片消息（POST / 允许空 content + images）content 为空但 images 非空，
        //   同样必须保留，否则带图轮次在历史里整条消失。
        if (!content.isEmpty() || !reasoning.isEmpty() || !images.isEmpty()) {
            ChatMessage cm = new ChatMessage(role, content, created);
            if (!toolCallId.isEmpty()) {
                cm.toolCallId = toolCallId;
            }
            cm.usage = usage;
            cm.reasoningContent = reasoning.isEmpty() ? null : reasoning;
            if (!images.isEmpty()) {
                cm.images = images;
            }
            return cm;
        }

        // 无可显示内容，返回 null
        Log.d(TAG, "parseMessage: returning null for role=" + role + ", content empty=" + content.isEmpty()
                + ", reasoning empty=" + reasoning.isEmpty()
                + ", images=" + images.size()
                + ", toolCalls=" + (toolCalls == null ? "null" : toolCalls.size()));
        return null;
    }

    /**
     * 解析消息数组为 ChatMessage 列表
     * on_complete 标记（携带该次请求的 usage）保留在列表中：
     * - 其 rawIndex 使 ChatActivity 的 processedServerMessageCount 正确推进
     * - ChatActivity 将其 usage 归属到前一条 assistant 消息（按服务端索引邻接规则）
     */
    private List<ChatMessage> parseMessageList(JSONArray jsonArray) throws Exception {
        List<ChatMessage> messages = new ArrayList<>();
        for (int i = 0; i < jsonArray.length(); i++) {
            JSONObject msg = jsonArray.getJSONObject(i);
            ChatMessage chatMsg = parseMessage(msg);
            if (chatMsg != null) {
                chatMsg.rawIndex = i;
                if (chatMsg.hasDisplayableContent() || chatMsg.hasToolCalls()
                        || chatMsg.isToolResult() || chatMsg.isOnComplete()) {
                    messages.add(chatMsg);
                }
            }
        }
        return messages;
    }

    public void getMessages(String sessionId, MessagesCallback callback) {
        String baseUrl = config.getBaseUrl();
        String apiKey = config.getApiKey();

        if (baseUrl.isEmpty() || apiKey.isEmpty()) {
            callback.onError("Please configure API settings");
            return;
        }

        if (sessionId == null || sessionId.isEmpty()) {
            sessionId = config.getSession();
            if (sessionId.isEmpty()) {
                callback.onError("Please configure Session ID");
                return;
            }
        }

        final String finalSessionId = sessionId;

        new Thread(() -> {
            HttpURLConnection conn = null;
            BufferedReader br = null;
            try {
                URL url = new URL(baseUrl + "/messages?session=" + finalSessionId);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("X-API-Key", apiKey);
                conn.setRequestProperty("Connection", "close");
                conn.setRequestProperty("Accept", "application/json");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                conn.setUseCaches(false);
                conn.setDoInput(true);

                int responseCode = conn.getResponseCode();

                if (responseCode == 200) {
                    br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder response = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) {
                        response.append(line);
                    }

                    JSONArray jsonArray = new JSONArray(response.toString());
                    List<ChatMessage> messages = parseMessageList(jsonArray);

                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onSuccess(messages));
                } else if (responseCode == 401) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Unauthorized: Invalid API Key"));
                } else if (responseCode == 404) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Session not found"));
                } else if (responseCode == 400) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Bad Request: Missing session ID"));
                } else {
                    final int code = responseCode;
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Error: " + code));
                }
            } catch (java.net.SocketException e) {
                Log.e(TAG, "getMessages SocketException: " + e.getMessage());
                new Handler(Looper.getMainLooper()).post(() ->
                    callback.onError("Connection error: " + e.getMessage()));
            } catch (java.io.IOException e) {
                Log.e(TAG, "getMessages IOException: " + e.getMessage());
                new Handler(Looper.getMainLooper()).post(() ->
                    callback.onError("Network error: " + e.getMessage()));
            } catch (Exception e) {
                Log.e(TAG, "getMessages failed", e);
                new Handler(Looper.getMainLooper()).post(() ->
                    callback.onError("Error: " + e.getMessage()));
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

    public void getMessagesWithOptions(String sessionId, int since, int limit, boolean last, MessagesCallback callback) {
        String baseUrl = config.getBaseUrl();
        String apiKey = config.getApiKey();

        if (baseUrl.isEmpty() || apiKey.isEmpty()) {
            callback.onError("Please configure API settings");
            return;
        }

        if (sessionId == null || sessionId.isEmpty()) {
            sessionId = config.getSession();
            if (sessionId.isEmpty()) {
                callback.onError("Please configure Session ID");
                return;
            }
        }

        final String finalSessionId = sessionId;

        new Thread(() -> {
            HttpURLConnection conn = null;
            BufferedReader br = null;
            try {
                StringBuilder urlBuilder = new StringBuilder(baseUrl + "/messages?session=" + finalSessionId);

                if (since >= 0) {
                    urlBuilder.append("&since=").append(since);
                }
                if (limit > 0) {
                    urlBuilder.append("&limit=").append(limit);
                }
                if (last) {
                    urlBuilder.append("&last=true");
                }

                URL url = new URL(urlBuilder.toString());
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("X-API-Key", apiKey);
                conn.setRequestProperty("Connection", "close");
                conn.setRequestProperty("Accept", "application/json");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                conn.setUseCaches(false);
                conn.setDoInput(true);

                int responseCode = conn.getResponseCode();

                if (responseCode == 200) {
                    br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder response = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) {
                        response.append(line);
                    }

                    JSONArray jsonArray = new JSONArray(response.toString());
                    List<ChatMessage> messages = parseMessageList(jsonArray);

                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onSuccess(messages));
                } else if (responseCode == 401) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Unauthorized: Invalid API Key"));
                } else if (responseCode == 404) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Session not found"));
                } else if (responseCode == 400) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Bad Request: Invalid parameters"));
                } else {
                    final int code = responseCode;
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Error: " + code));
                }
            } catch (java.net.SocketException e) {
                Log.e(TAG, "getMessagesWithOptions SocketException: " + e.getMessage());
                new Handler(Looper.getMainLooper()).post(() ->
                    callback.onError("Connection error: " + e.getMessage()));
            } catch (java.io.IOException e) {
                Log.e(TAG, "getMessagesWithOptions IOException: " + e.getMessage());
                new Handler(Looper.getMainLooper()).post(() ->
                    callback.onError("Network error: " + e.getMessage()));
            } catch (Exception e) {
                Log.e(TAG, "getMessagesWithOptions failed", e);
                new Handler(Looper.getMainLooper()).post(() ->
                    callback.onError("Error: " + e.getMessage()));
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

    public void getLastMessage(String sessionId, MessagesCallback callback) {
        getMessagesWithOptions(sessionId, -1, -1, true, callback);
    }

    public void getNewMessages(String sessionId, int sinceIndex, MessagesCallback callback) {
        getMessagesWithOptions(sessionId, sinceIndex, -1, false, callback);
    }

    public void getMessagesPaginated(String sessionId, int limit, MessagesCallback callback) {
        getMessagesWithOptions(sessionId, -1, limit, false, callback);
    }

    /**
     * 会话内搜索消息
     * API 端点: GET /session/:id/search?q=:query
     *
     * 服务端对每条消息的 content / reasoning_content 做
     * 大小写不敏感的字面量子串匹配，返回匹配消息的 1-based 下标。
     * 响应格式: {"count": N, "indices": [i1, i2, ...]}
     *
     * @param sessionId 会话 ID
     * @param query     搜索关键词（必填，缺失或为空返回 400）
     * @param callback  回调，indices 为升序去重后的 1-based 消息下标
     */
    public void searchMessages(String sessionId, String query, final SearchCallback callback) {
        String baseUrl = config.getBaseUrl();
        String apiKey = config.getApiKey();

        if (baseUrl.isEmpty() || apiKey.isEmpty()) {
            callback.onError("Please configure API settings");
            return;
        }

        if (sessionId == null || sessionId.isEmpty()) {
            callback.onError("Session ID is required");
            return;
        }

        if (query == null || query.trim().isEmpty()) {
            callback.onError("Search query is required");
            return;
        }

        final String finalSessionId = sessionId;
        final String encodedQuery;
        try {
            encodedQuery = URLEncoder.encode(query.trim(), "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            // UTF-8 是 JVM 必备字符集，理论上不会到这里
            callback.onError("Error: " + e.getMessage());
            return;
        }

        new Thread(() -> {
            HttpURLConnection conn = null;
            BufferedReader br = null;
            try {
                URL url = new URL(baseUrl + "/session/" + finalSessionId + "/search?q=" + encodedQuery);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("X-API-Key", apiKey);
                conn.setRequestProperty("Connection", "close");
                conn.setRequestProperty("Accept", "application/json");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setUseCaches(false);
                conn.setDoInput(true);

                int responseCode = conn.getResponseCode();

                if (responseCode == 200) {
                    br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder response = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) {
                        response.append(line);
                    }

                    JSONObject json = new JSONObject(response.toString());
                    JSONArray indicesArray = json.optJSONArray("indices");
                    List<Integer> indices = new ArrayList<>();
                    if (indicesArray != null) {
                        for (int i = 0; i < indicesArray.length(); i++) {
                            int idx = indicesArray.optInt(i, -1);
                            if (idx >= 1) {
                                indices.add(idx);
                            }
                        }
                    }
                    Collections.sort(indices);
                    final List<Integer> finalIndices = indices;
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onSuccess(finalIndices));
                } else if (responseCode == 400) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Bad Request: Missing search query"));
                } else if (responseCode == 401) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Unauthorized: Invalid API Key"));
                } else if (responseCode == 404) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Session not found"));
                } else {
                    final int code = responseCode;
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Error: " + code));
                }
            } catch (java.net.SocketException e) {
                Log.e(TAG, "searchMessages SocketException: " + e.getMessage());
                new Handler(Looper.getMainLooper()).post(() ->
                    callback.onError("Connection error: " + e.getMessage()));
            } catch (java.io.IOException e) {
                Log.e(TAG, "searchMessages IOException: " + e.getMessage());
                new Handler(Looper.getMainLooper()).post(() ->
                    callback.onError("Network error: " + e.getMessage()));
            } catch (Exception e) {
                Log.e(TAG, "searchMessages failed", e);
                new Handler(Looper.getMainLooper()).post(() ->
                    callback.onError("Error: " + e.getMessage()));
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
     * 删除会话中的指定消息
     * API 端点: DELETE /session/:id/messages/:index
     *
     * @param sessionId    会话 ID
     * @param messageIndex 消息在服务端的 1-based 索引
     * @param callback     回调
     */
    public void deleteMessage(String sessionId, int messageIndex, DeleteMessageCallback callback) {
        String baseUrl = config.getBaseUrl();
        String apiKey = config.getApiKey();

        if (baseUrl.isEmpty() || apiKey.isEmpty()) {
            callback.onError("Please configure API settings");
            return;
        }

        if (sessionId == null || sessionId.isEmpty()) {
            callback.onError("Session ID is required");
            return;
        }

        if (messageIndex < 1) {
            callback.onError("Invalid message index");
            return;
        }

        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(baseUrl + "/session/" + sessionId + "/messages/" + messageIndex);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("DELETE");
                conn.setRequestProperty("X-API-Key", apiKey);
                conn.setRequestProperty("Connection", "close");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setUseCaches(false);

                int responseCode = conn.getResponseCode();

                if (responseCode == 204) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onSuccess());
                } else if (responseCode == 400) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Invalid or out-of-range message index"));
                } else if (responseCode == 404) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Session not found"));
                } else if (responseCode == 409) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Session is in progress, cannot delete message"));
                } else if (responseCode == 401) {
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Unauthorized: Invalid API Key"));
                } else {
                    final int code = responseCode;
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError("Error: " + code));
                }
            } catch (Exception e) {
                Log.e(TAG, "deleteMessage failed", e);
                new Handler(Looper.getMainLooper()).post(() ->
                    callback.onError("Network error: " + e.getMessage()));
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }).start();
    }
}

