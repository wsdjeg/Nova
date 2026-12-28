package net.wsdjeg.nova;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.speech.RecognizerIntent;
import android.util.Log;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

import net.wsdjeg.nova.api.AsrApi;

import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 语音识别辅助类
 * 从 ChatActivity 提取，负责语音输入的全链路（录音 / 上传 / 回退）
 *
 * 两条路，默认优先服务端，具体走哪条/能否回退由设置项
 * {@link SettingsManager#getVoiceInputMode()}（"语音输入 → 识别方式"）决定：
 *
 * 1. 服务端识别（POST /asr）：
 *    麦克风 -> {@link ChatVoiceRecorder} 录 16kHz/mono/16bit PCM -> 封 WAV ->
 *    ApiClient#transcribe -> 服务端返回 text -> VoiceTextNormalizer 归一化 ->
 *    追加到输入框。录音上限 60s 自动结束并上传。
 *
 * 2. 本地回退（Vosk 离线模型 → Android 系统 RecognizerIntent）：
 *    - 服务端不支持（404，旧版 chat.nvim 没有 /asr）：记入
 *      {@link #UNSUPPORTED_ASR_SERVERS}（按 baseUrl，进程级），本次**静默**
 *      回退本地识别，之后该服务器直接走本地，不再白传一次音频；
 *    - 引擎/模型不可用（503）等带状态码的错误：把服务端 error 文案弹给用户，
 *      不回退（服务端是醒着的，只是没配引擎，静默降级会掩盖配置问题）；
 *    - Vosk 模型未就绪 / 不可用：走系统 RecognizerIntent（与历史行为一致）。
 *
 * 每会话 ASR 引擎（服务端会话属性 asr_engine，PUT /session/:id/asr）：
 *    上传前现读当前会话的 asrEngine（SessionManager），非空就带 ?engine=<name>；
 *    空串 = 会话没设置 → **不带**该参数，由服务端 asr.engine 决定（服务端默认）。
 *    会话固定了一个服务端已不认识的引擎（400 unknown engine）时，本次改用默认
 *    引擎重试一次并提示（同一段录音，不重新录），不把用户卡在死路上。
 *
 * 三种模式（SettingsManager.VOICE_*）：
 *    AUTO   服务端优先，404 静默回退本地（上面描述的行为，默认）
 *    SERVER 只用服务端：404 也不回退，改为提示用户去设置里换模式
 *    LOCAL  只用本地：不录音、不上传，直接从 Vosk / 系统识别开始
 *
 * 按钮状态协作：录音与等待识别结果期间都算 isListening()，这样
 * ChatActivity 的 setButtonStateSending/Normal 守卫不会把 LISTENING 覆盖掉，
 * 发送按钮保持脉动样式，用户再点一次就停止录音并提交识别。
 */
public class ChatVoiceHelper {
    private static final String TAG = "ChatVoiceHelper";

    /**
     * 已确认没有 POST /asr 的服务端（按 baseUrl 记录，只在内存里）
     *
     * 404 是"旧版服务端没有这个端点"，不是错误；记住它让后续语音输入直接
     * 走本地识别，省掉一次必然失败的录音上传。
     */
    private static final Set<String> UNSUPPORTED_ASR_SERVERS =
            Collections.synchronizedSet(new HashSet<>());

    public interface VoiceCallback {
        EditText getEditText();
        ImageButton getSendButton();
        boolean isInProgress();
        void onButtonStateChanged(int state);
        void onUpdateButtonAppearance();
    }

    private final AppCompatActivity activity;
    private final VoiceCallback callback;

    /** 服务端语音识别用的 API 客户端（由 ChatActivity 注入） */
    private ApiClient apiClient;

    /** 设置项读取（语音识别方式，每次开始语音输入时现读，设置改完无需重建页面） */
    private final SettingsManager settingsManager;

    /** 会话读取（每会话 ASR 引擎，每次上传时现读，设置改完无需重建页面） */
    private final SessionManager sessionManager;

    /** 当前会话 ID：用于解析该会话的 asrEngine（由 ChatActivity 注入） */
    private String sessionId = "";

    // ==================== 服务端识别状态 ====================
    private ChatVoiceRecorder recorder;
    private boolean remoteListening = false;
    private boolean remoteUploading = false;
    /** 请求序号：取消 / 重新开始后让在途的识别结果作废 */
    private int remoteSeq = 0;
    /** 记住 requestCode：服务端返回 404 回退本地识别时要用它启动系统识别 */
    private int lastRequestCodeVoiceInput = 0;

    // ==================== 本地 Vosk 回退状态 ====================
    private VoskSpeechRecognizer voskRecognizer;
    private boolean isVoskListening = false;
    private String voskBaseText = "";
    private android.animation.ObjectAnimator pulseAnimator;

    /** 下载确认对话框已在显示，避免连点重复弹 */
    private boolean modelDownloadDialogShowing = false;

    /** 下载监听器（下载完成后自动继续本地识别，用完即解绑） */
    private VoskModelDownloader.Listener modelDownloadListener;

    /** 模型重新加载完成后是否要开始识别（由 initModel 的 onModelReady 消费） */
    private boolean pendingListenOnReady = false;

    public ChatVoiceHelper(AppCompatActivity activity, VoiceCallback callback) {
        this.activity = activity;
        this.callback = callback;
        this.settingsManager = new SettingsManager(activity);
        this.sessionManager = new SessionManager(activity);
    }

    /** 注入当前账号的 API 客户端（服务端语音识别用；null 时直接走本地） */
    public void setApiClient(ApiClient client) {
        this.apiClient = client;
    }

    /**
     * 注入当前会话 ID（用于按会话读取 ASR 引擎设置）
     *
     * 引擎值每次上传时从 SessionManager 现读，因此会话设置页改完返回即可生效，
     * 不需要重新创建 helper。
     */
    public void setSessionId(String sessionId) {
        this.sessionId = sessionId != null ? sessionId : "";
    }

    /**
     * 是否正在语音输入流程中（录音中 或 等待服务端识别结果）
     *
     * ChatActivity 用它守住发送/停止的按钮状态：为 true 时不覆盖 LISTENING。
     */
    public boolean isListening() {
        return remoteListening || remoteUploading || isVoskListening;
    }

    /**
     * 初始化本地 Vosk 离线语音识别（模型异步加载）
     */
    public void init() {
        try {
            voskRecognizer = new VoskSpeechRecognizer(activity);
            voskRecognizer.setListener(new VoskSpeechRecognizer.RecognitionListener() {
                @Override
                public void onModelReady() {
                    Log.i(TAG, "Vosk model ready");
                    // 下载完成（或删除后重新下载）触发的重载：若用户当初就是想说话，
                    // 这里接着开始识别，不需要用户再点一次麦克风
                    if (pendingListenOnReady) {
                        pendingListenOnReady = false;
                        activity.runOnUiThread(() -> {
                            if (isVoskListening) return;
                            startVoskListening();
                        });
                    }
                }

                @Override
                public void onModelMissing() {
                    // 模型还没下载：不是错误。真正的判定在 startLocalVoiceInput 里
                    // 现读 VoskModelStore.isReady()，这里只记日志
                    Log.i(TAG, "Vosk model missing (not installed yet)");
                }

                @Override
                public void onModelError(String error) {
                    Log.w(TAG, "Vosk model error: " + error);
                    if (voskRecognizer != null) {
                        voskRecognizer.setModelError(error);
                    }
                }

                @Override
                public void onFinalResult(String text) {
                    // 一句话结束：补齐句末标点再接到 base 后面，
                    // 这样下一句接上来时两句之间有标点隔开
                    String finalPart = VoiceTextNormalizer.normalizeFinal(text);
                    if (!finalPart.isEmpty()) {
                        activity.runOnUiThread(() -> {
                            voskBaseText = VoiceTextNormalizer.join(voskBaseText, finalPart);
                            callback.getEditText().setText(voskBaseText);
                            callback.getEditText().setSelection(callback.getEditText().length());
                        });
                    }
                }

                @Override
                public void onPartialResult(String text) {
                    // 实时结果不补标点（否则句末句号会在说话过程中反复出现 / 消失），
                    // 只合并 CJK 之间的空格
                    String partialPart = VoiceTextNormalizer.normalize(text);
                    if (!partialPart.isEmpty()) {
                        activity.runOnUiThread(() -> {
                            callback.getEditText().setText(
                                    VoiceTextNormalizer.join(voskBaseText, partialPart));
                            callback.getEditText().setSelection(callback.getEditText().length());
                        });
                    }
                }

                @Override
                public void onError(String error) {
                    activity.runOnUiThread(() -> {
                        isVoskListening = false;
                        voskBaseText = "";
                        callback.onButtonStateChanged(ChatActivity.STATE_NORMAL);
                        callback.onUpdateButtonAppearance();
                        stopListeningPulse();
                        Toast.makeText(activity,
                                activity.getString(R.string.voice_recognize_failed, error),
                                Toast.LENGTH_LONG).show();
                    });
                }

                @Override
                public void onTimeout() {
                    activity.runOnUiThread(() -> {
                        isVoskListening = false;
                        voskBaseText = "";
                        callback.onButtonStateChanged(ChatActivity.STATE_NORMAL);
                        callback.onUpdateButtonAppearance();
                        stopListeningPulse();
                        String currentText = callback.getEditText().getText().toString().trim();
                        if (!currentText.isEmpty()) {
                            Toast.makeText(activity,
                                    activity.getString(R.string.voice_recognize_ended),
                                    Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            });
            voskRecognizer.initModel();
        } catch (Exception e) {
            Log.e(TAG, "Failed to create VoskSpeechRecognizer", e);
            voskRecognizer = null;
        }
    }

    /**
     * 语音输入入口：优先服务端识别，服务端不支持时回退本地方案
     *
     * @param requestCodeVoiceInput  系统语音识别（RecognizerIntent）的 requestCode
     * @param requestCodePermission  麦克风权限请求的 requestCode
     */
    public void startVoiceInput(int requestCodeVoiceInput, int requestCodePermission) {
        this.lastRequestCodeVoiceInput = requestCodeVoiceInput;

        if (ActivityCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(activity,
                    new String[]{Manifest.permission.RECORD_AUDIO},
                    requestCodePermission);
            return;
        }

        int mode = settingsManager.getVoiceInputMode();

        if (mode == SettingsManager.VOICE_LOCAL) {
            // 仅本地：完全不录音、不上传
            startLocalVoiceInput();
            return;
        }

        if (mode == SettingsManager.VOICE_SERVER) {
            // 仅服务端：不回退本地；缺少可用服务端配置时直接提示
            if (canUseRemoteAsr(true)) {
                startRemoteAsr();
            } else {
                Toast.makeText(activity,
                        activity.getString(R.string.voice_asr_server_unavailable),
                        Toast.LENGTH_LONG).show();
            }
            return;
        }

        // 自动：服务端优先，服务端没有 /asr（404）时静默回退本地
        if (canUseRemoteAsr(false)) {
            startRemoteAsr();
            return;
        }
        startLocalVoiceInput();
    }

    /**
     * 处理权限请求结果（在 Activity.onRequestPermissionsResult 中调用）
     */
    public boolean handlePermissionResult(int requestCode, int[] grantResults,
                                          int expectedCode, int requestCodeVoiceInput,
                                          int requestCodePermission) {
        if (requestCode == expectedCode) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startVoiceInput(requestCodeVoiceInput, requestCodePermission);
            } else {
                Toast.makeText(activity,
                        activity.getString(R.string.need_mic_permission),
                        Toast.LENGTH_SHORT).show();
            }
            return true;
        }
        return false;
    }

    // ==================== 服务端识别（POST /asr） ====================

    /**
     * 当前账号的服务端是否支持 /asr
     *
     * @param strictServerOnly true = "仅服务端"模式：忽略 404 记忆（用户显式要求走服务端，
     *                         该服务端之前回过 404 也照试一次，让上层的 404 处理给出提示）
     */
    private boolean canUseRemoteAsr(boolean strictServerOnly) {
        if (apiClient == null || !apiClient.hasValidSettings()) return false;
        String baseUrl = apiClient.getBaseUrl();
        if (baseUrl == null || baseUrl.isEmpty()) return false;
        return strictServerOnly || !UNSUPPORTED_ASR_SERVERS.contains(baseUrl);
    }

    /**
     * 当前会话设置的 ASR 引擎（每次上传时现读）
     *
     * @return 引擎名（GET /asr 的 engines[].name）；null 表示会话没设置，
     *         请求不带 ?engine=，由服务端 asr.engine 决定
     */
    private String resolveSessionAsrEngine() {
        if (sessionId == null || sessionId.isEmpty()) return null;
        Session session = sessionManager != null ? sessionManager.getSession(sessionId) : null;
        if (session == null) return null;
        String engine = session.getAsrEngine();
        return (engine == null || engine.isEmpty()) ? null : engine;
    }

    /** 开始本地录音（16kHz/mono/16bit PCM），结束后封 WAV 上传识别 */
    private void startRemoteAsr() {
        if (remoteListening || remoteUploading) return;

        final int seq = ++remoteSeq;
        recorder = new ChatVoiceRecorder();
        boolean started = recorder.start(new ChatVoiceRecorder.Listener() {
            @Override
            public void onRecordingCapReached() {
                // 录音到上限：自动结束并上传，用户不用再点
                activity.runOnUiThread(() -> {
                    if (seq == remoteSeq) finishRemoteRecording();
                });
            }

            @Override
            public void onRecordingError(String error) {
                activity.runOnUiThread(() -> {
                    if (seq != remoteSeq) return;
                    Log.e(TAG, "Remote recording failed: " + error);
                    recorder = null;
                    remoteListening = false;
                    stopListeningPulse();
                    restoreButtonState();
                    Toast.makeText(activity,
                            activity.getString(R.string.voice_recognize_failed, error),
                            Toast.LENGTH_LONG).show();
                });
            }
        });

        if (!started) {
            recorder = null;
            Toast.makeText(activity,
                    activity.getString(R.string.voice_start_failed, "AudioRecord unavailable"),
                    Toast.LENGTH_LONG).show();
            return;
        }

        remoteListening = true;
        callback.onButtonStateChanged(ChatActivity.STATE_LISTENING);
        callback.onUpdateButtonAppearance();
        startListeningPulse();
    }

    /**
     * 结束录音 -> WAV -> POST /asr
     *
     * 没录到任何样本（只有 44 字节 WAV 头）时不上传，直接提示并复位。
     */
    private void finishRemoteRecording() {
        if (!remoteListening || recorder == null) return;
        remoteListening = false;

        byte[] wav = recorder.stop();
        recorder = null;

        if (wav == null || wav.length <= ChatVoiceRecorder.WAV_HEADER_SIZE) {
            stopListeningPulse();
            restoreButtonState();
            Toast.makeText(activity,
                    activity.getString(R.string.voice_asr_no_speech),
                    Toast.LENGTH_SHORT).show();
            return;
        }

        remoteUploading = true;
        final int seq = remoteSeq;
        Toast.makeText(activity,
                activity.getString(R.string.voice_asr_recognizing),
                Toast.LENGTH_SHORT).show();

        // 会话设置了引擎就带上；没设置则不带参数 —— 服务端用 asr.engine 默认
        sendRemoteAsr(wav, resolveSessionAsrEngine(), seq, true);
    }

    /**
     * 上传录音并等待识别结果
     *
     * @param wav           完整 WAV 字节
     * @param engine        本次使用的引擎名；null = 跟随服务端默认（不带 ?engine=）
     * @param seq           当前请求序号（取消 / 新一轮后过期）
     * @param allowFallback true 时允许「会话引擎已失效 -> 用默认引擎重试一次」
     */
    private void sendRemoteAsr(final byte[] wav, final String engine,
                               final int seq, final boolean allowFallback) {
        apiClient.transcribe(wav, asrLanguage(), engine, new ApiClient.AsrCallback() {
            @Override
            public void onSuccess(AsrResult result) {
                activity.runOnUiThread(() -> {
                    if (seq != remoteSeq) return;
                    remoteUploading = false;
                    stopListeningPulse();
                    restoreButtonState();

                    String text = VoiceTextNormalizer.normalizeFinal(result.getText());
                    if (text.isEmpty()) {
                        Toast.makeText(activity,
                                activity.getString(R.string.voice_asr_no_speech),
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    appendRecognizedText(text);
                });
            }

            @Override
            public void onError(int httpCode, String error) {
                activity.runOnUiThread(() -> {
                    if (seq != remoteSeq) return;

                    // 会话固定的引擎服务端已不认识（400 unknown engine）：
                    // 保持 listening 状态，用服务端默认引擎把同一段录音重试一次
                    if (allowFallback && engine != null
                            && httpCode == AsrApi.HTTP_UNKNOWN_ENGINE) {
                        Log.w(TAG, "Session ASR engine rejected by server: " + engine);
                        Toast.makeText(activity,
                                activity.getString(R.string.voice_asr_engine_fallback, engine),
                                Toast.LENGTH_LONG).show();
                        sendRemoteAsr(wav, null, seq, false);
                        return;
                    }

                    remoteUploading = false;
                    stopListeningPulse();
                    restoreButtonState();

                    if (httpCode == AsrApi.HTTP_NOT_IMPLEMENTED) {
                        // 404 = 旧版服务端没有 POST /asr：不是错误，记住它
                        String baseUrl = apiClient != null ? apiClient.getBaseUrl() : null;
                        if (baseUrl != null && !baseUrl.isEmpty()) {
                            UNSUPPORTED_ASR_SERVERS.add(baseUrl);
                        }
                        if (settingsManager.getVoiceInputMode() == SettingsManager.VOICE_SERVER) {
                            // 仅服务端模式：用户明确要求走服务端，不回退本地，提示改设置
                            Toast.makeText(activity,
                                    activity.getString(R.string.voice_asr_unsupported_server),
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        Log.i(TAG, "Server has no POST /asr, falling back to local recognition");
                        startLocalVoiceInput();
                        return;
                    }

                    // 503（引擎/模型不可用）等：把服务端的 error 文案原样弹给用户
                    Toast.makeText(activity,
                            activity.getString(R.string.voice_recognize_failed, error),
                            Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    /** 识别出的文本按两侧字符插空格并接到输入框现有内容之后 */
    private void appendRecognizedText(String text) {
        EditText edit = callback.getEditText();
        if (edit == null) return;
        String current = edit.getText().toString().trim();
        edit.setText(VoiceTextNormalizer.join(current, text));
        edit.setSelection(edit.length());
        edit.requestFocus();
    }

    /** 服务端识别语言提示：只报 zh / en，其它语言用服务端默认 */
    private static String asrLanguage() {
        String lang = Locale.getDefault().getLanguage();
        if ("zh".equals(lang) || "en".equals(lang)) {
            return lang;
        }
        return null;
    }

    // ==================== 本地回退（Vosk / 系统识别） ====================

    /**
     * 本地识别：Vosk 离线模型可用时直接听；
     * 模型在磁盘上但识别器还没加载（例如刚在设置页下载完）时重新加载后接上识别；
     * 模型尚未下载时弹一次下载确认（下载完成后自动接上本次识别）；
     * 用户取消下载或模型确实不可用时走系统识别
     */
    private void startLocalVoiceInput() {
        if (voskRecognizer != null && voskRecognizer.isModelReady()) {
            startVoskListening();
            return;
        }

        // 磁盘上已经有模型但识别器还没加载（在设置页下载完直接返回聊天页就是这种情况）：
        // 清掉过期标记、重新加载模型，onModelReady 里接着开始识别
        if (VoskModelStore.isReady(activity)) {
            if (voskRecognizer != null) {
                voskRecognizer.clearModelError();
                pendingListenOnReady = true;
                voskRecognizer.initModel();
            } else {
                startSystemVoiceInput();
            }
            return;
        }

        // 模型还没下载（首次使用 / 被删除）：先问用户是否下载，不再把
        // 内部诊断信息当成错误 toast 弹出来
        promptModelDownload();
    }

    /** 系统语音识别（RecognizerIntent）：模型不可用时的兜底路径 */
    private void startSystemVoiceInput() {
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault());
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, activity.getString(R.string.speak));
        try {
            activity.startActivityForResult(intent, lastRequestCodeVoiceInput);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(activity,
                    activity.getString(R.string.no_speech_engine),
                    Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(activity,
                    activity.getString(R.string.voice_start_failed, e.getMessage()),
                    Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 弹出「下载离线语音模型」确认框
     *
     * 不在移动网络下静默自动下载：必须用户点确认。确认后开始下载，成功后自动
     * 重新加载模型并接上本次识别；取消则本次改用系统识别，不阻塞用户说话。
     */
    private void promptModelDownload() {
        if (modelDownloadDialogShowing) {
            return;
        }
        if (VoskModelDownloader.isRunning()) {
            // 已经在下：挂上监听器等它完成，完成后自动接上本次识别
            bindModelDownloadListener();
            Toast.makeText(activity,
                    activity.getString(R.string.offline_model_download_in_progress,
                            downloadPercent()),
                    Toast.LENGTH_SHORT).show();
            return;
        }

        modelDownloadDialogShowing = true;
        String size = VoskModelStore.formatSize(VoskModelStore.MODEL_ZIP_BYTES);
        new androidx.appcompat.app.AlertDialog.Builder(activity)
                .setTitle(R.string.offline_model_download_confirm_title)
                .setMessage(activity.getString(
                        R.string.offline_model_download_confirm_message, size))
                .setPositiveButton(R.string.offline_model_download_now, (dialog, which) -> {
                    modelDownloadDialogShowing = false;
                    startModelDownloadAndListen();
                })
                .setNegativeButton(R.string.offline_model_download_later, (dialog, which) -> {
                    modelDownloadDialogShowing = false;
                    // 用户不下载：本次走系统识别
                    startSystemVoiceInput();
                })
                .setOnCancelListener(dialog -> {
                    modelDownloadDialogShowing = false;
                    startSystemVoiceInput();
                })
                .show();
    }

    /** 开始下载并挂上监听器：完成后重新加载模型并接上本次识别 */
    private void startModelDownloadAndListen() {
        bindModelDownloadListener();
        VoskModelDownloader.download(activity, modelDownloadListener);
    }

    /** 绑定下载监听器（幂等：已绑过就不重复建） */
    private void bindModelDownloadListener() {
        if (modelDownloadListener != null) {
            return;
        }
        modelDownloadListener = new VoskModelDownloader.Listener() {
            @Override
            public void onProgress(long downloaded, long total) {
                // 聊天页不显示进度条，进度只在设置页呈现
            }

            @Override
            public void onStateChanged(int state, String error) {
                activity.runOnUiThread(() -> onModelDownloadState(state, error));
            }
        };
        VoskModelDownloader.addListener(modelDownloadListener);
    }

    /** 下载状态变化（主线程）：成功则重载模型并接上识别，失败则提示并回退系统识别 */
    private void onModelDownloadState(int state, String error) {
        switch (state) {
            case VoskModelDownloader.STATE_READY:
                unbindModelDownloadListener();
                // 重新加载模型（模型字节已落盘），onModelReady 里接上识别
                pendingListenOnReady = true;
                if (voskRecognizer != null) {
                    voskRecognizer.initModel();
                } else {
                    pendingListenOnReady = false;
                    startVoskListening();
                }
                break;

            case VoskModelDownloader.STATE_FAILED:
                unbindModelDownloadListener();
                Toast.makeText(activity,
                        activity.getString(R.string.offline_model_download_failed,
                                error != null ? error : ""),
                        Toast.LENGTH_LONG).show();
                startSystemVoiceInput();
                break;

            case VoskModelDownloader.STATE_CANCELLED:
                unbindModelDownloadListener();
                break;

            default:
                // DOWNLOADING / VERIFYING / EXTRACTING：等最终结果
                break;
        }
    }

    private void unbindModelDownloadListener() {
        if (modelDownloadListener != null) {
            VoskModelDownloader.removeListener(modelDownloadListener);
            modelDownloadListener = null;
        }
    }

    /** 当前下载进度百分比（0-100） */
    private int downloadPercent() {
        long total = VoskModelStore.MODEL_ZIP_BYTES;
        if (total <= 0) return 0;
        long done = VoskModelDownloader.getDownloadedBytes();
        return (int) Math.min(100, done * 100 / total);
    }

    private void startVoskListening() {
        if (voskRecognizer == null || isVoskListening) return;
        if (!voskRecognizer.isModelReady()) {
            Toast.makeText(activity,
                    activity.getString(R.string.voice_model_loading_start),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            // 已有草稿原样作为 base，分隔符由 VoiceTextNormalizer.join() 按两侧字符决定，
            // 这里不再手动补空格（否则中文草稿后面会多出一个空格）
            voskBaseText = callback.getEditText().getText().toString().trim();
            voskRecognizer.startListening();
            isVoskListening = true;
            callback.onButtonStateChanged(ChatActivity.STATE_LISTENING);
            callback.onUpdateButtonAppearance();
            startListeningPulse();
        } catch (Exception e) {
            isVoskListening = false;
            Toast.makeText(activity,
                    activity.getString(R.string.voice_start_error, e.getMessage()),
                    Toast.LENGTH_SHORT).show();
        }
    }

    // ==================== 停止 / 取消 ====================

    /**
     * 停止当前语音输入
     *
     * 服务端链路：录音中 -> 结束录音并上传识别；等待识别结果时再点忽略
     * （同一段录音不重复上传）。本地链路：停止 Vosk 监听。
     */
    public void stopListening() {
        if (remoteListening) {
            finishRemoteRecording();
            return;
        }
        if (remoteUploading) {
            return;
        }
        if (voskRecognizer == null || !isVoskListening) return;
        try {
            voskRecognizer.stopListening();
        } catch (Exception e) {
            // ignore
        } finally {
            isVoskListening = false;
            voskBaseText = "";
            restoreButtonState();
            stopListeningPulse();
        }
    }

    /**
     * 取消服务端语音输入（录音中或等待识别结果）
     *
     * 在 Activity onPause 里调用：页面不可见时不该继续占着麦克风，也不该让
     * 在途的识别结果回来改写输入框。本地 Vosk 监听不受影响（沿用旧行为）。
     */
    public void cancelRemoteListening() {
        if (!remoteListening && !remoteUploading) return;
        remoteSeq++;
        remoteListening = false;
        remoteUploading = false;
        if (recorder != null) {
            recorder.cancel();
            recorder = null;
        }
        stopListeningPulse();
        restoreButtonState();
    }

    /**
     * 取消当前语音输入并丢弃已录数据（页面销毁时用，不上传）
     *
     * 会让在途的识别结果作废（remoteSeq 自增），避免结果回来改写输入框。
     */
    public void cancelListening() {
        cancelRemoteListening();
        if (isVoskListening) {
            stopListening();
        }
    }

    /** 收尾：按钮状态回到"请求中 -> 发送 / 空闲" */
    private void restoreButtonState() {
        callback.onButtonStateChanged(callback.isInProgress()
                ? ChatActivity.STATE_SENDING
                : ChatActivity.STATE_NORMAL);
        callback.onUpdateButtonAppearance();
    }

    private void startListeningPulse() {
        stopListeningPulse();
        pulseAnimator = android.animation.ObjectAnimator.ofFloat(callback.getSendButton(), "alpha", 1f, 0.4f);
        pulseAnimator.setDuration(600);
        pulseAnimator.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        pulseAnimator.setRepeatMode(android.animation.ValueAnimator.REVERSE);
        pulseAnimator.start();
    }

    private void stopListeningPulse() {
        if (pulseAnimator != null) {
            pulseAnimator.cancel();
            pulseAnimator = null;
        }
        if (callback.getSendButton() != null) {
            callback.getSendButton().setAlpha(1f);
        }
    }

    /**
     * 销毁，释放资源（在 Activity.onDestroy 中调用）
     */
    public void destroy() {
        cancelListening();
        stopListeningPulse();
        // 页面销毁时解绑下载监听器：下载本身是进程级的，会在后台继续，
        // 但回调不能再打到已经销毁的页面上
        unbindModelDownloadListener();
        pendingListenOnReady = false;
        if (voskRecognizer != null) {
            voskRecognizer.destroy();
            voskRecognizer = null;
        }
    }
}

