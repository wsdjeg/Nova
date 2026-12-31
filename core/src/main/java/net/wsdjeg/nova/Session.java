package net.wsdjeg.nova;

import java.util.Date;
import java.util.Locale;

/**
 * 会话数据模型
 * 用于在会话列表中显示每个会话的信息
 * 支持多账号聚合
 */
public class Session {
    private String sessionId;
    private String accountId;     // 关联的账号ID（支持多账号）
    private String title;         // 服务器返回的会话标题（优先显示）
    private String firstMessage;  // 第一个消息（用于显示标题，备用）
    private String lastMessage;
    private String lastMessageRole;  // 最后一条消息的角色（user/assistant）
    private long lastMessageTime;
    private int messageCount;
    private String preview;
    private int unreadCount;  // 未读消息数量
    
    // 新增字段：来自 API /sessions
    private String provider;     // AI provider
    private String model;        // Model name
    private String cwd;          // Working directory
    // 思考强度（reasoning effort）：low / medium / high，空字符串表示使用 provider 默认值
    private String reasoningEffort = "";
    // 语音识别引擎（服务端会话属性 asr_engine）：空字符串表示跟随服务端默认 asr.engine
    private String asrEngine = "";
    private boolean inProgress;  // 会话是否正在进行中
    private boolean pinned;      // 是否置顶
    private long clearedAt;      // 清除消息的时间戳（Unix 秒，0 表示未清除）
    
    // Token 用量统计（来自 API /sessions 的 usage 字段，累计值）
    private long usageTotalTokens;      // 总 tokens
    private long usagePromptTokens;     // 输入 tokens
    private long usageCompletionTokens; // 输出 tokens
    private long usageCachedTokens;     // 缓存命中 tokens（provider 前缀缓存）
    
    // 分页加载相关：当前已加载的最旧消息索引（索引从 1 开始）
    // firstMessageIndex = 1 表示已加载到第一条消息
    // firstMessageIndex = 0 表示尚未初始化
    private int firstMessageIndex = 0;
    
    // 草稿消息：用户输入但未发送的消息
    private String draft = "";
    
    public Session(String sessionId) {
        this.sessionId = sessionId;
        this.accountId = "";  // 默认空，表示本地会话或当前账号
        this.title = "";
        this.firstMessage = "";
        this.lastMessage = "";
        this.lastMessageRole = "";
        this.lastMessageTime = System.currentTimeMillis();
        this.messageCount = 0;
        this.preview = "";
        this.unreadCount = 0;
        this.provider = "";
        this.model = "";
        this.cwd = "";
        this.inProgress = false;
        this.pinned = false;
        this.firstMessageIndex = 0;
        this.draft = "";
    }
    
    public Session(String sessionId, String firstMessage, String lastMessage, long lastMessageTime, int messageCount) {
        this.sessionId = sessionId;
        this.accountId = "";
        this.title = "";
        this.firstMessage = firstMessage != null ? firstMessage : "";
        this.lastMessage = lastMessage;
        this.lastMessageRole = "";
        this.lastMessageTime = lastMessageTime;
        this.messageCount = messageCount;
        this.preview = generatePreview(lastMessage);
        this.unreadCount = 0;
        this.provider = "";
        this.model = "";
        this.cwd = "";
        this.inProgress = false;
        this.pinned = false;
        this.firstMessageIndex = 0;
        this.draft = "";
    }
    
    /**
     * 新构造函数：包含 accountId, provider, model, cwd
     */
    public Session(String sessionId, String accountId, String cwd, String provider, String model) {
        this.sessionId = sessionId;
        this.accountId = accountId != null ? accountId : "";
        this.cwd = cwd != null ? cwd : "";
        this.provider = provider != null ? provider : "";
        this.model = model != null ? model : "";
        this.title = "";
        this.firstMessage = "";
        this.lastMessage = "";
        this.lastMessageRole = "";
        this.lastMessageTime = System.currentTimeMillis();
        this.messageCount = 0;
        this.preview = "";
        this.unreadCount = 0;
        this.inProgress = false;
        this.pinned = false;
        this.firstMessageIndex = 0;
        this.draft = "";
    }
    
    // 兼容旧版本的构造函数
    public Session(String sessionId, String lastMessage, long lastMessageTime, int messageCount) {
        this(sessionId, "", lastMessage, lastMessageTime, messageCount);
    }
    
    /**
     * 按码点（code point）安全截断字符串前缀。
     * Java 的 String.length()/substring() 按 UTF-16 code unit 计数，
     * emoji 等增补平面字符占 2 个 unit（surrogate pair），
     * 直接 substring 会把代理对从中间劈开，产生孤立代理项导致显示乱码。
     * 此方法按码点计数并截断，保证不会劈开任何完整字符。
     * @param s 原字符串
     * @param maxCodePoints 最多保留的码点数（一个汉字/英文/emoji 均算 1 个码点）
     * @return 超长时截断并以 "..." 结尾，否则原样返回
     */
    private static String truncateByCodePoints(String s, int maxCodePoints) {
        if (s == null || s.codePointCount(0, s.length()) <= maxCodePoints) {
            return s;
        }
        return s.substring(0, s.offsetByCodePoints(0, maxCodePoints)) + "...";
    }
    
    /**
     * 按码点安全截断字符串后缀（保留最后 N 个码点）。
     * 与 truncateByCodePoints 对应，用于从尾部截取的场景，
     * 同样避免劈开代理对字符导致乱码。
     * @param s 原字符串
     * @param maxCodePoints 保留的最后 N 个码点数
     * @return 超长时以 "..." 开头，否则原样返回
     */
    private static String truncateTailByCodePoints(String s, int maxCodePoints) {
        if (s == null || s.codePointCount(0, s.length()) <= maxCodePoints) {
            return s;
        }
        int startIndex = s.offsetByCodePoints(s.length(), -maxCodePoints);
        return "..." + s.substring(startIndex);
    }
    
    /**
     * 生成消息预览（只显示 content，截取前50个字符）
     * 用户需求：只显示 content，不需要角色图标
     */
    private String generatePreview(String message) {
        return generatePreview(message, null);
    }
    
    /**
     * 生成消息预览（只显示 content，截取前50个字符）
     * 不添加角色图标，只显示纯文本内容
     */
    private String generatePreview(String message, String role) {
        if (message == null || message.isEmpty()) {
            return "";
        }
        // 去除换行符，显示单行预览
        String singleLine = message.replace("\n", " ").trim();
        // 按码点截断，避免劈开 emoji 等代理对字符
        singleLine = truncateByCodePoints(singleLine, 50);
        // 只显示 content，不添加角色图标
        return singleLine;
    }
    
    /**
     * 获取格式化的时间显示
     * 今天：HH:mm
     * 非今天但今年：MM-dd HH:mm
     * 非今年：yyyy-MM-dd HH:mm
     */
    public String getFormattedTime() {
        return TimeUtils.formatTime(lastMessageTime);
    }
    
    /**
     * 会话列表右侧窄列（item_session.xml 的 rightArea）专用的时间显示
     * 列宽固定，由 TimeUtils#formatListTime 显式按行拆分，最多两行：
     * 今天 HH:mm；今年 MM-dd / HH:mm；往年 yyyy / MM-dd
     */
    public String getFormattedListTime() {
        return TimeUtils.formatListTime(lastMessageTime);
    }
    
    /**
     * 获取会话信息显示
     * 格式：provider / model
     */
    public String getSessionInfo() {
        if (provider != null && !provider.isEmpty() && model != null && !model.isEmpty()) {
            return provider + " / " + model;
        }
        return "Unknown Provider";
    }
    
    /**
     * 获取路径显示
     * 如果路径太长，只显示最后部分
     */
    public String getShortPath() {
        if (cwd == null || cwd.isEmpty()) {
            return "";
        }
        // 只显示最后 30 个字符（按码点截断，避免劈开代理对字符）
        return truncateTailByCodePoints(cwd, 30);
    }
    
    /**
     * 获取格式化的 token 用量（紧凑格式，用于会话列表）
     * 0：空字符串（不显示）
     * <1000：原始数字，如 "856"
     * <1000000：千位缩写，如 "12.3k"
     * >=1000000：百万位缩写，如 "1.2M"
     */
    public String getFormattedUsage() {
        if (usageTotalTokens <= 0) {
            return "";
        }
        return formatTokens(usageTotalTokens);
    }
    
    /**
     * 格式化 token 数量为紧凑单位显示（供会话列表和设置页共用）
     * <1000：原始数字，如 "856"
     * <1000000：千位缩写，如 "12.3k"
     * >=1000000：百万位缩写，如 "1.2M"
     */
    public static String formatTokens(long tokens) {
        if (tokens < 1000) {
            return String.valueOf(tokens);
        }
        if (tokens < 1000000) {
            return String.format(Locale.US, "%.1fk", tokens / 1000.0);
        }
        return String.format(Locale.US, "%.1fM", tokens / 1000000.0);
    }
    
    /**
     * 更新会话信息（从消息列表获取）
     * @param lastMessageContent 最后一条消息内容
     * @param count 消息数量
     * @param time 最后消息时间
     */
    public void updateSessionInfo(String lastMessageContent, int count, long time) {
        this.lastMessage = lastMessageContent;
        this.preview = generatePreview(lastMessageContent);
        this.messageCount = count;
        this.lastMessageTime = time;
    }
    
    /**
     * 计算首次加载时的 since 值
     * @param pageSize 每页消息数（默认 20）
     * @return since 值（从第几条消息开始加载）
     */
    public int calculateInitialSince(int pageSize) {
        if (messageCount <= 0) {
            return 1;
        }
        if (messageCount <= pageSize) {
            return 1;
        }
        // 加载最后 pageSize 条消息
        return messageCount - pageSize + 1;
    }
    
    /**
     * 初始化 firstMessageIndex
     * @param pageSize 每页消息数
     */
    public void initializeFirstMessageIndex(int pageSize) {
        if (firstMessageIndex == 0) {
            firstMessageIndex = calculateInitialSince(pageSize);
        }
    }
    
    /**
     * 是否还有更早的消息可加载
     * @return true 如果 firstMessageIndex > 1
     */
    public boolean hasOlderMessages() {
        return firstMessageIndex > 1;
    }
    
    /**
     * 计算加载更早消息的 since 值
     * @param pageSize 每页消息数
     * @return 新的 since 值，如果已到第一条则返回当前值
     */
    public int calculateOlderSince(int pageSize) {
        if (firstMessageIndex <= 1) {
            return 1;
        }
        int newSince = firstMessageIndex - pageSize;
        if (newSince < 1) {
            newSince = 1;
        }
        return newSince;
    }
    
    /**
     * 更新 firstMessageIndex（加载更早消息后）
     * @param newSince 新的 since 值
     */
    public void updateFirstMessageIndex(int newSince) {
        firstMessageIndex = newSince;
    }
    
    /**
     * 是否已加载到第一条消息
     * @return true 如果 firstMessageIndex == 1
     */
    public boolean isAtFirstMessage() {
        return firstMessageIndex == 1;
    }
    
    // Getters and Setters
    public String getSessionId() {
        return sessionId;
    }
    
    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }
    
    public String getAccountId() {
        return accountId;
    }
    
    public void setAccountId(String accountId) {
        this.accountId = accountId != null ? accountId : "";
    }
    
    public String getTitle() {
        // 优先使用服务器返回的 title
        if (title != null && !title.isEmpty()) {
            // 如果标题太长，按码点截取前30个字符（避免劈开 emoji 等代理对字符导致乱码）
            return truncateByCodePoints(title, 30);
        }
        // 备用：使用第一个消息
        if (firstMessage != null && !firstMessage.isEmpty()) {
            String firstLine = firstMessage.split("\n")[0].trim();
            return truncateByCodePoints(firstLine, 30);
        }
        // 占位标题由各端注入（Android: R.string.new_session），core 没有字符串资源
        return net.wsdjeg.nova.core.Labels.Holder.get().newSessionLabel();
    }
    
    /**
     * 服务器返回的原始标题（不截断、不回落首条消息 / 占位标题）
     *
     * 只在「需要比较两份标题是否一样」时使用（SessionStore 同步服务器列表、
     * 落盘前的原始值）。界面显示一律用 {@link #getTitle()}，它负责截断与兜底。
     */
    public String getRawTitle() {
        return title != null ? title : "";
    }
    
    public void setTitle(String title) {
        this.title = title != null ? title : "";
    }
    
    public String getFirstMessage() {
        return firstMessage;
    }
    
    public void setFirstMessage(String firstMessage) {
        this.firstMessage = firstMessage != null ? firstMessage : "";
    }
    
    public String getLastMessage() {
        return lastMessage;
    }
    
    public void setLastMessage(String lastMessage) {
        this.lastMessage = lastMessage;
        this.preview = generatePreview(lastMessage);
    }
    
    /**
     * 设置最后消息内容和角色
     */
    public void setLastMessageWithRole(String lastMessage, String role) {
        this.lastMessage = lastMessage;
        this.lastMessageRole = role;
        this.preview = generatePreview(lastMessage);
    }
    
    /**
     * 获取最后消息角色
     */
    public String getLastMessageRole() {
        return lastMessageRole;
    }
    
    /**
     * 设置最后消息角色
     */
    public void setLastMessageRole(String role) {
        this.lastMessageRole = role;
        this.preview = generatePreview(this.lastMessage);
    }
    
    public long getLastMessageTime() {
        return lastMessageTime;
    }
    
    public void setLastMessageTime(long lastMessageTime) {
        this.lastMessageTime = lastMessageTime;
    }
    
    public int getMessageCount() {
        return messageCount;
    }
    
    public void setMessageCount(int messageCount) {
        this.messageCount = messageCount;
    }
    
    public String getPreview() {
        return preview;
    }
    
    public int getUnreadCount() {
        return unreadCount;
    }
    
    public void setUnreadCount(int unreadCount) {
        this.unreadCount = unreadCount;
    }
    
    public String getProvider() {
        return provider;
    }
    
    public void setProvider(String provider) {
        this.provider = provider != null ? provider : "";
    }
    
    public String getModel() {
        return model;
    }
    
    public void setModel(String model) {
        this.model = model != null ? model : "";
    }
    
    public String getCwd() {
        return cwd;
    }
    
    public void setCwd(String cwd) {
        this.cwd = cwd != null ? cwd : "";
    }
    
    /**
     * 获取思考强度（reasoning effort）
     * @return "low" / "medium" / "high"，空字符串表示使用 provider 默认值
     */
    public String getReasoningEffort() {
        return reasoningEffort != null ? reasoningEffort : "";
    }
    
    /**
     * 设置思考强度
     * @param reasoningEffort "low" / "medium" / "high"，空字符串或 null 表示清除（回落 provider 默认）
     */
    public void setReasoningEffort(String reasoningEffort) {
        this.reasoningEffort = reasoningEffort != null ? reasoningEffort : "";
    }
    
    /**
     * 获取会话的语音识别引擎（服务端会话属性 asr_engine）
     * @return 引擎名，空字符串表示跟随服务端默认（asr.engine）
     */
    public String getAsrEngine() {
        return asrEngine != null ? asrEngine : "";
    }
    
    /**
     * 设置会话的语音识别引擎
     * @param asrEngine 引擎名（GET /asr 的 engines[].name），空字符串或 null 表示清除
     */
    public void setAsrEngine(String asrEngine) {
        this.asrEngine = asrEngine != null ? asrEngine : "";
    }
    
    public boolean isInProgress() {
        return inProgress;
    }
    
    public void setInProgress(boolean inProgress) {
        this.inProgress = inProgress;
    }
    
    /**
     * 获取置顶状态
     */
    public boolean isPinned() {
        return pinned;
    }
    
    /**
     * 设置置顶状态
     */
    public void setPinned(boolean pinned) {
        this.pinned = pinned;
    }
    
    /**
     * 获取清除消息时间戳（Unix 秒）
     * @return 时间戳，0 表示未清除
     */
    public long getClearedAt() {
        return clearedAt;
    }
    
    /**
     * 设置清除消息时间戳（Unix 秒）
     * @param clearedAt Unix 时间戳（秒），0 表示未清除
     */
    public void setClearedAt(long clearedAt) {
        this.clearedAt = clearedAt;
    }
    
    /**
     * 获取总 token 用量
     */
    public long getUsageTotalTokens() {
        return usageTotalTokens;
    }
    
    /**
     * 设置总 token 用量
     */
    public void setUsageTotalTokens(long usageTotalTokens) {
        this.usageTotalTokens = usageTotalTokens;
    }
    
    /**
     * 获取输入（prompt）token 用量
     */
    public long getUsagePromptTokens() {
        return usagePromptTokens;
    }
    
    /**
     * 设置输入（prompt）token 用量
     */
    public void setUsagePromptTokens(long usagePromptTokens) {
        this.usagePromptTokens = usagePromptTokens;
    }
    
    /**
     * 获取输出（completion）token 用量
     */
    public long getUsageCompletionTokens() {
        return usageCompletionTokens;
    }
    
    /**
     * 设置输出（completion）token 用量
     */
    public void setUsageCompletionTokens(long usageCompletionTokens) {
        this.usageCompletionTokens = usageCompletionTokens;
    }
    
    /**
     * 获取缓存命中 token 用量（provider 前缀缓存）
     */
    public long getUsageCachedTokens() {
        return usageCachedTokens;
    }
    
    /**
     * 设置缓存命中 token 用量（provider 前缀缓存）
     */
    public void setUsageCachedTokens(long usageCachedTokens) {
        this.usageCachedTokens = usageCachedTokens;
    }
    
    /**
     * 计算缓存命中率（cached / prompt，0~100 整数），prompt 为 0 或无缓存时返回 0
     */
    public static int cacheHitPercent(long promptTokens, long cachedTokens) {
        if (promptTokens <= 0 || cachedTokens <= 0) {
            return 0;
        }
        long pct = cachedTokens * 100 / promptTokens;
        if (pct > 100) {
            pct = 100;
        }
        return (int) pct;
    }
    
    /**
     * 获取会话累计缓存命中率（0~100 整数，无数据时为 0）
     */
    public int getUsageCacheHitPercent() {
        return cacheHitPercent(usagePromptTokens, usageCachedTokens);
    }
    
    public int getFirstMessageIndex() {
        return firstMessageIndex;
    }
    
    public void setFirstMessageIndex(int firstMessageIndex) {
        this.firstMessageIndex = firstMessageIndex;
    }
    
    /**
     * 获取草稿消息
     */
    public String getDraft() {
        return draft != null ? draft : "";
    }
    
    /**
     * 设置草稿消息
     */
    public void setDraft(String draft) {
        this.draft = draft != null ? draft : "";
    }
}

