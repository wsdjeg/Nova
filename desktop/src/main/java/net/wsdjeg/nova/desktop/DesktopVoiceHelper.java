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
 * - VOICE_AUTO（默认）：服务端优先；404 记住该 baseUrl 并跳过
 *
 * 录音设备（{@link SettingsStore#getVoiceInputDevice()}，同样是客户端偏好）：
 * 空字符串 = 系统默认输入设备（与桌面端旧行为一致）；非空则按 mixer 名打开
 * （设置页的下拉框列的是本机真正有采集线的 mixer）。每次开始录音现读，
 * 换设备不需要重启 —— 与识别方式同一个「写穿」的约定。
 *
 * 状态码语义：
 * - 404 不是错误：旧版服务端没有 /asr -> 记 memo（进程内），本次与后续都跳过
 * - 503 引擎 / 模型不可用 -> 服务端 error 文案原样提示，绝不静默降级
 * - 400 unknown engine -> 会话引擎失效，保持识别中状态用默认引擎重试一次
 *
 * 「静音」与「没听出来」是两件事（{@link #silentCapture}）：
 * {@link DesktopVoiceRecorder#stop()} 会量出这趟录音的峰值 / RMS。峰值低于
 * {@link DesktopVoiceRecorder#SILENCE_PEAK_PERCENT} 时**仍然上传**（服务端偶尔
 * 也能从极安静的音频里认出内容），但结果为空时提示的是「音量过低，请检查麦克风 /
 * 换设备」而不是「没有识别到内容，请再说一次」—— 后者会让用户反复重说，而真正
 * 的原因是选错了输入设备（默认设备常是「立体声混音」或虚拟声卡）。
 *
 * 三态（{@link #STATE_IDLE} / {@link #STATE_RECORDING} / {@link #STATE_RECOGNIZING}）：
 * 「录音中」与「等待识别结果」都不算空闲，所以重复点击是 no-op（一次录音不会上传
 * 两遍）；但两者要分开 —— 前者点一下是「结束并上传」，后者点一下什么都不该发生，
 * 按钮文案也必须是「识别中…」而不是还在催用户再点一次「停止录音」。
 *
 * **每个终态都必须回调 {@link Callback#onVoiceStateChanged(int)}**
 * （对应 Android 的 restoreButtonState）：把内部标志归零却不通知，按钮就会永远停在
 * 「停止录音」，而此时内部已经是空闲态 —— 下一次点击直接开始一轮新录音，
 * 用户看到的现象正是「按了没反应 / 界面一直显示停止录音」。
 * 识别成功但结果为空（没有识别到内容）、recording error、404 都属于终态。
 *
 * 界面文案走 {@link DesktopStrings}（中文原文当 key）；服务端返回的 error 文案
 * 与引擎名是数据，原样透传不翻译。
 */
final class DesktopVoiceHelper {

    private static final String TAG = "DesktopVoiceHelper";

    /** 空闲：既没在录音也没在等识别结果 */
    static final int STATE_IDLE = 0;
    /** 录音中：再点一次 = 结束录音并上传 */
    static final int STATE_RECORDING = 1;
    /** 等待服务端识别结果：再点是 no-op，按钮应禁用 */
    static final int STATE_RECOGNIZING = 2;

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

        /** 语音输入状态变化：{@link #STATE_IDLE} / {@link #STATE_RECORDING} / {@link #STATE_RECOGNIZING} */
        void onVoiceStateChanged(int state);
    }

    private final Callback callback;
    private final SettingsStore settings;

    private ApiClient apiClient;
    private String sessionId;
    /** 会话当前设置的 ASR 引擎（每次上传现读，null 表示跟随服务端默认） */
    private Session session;

    private DesktopVoiceRecorder recorder;
    /** 本次录音是否是「近乎静音」（由 recorder 的峰值判定），结果为空时据此换提示 */
    private boolean silentCapture;
    /** 当前状态，三态之一（volatile：采集线程 / 后台回调也可能读） */
    private volatile int state = STATE_IDLE;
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

    /** 当前状态（{@link #STATE_IDLE} / {@link #STATE_RECORDING} / {@link #STATE_RECOGNIZING}） */
    int getState() {
        return state;
    }

    /** 是否正在录音（不含等待识别结果） */
    boolean isRecording() {
        return getState() == STATE_RECORDING;
    }

    /** 是否正在等待服务端识别结果 */
    boolean isRecognizing() {
        return getState() == STATE_RECOGNIZING;
    }

    /** 是否正在语音输入流程中（录音中 或 等待识别结果，与 Android 的 isListening 同一个判据） */
    boolean isListening() {
        return getState() != STATE_IDLE;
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
        if (getState() == STATE_RECORDING) {
            finishRecording();
            return;
        }
        if (getState() == STATE_RECOGNIZING) {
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
        if (getState() != STATE_IDLE) {
            return;
        }
        final int mySeq = ++seq;
        silentCapture = false;
        recorder = new DesktopVoiceRecorder();
        // 每次现读设备：设置页换一个麦克风后不需要重建聊天页
        final String device = settings != null ? settings.getVoiceInputDevice() : "";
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
                    setState(STATE_IDLE);
                    callback.onStatus(t("录音失败：{0}", error));
                });
            }
        }, device);

        if (!started) {
            recorder = null;
            setState(STATE_IDLE);
            callback.onStatus(t("无法启动录音：未找到可用的麦克风"));
            return;
        }
        setState(STATE_RECORDING);
        callback.onStatus(t("正在录音…再点一次结束"));
    }

    /**
     * 结束录音 -> WAV -> POST /asr
     *
     * 空录音（只有 44 字节 WAV 头）不上传，直接提示并复位。
     * 非空但近乎静音（选错设备 / 麦克风被静音）仍然上传，只记下
     * {@link #silentCapture} 以便结果为空时给出对得上的提示。
     */
    private void finishRecording() {
        if (getState() != STATE_RECORDING || recorder == null) {
            return;
        }
        byte[] wav = recorder.stop();
        int peak = recorder.getLastPeakPercent();
        recorder = null;

        if (wav == null || wav.length <= WavEncoder.WAV_HEADER_SIZE) {
            // 空录音永远不上传
            Log.w(TAG, "recorded nothing, skipping upload");
            setState(STATE_IDLE);
            callback.onStatus(t("没有听到声音，请再说一次"));
            return;
        }
        silentCapture = peak < DesktopVoiceRecorder.SILENCE_PEAK_PERCENT;
        Log.i(TAG, "recorded " + (wav.length - WavEncoder.WAV_HEADER_SIZE) + " bytes of PCM"
                + ", peak " + peak + "%" + (silentCapture ? " (nearly silent)" : ""));

        // 先切到 RECOGNIZING 再上传：等待识别结果同样算忙碌，
        // 按钮不能在识别途中回到空闲态（否则再点一次就会重复录音 / 上传）
        setState(STATE_RECOGNIZING);
        callback.onStatus(silentCapture ? t("录到的音量过低，请检查麦克风") : t("正在识别…"));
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
        final ApiClient client = apiClient;
        if (client == null) {
            setState(STATE_IDLE);
            callback.onStatus(t("请先配置账号（服务器地址 + API Key）"));
            return;
        }
        client.transcribe(wav, null, engine, new ApiClient.AsrCallback() {
            @Override
            public void onSuccess(AsrResult result) {
                Platform.runLater(() -> {
                    if (mySeq != seq) {
                        return;
                    }
                    String text = VoiceTextNormalizer.normalizeFinal(
                            result != null ? result.getText() : "");
                    Log.i(TAG, "asr ok: " + text.length() + " chars");
                    // 终态必须先复位状态，再决定要不要插文本：
                    // 漏了这一步按钮就会永远停在「停止录音」，而内部早已空闲
                    setState(STATE_IDLE);
                    if (text.isEmpty()) {
                        // 静音录音的失败原因和「模型没听出来」不是一回事：
                        // 前者让用户反复重说没有意义，得指引他去检查 / 更换输入设备
                        callback.onStatus(silentCapture
                                ? t("录到的音量过低，请检查麦克风或在设置里换个输入设备")
                                : t("没有识别到内容，请再说一次"));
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

                    // 会话固定的引擎服务端已不认识：保持 RECOGNIZING，
                    // 用服务端默认引擎把同一段录音重试一次
                    if (allowFallback && engine != null && httpCode == HTTP_UNKNOWN_ENGINE) {
                        Log.w(TAG, "session ASR engine rejected: " + engine);
                        callback.onStatus(t("引擎 {0} 不可用，改用服务端默认引擎重试", engine));
                        sendAsr(wav, null, mySeq, false);
                        return;
                    }

                    setState(STATE_IDLE);

                    if (httpCode == HTTP_NOT_IMPLEMENTED) {
                        // 404 = 旧版服务端没有 POST /asr：不是错误，记下它
                        String baseUrl = client.getBaseUrl();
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
        silentCapture = false;
        setState(STATE_IDLE);
    }

    /** 状态切换的唯一入口：内部字段与界面通知必须一起走这里 */
    private void setState(int newState) {
        state = newState;
        callback.onVoiceStateChanged(getState());
    }
}

