package net.wsdjeg.nova.api;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import net.wsdjeg.nova.ApiClient.AsrCallback;
import net.wsdjeg.nova.AsrResult;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * 服务端语音识别 API（识别跑在 chat.nvim，手机只负责录音）
 * 端点: POST /asr
 *
 * 请求:
 *   X-API-Key: <api key>
 *   Content-Type: audio/wav
 *   请求体: 原始 WAV 字节（16kHz / mono / 16bit PCM，binary-safe，不是 base64）
 *   可选查询参数 ?language=zh|en（缺省用服务端默认）
 *
 * 响应:
 *   200 { "text": "识别文本", "language": "zh", "duration_ms": 1234 }
 *   400 音频为空 / 不可解析
 *   401 API key 无效
 *   413 超过服务端语音大小上限
 *   415 不支持的音频 Content-Type
 *   503 识别引擎 / 模型不可用
 *
 * 404 的意思是「服务端还没有这个端点」（旧版 chat.nvim）：调用方据此静默回退
 * 本地 Vosk / 系统识别，而不是当成失败弹错，所以状态码必须原样交给调用方，
 * 不能像其它 Api 那样把非 200 一律折叠成文本 error。
 */
public class AsrApi {
    private static final String TAG = "AsrApi";

    /** 网络异常（拿不到 HTTP 状态码）时回调里使用的伪状态码 */
    public static final int NETWORK_ERROR = -1;

    /** 服务端没有实现该端点（旧版 chat.nvim）：调用方应回退本地识别 */
    public static final int HTTP_NOT_IMPLEMENTED = 404;

    /** 服务端识别引擎 / 模型不可用 */
    public static final int HTTP_ENGINE_UNAVAILABLE = 503;

    /** WAV 头部长度：比这还小的 body 说明没有任何 PCM 样本 */
    public static final int WAV_HEADER_SIZE = 44;

    private final ApiConfig config;

    public AsrApi(ApiConfig config) {
        this.config = config;
    }

    /**
     * 上传一段 WAV 录音并取回识别文本
     *
     * @param wav      完整 WAV 文件字节（含 44 字节 RIFF 头）
     * @param language 识别语言提示（如 "zh" / "en"）；null 或空串用服务端默认
     * @param callback 成功回调识别结果；失败回调 HTTP 状态码（网络异常为 NETWORK_ERROR）
     */
    public void transcribe(byte[] wav, String language, AsrCallback callback) {
        String baseUrl = config.getBaseUrl();
        String apiKey = config.getApiKey();

        if (baseUrl.isEmpty() || apiKey.isEmpty()) {
            callback.onError(NETWORK_ERROR, "Please configure API settings");
            return;
        }
        if (wav == null || wav.length <= WAV_HEADER_SIZE) {
            callback.onError(400, "Audio is empty");
            return;
        }

        new Thread(() -> {
            HttpURLConnection conn = null;
            BufferedReader br = null;
            try {
                StringBuilder urlBuilder = new StringBuilder(baseUrl).append("/asr");
                if (language != null && !language.isEmpty()) {
                    urlBuilder.append("?language=")
                            .append(URLEncoder.encode(language, "UTF-8"));
                }

                URL url = new URL(urlBuilder.toString());
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("X-API-Key", apiKey);
                conn.setRequestProperty("Content-Type", "audio/wav");
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("Connection", "close");
                conn.setDoOutput(true);
                conn.setConnectTimeout(15000);
                // 识别是同步的（服务端跑完引擎才回），长句 + 大模型要几十秒
                conn.setReadTimeout(120000);
                conn.setUseCaches(false);

                try (OutputStream os = conn.getOutputStream()) {
                    os.write(wav, 0, wav.length);
                }

                int responseCode = conn.getResponseCode();

                if (responseCode == 200) {
                    br = new BufferedReader(new InputStreamReader(
                            conn.getInputStream(), StandardCharsets.UTF_8));
                    StringBuilder response = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) {
                        response.append(line);
                    }

                    JSONObject json = new JSONObject(response.toString());
                    AsrResult result = new AsrResult(
                            json.optString("text", ""),
                            json.optString("language", ""),
                            json.optLong("duration_ms", 0));
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onSuccess(result));
                } else {
                    final int code = responseCode;
                    final String message = readErrorMessage(conn);
                    new Handler(Looper.getMainLooper()).post(() ->
                        callback.onError(code,
                                message != null && !message.isEmpty()
                                        ? message : ("Error: " + code)));
                }
            } catch (Exception e) {
                Log.e(TAG, "transcribe failed", e);
                new Handler(Looper.getMainLooper()).post(() ->
                    callback.onError(NETWORK_ERROR, "Network error: " + e.getMessage()));
            } finally {
                if (br != null) {
                    try { br.close(); } catch (Exception ignored) {}
                }
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }).start();
    }

    /**
     * 读取错误响应体中的 error 字段（服务端错误格式: {"error": "..."}），
     * 解析失败时返回响应体原文，无响应体时返回 null。
     */
    private static String readErrorMessage(HttpURLConnection conn) {
        BufferedReader br = null;
        try {
            InputStream es = conn.getErrorStream();
            if (es == null) {
                return null;
            }
            br = new BufferedReader(new InputStreamReader(es, StandardCharsets.UTF_8));
            StringBuilder response = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                response.append(line);
            }
            String body = response.toString().trim();
            if (body.isEmpty()) {
                return null;
            }
            try {
                JSONObject json = new JSONObject(body);
                String error = json.optString("error", "");
                if (!error.isEmpty()) {
                    return error;
                }
            } catch (Exception ignored) {
            }
            return body;
        } catch (Exception e) {
            return null;
        } finally {
            if (br != null) {
                try { br.close(); } catch (Exception ignored) {}
            }
        }
    }
}

