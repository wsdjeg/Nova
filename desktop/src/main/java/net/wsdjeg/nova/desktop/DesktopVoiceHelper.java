package net.wsdjeg.nova.desktop;

import static net.wsdjeg.nova.desktop.DesktopStrings.t;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import javafx.application.Platform;

import net.wsdjeg.nova.ApiClient;
import net.wsdjeg.nova.AsrResult;
import net.wsdjeg.nova.Session;
import net.wsdjeg.nova.VoiceTextNormalizer;
import net.wsdjeg.nova.WavEncoder;
import net.wsdjeg.nova.api.AsrApi;
import net.wsdjeg.nova.core.Log;
import net.wsdjeg.nova.core.SettingsStore;

/**
 * 桌面端语音输入（对应 Android 的 ChatVoiceHelper）
 *
 * 识别跑在服务端（POST /asr），桌面端只负责录音 —— 与手机端同一条链路，
 * 音频容器是 core 的 {@link WavEncoder} 封出来的 WAV。
 *
 * 识别方式（{@link SettingsStore#getVoiceInputMode()}，客户端偏好，与账号无关）：
 * - VOICE_LOCAL：不录音、不上传（桌面端没有离线模型，直接提示）
 * - VOICE_SERVER：只用服务端；404 时提示改设置而**不**静默降级
 * - VOICE_AUTO（默认）：服务端优先；404 记住该 baseUrl 并静默提示用户
 *
 * 状态码语义：
 * - 404 不是错误：旧版服务端没有 /asr -> 记 memo（进程内），本次与后续都跳过
 * - 503 引擎 / 模型不可用 -> 服务端 error 文案原样提示，绝不静默降级
 * - 400 unknown engine -> 会话引擎失效，保持 listening 状态用默认引擎重试一次
 *
 * 录音**和**等待回复都算 {@link #isListening()}：这样按钮状态在整个
 * 「说话 + 等待识别」窗口里保持一致，重复点击是 no-op（一次录音不会上传两遍）。
 *
 * 界面文案走 {@link DesktopStrings}（中文原文当 key）；服务端返回的 error 文案
 * 与引擎名是数据，原样透传不翻译。
 */
final class DesktopVoiceHelper {

    private static final String TAG = "DesktopVoiceHelper";

    /** 会话 ASR 引擎失效（400 unknown engine）时只用默认引擎重试一次 */
    private static final int HTTP_UNKNOWN_ENGINE = AsrApi.HTTP_UNKNOWN_ENGINE;
    private static final int HTTP_NOT_IMPLEMENTED = AsrApi.HTTP_NOT_IMPLEMENTED;

    /**
     * 已确认没有 /asr 的服务端（进程内）
     *
     * 404 说明这是旧版服务端：每次都重新上传音频只会白等一轮往返，
     * 记住 baseUrl 后直接跳过。VOICE_SERVER 模式会刻意忽略这份 memo。
     */
    private static final Set<String> UNSUPPORTED_ASR_SERVERS =
            Collections.synchronizedSet(new HashSet<String>());

    interface Callback {
        /** 识别出的文本（已归一化，可直接写进输入框） */
        void onTextRecognized(String text);

        /** 给用户的一句话反馈（错误 / 回退提示等） */
        void onStatus(String message);

        /** 录音 / 识别状态变化（用于按钮文案与禁用状态） */
        void onListeningChanged(boolean listening);
    }

    private final Callback callback;
    private final SettingsStore settings;

    private ApiClient apiClient;
    private String sessionId;
    /** 会话当前设置的 ASR 引擎（每次上传现读，null 表示跟随服务端默认） */
    private Session session;

    private DesktopVoiceRecorder recorder;
    private volatile boolean listening;
    private volatile boolean uploading;
    /** 取消 / 新一轮时自增，回调里比对，过期结果直接丢弃 */
    private int seq;

    DesktopVoiceHelper(Callback callback, SettingsStore settings) {
        this.callback = callback;
        this.settings = settings;
    }

    void setApiClient(ApiClient apiClient) {
        this.apiClient = apiClient;
    }

    void setSession(Session session) {
        this.session = session;
        this.sessionId = session != null ? session.getSessionId() : null;
    }

    /** 是否正在听 / 等待识别结果（两者都算，避免重复点击上传两遍） */
    boolean isListening() {
        return listening || uploading;
    }

    /**
     * 语音输入入口
     *
     * 每次现读 {@link SettingsStore#getVoiceInputMode()}：设置页改了模式后
     * 不需要重建聊天页就能生效。
     */
    void startVoiceInput() {
        // 录音中再点一次 = 结束并上传（对应 Android 的 stopListening）；
        // 等待识别结果期间再点则忽略 —— 同一段录音绝不重复上传
        if (listening) {
            finishRecording();
            return;
        }
        if (uploading) {
            return;
        }
        if (apiClient == null || sessionId == null || sessionId.isEmpty()) {
            callback.onStatus(t("请先选择一个会话"));
            return;
        }
        int mode = settings != null
                ? settings.getVoiceInputMode() : SettingsStore.VOICE_AUTO;

        if (mode == SettingsStore.VOICE_LOCAL) {
            // 仅本地：桌面端没有离线模型，也绝不能碰麦克风或上传
            callback.onStatus(t("桌面端暂不支持离线识别，请在设置里改用服务端识别"));
            return;
        }

        if (mode == SettingsStore.VOICE_SERVER) {
            // 仅服务端：忽略 404 memo（用户明确要求走服务端），该端点缺失时提示
            if (canUseRemoteAsr(true)) {
                startRecording();
            } else {
                callback.onStatus(t("当前账号未配置服务器地址或 API Key"));
            }
            return;
        }

        // 自动：服务端优先，已确认没有 /asr 的服务端直接跳过
        if (canUseRemoteAsr(false)) {
            startRecording();
        } else {
            callback.onStatus(t("该服务端没有语音识别接口（旧版服务端），无法识别"));
        }
    }

    /**
     * 当前账号的服务端是否可能支持 /asr
     *
     * @param strictServerOnly true = 仅服务端模式：忽略 404 memo
     */
    private boolean canUseRemoteAsr(boolean strictServerOnly) {
        if (apiClient == null || !apiClient.hasValidSettings()) {
            return false;
        }
        String baseUrl = apiClient.getBaseUrl();
        if (baseUrl == null || baseUrl.isEmpty()) {
            return false;
        }
        return strictServerOnly || !UNSUPPORTED_ASR_SERVERS.contains(baseUrl);
    }

    // ==================== 录音 ====================

    private void startRecording() {
        if (listening || uploading) {
            return;
        }
        final int mySeq = ++seq;
        recorder = new DesktopVoiceRecorder();
        boolean started = recorder.start(new DesktopVoiceRecorder.Listener() {
            @Override
            public void onRecordingCapReached() {
                Platform.runLater(() -> {
                    if (mySeq == seq) {
                        finishRecording();
                    }
                });
            }

            @Override
            public void onRecordingError(String error) {
                Platform.runLater(() -> {
                    if (mySeq != seq) {
                        return;
                    }
                    Log.e(TAG, "recording failed: " + error);
                    recorder = null;
                    setListening(false);
                    callback.onStatus(t("录音失败：{0}", error));
                });
            }
        });

        if (!started) {
            recorder = null;
            callback.onStatus(t("无法启动录音：未找到可用的麦克风"));
            return;
        }
        setListening(true);
        callback.onStatus(t("正在录音…再点一次结束"));
    }

    /**
     * 结束录音 -> WAV -> POST /asr
     *
     * 空录音（只有 44 字节 WAV 头）不上传，直接提示并复位。
     */
    private void finishRecording() {
        if (!listening || recorder == null) {
            return;
        }
        listening = false;

        byte[] wav = recorder.stop();
        recorder = null;

        if (wav == null || wav.length <= WavEncoder.WAV_HEADER_SIZE) {
            // 空录音永远不上传
            callback.onListeningChanged(isListening());
            callback.onStatus(t("没有听到声音，请再说一次"));
            return;
        }

        // uploading 先置位再通知状态：等待识别结果同样算「正在听」，
        // 按钮不能在识别途中回到空闲态（否则再点一次就会重复录音 / 上传）
        uploading = true;
        callback.onListeningChanged(isListening());
        callback.onStatus(t("正在识别…"));
        sendAsr(wav, resolveSessionAsrEngine(), seq, true);
    }

    /** 会话设置的 ASR 引擎；null 表示不带 ?engine=（由服务端 asr.engine 决定） */
    private String resolveSessionAsrEngine() {
        if (session == null) {
            return null;
        }
        String engine = session.getAsrEngine();
        return (engine == null || engine.isEmpty()) ? null : engine;
    }

    /**
     * 上传录音并等待识别结果
     *
     * @param wav           完整 WAV 字节
     * @param engine        本次使用的引擎名；null = 跟随服务端默认
     * @param mySeq         当前请求序号（取消 / 新一轮后过期）
     * @param allowFallback true 时允许「会话引擎已失效 -> 用默认引擎重试一次」
     */
    private void sendAsr(final byte[] wav, final String engine,
                         final int mySeq, final boolean allowFallback) {
        apiClient.transcribe(wav, null, engine, new ApiClient.AsrCallback() {
            @Override
            public void onSuccess(AsrResult result) {
                Platform.runLater(() -> {
                    if (mySeq != seq) {
                        return;
                    }
                    uploading = false;
                    String text = VoiceTextNormalizer.normalizeFinal(
                            result != null ? result.getText() : "");
                    if (text.isEmpty()) {
                        callback.onStatus(t("没有识别到内容，请再说一次"));
                        return;
                    }
                    callback.onTextRecognized(text);
                    callback.onStatus(t("识别完成"));
                });
            }

            @Override
            public void onError(int httpCode, String error) {
                Platform.runLater(() -> {
                    if (mySeq != seq) {
                        return;
                    }

                    // 会话固定的引擎服务端已不认识：保持 listening，
                    // 用服务端默认引擎把同一段录音重试一次
                    if (allowFallback && engine != null && httpCode == HTTP_UNKNOWN_ENGINE) {
                        Log.w(TAG, "session ASR engine rejected: " + engine);
                        callback.onStatus(t("引擎 {0} 不可用，改用服务端默认引擎重试", engine));
                        sendAsr(wav, null, mySeq, false);
                        return;
                    }

                    uploading = false;

                    if (httpCode == HTTP_NOT_IMPLEMENTED) {
                        // 404 = 旧版服务端没有 POST /asr：不是错误，记下它
                        String baseUrl = apiClient != null ? apiClient.getBaseUrl() : null;
                        if (baseUrl != null && !baseUrl.isEmpty()) {
                            UNSUPPORTED_ASR_SERVERS.add(baseUrl);
                        }
                        int mode = settings != null
                                ? settings.getVoiceInputMode() : SettingsStore.VOICE_AUTO;
                        if (mode == SettingsStore.VOICE_SERVER) {
                            callback.onStatus(t("该服务端没有语音识别接口，请在设置里改用其它方式"));
                        } else {
                            callback.onStatus(t("该服务端没有语音识别接口（旧版服务端）"));
                        }
                        return;
                    }

                    // 503（引擎 / 模型不可用）等：服务端 error 文案原样提示
                    callback.onStatus(t("识别失败：{0}", error));
                });
            }
        });
    }

    // ==================== 取消 ====================

    /**
     * 取消正在进行的录音 / 丢弃迟到的识别结果（离开页面时调用）
     *
     * seq 自增让所有在途回调过期：离开页面后麦克风要立刻释放，
     * 也不允许迟到的结果再改写输入框。
     */
    void cancel() {
        seq++;
        if (recorder != null) {
            recorder.cancel();
            recorder = null;
        }
        uploading = false;
        setListening(false);
    }

    private void setListening(boolean value) {
        listening = value;
        callback.onListeningChanged(isListening());
    }
}

