package net.wsdjeg.nova;

import java.util.List;
import java.util.Map;
import net.wsdjeg.nova.api.ApiConfig;
import net.wsdjeg.nova.api.AsrApi;
import net.wsdjeg.nova.api.BridgeApi;
import net.wsdjeg.nova.api.ChatApi;
import net.wsdjeg.nova.api.FileApi;
import net.wsdjeg.nova.api.LarkApi;
import net.wsdjeg.nova.api.MessageApi;
import net.wsdjeg.nova.api.ProviderApi;
import net.wsdjeg.nova.api.QuotaApi;
import net.wsdjeg.nova.api.ServerApi;
import net.wsdjeg.nova.api.SessionActionApi;
import net.wsdjeg.nova.api.SessionApi;
import net.wsdjeg.nova.api.SessionSettingsApi;
import net.wsdjeg.nova.api.StreamSubscription;
import net.wsdjeg.nova.api.TrashApi;
import net.wsdjeg.nova.api.UploadApi;
import net.wsdjeg.nova.api.UsageStatsApi;
import net.wsdjeg.nova.api.WeChatApi;

/**
 * API 客户端（门面）
 * 实现已按功能拆分到 net.wsdjeg.nova.api 子包：
 * - ChatApi           发送消息
 * - MessageApi        消息查询/解析/删除/搜索
 * - SessionApi        会话 CRUD
 * - SessionSettingsApi 会话属性更新
 * - SessionActionApi  stop/clear/retry
 * - UploadApi         文件上传
 * - FileApi           会话文件读取（GET /session/:id/file，图片缩略图的数据源）
 * - ProviderApi       providers/skills
 * - ServerApi         日志/连接测试/预览
 * - UsageStatsApi     用量统计查询/清空
 * - TrashApi          会话回收站（列表/恢复/永久清除）
 * - WeChatApi         微信登录
 * - LarkApi           飞书用户授权（登录状态 / 提交 code / 清除授权）
 * - BridgeApi         集成桥接
 * - QuotaApi          订阅配额快照（GET /quota）
 * - AsrApi            服务端语音识别（POST /asr，上传 WAV 取回文本）
 * - StreamSubscription SSE 订阅（GET /sessions/{id}/stream）
 *
 * 支持多账号：可以指定 baseUrl 和 apiKey，或使用 ApiSettings（Android 端为
 * SettingsManager）的默认设置
 */
public class ApiClient {
    private final ApiConfig config;
    private final ChatApi chatApi;
    private final MessageApi messageApi;
    private final SessionApi sessionApi;
    private final SessionSettingsApi sessionSettingsApi;
    private final SessionActionApi sessionActionApi;
    private final UploadApi uploadApi;
    private final ProviderApi providerApi;
    private final ServerApi serverApi;
    private final UsageStatsApi usageStatsApi;
    private final TrashApi trashApi;
    private final WeChatApi weChatApi;
    private final LarkApi larkApi;
    private final BridgeApi bridgeApi;
    private final QuotaApi quotaApi;
    private final AsrApi asrApi;
    private final FileApi fileApi;
    private String sessionId;

    public interface ApiCallback {
        void onSuccess(String response);
        void onError(String error);
    }

    public interface MessageCallback {
        void onSuccess();
        void onError(String error);
    }

    public interface SessionsCallback {
        void onSuccess(List<Session> sessions);
        void onError(String error);
    }

    public interface MessagesCallback {
        void onSuccess(List<ChatMessage> messages);
        void onError(String error);
    }

    public interface CreateSessionCallback {
        void onSuccess(Session session);
        void onError(String error);
    }

    public interface DeleteSessionCallback {
        void onSuccess();
        void onError(String error);
    }

    public interface StopCallback {
        void onSuccess();
        void onError(String error);
    }

    public interface RetryCallback {
        void onSuccess();
        void onError(String error);
    }

    public interface UpdateSessionCallback {
        void onSuccess();
        void onError(String error);
    }

    public interface ClearCallback {
        void onSuccess();
        void onError(String error);
    }

    /**
     * 删除消息的回调接口
     * 用于 DELETE /session/:id/messages/:index API
     */
    public interface DeleteMessageCallback {
        void onSuccess();
        void onError(String error);
    }

    /**
     * 会话内搜索的回调接口
     * 用于 GET /session/:id/search?q= API
     * indices 为匹配消息的 1-based 下标列表（升序）
     */
    public interface SearchCallback {
        void onSuccess(List<Integer> indices);
        void onError(String error);
    }

    /**
     * 文件上传的回调接口
     * 用于 POST /session/:id/upload API
     */
    public interface UploadCallback {
        void onSuccess(String path, String fullPath, long size);
        void onError(String error);
    }

    public interface ProvidersCallback {
        void onSuccess(List<Provider> providers);
        void onError(String error);
    }

    /**
     * 获取单个会话的回调接口
     * 用于 GET /sessions/:id API
     */
    public interface SessionCallback {
        void onSuccess(Session session);
        void onError(String error);
    }

    /**
     * 获取/设置上传目录的回调接口
     * 用于 GET/PUT /session/:id/upload-dir API
     */
    public interface UploadDirCallback {
        void onSuccess(String uploadDir); // uploadDir can be null
        void onError(String error);
    }

    /**
     * 微信登录状态轮询的回调接口
     * 用于 GET /weixin/login/status API
     */
    public interface WeChatLoginCallback {
        void onSuccess(WeChatLoginResult result);
        void onError(String error);
    }

    /**
     * 回收站列表的回调接口
     * 用于 GET /trash API（响应为裸数组，与 GET /sessions 同形状）
     */
    public interface TrashCallback {
        void onSuccess(List<TrashEntry> entries);
        void onError(String error);
    }

    /**
     * 恢复回收站条目的回调接口
     * 用于 POST /trash/{target}/restore API
     *
     * 成功时返回服务端给出的会话 ID（响应体 {"id": "..."}）。
     * 失败时 httpCode 为服务端状态码，语义见 TrashApi：
     * 404 回收站中不存在该条目，409 同名会话已存在（服务端拒绝覆盖），
     * 400 文件存在但内容不可用；网络异常时为 TrashApi.NETWORK_ERROR。
     */
    public interface TrashRestoreCallback {
        void onSuccess(String sessionId);
        void onError(int httpCode, String error);
    }

    /**
     * 永久删除回收站条目的回调接口
     * 用于 DELETE /trash/{target} API
     *
     * 失败时 httpCode 语义同 {@link TrashRestoreCallback}。
     */
    public interface TrashPurgeCallback {
        void onSuccess();
        void onError(int httpCode, String error);
    }

    /**
     * 微信凭证写入的回调接口
     * 用于 POST /weixin/credentials API
     */
    public interface WeChatCredentialsCallback {
        void onSuccess(String message);
        void onError(String error);
    }

    /**
     * 飞书用户授权状态轮询的回调接口
     * 用于 GET /lark/login/status API
     */
    public interface LarkLoginCallback {
        void onSuccess(LarkLoginResult result);
        void onError(String error);
    }

    /**
     * 提交飞书授权码的回调接口
     * 用于 POST /lark/login/code API
     *
     * 成功（202）只代表服务端已接受授权码并在后台换取 token，
     * 最终结果要从下一次 GET /lark/login/status 轮询读取。
     */
    public interface LarkCodeCallback {
        void onSuccess(String message);
        void onError(String error);
    }

    /**
     * 清除飞书用户授权的回调接口
     * 用于 DELETE /lark/credentials API
     */
    public interface LarkCredentialsCallback {
        void onSuccess(String message);
        void onError(String error);
    }

    /**
     * 获取会话已绑定集成列表的回调接口
     * 用于 GET /session/:id/bridge API
     */
    public interface BridgesCallback {
        void onSuccess(List<String> bridges);
        void onError(String error);
    }

    /**
     * 绑定集成到会话的回调接口
     * 用于 PUT /session/:id/bridge/:platform API
     */
    public interface BridgeCallback {
        void onSuccess(String platform);
        void onError(String error);
    }

    /**
     * 获取 skills 列表的回调接口
     * 用于 GET /skills API
     */
    public interface SkillsCallback {
        void onSuccess(List<Skill> skills);
        void onError(String error);
    }

    /**
     * 获取运行时日志的回调接口
     * 用于 GET /logs API
     *
     * 结果是一次增量页 {@link LogsPage}：既带本次返回的行，也带游标
     * （total / next）与 reset 标记，调用方据此决定追加还是全量替换。
     */
    public interface LogsCallback {
        void onSuccess(LogsPage page);
        void onError(String error);
    }

    /**
     * 清空运行时日志的回调接口
     * 用于 DELETE /logs API
     */
    public interface ClearLogsCallback {
        void onSuccess();
        void onError(String error);
    }

    /**
     * 获取用量统计的回调接口
     * 用于 GET /usage-stats API
     */
    public interface UsageStatsCallback {
        void onSuccess(UsageStats stats);
        void onError(String error);
    }

    /**
     * 清空用量统计的回调接口
     * 用于 DELETE /usage-stats API
     */
    public interface ClearUsageStatsCallback {
        void onSuccess();
        void onError(String error);
    }

    /**
     * 获取订阅配额快照的回调接口
     * 用于 GET /quota API
     *
     * 结果为 provider 名 -> 配额快照（保持服务端返回顺序）。
     * 服务端是异步拉取上游的，首次请求常拿到 refreshing=true 且没有 meters，
     * 调用方需要稍后重试一次。
     */
    public interface QuotaCallback {
        void onSuccess(Map<String, ProviderQuota> quotas);
        void onError(String error);
    }

    /**
     * 服务端语音识别的回调接口
     * 用于 POST /asr API
     *
     * 失败时带回 HTTP 状态码，调用方据此分流：
     * 404（旧版服务端没有该端点）静默回退本地识别，503（引擎 / 模型不可用）
     * 把服务端 error 文案原样给用户，AsrApi.NETWORK_ERROR 表示网络异常。
     */
    public interface AsrCallback {
        void onSuccess(AsrResult result);
        void onError(int httpCode, String error);
    }

    /**
     * 服务端 ASR 能力清单的回调接口
     * 用于 GET /asr API
     *
     * 失败时带回 HTTP 状态码：404 表示旧版服务端没有该端点（能力未知 ->
     * 不启用每会话引擎选择器），AsrApi.NETWORK_ERROR 表示网络异常。
     */
    public interface AsrCapabilitiesCallback {
        void onSuccess(AsrCapabilities capabilities);
        void onError(int httpCode, String error);
    }

    /**
     * 读取会话 ASR 引擎的回调接口
     * 用于 GET /session/:id/asr API
     *
     * 成功回调引擎名，空串表示跟随服务端默认 asr.engine。
     */
    public interface AsrEngineCallback {
        void onSuccess(String engine);
        void onError(String error);
    }

    public ApiClient(net.wsdjeg.nova.core.ApiSettings settingsManager) {
        this.config = new ApiConfig(settingsManager);
        this.chatApi = new ChatApi(config);
        this.messageApi = new MessageApi(config);
        this.sessionApi = new SessionApi(config);
        this.sessionSettingsApi = new SessionSettingsApi(config);
        this.sessionActionApi = new SessionActionApi(config);
        this.uploadApi = new UploadApi(config);
        this.providerApi = new ProviderApi(config);
        this.serverApi = new ServerApi(config);
        this.usageStatsApi = new UsageStatsApi(config);
        this.trashApi = new TrashApi(config);
        this.weChatApi = new WeChatApi(config);
        this.larkApi = new LarkApi(config);
        this.bridgeApi = new BridgeApi(config);
        this.quotaApi = new QuotaApi(config);
        this.asrApi = new AsrApi(config);
        this.fileApi = new FileApi(config);
    }

    public ApiClient(String baseUrl, String apiKey) {
        this.config = new ApiConfig(baseUrl, apiKey);
        this.chatApi = new ChatApi(config);
        this.messageApi = new MessageApi(config);
        this.sessionApi = new SessionApi(config);
        this.sessionSettingsApi = new SessionSettingsApi(config);
        this.sessionActionApi = new SessionActionApi(config);
        this.uploadApi = new UploadApi(config);
        this.providerApi = new ProviderApi(config);
        this.serverApi = new ServerApi(config);
        this.usageStatsApi = new UsageStatsApi(config);
        this.trashApi = new TrashApi(config);
        this.weChatApi = new WeChatApi(config);
        this.larkApi = new LarkApi(config);
        this.bridgeApi = new BridgeApi(config);
        this.quotaApi = new QuotaApi(config);
        this.asrApi = new AsrApi(config);
        this.fileApi = new FileApi(config);
    }

    public void setSession(String sessionId) {
        this.sessionId = sessionId;
    }

    /**
     * 读取会话文件（GET /session/:id/file）的模块
     *
     * 图片缩略图用它拿原始字节；调用方需要自己提供后台线程
     * （{@code FileApi#download} 是阻塞调用）。
     */
    public FileApi getFileApi() {
        return fileApi;
    }

    public String getBaseUrl() {
        return config.getBaseUrl();
    }

    public boolean hasValidSettings() {
        return config.hasValidSettings();
    }

    // ===== ChatApi =====

    public void sendMessage(String sessionId, String content, ApiCallback callback) {
        chatApi.sendMessage(sessionId, content, null, callback);
    }

    public void sendMessage(String content, ApiCallback callback) {
        chatApi.sendMessage(content, callback);
    }

    public void sendMessage(String sessionId, String content, MessageCallback callback) {
        chatApi.sendMessage(sessionId, content, null, callback);
    }

    /**
     * 发送带图片引用的消息
     * API 端点: POST / （请求体附带 images: [{ "path": "..." }]）
     *
     * 图片必须先经 POST /session/:id/upload 上传，path 用上传返回的相对路径；
     * content 可以为空（纯图片轮次），但 content 与 images 不能同时为空。
     */
    public void sendMessage(String sessionId, String content, java.util.List<ImageRef> images,
                            MessageCallback callback) {
        chatApi.sendMessage(sessionId, content, images, callback);
    }

    // ===== StreamSubscription (SSE) =====

    /**
     * 创建当前会话的 SSE 订阅连接
     * API 端点: GET /sessions/:id/stream
     *
     * 只创建对象，不建立连接；调用方需显式调用 {@link StreamSubscription#start()}，
     * 页面不可见时调用 {@link StreamSubscription#stop()} 释放连接。
     */
    public StreamSubscription createStreamSubscription(String sessionId,
                                                      StreamSubscription.Listener listener) {
        return new StreamSubscription(config.getBaseUrl(), config.getApiKey(), sessionId, listener);
    }

    // ===== MessageApi =====

    public void getMessages(String sessionId, MessagesCallback callback) {
        messageApi.getMessages(sessionId, callback);
    }

    public void getMessagesWithOptions(String sessionId, int since, int limit, boolean last, MessagesCallback callback) {
        messageApi.getMessagesWithOptions(sessionId, since, limit, last, callback);
    }

    public void getLastMessage(String sessionId, MessagesCallback callback) {
        messageApi.getLastMessage(sessionId, callback);
    }

    public void getNewMessages(String sessionId, int sinceIndex, MessagesCallback callback) {
        messageApi.getNewMessages(sessionId, sinceIndex, callback);
    }

    public void getMessagesPaginated(String sessionId, int limit, MessagesCallback callback) {
        messageApi.getMessagesPaginated(sessionId, limit, callback);
    }

    public void deleteMessage(String sessionId, int messageIndex, DeleteMessageCallback callback) {
        messageApi.deleteMessage(sessionId, messageIndex, callback);
    }

    public void searchMessages(String sessionId, String query, SearchCallback callback) {
        messageApi.searchMessages(sessionId, query, callback);
    }

    // ===== SessionApi =====

    public void getSessions(String accountId, SessionsCallback callback) {
        sessionApi.getSessions(accountId, callback);
    }

    public void getSession(String sessionId, String accountId, SessionCallback callback) {
        sessionApi.getSession(sessionId, accountId, callback);
    }

    public void createSession(String cwd, String provider, String model, String accountId, CreateSessionCallback callback) {
        sessionApi.createSession(cwd, provider, model, accountId, callback);
    }

    public void createSession(String cwd, String provider, String model, CreateSessionCallback callback) {
        sessionApi.createSession(cwd, provider, model, callback);
    }

    public void deleteSession(String sessionId, DeleteSessionCallback callback) {
        sessionApi.deleteSession(sessionId, callback);
    }

    // ===== SessionSettingsApi =====

    public void setSessionCwd(String sessionId, String cwd, UpdateSessionCallback callback) {
        sessionSettingsApi.setSessionCwd(sessionId, cwd, callback);
    }

    public void setSessionTitle(String sessionId, String title, UpdateSessionCallback callback) {
        sessionSettingsApi.setSessionTitle(sessionId, title, callback);
    }

    public void setSessionPinned(String sessionId, boolean pinned, UpdateSessionCallback callback) {
        sessionSettingsApi.setSessionPinned(sessionId, pinned, callback);
    }

    public void updateSession(String sessionId, String provider, String model, UpdateSessionCallback callback) {
        sessionSettingsApi.updateSession(sessionId, provider, model, callback);
    }

    /**
     * 设置会话的思考强度
     * API 端点: PUT /session/:id/reasoning
     *
     * @param effort "low" / "medium" / "high"；null、空字符串或 off/none/default 表示清除（回落 provider 默认）
     */
    public void setSessionReasoningEffort(String sessionId, String effort, UpdateSessionCallback callback) {
        sessionSettingsApi.setSessionReasoningEffort(sessionId, effort, callback);
    }

    /**
     * 读取会话的 ASR 引擎（asr_engine）
     * API 端点: GET /session/:id/asr
     *
     * 成功回调引擎名，空串表示跟随服务端默认 asr.engine。
     * 404 表示会话不存在（或旧版服务端没有该端点）。
     */
    public void getSessionAsrEngine(String sessionId, AsrEngineCallback callback) {
        sessionSettingsApi.getSessionAsrEngine(sessionId, callback);
    }

    /**
     * 设置会话的 ASR 引擎（asr_engine）
     * API 端点: PUT /session/:id/asr
     *
     * @param engine 引擎名（GET /asr 的 engines[].name）；空串或 null 表示清除（跟随服务端默认）
     */
    public void setSessionAsrEngine(String sessionId, String engine, UpdateSessionCallback callback) {
        sessionSettingsApi.setSessionAsrEngine(sessionId, engine, callback);
    }

    // ===== SessionActionApi =====

    public void stopSession(String sessionId, StopCallback callback) {
        sessionActionApi.stopSession(sessionId, callback);
    }

    public void clearSession(String sessionId, ClearCallback callback) {
        sessionActionApi.clearSession(sessionId, callback);
    }

    public void retrySession(String sessionId, RetryCallback callback) {
        sessionActionApi.retrySession(sessionId, callback);
    }

    // ===== UploadApi =====

    public void uploadFile(String sessionId, byte[] fileData, String relativePath,
                           String contentType, UploadCallback callback) {
        uploadApi.uploadFile(sessionId, fileData, relativePath, contentType, callback);
    }

    public void getUploadDir(String sessionId, UploadDirCallback callback) {
        uploadApi.getUploadDir(sessionId, callback);
    }

    public void setUploadDir(String sessionId, String uploadDir, UpdateSessionCallback callback) {
        uploadApi.setUploadDir(sessionId, uploadDir, callback);
    }

    // ===== ProviderApi =====

    public void getProviders(ProvidersCallback callback) {
        providerApi.getProviders(callback);
    }

    public void getSkills(SkillsCallback callback) {
        providerApi.getSkills(callback);
    }

    /**
     * 静态方法：直接指定服务器地址查询 providers
     */
    public static void getProviders(String serverUrl, String apiKey, ProvidersCallback callback) {
        ProviderApi.getProviders(serverUrl, apiKey, callback);
    }

    // ===== QuotaApi =====

    /**
     * 查询订阅配额快照
     * API 端点: GET /quota
     *
     * 只应在会话设置页进入 / 切换 provider 时调用，不要挂在聊天页或
     * 每条回复完成后 —— 配额会随订阅窗口缓慢变化，服务端已有 60s TTL。
     *
     * @param provider 只查该 provider；null 或空串表示查询全部支持的 provider
     * @param force    true 时跳过服务端 TTL 立即重取（用于用户主动切换 provider）
     */
    public void getQuota(String provider, boolean force, QuotaCallback callback) {
        quotaApi.getQuota(provider, force, callback);
    }

    // ===== AsrApi =====

    /**
     * 服务端语音识别
     * API 端点: POST /asr
     *
     * 手机只负责录音（{@link ChatVoiceRecorder}），识别跑在 chat.nvim。
     * 上传的是完整 WAV 字节（16kHz / mono / 16bit PCM）。
     *
     * 失败回调带 HTTP 状态码：
     * - 404：旧版服务端没有该端点 —— 调用方静默回退本地 Vosk / 系统识别
     * - 503：识别引擎 / 模型不可用 —— 把服务端 error 文案弹给用户
     * - {@link AsrApi#NETWORK_ERROR}：网络异常（拿不到状态码）
     *
     * @param wav      含 44 字节 RIFF 头的 WAV 字节
     * @param language 语言提示（"zh" / "en"）；null 或空串用服务端默认
     * @param engine   ASR 引擎名（GET /asr 的 engines[].name）；
     *                 null 或空串 = 不指定，由服务端 asr.engine 决定
     */
    public void transcribe(byte[] wav, String language, String engine, AsrCallback callback) {
        asrApi.transcribe(wav, language, engine, callback);
    }

    /**
     * 服务端语音识别（跟随服务端默认引擎，不带 ?engine=）
     */
    public void transcribe(byte[] wav, String language, AsrCallback callback) {
        asrApi.transcribe(wav, language, null, callback);
    }

    /**
     * 查询服务端 ASR 能力清单
     * API 端点: GET /asr
     *
     * 给「每会话 ASR 引擎」选择器提供候选引擎；404 = 旧版服务端没有该端点，
     * engine_override=false 时同样不要启用选择器（服务端忽略 ?engine=）。
     */
    public void getAsrCapabilities(AsrCapabilitiesCallback callback) {
        asrApi.getCapabilities(callback);
    }

    // ===== TrashApi =====

    /**
     * 列出回收站条目
     * API 端点: GET /trash
     */
    public void listTrash(TrashCallback callback) {
        trashApi.listTrash(callback);
    }

    /**
     * 恢复回收站条目
     * API 端点: POST /trash/{target}/restore
     *
     * @param target 会话 ID 或回收站文件名（优先使用文件名，见 TrashEntry#getTarget()）
     */
    public void restoreTrash(String target, TrashRestoreCallback callback) {
        trashApi.restoreTrash(target, callback);
    }

    /**
     * 永久清除回收站条目
     * API 端点: DELETE /trash/{target}
     *
     * @param target 会话 ID 或回收站文件名
     */
    public void purgeTrash(String target, TrashPurgeCallback callback) {
        trashApi.purgeTrash(target, callback);
    }

    // ===== ServerApi =====

    /**
     * 获取运行时日志（增量游标模式）
     * API 端点: GET /logs
     *
     * @param after 行号游标：只返回第 N 行之后的行；< 0 表示不带该参数（全量）
     */
    public void getLogs(String level, String name, int tail, int after, LogsCallback callback) {
        serverApi.getLogs(level, name, tail, after, callback);
    }

    /**
     * 获取运行时日志（按行号区间 + 反向游标）
     * API 端点: GET /logs
     *
     * 向上翻页用 before（反向游标）+ tail（页大小），下一轮把响应里的 prev
     * 当 before 传回来；prev == 0 表示已经到顶。
     *
     * @param after  正向游标：只返回第 N 行之后的行；< 0 表示不带该参数
     * @param before 反向游标：只保留第 N 行之前的行；<= 0 表示不带该参数
     */
    public void getLogs(String level, String name, int tail, int after, int before,
                        LogsCallback callback) {
        serverApi.getLogs(level, name, tail, after, before, callback);
    }

    /** 获取运行时日志（全量，不带游标） */
    public void getLogs(String level, String name, int tail, LogsCallback callback) {
        serverApi.getLogs(level, name, tail, callback);
    }

    public void clearLogs(ClearLogsCallback callback) {
        serverApi.clearLogs(callback);
    }

    /**
     * 静态方法：测试服务器连接
     */
    public static void testConnection(String serverUrl, String apiKey, ApiCallback callback) {
        ServerApi.testConnection(serverUrl, apiKey, callback);
    }

    public void testConnection(ApiCallback callback) {
        serverApi.testConnection(callback);
    }

    public void getSessionPreview(String sessionId, ApiCallback callback) {
        serverApi.getSessionPreview(sessionId, callback);
    }

    // ===== UsageStatsApi =====

    /**
     * 获取用量统计
     * @param hours 最近 N 小时窗口（<= 0 表示忽略，优先级高于 days）
     * @param days  最近 N 天窗口（<= 0 表示忽略）
     */
    public void getUsageStats(int hours, int days, UsageStatsCallback callback) {
        usageStatsApi.getUsageStats(hours, days, callback);
    }

    /**
     * 清空全部用量统计（total/hourly/daily 三层）
     */
    public void clearUsageStats(ClearUsageStatsCallback callback) {
        usageStatsApi.clearUsageStats(callback);
    }

    // ===== WeChatApi =====

    public void getWeChatLoginStatus(WeChatLoginCallback callback) {
        weChatApi.getWeChatLoginStatus(callback);
    }

    public void writeWeChatCredentials(String id, String key, String baseUrl,
                                        String userId, WeChatCredentialsCallback callback) {
        weChatApi.writeWeChatCredentials(id, key, baseUrl, userId, callback);
    }

    public void deleteWeChatCredentials(WeChatCredentialsCallback callback) {
        weChatApi.deleteWeChatCredentials(callback);
    }

    // ===== LarkApi =====

    /**
     * 轮询飞书用户授权状态
     * API 端点: GET /lark/login/status
     *
     * 首次调用会启动授权流程并返回 authorize_url（而不是二维码）；
     * 已有用户授权时直接返回 connected。
     */
    public void getLarkLoginStatus(LarkLoginCallback callback) {
        larkApi.getLarkLoginStatus(callback);
    }

    /**
     * 提交飞书授权码
     * API 端点: POST /lark/login/code
     *
     * @param code        裸 code，或整条重定向 URL（服务端会自动抽取 code= 参数）
     * @param redirectUri 覆盖服务端的 redirect_uri；不需要时传 null
     */
    public void submitLarkCode(String code, String redirectUri, LarkCodeCallback callback) {
        larkApi.submitLarkCode(code, redirectUri, callback);
    }

    /**
     * 清除飞书用户授权
     * API 端点: DELETE /lark/credentials
     *
     * 只清除用户授权；bot 自身的 tenant_access_token 由 config 里的
     * app_id / app_secret 生成，不受影响。
     */
    public void deleteLarkCredentials(LarkCredentialsCallback callback) {
        larkApi.deleteLarkCredentials(callback);
    }

    // ===== BridgeApi =====

    public void getBridges(String sessionId, BridgesCallback callback) {
        bridgeApi.getBridges(sessionId, callback);
    }

    public void bridgeIntegration(String sessionId, String platform, BridgeCallback callback) {
        bridgeApi.bridgeIntegration(sessionId, platform, callback);
    }

    public void unbridgeIntegration(String sessionId, String platform, UpdateSessionCallback callback) {
        bridgeApi.unbridgeIntegration(sessionId, platform, callback);
    }

    public void unbridgeAll(String sessionId, UpdateSessionCallback callback) {
        bridgeApi.unbridgeAll(sessionId, callback);
    }
}

