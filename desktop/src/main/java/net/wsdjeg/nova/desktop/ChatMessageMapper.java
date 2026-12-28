package net.wsdjeg.nova.desktop;

import net.wsdjeg.nova.ChatMessage;
import net.wsdjeg.nova.Message;

/**
 * ChatMessage -> Message 的转换
 *
 * 与 Android 端 ChatActivity#createMessageFromChatMessage 保持同一套规则
 * （error / notice / usage / reasoning / images / toolCalls / tool 状态），
 * 否则两端对同一份 /messages 响应会渲染出不同的消息列表。
 */
final class ChatMessageMapper {

    private ChatMessageMapper() {
    }

    static Message toMessage(ChatMessage msg, int serverIndex) {
        Message message;

        if (msg.hasNotice()) {
            message = Message.createNotice(msg.notice, msg.created);
        } else if (msg.error != null && !msg.error.isEmpty()) {
            message = new Message(msg.error, msg.created);
        } else {
            message = new Message(msg.content, msg.role, msg.created);
            message.setUsage(msg.usage);
            // thinking 模型的思考过程（reasoning_content），与正文分开显示
            message.setReasoningContent(msg.reasoningContent);
            // 图片引用（服务端只给路径，纯图消息 content 为空）
            if (msg.hasImages()) {
                message.setImages(msg.images);
            }
            if (msg.toolCalls != null && !msg.toolCalls.isEmpty()) {
                message.setToolCalls(msg.toolCalls);
            }
            if (msg.toolCallState != null) {
                message.setToolName(msg.toolCallState.name);
                message.setToolError(msg.toolCallState.error);
            }
            if (msg.toolCallId != null && !msg.toolCallId.isEmpty()) {
                message.setToolCallId(msg.toolCallId);
            }
        }

        if (serverIndex > 0) {
            message.setServerIndex(serverIndex);
        }
        return message;
    }

    static Message toMessage(ChatMessage msg) {
        return toMessage(msg, -1);
    }
}

