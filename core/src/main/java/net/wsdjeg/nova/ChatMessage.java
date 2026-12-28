package net.wsdjeg.nova;

import java.util.List;

/**
 * 聊天消息数据模型
 * 包含 role、content、reasoning_content、error、notice、created、tool_calls、images 和 tool_call_state 字段
 * 
 * 消息类型：
 * - 正常消息：有 role 和 content
 * - 带图消息：images 非空（content 可以为空 —— 服务端 POST / 允许空 content + images）
 * - 思考消息：有 role=assistant 和 reasoning_content（thinking 模型）
 * - 错误消息：有 error 字段（无 role 或 role 为空）
 * - 通知消息：有 notice 字段（UI-only，无 role，如 API key 轮换提示）
 * - 工具调用消息：有 tool_calls（role=assistant）
 * - 工具结果消息：role=tool，有 tool_call_state 和 content
 * - 完成标记：onComplete=true（UI-only，无 role，携带该次 LLM 请求的 usage）
 */
public class ChatMessage {
    public String role;
    public String content;
    public String reasoningContent;  // 思考过程（thinking 模型，reasoning_content）
    public String error;    // 错误消息字段
    public String notice;   // UI-only 通知字段（无 role，不发送给模型）
    public long created;
    public List<ToolCall> toolCalls;  // 工具调用（AI 调用工具时）
    public List<ImageRef> images;     // 图片引用（{path, media_type}，仅路径引用，不是 base64）
    public ToolCallState toolCallState;  // 工具状态（工具结果消息）
    public String toolCallId;  // tool 消息引用的 tool_call.id（顶层 tool_call_id）
    public int rawIndex = -1;  // 在 API 原始响应中的位置（0-based），用于计算正确的 serverIndex
    public boolean onComplete;  // on_complete 标记（UI-only，服务端在每次 LLM 请求完成后追加）
    public MessageUsage usage;  // 消息级 token 用量（来自消息自带 usage 或 on_complete 标记归属）
    
    public ChatMessage(String role, String content, long created) {
        this.role = role;
        this.content = content;
        this.reasoningContent = null;
        this.error = null;
        this.notice = null;
        this.created = created;
        this.toolCalls = null;
        this.images = null;
        this.toolCallState = null;
        this.toolCallId = null;
        this.onComplete = false;
        this.usage = null;
    }
    
    /**
     * 创建错误消息
     */
    public ChatMessage(String error, long created) {
        this.role = null;
        this.content = null;
        this.reasoningContent = null;
        this.error = error;
        this.notice = null;
        this.created = created;
        this.toolCalls = null;
        this.images = null;
        this.toolCallState = null;
        this.toolCallId = null;
        this.onComplete = false;
        this.usage = null;
    }
    
    /**
     * 创建带工具调用的消息
     */
    public ChatMessage(String role, String content, long created, List<ToolCall> toolCalls) {
        this.role = role;
        this.content = content;
        this.reasoningContent = null;
        this.error = null;
        this.notice = null;
        this.created = created;
        this.toolCalls = toolCalls;
        this.images = null;
        this.toolCallState = null;
        this.toolCallId = null;
        this.onComplete = false;
        this.usage = null;
    }
    
    /**
     * 创建工具结果消息
     */
    public static ChatMessage createToolResult(String content, long created, ToolCallState state) {
        ChatMessage msg = new ChatMessage("tool", content, created);
        msg.toolCallState = state;
        return msg;
    }
    
    /**
     * 创建工具结果消息（带 tool_call_id）
     */
    public static ChatMessage createToolResult(String content, long created, ToolCallState state, String toolCallId) {
        ChatMessage msg = new ChatMessage("tool", content, created);
        msg.toolCallState = state;
        msg.toolCallId = toolCallId;
        return msg;
    }
    
    /**
     * 创建 UI-only 通知消息（无 role，如 API key 轮换提示）
     */
    public static ChatMessage createNotice(String notice, long created) {
        ChatMessage msg = new ChatMessage(null, null, created);
        msg.notice = notice;
        return msg;
    }
    
    /**
     * 创建 on_complete 标记消息（UI-only，无 role，携带该次请求的 usage）
     */
    public static ChatMessage createOnComplete(long created, MessageUsage usage) {
        ChatMessage msg = new ChatMessage(null, null, created);
        msg.onComplete = true;
        msg.usage = usage;
        return msg;
    }
    
    /**
     * 是否是错误消息
     */
    public boolean isError() {
        return error != null && !error.isEmpty();
    }
    
    /**
     * 是否是 UI-only 通知消息
     */
    public boolean hasNotice() {
        return notice != null && !notice.isEmpty();
    }
    
    /**
     * 是否是 on_complete 标记（每次 LLM 请求完成后服务端追加，携带该次请求的 usage）
     */
    public boolean isOnComplete() {
        return onComplete;
    }
    
    /**
     * 是否有工具调用
     */
    public boolean hasToolCalls() {
        return toolCalls != null && !toolCalls.isEmpty();
    }
    
    /**
     * 是否是工具结果消息
     */
    public boolean isToolResult() {
        return "tool".equals(role) && toolCallState != null;
    }
    
    /**
     * 是否是工具错误消息
     */
    public boolean isToolError() {
        return "tool".equals(role) && toolCallState != null 
            && toolCallState.error != null && !toolCallState.error.isEmpty();
    }
    
    /**
     * 是否有思考过程内容（thinking 模型的 reasoning_content）
     */
    public boolean hasReasoningContent() {
        return reasoningContent != null && !reasoningContent.isEmpty();
    }
    
    /**
     * 是否有图片引用（服务端 allowed_path 内的本地路径）
     */
    public boolean hasImages() {
        return images != null && !images.isEmpty();
    }
    
    /**
     * 是否有可显示的内容（content、reasoning_content、images、error 或 notice）
     *
     * 纯图片消息（content 为空 + images 非空）必须算作可显示，
     * 否则服务端返回的带图 user 消息会在解析阶段被丢掉。
     */
    public boolean hasDisplayableContent() {
        return (content != null && !content.isEmpty())
            || hasReasoningContent()
            || hasImages()
            || isError()
            || hasNotice();
    }
}

