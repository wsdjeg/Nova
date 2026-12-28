package net.wsdjeg.nova;

import java.util.ArrayList;
import java.util.List;

/**
 * 消息数据模型
 * 存储完整的消息信息，包括原始 role 类型
 * 
 * 支持的消息类型：
 * - user: 用户消息（可带图片引用 images）
 * - assistant: AI 消息（可能包含 tool_calls，可能包含 reasoning_content 思考过程）
 * - tool: 工具执行结果
 * - error: 错误消息
 * - notice: UI-only 通知消息（服务端提示，如 API key 轮换，不发送给模型）
 * 
 * 显示过滤规则：
 * - 只显示 content 不为空的消息，或 reasoning_content 不为空，
 *   或 images 不为空（纯图消息 content 可以为空），或 tool_calls 不为空
 * - tool 消息单独显示
 * - 错误消息特殊显示
 * - 通知消息居中提示样式显示
 *
 * 图片引用（images）：
 * 服务端只保存路径引用（{path, media_type}），不含 base64 数据；
 * 发送前必须先 POST /session/{id}/upload 上传，再把返回的 path 放进 images。
 *
 * 流式标记（streaming）：
 * 通过 SSE（GET /sessions/{id}/stream）收到的未完成内容不属于会话历史，
 * 由 ChatStreamHelper 构造为带 streaming=true 的临时 Message，
 * 交给 MessageAdapter 作为"尾部项"渲染，不进入 ChatActivity 的消息列表。
 * streamKey 用于生成稳定的 StableKey（内容变化时不重建视图项），
 * 因此同一轮流式内容即使内容不断增长也只做 DiffUtil 内容更新。
 *
 * 定稿标记（streamSettled）：
 * SSE done(complete=true) 到达后服务端已落库，但 Nova 还要两次网络往返
 * （GET /sessions/{id} -> GET /messages?since=N）才能把正式消息拉进列表。
 * 这段时间尾部项被"冻结"——内容不再增长，只是继续显示，
 * 避免回复在两次往返之间闪一下消失。streamSettled=true 就是这一状态：
 * 内容已定稿，思考卡片标题回落为"思考过程"（不再显示"思考中…"）。
 * 历史消息落地后由 ChatStreamHelper#clearBuffer 清掉尾部项。
 */
public class Message {
    private String content;
    private boolean isUser;
    private long timestamp;
    private String role;          // 原始 role: user, assistant, tool, system, notice 等
    private long created;         // 服务器时间戳（秒）
    private boolean isPending;    // 是否是待确认的消息
    private String error;         // 错误信息
    private String notice;        // UI-only 通知文本（role=notice）
    private int serverIndex = -1; // 服务端 1-indexed 索引（来自 /messages 数组的位置）

    // thinking 模型的思考过程（reasoning_content），与正文 content 分开显示
    private String reasoningContent;

    // 图片引用（{path, media_type}，服务端只存路径，不含 base64）
    private List<ImageRef> images;

    // Tool calls 支持
    private List<ToolCall> toolCalls;  // assistant 消息中的工具调用请求
    private String toolCallId;                   // tool 消息关联的工具调用 ID
    private String toolName;                     // tool 消息的工具名称
    private String toolError;                    // tool 消息的错误信息

    // 消息级 token 用量（assistant 消息，来自消息自带 usage 或 on_complete 标记归属）
    private MessageUsage usage;

    // SSE 流式未完成内容标记（不进入会话历史）
    private boolean streaming;
    private String streamKey;     // 流式内容的稳定标识（通常为会话 ID）
    // 流式内容已定稿（done complete=true 已到达，等历史消息落地后由 clearBuffer 收尾）
    private boolean streamSettled;

    // 使用指定时间戳的构造方法
    public Message(String content, boolean isUser, long timestamp) {
        this.content = content;
        this.isUser = isUser;
        this.timestamp = timestamp;
        this.role = isUser ? "user" : "assistant";
        this.created = timestamp / 1000;
        this.isPending = false;
        this.error = null;
        this.notice = null;
        this.reasoningContent = null;
        this.images = null;
        this.toolCalls = null;
        this.toolCallId = null;
        this.toolName = null;
        this.toolError = null;
        this.usage = null;
        this.streaming = false;
        this.streamKey = null;
        this.streamSettled = false;
    }

    // 完整构造方法（包含 role 和 created）
    public Message(String content, String role, long created) {
        this.content = content != null ? content : "";
        this.role = role != null ? role : "assistant";
        this.isUser = "user".equals(this.role);
        this.created = created;
        this.timestamp = created * 1000;
        this.isPending = false;
        this.error = null;
        this.notice = null;
        this.reasoningContent = null;
        this.images = null;
        this.toolCalls = null;
        this.toolCallId = null;
        this.toolName = null;
        this.toolError = null;
        this.usage = null;
        this.streaming = false;
        this.streamKey = null;
        this.streamSettled = false;
    }

    // 错误消息构造方法
    public Message(String error, long created) {
        this.content = "";
        this.role = "error";
        this.isUser = false;
        this.error = error;
        this.created = created;
        this.timestamp = created * 1000;
        this.isPending = false;
        this.notice = null;
        this.reasoningContent = null;
        this.images = null;
        this.toolCalls = null;
        this.toolCallId = null;
        this.toolName = null;
        this.toolError = null;
        this.usage = null;
        this.streaming = false;
        this.streamKey = null;
        this.streamSettled = false;
    }

    // 使用当前时间的构造方法（用于用户刚发送的消息）
    public Message(String content, boolean isUser) {
        this.content = content;
        this.isUser = isUser;
        this.timestamp = System.currentTimeMillis();
        this.role = isUser ? "user" : "assistant";
        this.created = this.timestamp / 1000;
        this.isPending = false;
        this.error = null;
        this.notice = null;
        this.reasoningContent = null;
        this.images = null;
        this.toolCalls = null;
        this.toolCallId = null;
        this.toolName = null;
        this.toolError = null;
        this.usage = null;
        this.streaming = false;
        this.streamKey = null;
        this.streamSettled = false;
    }

    // 创建 pending 消息的静态方法
    public static Message createPending(String content, boolean isUser) {
        Message msg = new Message(content, isUser);
        msg.isPending = true;
        return msg;
    }

    /**
     * 创建 UI-only 通知消息（服务端提示，如 API key 轮换，不发送给模型）
     */
    public static Message createNotice(String notice, long created) {
        Message msg = new Message("", "notice", created);
        msg.notice = notice;
        return msg;
    }

    public String getContent() {
        return content;
    }

    public boolean isUser() {
        return isUser;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public String getRole() {
        return role;
    }

    public long getCreated() {
        return created;
    }

    public boolean isPending() {
        return isPending;
    }

    public void setPending(boolean pending) {
        isPending = pending;
    }

    public String getError() {
        return error;
    }

    public boolean isError() {
        return error != null && !error.isEmpty();
    }

    public String getNotice() {
        return notice;
    }

    /**
     * 是否是 UI-only 通知消息
     */
    public boolean isNotice() {
        return "notice".equals(role) && notice != null && !notice.isEmpty();
    }

    public int getServerIndex() {
        return serverIndex;
    }
    
    public void setServerIndex(int serverIndex) {
        this.serverIndex = serverIndex;
    }

    /**
     * 是否是 SSE 推送的未完成内容（尚未写入会话历史）
     */
    public boolean isStreaming() {
        return streaming;
    }

    /**
     * 设置 SSE 流式标记
     */
    public void setStreaming(boolean streaming) {
        this.streaming = streaming;
    }

    /**
     * 获取流式内容的稳定标识（通常为会话 ID）
     */
    public String getStreamKey() {
        return streamKey;
    }

    /**
     * 设置流式内容的稳定标识
     */
    public void setStreamKey(String streamKey) {
        this.streamKey = streamKey;
    }

    /**
     * 流式内容是否已定稿
     *
     * SSE done(complete=true) 已到达、服务端已落库，但 Nova 还没把正式消息
     * 拉进列表，此时尾部项被冻结继续显示，避免回复闪一下消失。
     */
    public boolean isStreamSettled() {
        return streamSettled;
    }

    /**
     * 设置流式内容定稿标记
     */
    public void setStreamSettled(boolean streamSettled) {
        this.streamSettled = streamSettled;
    }
    
    /**
     * 是否是 assistant 消息
     */
    public boolean isAssistant() {
        return "assistant".equals(role);
    }
    
    /**
     * 是否是 tool 消息（工具执行结果）
     */
    public boolean isToolMessage() {
        return "tool".equals(role);
    }
    
    /**
     * 获取思考过程（thinking 模型的 reasoning_content）
     */
    public String getReasoningContent() {
        return reasoningContent;
    }
    
    /**
     * 设置思考过程
     */
    public void setReasoningContent(String reasoningContent) {
        this.reasoningContent = reasoningContent;
    }
    
    /**
     * 是否有思考过程内容
     */
    public boolean hasReasoning() {
        return reasoningContent != null && !reasoningContent.trim().isEmpty();
    }

    /**
     * 获取图片引用列表（{path, media_type}，服务端只保存路径）
     */
    public List<ImageRef> getImages() {
        return images;
    }

    /**
     * 设置图片引用列表
     */
    public void setImages(List<ImageRef> images) {
        this.images = images;
    }

    /**
     * 是否有图片引用
     */
    public boolean hasImages() {
        return images != null && !images.isEmpty();
    }
    
    /**
     * 获取 tool_calls
     */
    public List<ToolCall> getToolCalls() {
        return toolCalls;
    }
    
    /**
     * 设置 tool_calls
     */
    public void setToolCalls(List<ToolCall> toolCalls) {
        this.toolCalls = toolCalls;
    }
    
    /**
     * 是否有 tool_calls
     */
    public boolean hasToolCalls() {
        return toolCalls != null && !toolCalls.isEmpty();
    }
    
    /**
     * 获取工具调用 ID（tool 消息）
     */
    public String getToolCallId() {
        return toolCallId;
    }
    
    /**
     * 设置工具调用 ID
     */
    public void setToolCallId(String toolCallId) {
        this.toolCallId = toolCallId;
    }
    
    /**
     * 获取工具名称（tool 消息）
     */
    public String getToolName() {
        return toolName;
    }
    
    /**
     * 设置工具名称
     */
    public void setToolName(String toolName) {
        this.toolName = toolName;
    }
    
    /**
     * 获取工具错误信息（tool 消息）
     */
    public String getToolError() {
        return toolError;
    }
    
    /**
     * 设置工具错误信息
     */
    public void setToolError(String toolError) {
        this.toolError = toolError;
    }
    
    /**
     * 是否有工具执行错误
     */
    public boolean hasToolError() {
        return toolError != null && !toolError.isEmpty();
    }

    /**
     * 获取消息级 token 用量
     */
    public MessageUsage getUsage() {
        return usage;
    }

    /**
     * 设置消息级 token 用量
     */
    public void setUsage(MessageUsage usage) {
        this.usage = usage;
    }

    /**
     * 创建当前消息的浅拷贝并设置 token 用量
     *
     * 用于 on_complete 标记延迟归属 usage 后替换原消息对象：
     * MessageAdapter 的 DiffUtil 通过对象内容比较刷新视图，
     * 原地修改无法触发内容变化检测，必须替换为新对象。
     *
     * 注意：所有字段都必须复制，否则替换对象会导致内容丢失
     * （尤其 reasoningContent：漏了它思考过程会凭空消失；
     * images：漏了它带图消息的气泡在用量归属后图片就没了）。
     */
    public Message copyWithUsage(MessageUsage usage) {
        Message copy = new Message(this.content, this.role, this.created);
        copy.timestamp = this.timestamp;
        copy.isPending = this.isPending;
        copy.error = this.error;
        copy.notice = this.notice;
        copy.serverIndex = this.serverIndex;
        copy.reasoningContent = this.reasoningContent;
        copy.images = this.images;
        copy.toolCalls = this.toolCalls;
        copy.toolCallId = this.toolCallId;
        copy.toolName = this.toolName;
        copy.toolError = this.toolError;
        copy.usage = usage;
        copy.streaming = this.streaming;
        copy.streamKey = this.streamKey;
        copy.streamSettled = this.streamSettled;
        return copy;
    }

    /**
     * 是否应该显示在列表中
     * - content 不为空（正常消息）
     * - 或者是错误消息
     * - 或者是 UI-only 通知消息
     * - 或者是 tool 消息
     * - 或者有 tool_calls（assistant 消息）
     * - 或者有 reasoning_content（thinking 模型纯思考阶段，content 为空）
     * - 或者有 images（纯图片消息，content 可以为空）
     */
    public boolean shouldDisplay() {
        // 错误消息需要显示
        if (isError()) {
            return true;
        }
        
        // UI-only 通知消息需要显示
        if (isNotice()) {
            return true;
        }
        
        // tool 消息需要显示
        if (isToolMessage()) {
            return true;
        }
        
        // assistant 消息：有 tool_calls 就显示
        if (isAssistant() && hasToolCalls()) {
            return true;
        }
        
        // assistant 消息：有思考过程就显示（纯思考阶段 content 为空）
        if (isAssistant() && hasReasoning()) {
            return true;
        }

        // 有图片引用就显示：服务端 POST / 允许空 content + images，
        // 这类纯图消息的 content 是空字符串，不能按 content 判空丢弃
        if (hasImages()) {
            return true;
        }
        
        // 正常消息：content 不为空
        return content != null && !content.isEmpty();
    }
}

