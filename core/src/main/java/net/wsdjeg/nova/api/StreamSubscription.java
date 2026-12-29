package net.wsdjeg.nova.api;

import net.wsdjeg.nova.core.Platforms;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import net.wsdjeg.nova.core.Log;
import net.wsdjeg.nova.StreamEvent;
import org.json.JSONObject;

/**
 * 单个 SSE 订阅连接（GET /sessions/{id}/stream）
 *
 * 行为约定（见 chat.nvim HTTP API 文档）：
 * - 响应类型 text/event-stream，HTTP/1.1 chunked，连接长时间保持
 * - 首个帧为 `retry: 3000`（重连间隔毫秒）
 * - 之后为 event/data 帧；`: keep-alive` 注释用于探活
 * - 断线后自动重连，重连时服务端会重新推送 snapshot（可补齐订阅前已产出的文本）
 *
 * 线程模型：
 * - 连接与读取在独立 daemon 线程，回调统一 post 到主线程
 * - {@link #stop()} 可从任意线程调用：先置停止标记，再断开当前连接打断阻塞读
 *
 * 终止条件：
 * - 401 / 403 / 404 / 503 属于"重试无意义"的错误（密钥错误、会话不存在、
 *   服务端关闭 SSE 或订阅数已满），直接结束循环，由调用方回退到轮询
 * - 其他错误按退避间隔重试（默认 3s，上限 30s）
 *
 * 日志：
 * - 统一写入 core 的 Log（tag = "SSE"），Android 端经 NovaLog 透传 logcat；
 *   因此可在 App 内日志查看器按关键字 "SSE" 过滤，验证流式链路是否生效
 */
public class StreamSubscription {
    private static final String TAG = "SSE";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int DEFAULT_RETRY_MS = 3000;
    private static final int MAX_RETRY_MS = 30000;
    /** 每收到这么多帧记录一次进度（避免 delta 高频帧刷满日志缓冲） */
    private static final int EVENT_LOG_INTERVAL = 50;

    /** 网络异常（无 HTTP 状态码） */
    public static final int HTTP_NETWORK_ERROR = -1;
    /** 本地配置缺失（无 baseUrl / apiKey） */
    public static final int HTTP_NOT_CONFIGURED = 400;

    /**
     * SSE 监听器，所有回调均在主线程触发
     */
    public interface Listener {
        /** 连接建立（每次重连成功都会回调） */
        void onOpen();

        /** 收到一条已解析的事件 */
        void onEvent(StreamEvent event);

        /** 连接失败 / 断开；httpCode 为 HTTP 状态码或本类常量 */
        void onError(int httpCode, String error);
    }

    private final String baseUrl;
    private final String apiKey;
    private final String sessionId;
    private final Listener listener;
    private final Object connectionLock = new Object();

    private volatile boolean stopped;
    private volatile HttpURLConnection connection;
    private Thread worker;
    private int retryMs = DEFAULT_RETRY_MS;
    /** 本次订阅累计派发的事件数（仅 worker 线程访问） */
    private int dispatchedCount;

    public StreamSubscription(String baseUrl, String apiKey, String sessionId, Listener listener) {
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.sessionId = sessionId;
        this.listener = listener;
    }

    /**
     * 启动订阅（幂等：重复调用不会创建第二个线程）
     */
    public void start() {
        if (worker != null) {
            return;
        }
        Log.i(TAG, "subscribe start, session=" + sessionId);
        worker = new Thread(this::runLoop, "nova-sse-stream");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * 关闭订阅：停止重连并断开当前连接（阻塞中的 readLine 会立即抛异常返回）
     *
     * 断开动作必须放到后台线程：调用点通常是 UI 线程（切会话 / 关页面），
     * 而 disconnect() 在另一个线程正阻塞于 readLine 时会等它返回 ——
     * 直接把 UI 卡住。这里只置停止标记 + interrupt，剩下交给后台线程收尾。
     * 读循环在 stopped 置位后自己退出（finally 里的 disconnect 也会关掉连接）。
     */
    public void stop() {
        if (stopped) {
            return;
        }
        stopped = true;
        Log.d(TAG, "stop subscription, session=" + sessionId
                + ", events=" + dispatchedCount);
        HttpURLConnection conn;
        synchronized (connectionLock) {
            conn = connection;
            connection = null;
        }
        if (worker != null) {
            // interrupt 只能唤醒 sleep（重连退避），阻塞中的 socket 读要靠 disconnect
            worker.interrupt();
        }
        if (conn != null) {
            final HttpURLConnection toClose = conn;
            Thread t = new Thread(() -> {
                try {
                    toClose.disconnect();
                } catch (Exception ignored) {
                }
            }, "nova-sse-stop");
            t.setDaemon(true);
            t.start();
        }
    }

    public boolean isStopped() {
        return stopped;
    }

    private void runLoop() {
        while (!stopped) {
            int code;
            try {
                code = connectAndRead();
            } catch (Exception e) {
                if (stopped) {
                    Log.d(TAG, "stream interrupted by stop()");
                    return;
                }
                Log.w(TAG, "stream interrupted: " + e.getMessage());
                postError(HTTP_NETWORK_ERROR, "Network error: " + e.getMessage());
                code = HTTP_NETWORK_ERROR;
            }

            if (stopped) {
                return;
            }
            if (code == 400 || code == 401 || code == 403 || code == 404 || code == 503) {
                Log.w(TAG, "stream permanently stopped, http=" + code
                        + " (fallback to polling)");
                return;
            }

            Log.d(TAG, "reconnect in " + retryMs + "ms, last http=" + code);
            try {
                Thread.sleep(retryMs);
            } catch (InterruptedException e) {
                return;
            }

            if (code == 200) {
                // 服务端正常关闭连接：按默认间隔立即重连（重连会收到新的 snapshot）
                retryMs = DEFAULT_RETRY_MS;
            } else {
                retryMs = Math.min(MAX_RETRY_MS, Math.max(DEFAULT_RETRY_MS, retryMs * 2));
            }
        }
    }

    /**
     * 建立一次连接并读取到连接结束
     *
     * @return HTTP 状态码；200 表示流正常建立（读取结束不代表错误）
     */
    private int connectAndRead() throws IOException {
        if (baseUrl == null || baseUrl.isEmpty() || apiKey == null || apiKey.isEmpty()) {
            Log.w(TAG, "missing api config (baseUrl or apiKey empty)");
            postError(HTTP_NOT_CONFIGURED, "Please configure API settings");
            return HTTP_NOT_CONFIGURED;
        }

        String base = baseUrl.endsWith("/")
            ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        String url = base + "/sessions/" + sessionId + "/stream";

        Log.i(TAG, "connecting " + url);
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("GET");
        conn.setRequestProperty("X-API-Key", apiKey);
        conn.setRequestProperty("Accept", "text/event-stream");
        // SSE 必须是纯文本分块；显式禁用压缩，避免中间层把帧合并成一次性响应
        conn.setRequestProperty("Accept-Encoding", "identity");
        conn.setRequestProperty("Cache-Control", "no-cache");
        conn.setRequestProperty("Connection", "keep-alive");
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        // 长连接：不设读超时，断线由 keep-alive 帧或调用方 stop() 检测
        conn.setReadTimeout(0);
        conn.setUseCaches(false);

        synchronized (connectionLock) {
            if (stopped) {
                conn.disconnect();
                return 401;
            }
            connection = conn;
        }

        try {
            long startedAt = System.currentTimeMillis();
            int code = conn.getResponseCode();
            long costMs = System.currentTimeMillis() - startedAt;
            if (code != 200) {
                String detail = describeHttpError(code);
                Log.w(TAG, "connect failed: HTTP " + code + " (" + costMs + "ms) " + detail);
                postError(code, detail);
                return code;
            }

            Log.i(TAG, "stream opened: HTTP 200 (" + costMs + "ms, type="
                    + conn.getContentType() + ", events=" + dispatchedCount + ")");
            postOpen();
            readEventStream(conn);
            Log.d(TAG, "stream closed by server, session=" + sessionId);
            return 200;
        } finally {
            synchronized (connectionLock) {
                if (connection == conn) {
                    connection = null;
                }
            }
            try {
                conn.disconnect();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 解析 SSE 帧并派发
     * 帧格式：可选 `event: name` + 若干 `data: line`，空行结束一帧
     */
    private void readEventStream(HttpURLConnection conn) throws IOException {
        InputStream in = conn.getInputStream();
        BufferedReader reader = new BufferedReader(
            new InputStreamReader(in, StandardCharsets.UTF_8));

        String eventName = null;
        StringBuilder dataBuffer = new StringBuilder();
        int frames = 0;
        String line;

        while (!stopped && (line = reader.readLine()) != null) {
            // 兼容 CRLF：BufferedReader 只按 \n 切分，残留的 \r 需要去掉
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }

            if (line.isEmpty()) {
                if (dataBuffer.length() > 0) {
                    dispatch(eventName, dataBuffer.toString());
                    frames++;
                }
                eventName = null;
                dataBuffer.setLength(0);
                continue;
            }

            // 以冒号开头的行是注释（`: keep-alive`），忽略
            if (line.startsWith(":")) {
                continue;
            }

            int colon = line.indexOf(':');
            String field;
            String value;
            if (colon < 0) {
                field = line;
                value = "";
            } else {
                field = line.substring(0, colon);
                value = line.substring(colon + 1);
                if (value.startsWith(" ")) {
                    value = value.substring(1);
                }
            }

            if ("event".equals(field)) {
                eventName = value;
            } else if ("data".equals(field)) {
                if (dataBuffer.length() > 0) {
                    dataBuffer.append('\n');
                }
                dataBuffer.append(value);
            } else if ("retry".equals(field)) {
                try {
                    retryMs = Math.max(1000, Integer.parseInt(value.trim()));
                } catch (NumberFormatException ignored) {
                }
            }
        }

        // 连接结束但缓冲区里还有未以空行收尾的帧
        if (dataBuffer.length() > 0) {
            dispatch(eventName, dataBuffer.toString());
            frames++;
        }
        Log.d(TAG, "read loop ended, frames=" + frames);
    }

    private void dispatch(String eventName, String data) {
        String type = (eventName == null || eventName.isEmpty()) ? "message" : eventName;
        if (!StreamEvent.isKnownType(type)) {
            Log.d(TAG, "ignore unknown event: " + type);
            return;
        }
        try {
            JSONObject json = new JSONObject(data);
            final StreamEvent event = StreamEvent.fromJson(type, json);
            if (event == null) {
                Log.d(TAG, "event dropped (fromJson returned null): " + type);
                return;
            }
            dispatchedCount++;
            if (dispatchedCount == 1) {
                Log.i(TAG, "first event received: " + type);
            } else if (dispatchedCount % EVENT_LOG_INTERVAL == 0) {
                Log.v(TAG, "events dispatched: " + dispatchedCount + ", last=" + type);
            }
            Platforms.get().post(() -> {
                if (!stopped && listener != null) {
                    listener.onEvent(event);
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "failed to parse SSE data (" + type + "): " + e.getMessage());
        }
    }

    private void postOpen() {
        Platforms.get().post(() -> {
            if (!stopped && listener != null) {
                listener.onOpen();
            }
        });
    }

    private void postError(int httpCode, String error) {
        Platforms.get().post(() -> {
            if (!stopped && listener != null) {
                listener.onError(httpCode, error);
            }
        });
    }

    private static String describeHttpError(int code) {
        switch (code) {
            case 400:
                return "Bad Request";
            case 401:
                return "Unauthorized: Invalid API Key";
            case 403:
                return "Forbidden";
            case 404:
                return "Not Found: session not found";
            case 503:
                return "Service Unavailable: streaming disabled or subscriber limit reached";
            default:
                return "Error: HTTP " + code;
        }
    }
}

