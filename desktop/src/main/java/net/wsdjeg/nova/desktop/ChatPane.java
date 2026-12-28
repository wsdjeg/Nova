package net.wsdjeg.nova.desktop;

import java.util.ArrayList;
import java.util.List;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.ChatMessage;
import net.wsdjeg.nova.ChatStreamHelper;
import net.wsdjeg.nova.Message;
import net.wsdjeg.nova.Session;

/**
 * 聊天面板（JavaFX）
 *
 * 复用 :core 的消息层：
 * - GET /messages 拉历史 -> ChatMessageMapper 转 Message
 * - POST / 发送 -> SSE（ChatStreamHelper）渲染未落库的尾部内容
 *
 * done 之后的交接（与 Android 端 ChatActivity 同一条路径，见 AGENTS.md
 * 的 "SSE done Freeze"）：
 *
 *   done(complete=true) -> ChatStreamHelper#freezeTail：尾部项保留成最终文本
 *                          并标记 streamSettled，缓冲不丢
 *   onStreamCompleted   -> 只触发一次历史刷新，**不** clearBuffer
 *                          （否则两次网络往返之间整条回复会闪一下消失）
 *   历史真的落地      -> addedNew && streamingActive -> clearBuffer() 收尾
 *   complete=false     -> ChatStreamHelper 自己已经把尾部项丢掉，这里只刷新
 */
final class ChatPane extends BorderPane {

    private final DesktopApp app;

    private final VBox messagesBox = new VBox(8);
    private final TextArea input = new TextArea();
    private final Button sendButton = new Button("发送");
    private final Button stopButton = new Button("停止");

    private final List<Message> messages = new ArrayList<>();

    private String sessionId;
    private ApiClient apiClient;
    private ChatStreamHelper streamHelper;

    /** 正在流式渲染的尾部消息（不进入 messages 列表） */
    private Message streamingMessage;
    /** 尾部项是否存在（对应 Android 的 streamingActive） */
    private boolean streamingActive;

    /** 上一批历史消息的指纹，用于判断「这次刷新是否真的带回新消息」 */
    private String lastHistoryFingerprint = "";

    ChatPane(DesktopApp app) {
        this.app = app;
        setPadding(new Insets(8));

        messagesBox.setPadding(new Insets(8));
        ScrollPane scroll = new ScrollPane(messagesBox);
        scroll.setFitToWidth(true);
        setCenter(scroll);

        input.setPromptText("输入消息，Ctrl+Enter 发送");
        input.setPrefRowCount(3);
        input.setOnKeyPressed(e -> {
            if (e.isControlDown() && e.getCode() == javafx.scene.input.KeyCode.ENTER) {
                send();
            }
        });

        sendButton.setOnAction(e -> send());
        stopButton.setOnAction(e -> stop());
        stopButton.setDisable(true);

        HBox.setHgrow(input, Priority.ALWAYS);
        HBox inputRow = new HBox(8, input, new VBox(4, sendButton, stopButton));
        inputRow.setAlignment(Pos.CENTER_LEFT);
        inputRow.setPadding(new Insets(8, 0, 0, 0));
        setBottom(inputRow);
    }

    /** 打开一个会话：拉历史消息并建立 SSE 订阅 */
    void openSession(Session session) {
        if (session == null) {
            return;
        }
        stopStreamHelper();

        this.sessionId = session.getSessionId();
        this.apiClient = app.apiClient();
        this.messages.clear();
        this.streamingMessage = null;
        this.streamingActive = false;
        this.lastHistoryFingerprint = "";
        renderMessages();

        if (apiClient == null) {
            app.setStatus("请先配置账号（服务器地址 + API Key）");
            return;
        }
        apiClient.setSession(sessionId);
        loadMessages();
        startStreamHelper();
    }

    /** 新建会话（cwd / provider / model 走服务端默认） */
    void createSession() {
        if (apiClient == null) {
            app.setStatus("请先配置账号（服务器地址 + API Key）");
            return;
        }
        String accountId = app.activeAccount() != null ? app.activeAccount().getId() : null;
        app.setStatus("创建会话…");
        apiClient.createSession(null, null, null, accountId, new ApiClient.CreateSessionCallback() {
            @Override
            public void onSuccess(Session session) {
                app.sessionStore().addOrUpdateSession(session, accountId);
                app.refreshSessions();
                app.setStatus("已创建会话 " + session.getSessionId());
                openSession(session);
            }

            @Override
            public void onError(String error) {
                app.setStatus("创建会话失败：" + error);
            }
        });
    }

    // ==================== 历史消息 ====================

    private void loadMessages() {
        if (apiClient == null || sessionId == null) {
            return;
        }
        final String requestingSession = sessionId;
        apiClient.getMessages(sessionId, new ApiClient.MessagesCallback() {
            @Override
            public void onSuccess(List<ChatMessage> chatMessages) {
                // 迟到的响应（已经切到别的会话）直接丢弃
                if (!requestingSession.equals(sessionId)) {
                    return;
                }
                List<Message> loaded = new ArrayList<>();
                for (int i = 0; i < chatMessages.size(); i++) {
                    ChatMessage raw = chatMessages.get(i);
                    Message msg = ChatMessageMapper.toMessage(raw, i + 1);
                    if (msg.shouldDisplay()) {
                        loaded.add(msg);
                    }
                }

                String fingerprint = historyFingerprint(loaded);
                boolean addedNew = !fingerprint.equals(lastHistoryFingerprint);

                messages.clear();
                messages.addAll(loaded);
                lastHistoryFingerprint = fingerprint;

                // 官方消息已进入历史：这时才释放冻结尾部项。
                // 反过来（收到 done 就 clearBuffer）会在两次网络往返之间
                // 让整条回复闪一下消失 —— 见类注释。
                if (addedNew && streamingActive) {
                    clearStreamBuffer();
                }
                renderMessages();
            }

            @Override
            public void onError(String error) {
                if (!requestingSession.equals(sessionId)) {
                    return;
                }
                app.setStatus("消息加载失败：" + error);
            }
        });
    }

    private static String historyFingerprint(List<Message> list) {
        if (list.isEmpty()) {
            return "0";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(list.size());
        Message last = list.get(list.size() - 1);
        sb.append('|').append(last.getRole())
                .append('|').append(last.getCreated())
                .append('|').append(last.getContent() != null ? last.getContent().length() : 0);
        return sb.toString();
    }

    // ==================== SSE ====================

    private void startStreamHelper() {
        streamHelper = new ChatStreamHelper(apiClient, sessionId, new ChatStreamHelper.Callback() {
            @Override
            public void onStreamingMessage(Message message) {
                streamingMessage = message;
                streamingActive = message != null;
                renderMessages();
            }

            @Override
            public void onStreamCompleted(boolean persisted) {
                // persisted=true：尾部项已被 ChatStreamHelper 冻结（内容不再增长，
                // streamSettled=true），这里只刷新历史把正式消息拉进来 ——
                // 释放尾部项由 loadMessages 的 addedNew 分支负责。
                // persisted=false：部分文本作废，ChatStreamHelper 已经回调过
                // onStreamingMessage(null)，这里同样只刷新。
                loadMessages();
            }

            @Override
            public void onStreamUnavailable(String reason) {
                app.setStatus("SSE 不可用：" + reason);
            }
        });
        streamHelper.start();
    }

    private void stopStreamHelper() {
        if (streamHelper != null) {
            streamHelper.stop();
            streamHelper = null;
        }
        streamingMessage = null;
        streamingActive = false;
    }

    /** 丢弃本地流式缓冲（历史已带回新消息时调用） */
    private void clearStreamBuffer() {
        if (streamHelper != null) {
            streamHelper.clearBuffer();
        }
    }

    // ==================== 发送 / 停止 ====================

    private void send() {
        if (sessionId == null || apiClient == null) {
            app.setStatus("请先选择一个会话");
            return;
        }
        String content = input.getText() != null ? input.getText().trim() : "";
        if (content.isEmpty()) {
            return;
        }
        input.clear();

        Message pending = Message.createPending(content, true);
        messages.add(pending);
        renderMessages();

        sendButton.setDisable(true);
        stopButton.setDisable(false);
        apiClient.sendMessage(sessionId, content, new ApiClient.MessageCallback() {
            @Override
            public void onSuccess() {
                sendButton.setDisable(false);
                stopButton.setDisable(true);
                app.setStatus("已发送");
            }

            @Override
            public void onError(String error) {
                sendButton.setDisable(false);
                stopButton.setDisable(true);
                messages.add(new Message(error, System.currentTimeMillis() / 1000));
                renderMessages();
            }
        });
    }

    private void stop() {
        if (apiClient == null || sessionId == null) {
            return;
        }
        apiClient.stopSession(sessionId, new ApiClient.StopCallback() {
            @Override
            public void onSuccess() {
                stopButton.setDisable(true);
                sendButton.setDisable(false);
                app.setStatus("已停止");
            }

            @Override
            public void onError(String error) {
                app.setStatus("停止失败：" + error);
            }
        });
    }

    // ==================== 渲染 ====================

    /** 重建消息区：历史消息 + 流式尾部项 */
    private void renderMessages() {
        messagesBox.getChildren().clear();
        for (Message msg : messages) {
            messagesBox.getChildren().add(buildBubble(msg));
        }
        if (streamingMessage != null) {
            messagesBox.getChildren().add(buildBubble(streamingMessage));
        }
    }

    private VBox buildBubble(Message msg) {
        VBox box = new VBox(4);

        String header;
        if (msg.isNotice()) {
            header = "提示";
        } else if (msg.isError()) {
            header = "错误";
        } else if (msg.isUser()) {
            header = "我";
        } else if (msg.isToolMessage()) {
            header = "工具 " + (msg.getToolName() != null ? msg.getToolName() : "");
        } else {
            header = "AI";
        }

        Label headerLabel = new Label(header);
        headerLabel.setStyle("-fx-font-weight: bold; -fx-text-fill: #666666;");
        box.getChildren().add(headerLabel);

        // 思考过程（reasoning_content）单独一段显示
        if (msg.getReasoningContent() != null && !msg.getReasoningContent().isEmpty()) {
            Label reasoning = new Label(msg.getReasoningContent());
            reasoning.setWrapText(true);
            reasoning.setStyle("-fx-text-fill: #888888; -fx-font-style: italic;"
                    + " -fx-background-color: #F5F5F5; -fx-padding: 6;");
            box.getChildren().add(reasoning);
        }

        // 正文：纯图片消息 content 为空时不画空气泡
        String content = msg.getContent();
        if (content != null && !content.isEmpty()) {
            Label body = new Label(content);
            body.setWrapText(true);
            if (msg.isError()) {
                body.setStyle("-fx-text-fill: #B00020;");
            }
            box.getChildren().add(body);
        }

        // 工具调用
        if (msg.hasToolCalls()) {
            for (int i = 0; i < msg.getToolCalls().size(); i++) {
                net.wsdjeg.nova.ToolCall call = msg.getToolCalls().get(i);
                String name = call.function != null ? call.function.name : "";
                String args = call.function != null ? call.function.arguments : "";
                Label tool = new Label("→ " + name + " " + (args != null ? args : ""));
                tool.setWrapText(true);
                tool.setStyle("-fx-text-fill: #333333; -fx-background-color: #EFEFEF;"
                        + " -fx-padding: 6;");
                box.getChildren().add(tool);
            }
        }

        if (msg.isStreaming() && !msg.isStreamSettled()) {
            Label thinking = new Label("生成中…");
            thinking.setStyle("-fx-text-fill: #999999;");
            box.getChildren().add(thinking);
        }

        return box;
    }

    void shutdown() {
        stopStreamHelper();
    }
}

