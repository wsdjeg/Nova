package net.wsdjeg.nova.api;

import net.wsdjeg.nova.core.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * 会话文件读取 API（图片缩略图的数据来源）
 * 端点: GET /session/:id/file?path=relative/path
 *
 * 服务端只保存路径引用（{path, media_type}），没有内联字节，
 * 所以消息气泡要显示缩略图必须走这个端口拿原始字节：
 * - 200 原始字节 + Content-Type + Content-Length + ETag / Last-Modified
 * - 400 缺 path
 * - 403 目录穿越 / 绝对路径 / allowed_path 之外 / .git 内
 * - 404 会话不存在或文件已被删
 * - 413 超过 image.max_bytes
 *
 * 支持 ETag 条件请求（If-None-Match -> 304）：文件没变时不重复下载，
 * 这正是"刷新消息列表不重复拉同一张图"的关键，所以 ETag 由调用方保存。
 *
 * 该方法是**阻塞**调用（自己带线程的调用方，如 ImageLoader 的线程池，
 * 不需要再切一次线程），返回 {@link FileResult} 而不是抛异常，
 * 让调用方用 httpCode 区分"端点不存在（404）"与"网络失败"。
 */
public class FileApi {
    private static final String TAG = "FileApi";

    private final ApiConfig config;

    public FileApi(ApiConfig config) {
        this.config = config;
    }

    /**
     * 一次文件读取的结果
     *
     * data 为 null 时看 notModified / httpCode：
     * - notModified=true  → 服务端 304，用调用方手里的旧位图
     * - httpCode=0        → 网络异常（TAG 里已有日志）
     * - 其他              → 400 / 403 / 404 / 413 等，按"图片不可用"处理
     */
    public static class FileResult {
        public final int httpCode;
        public final boolean notModified;
        public final byte[] data;
        public final String etag;

        FileResult(int httpCode, boolean notModified, byte[] data, String etag) {
            this.httpCode = httpCode;
            this.notModified = notModified;
            this.data = data;
            this.etag = etag;
        }

        public static FileResult error(int httpCode) {
            return new FileResult(httpCode, false, null, null);
        }
    }

    /**
     * 读取会话工作目录下的一个文件（阻塞）
     *
     * @param sessionId   会话 ID
     * @param path        相对路径（如 images/a.png），与 POST / 的 images[].path 同值
     * @param etagIfAny   上次响应留下的 ETag；为 null 时不做条件请求
     */
    public FileResult download(String sessionId, String path, String etagIfAny) {
        String baseUrl = config.getBaseUrl();
        String apiKey = config.getApiKey();
        if (baseUrl.isEmpty() || apiKey.isEmpty()) {
            return FileResult.error(0);
        }
        if (sessionId == null || sessionId.isEmpty()) {
            return FileResult.error(0);
        }
        if (path == null || path.isEmpty()) {
            return FileResult.error(400);
        }

        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            String encodedPath = URLEncoder.encode(path, "UTF-8");
            URL url = new URL(baseUrl + "/session/" + sessionId + "/file?path=" + encodedPath);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("X-API-Key", apiKey);
            conn.setRequestProperty("Connection", "close");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setUseCaches(false);
            if (etagIfAny != null && !etagIfAny.isEmpty()) {
                conn.setRequestProperty("If-None-Match", etagIfAny);
            }

            int code = conn.getResponseCode();
            String etag = conn.getHeaderField("ETag");

            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                return new FileResult(304, true, null, etag);
            }
            if (code != HttpURLConnection.HTTP_OK) {
                return FileResult.error(code);
            }

            in = conn.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) {
                baos.write(buffer, 0, n);
            }
            return new FileResult(200, false, baos.toByteArray(), etag);
        } catch (Exception e) {
            Log.e(TAG, "download failed: " + path, e);
            return FileResult.error(0);
        } finally {
            if (in != null) {
                try { in.close(); } catch (Exception ignored) {}
            }
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}

