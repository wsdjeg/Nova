package net.wsdjeg.nova;

import org.json.JSONObject;

/**
 * SSE snapshot 事件中的一条会话快照
 *
 * 服务端在客户端订阅 GET /sessions/{id}/stream 的瞬间推送一次，
 * 携带当前正在生成、尚未写入会话历史的完整未完成内容：
 * - content            已产出的正文全文
 * - reasoningContent   已产出的思考过程全文
 * - inProgress         该会话是否仍在生成
 *
 * 客户端可直接用 content 覆盖本地流式缓冲，
 * 从而在"中途接入"时补齐订阅前已经产出的文本。
 */
public class StreamSnapshot {
    public String session;
    public String provider;
    public String model;
    /** 思考强度（reasoning effort）：'' 表示 provider 默认 */
    public String reasoningEffort;
    public String cwd;
    public String content;
    public String reasoningContent;
    public boolean inProgress;

    /**
     * 解析 snapshot 数组中的单个会话对象
     */
    public static StreamSnapshot fromJson(JSONObject json) {
        StreamSnapshot snapshot = new StreamSnapshot();
        snapshot.session = json.optString("session", "");
        snapshot.provider = json.optString("provider", "");
        snapshot.model = json.optString("model", "");
        snapshot.reasoningEffort = json.optString("reasoning_effort", "");
        snapshot.cwd = json.optString("cwd", "");
        snapshot.content = json.optString("content", "");
        snapshot.reasoningContent = json.optString("reasoning_content", "");
        snapshot.inProgress = json.optBoolean("in_progress", false);
        return snapshot;
    }
}

