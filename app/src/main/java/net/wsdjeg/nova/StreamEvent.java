package net.wsdjeg.nova;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * SSE 推送帧模型（GET /sessions/{id}/stream）
 *
 * 服务端推送事件类型：
 * - snapshot  订阅瞬间的全量未完成状态（可含多个会话，单会话订阅时只有当前会话）
 * - delta     正文 / 思考过程的文本增量
 * - tool_call 工具调用参数增量（按 index 累积）
 * - partial   被 max_tokens 截断后自动续写的提示帧（客户端保留缓冲即可）
 * - done      本轮结束：complete=true 表示已落库；complete=false / aborted=true 表示被中止
 *
 * 字段缺省约定：
 * - 事件中不存在的字段解析为 null（而不是空串），
 *   以便调用方区分"没有这个字段"和"这个字段是空内容"。
 */
public class StreamEvent {
    public static final String TYPE_SNAPSHOT = "snapshot";
    public static final String TYPE_DELTA = "delta";
    public static final String TYPE_TOOL_CALL = "tool_call";
    public static final String TYPE_PARTIAL = "partial";
    public static final String TYPE_DONE = "done";

    public String type;
    public String session;
    public String content;           // delta / done：正文增量或全文（无该字段为 null）
    public String reasoningContent;  // delta / done：思考增量或全文（无该字段为 null）
    public int index;                // tool_call：工具调用序号
    public String name;              // tool_call：工具名称（无该字段为 null）
    public String argumentsDelta;    // tool_call：参数增量（无该字段为 null）
    public String finishReason;      // partial / done：结束原因（length / stop）
    public int contentLength;        // partial：当前已产出正文长度
    public boolean complete;         // done：是否成功落库
    public boolean aborted;          // done：是否被停止 / 连接失败 / 任务终止
    public int toolCalls;            // done：本轮工具调用数量
    public List<StreamSnapshot> snapshots;  // snapshot：未完成会话快照列表

    /**
     * 是否是服务端已知的事件类型
     */
    public static boolean isKnownType(String type) {
        return TYPE_SNAPSHOT.equals(type)
            || TYPE_DELTA.equals(type)
            || TYPE_TOOL_CALL.equals(type)
            || TYPE_PARTIAL.equals(type)
            || TYPE_DONE.equals(type);
    }

    /**
     * 解析事件名 + data JSON
     * 解析失败或未知类型由调用方丢弃（返回 null）
     */
    public static StreamEvent fromJson(String type, JSONObject data) {
        if (data == null || !isKnownType(type)) {
            return null;
        }

        StreamEvent event = new StreamEvent();
        event.type = type;
        event.session = data.optString("session", "");
        event.content = data.has("content") ? data.optString("content", "") : null;
        event.reasoningContent = data.has("reasoning_content")
            ? data.optString("reasoning_content", "") : null;
        event.index = data.optInt("index", 0);
        event.name = data.has("name") ? data.optString("name", "") : null;
        event.argumentsDelta = data.has("arguments_delta")
            ? data.optString("arguments_delta", "") : null;
        event.finishReason = data.optString("finish_reason", "");
        event.contentLength = data.optInt("content_length", 0);
        event.complete = data.optBoolean("complete", false);
        event.aborted = data.optBoolean("aborted", false);
        event.toolCalls = data.optInt("tool_calls", 0);

        JSONArray sessions = data.optJSONArray("sessions");
        if (sessions != null) {
            event.snapshots = new ArrayList<>();
            for (int i = 0; i < sessions.length(); i++) {
                JSONObject obj = sessions.optJSONObject(i);
                if (obj != null) {
                    event.snapshots.add(StreamSnapshot.fromJson(obj));
                }
            }
        }
        return event;
    }
}

