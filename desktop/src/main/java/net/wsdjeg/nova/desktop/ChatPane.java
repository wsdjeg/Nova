package net.wsdjeg.nova.desktop;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.ChatMessage;
import net.wsdjeg.nova.ChatStreamHelper;
import net.wsdjeg.nova.ImageRef;
import net.wsdjeg.nova.Message;
import net.wsdjeg.nova.Session;
import net.wsdjeg.nova.TimeUtils;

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
 *
 * 图片（见 AGENTS.md 的 "Image Attachments" / "Bubble Image Thumbnails"）：
 * 服务端只认路径引用，所以链路是「选图 -> POST /session/:id/upload -> 把返回的
 * path 累积成待发送附件 -> 发送时带 images: [{path}]」。
 * 气泡里的缩略图走 GET /session/:id/file（DesktopImageLoader，共用 core 的
 * ImageCacheStore 缓存规则），失败时保留文件名标签 —— 绝不出现空白框。
 */
final class ChatPane extends BorderPane {

    private final DesktopApp app;

    private final VBox messagesBox = new VBox(8);
    private final TextArea input = new TextArea();
    private final Button sendButton = new Button("发送");
    private final Button stopButton = new Button("停止");
    private final Button attachButton = new Button("图片");

    /** 附件条：先于输入行单独一行，空时 GONE，保证输入区高度不变 */
    private final FlowPane attachmentsBox = new FlowPane(6, 6);

    private final List<Message> messages = new ArrayList<>();
    /** 待发送图片：value 来自上传接口返回的 path（绝不自己编） */
    private final List<ImageRef> pendingImages = new ArrayList<>();

    private String sessionId;
    private ApiClient apiClient;
    private ChatStreamHelper streamHelper;
    private DesktopUploadHelper uploadHelper;
    private DesktopImageLoader imageLoader;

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

        attachButton.setOnAction(e -> pickImages());

        attachmentsBox.setPadding(new Insets(4, 0, 4, 0));
        hide(attachmentsBox);

        HBox.setHgrow(input, Priority.ALWAYS);
        HBox inputRow = new HBox(8, input,
                new VBox(4, attachButton, sendButton, stopButton));
        inputRow.setAlignment(Pos.CENTER_LEFT);
        inputRow.setPadding(new Insets(8, 0, 0, 0));

        VBox bottom = new VBox(attachmentsBox, inputRow);
        setBottom(bottom);

        uploadHelper = new DesktopUploadHelper(null, app.settings());
        uploadHelper.setListener(uploadListener());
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
        this.pendingImages.clear();
        this.streamingMessage = null;
        this.streamingActive = false;
        this.lastHistoryFingerprint = "";

        rebuildImageLoader(session);
        uploadHelper = new DesktopUploadHelper(apiClient, app.settings());
        uploadHelper.setSessionId(sessionId);
        uploadHelper.setListener(uploadListener());

        renderAttachments();
        renderMessages();

        if (apiClient == null) {
            app.setStatus("请先配置账号（服务器地址 + API Key）");
            return;
        }
        apiClient.setSession(sessionId);
        loadMessages();
        startStreamHelper();
    }

    /** 每个会话一套图片加载器（缓存键含 baseUrl + sessionId） */
    private void rebuildImageLoader(Session session) {
        if (imageLoader != null) {
            imageLoader.shutdown();
            imageLoader = null;
        }
        if (apiClient == null || session == null || session.getSessionId() == null) {
            return;
        }
        imageLoader = new DesktopImageLoader(apiClient.getFileApi(),
                session.getSessionId(), apiClient.getBaseUrl(), app.imageCacheDir());
    }

    /** 上传回调（换会话时重新装一次，绑到当前上传辅助） */
    private DesktopUploadHelper.Listener uploadListener() {
        return new DesktopUploadHelper.Listener() {
            @Override
            public void onImageUploaded(String relativePath, String mediaType, File sourceFile) {
                pendingImages.add(new ImageRef(relativePath, mediaType));
                if (imageLoader != null && sourceFile != null) {
                    imageLoader.putLocalFile(relativePath, sourceFile);
                }
                renderAttachments();
            }

            @Override
            public void onUploadFinished(int success, int failed) {
                renderAttachments();
                app.setStatus(failed > 0
                        ? "已上传 " + success + " 张，失败 " + failed + " 张"
                        : "已上传 " + success + " 张图片");
            }
        };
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

    // ==================== 图片上传 ====================

    private void pickImages() {
        if (apiClient == null || sessionId == null || sessionId.isEmpty()) {
            app.setStatus("请先选择一个会话");
            return;
        }
        uploadHelper.setSessionId(sessionId);
        uploadHelper.setListener(uploadListener());
        uploadHelper.pickAndUpload(app.mainWindow());
    }

    /**
     * 附件条：每个待发送图片一个 chip（文件名 + 移除按钮）
     *
     * 独立一行放在输入行上方，没有附件时整行 GONE —— 输入区高度保持不变
     * （与 Android 的 hs_attachments 一致，不能塞进输入行里）。
     */
    private void renderAttachments() {
        attachmentsBox.getChildren().clear();
        if (pendingImages.isEmpty()) {
            hide(attachmentsBox);
            return;
        }
        for (final ImageRef ref : pendingImages) {
            Label name = new Label(ref.getFileName());
            name.setStyle("-fx-text-fill: #333333; -fx-font-size: 11px;");

            Button remove = new Button("×");
            remove.setStyle("-fx-background-color: transparent; -fx-padding: 0 4 0 4;");
            remove.setTooltip(new Tooltip("移除这张图片"));
            remove.setOnAction(e -> {
                pendingImages.remove(ref);
                renderAttachments();
            });

            HBox chip = new HBox(4, name, remove);
            chip.setAlignment(Pos.CENTER_LEFT);
            chip.setStyle("-fx-background-color: #EFEFEF; -fx-background-radius: 4;"
                    + " -fx-padding: 2 4 2 6;");
            attachmentsBox.getChildren().add(chip);
        }
        attachmentsBox.setVisible(true);
        attachmentsBox.setManaged(true);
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
        // 上传还没结束：path 还没回来，此刻发送等于把这批图片丢掉
        if (uploadHelper != null && uploadHelper.isUploading()) {
            app.setStatus("图片还在上传，请稍候…");
            return;
        }
        String content = input.getText() != null ? input.getText().trim() : "";
        // content 为空但带图也是合法一轮（服务端规则：两者至少一项）
        if (content.isEmpty() && pendingImages.isEmpty()) {
            return;
        }

        List<ImageRef> images = new ArrayList<>(pendingImages);
        pendingImages.clear();
        renderAttachments();
        input.clear();

        Message pending = Message.createPending(content, true);
        if (!images.isEmpty()) {
            pending.setImages(images);
        }
        messages.add(pending);
        renderMessages();

        sendButton.setDisable(true);
        stopButton.setDisable(false);
        apiClient.sendMessage(sessionId, content, images.isEmpty() ? null : images,
                new ApiClient.MessageCallback() {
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

        HBox head = new HBox(8, buildHeaderLabel(header));
        head.setAlignment(Pos.CENTER_LEFT);
        if (msg.getCreated() > 0) {
            Label time = new Label(TimeUtils.formatTime(msg.getTimestamp()));
            time.setStyle("-fx-text-fill: #AAAAAA; -fx-font-size: 10px;");
            head.getChildren().add(time);
        }
        // 消息操作：复制正文（有内容时才有意义，但按钮始终占位以免行高跳动）
        Button copy = new Button("复制");
        copy.setStyle("-fx-background-color: transparent; -fx-text-fill: #999999;"
                + " -fx-font-size: 10px; -fx-padding: 0 4 0 4;");
        copy.setTooltip(new Tooltip("复制这条消息"));
        copy.setDisable(msg.getContent() == null || msg.getContent().isEmpty());
        copy.setOnAction(e -> copyToClipboard(msg.getContent()));
        head.getChildren().add(copy);
        box.getChildren().add(head);

        // 思考过程（reasoning_content）单独一段显示
        if (msg.getReasoningContent() != null && !msg.getReasoningContent().isEmpty()) {
            Label reasoning = new Label(msg.getReasoningContent());
            reasoning.setWrapText(true);
            reasoning.setStyle("-fx-text-fill: #888888; -fx-font-style: italic;"
                    + " -fx-background-color: #F5F5F5; -fx-padding: 6;");
            box.getChildren().add(reasoning);
        }

        // 气泡图片：缩略图 + 文件名标签（失败时只剩标签，绝不空白）
        if (msg.hasImages()) {
            box.getChildren().add(buildImagesRow(msg));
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

        // 每轮 token 用量徽章
        if (msg.getUsage() != null && msg.getUsage().hasUsage()) {
            StringBuilder sb = new StringBuilder();
            sb.append(Session.formatTokens(msg.getUsage().totalTokens))
                    .append(" tok");
            int hit = msg.getUsage().cacheHitPercent();
            if (hit > 0) {
                sb.append(" · ⚡ ").append(hit).append("%");
            }
            Label usage = new Label(sb.toString());
            usage.setStyle("-fx-text-fill: #999999; -fx-font-size: 10px;"
                    + " -fx-background-color: #F3F3F3; -fx-background-radius: 3;"
                    + " -fx-padding: 1 5 1 5;");
            box.getChildren().add(usage);
        }

        if (msg.isStreaming() && !msg.isStreamSettled()) {
            Label thinking = new Label("生成中…");
            thinking.setStyle("-fx-text-fill: #999999;");
            box.getChildren().add(thinking);
        }

        return box;
    }

    private Label buildHeaderLabel(String header) {
        Label headerLabel = new Label(header);
        headerLabel.setStyle("-fx-font-weight: bold; -fx-text-fill: #666666;");
        return headerLabel;
    }

    /**
     * 气泡里的图片行：缩略图（拿到像素才显示）+ 文件名标签（占位 / 兜底）
     *
     * ImageView 一开始不可见，只有解码成功才换成它；任何失败（404 / 403 / 网络）
     * 都保持文件名标签，气泡永远不是空框。
     */
    private Node buildImagesRow(Message msg) {
        FlowPane row = new FlowPane(6, 6);
        for (final ImageRef ref : msg.getImages()) {
            final Label chip = new Label(ref.getFileName());
            chip.setStyle("-fx-text-fill: #666666; -fx-font-size: 10px;"
                    + " -fx-background-color: #EFEFEF; -fx-background-radius: 3;"
                    + " -fx-padding: 1 5 1 5;");
            chip.setTooltip(new Tooltip(ref.getPath() != null ? ref.getPath() : ""));

            final ImageView view = new ImageView();
            view.setFitWidth(140);
            view.setPreserveRatio(true);
            view.setSmooth(true);
            view.setVisible(false);

            VBox unit = new VBox(2, chip, view);
            unit.setAlignment(Pos.TOP_LEFT);

            if (imageLoader != null && ref.getPath() != null && !ref.getPath().isEmpty()) {
                imageLoader.load(ref.getPath(), new DesktopImageLoader.Callback() {
                    @Override
                    public void onSuccess(Image image) {
                        view.setImage(image);
                        view.setVisible(true);
                    }

                    @Override
                    public void onFailure(int httpCode) {
                        // 保留文件名标签，不显示空白框
                        view.setVisible(false);
                    }
                });
            }
            row.getChildren().add(unit);
        }
        return row;
    }

    private void copyToClipboard(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
        app.setStatus("已复制到剪贴板");
    }

    private static void hide(Node node) {
        node.setVisible(false);
        node.setManaged(false);
    }

    void shutdown() {
        stopStreamHelper();
        if (imageLoader != null) {
            imageLoader.shutdown();
            imageLoader = null;
        }
    }
}

