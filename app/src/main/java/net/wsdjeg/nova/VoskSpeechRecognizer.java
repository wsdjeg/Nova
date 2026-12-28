package net.wsdjeg.nova;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.android.SpeechService;

import java.io.IOException;

/**
 * Vosk 离线语音识别器
 *
 * 功能：
 * - 加载 Vosk 模型（首次按需下载，见 {@link VoskModelDownloader}）
 * - 通过麦克风进行连续语音识别
 * - 通过回调返回部分识别结果和最终结果
 *
 * 模型存放路径（由 {@link VoskModelStore} 管理）：
 *   /sdcard/Android/data/net.wsdjeg.nova/files/vosk-model/
 *
 * 模型字节来源不再固定为 assets（那样 42 MB 的 zip 会一直占着 APK 体积，
 * 而多数用户根本不用本地识别）：首次真正用到本地识别时下载，之后长期离线可用。
 * 因此这里不再有「从 assets 复制」的分支 —— 模型没装就回调
 * {@link RecognitionListener#onModelMissing()}，由上层弹出下载确认。
 *
 * 使用流程：
 *   1. new VoskSpeechRecognizer(context)
 *   2. setListener(listener)
 *   3. initModel() — 异步加载模型
 *   4. startListening() — 开始识别
 *   5. stopListening() — 停止识别
 *   6. destroy() — 释放资源
 */
public class VoskSpeechRecognizer {

    private static final String TAG = "VoskSpeechRecognizer";

    // ========================================================================
    // 回调接口
    // ========================================================================

    /**
     * 语音识别结果回调接口
     */
    public interface RecognitionListener {

        /**
         * 模型加载完成，可以开始识别
         */
        void onModelReady();

        /**
         * 模型尚未安装（首次使用 / 被删除 / 版本需要更新）
         *
         * 这不是错误：上层据此弹出「下载离线语音模型」确认框，
         * 而不是把内部诊断信息当成错误 toast 弹给用户。
         */
        void onModelMissing();

        /**
         * 模型加载失败
         *
         * @param error 错误信息
         */
        void onModelError(String error);

        /**
         * 部分识别结果（实时更新，用户说话过程中持续回调）
         *
         * @param partialText 部分识别文本
         */
        void onPartialResult(String partialText);

        /**
         * 最终识别结果（一句话说完后的完整结果）
         *
         * @param finalText 最终识别文本
         */
        void onFinalResult(String finalText);

        /**
         * 识别超时（一段时间没有检测到语音）
         */
        void onTimeout();

        /**
         * 识别发生错误
         *
         * @param error 错误信息
         */
        void onError(String error);
    }


    // ========================================================================
    // 字段
    // ========================================================================

    private final Context context;
    private RecognitionListener listener;

    private Model model;
    private Recognizer recognizer;
    private SpeechService speechService;

    private boolean modelInitialized = false;
    private boolean isListening = false;

    /**
     * 模型加载线程在途标记
     *
     * 模型加载是异步的（几秒），期间界面上反复点麦克风会多次调 initModel()，
     * 那样会并发 new 出好几份 org.vosk.Model（内存直接爆）。用本标记单飞。
     */
    private volatile boolean modelLoading = false;

    /** 模型加载错误信息（供 UI 层查询） */
    private String modelError = null;

    /** 采样率，Vosk 默认 16000Hz */
    private static final float SAMPLE_RATE = 16000.0f;

    // ========================================================================
    // 构造函数
    // ========================================================================

    /**
     * 创建 VoskSpeechRecognizer 实例
     *
     * @param context 应用上下文
     */
    public VoskSpeechRecognizer(Context context) {
        this.context = context.getApplicationContext();
    }

    /**
     * 设置识别结果回调监听器
     *
     * @param listener 回调监听器
     */
    public void setListener(RecognitionListener listener) {
        this.listener = listener;
    }

    /**
     * 设置模型错误信息（由外部在 onModelError 回调中调用）
     */
    public void setModelError(String error) {
        this.modelError = error;
    }

    /**
     * 是否有模型错误
     */
    public boolean hasModelError() {
        return modelError != null;
    }

    /**
     * 获取模型错误信息
     */
    public String getModelError() {
        return modelError;
    }

    /**
     * 清除模型错误信息（显示给用户后清除）
     */
    public void clearModelError() {
        this.modelError = null;
    }


    // ========================================================================
    // 模型加载
    // ========================================================================


    /**
     * 初始化 Vosk 模型（异步执行）
     *
     * 模型由 {@link VoskModelStore} 管理：目录不存在 / 不完整时回调
     * {@link RecognitionListener#onModelMissing()}（由上层弹下载确认），
     * 已就绪则直接 new Model(path)。模型加载在后台线程执行。
     */
    public void initModel() {
        // 单飞：已在加载中 / 已加载完成时不再开新线程，避免并发 new 出多份 org.vosk.Model
        if (modelLoading || modelInitialized) {
            if (modelInitialized && listener != null) {
                listener.onModelReady();
            }
            return;
        }
        modelLoading = true;
        new Thread(() -> {
            try {
                if (!VoskModelStore.isReady(context)) {
                    // 还没下载过（或目录不完整 / 版本已更新）：不是错误，交给上层决定是否下载。
                    // 注意：不写 modelError —— 那是给「真正加载失败」留的，否则刚在设置页
                    // 下载完模型回来，旧的「未下载」原因会被当成加载失败弹给用户
                    Log.i(TAG, "Vosk model not installed: " + VoskModelStore.MODEL_ID);
                    if (listener != null) {
                        listener.onModelMissing();
                    }
                    return;
                }

                // 加载模型
                model = new Model(getModelPath());
                recognizer = new Recognizer(model, SAMPLE_RATE);
                modelInitialized = true;
                modelError = null;
                Log.i(TAG, "Vosk model loaded successfully");

                if (listener != null) {
                    listener.onModelReady();
                }

            } catch (IOException e) {
                Log.e(TAG, "Failed to load Vosk model", e);
                modelError = context.getString(R.string.voice_start_error, e.getMessage());
                if (listener != null) {
                    listener.onModelError(modelError);
                }
            } finally {
                modelLoading = false;
            }
        }).start();
    }


    /**
     * 获取模型存储路径（由 {@link VoskModelStore} 决定：优先应用专属外部存储）
     *
     * @return 模型目录的绝对路径
     */
    private String getModelPath() {
        return VoskModelStore.getModelDir(context).getAbsolutePath();
    }


    // ========================================================================
    // 识别控制
    // ========================================================================

    /**
     * 开始语音识别
     *
     * 需要在 initModel() 成功（onModelReady 回调）后调用。
     * 启动后会通过麦克风采集音频进行连续识别。
     */
    public void startListening() {
        if (!modelInitialized || recognizer == null) {
            if (listener != null) {
                listener.onError(context.getString(R.string.voice_model_loading));
            }
            return;
        }

        if (isListening) {
            Log.w(TAG, "Already listening");
            return;
        }

        try {
            // 创建 SpeechService，使用麦克风采集
            speechService = new SpeechService(recognizer, SAMPLE_RATE);

            // 开始识别，结果通过回调返回
            speechService.startListening(new org.vosk.android.RecognitionListener() {
                @Override
                public void onPartialResult(String s) {
                    try {
                        JSONObject json = new JSONObject(s);
                        String text = json.optString("partial", "");
                        if (!text.isEmpty() && listener != null) {
                            listener.onPartialResult(text);
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error parsing partial result", e);
                    }
                }

                @Override
                public void onFinalResult(String s) {
                    try {
                        JSONObject json = new JSONObject(s);
                        String text = json.optString("text", "");
                        if (!text.isEmpty() && listener != null) {
                            listener.onFinalResult(text);
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error parsing final result", e);
                    }
                }

                @Override
                public void onResult(String s) {
                    try {
                        JSONObject json = new JSONObject(s);
                        String text = json.optString("text", "");
                        if (!text.isEmpty() && listener != null) {
                            listener.onFinalResult(text);
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error parsing result", e);
                    }
                }

                @Override
                public void onError(Exception e) {
                    Log.e(TAG, "Recognition error", e);
                    if (listener != null) {
                        listener.onError(context.getString(R.string.voice_recognize_failed, e.getMessage()));
                    }
                }

                @Override
                public void onTimeout() {
                    Log.i(TAG, "Recognition timeout");
                    isListening = false;
                    if (listener != null) {
                        listener.onTimeout();
                    }
                }
            });

            isListening = true;
            Log.i(TAG, "Speech recognition started");

        } catch (IOException e) {
            Log.e(TAG, "Failed to start listening", e);
            if (listener != null) {
                listener.onError(context.getString(R.string.voice_start_error, e.getMessage()));
            }
        }
    }

    /**
     * 停止语音识别
     */
    public void stopListening() {
        if (speechService != null) {
            speechService.stop();
            speechService = null;
        }
        isListening = false;
        Log.i(TAG, "Speech recognition stopped");
    }


    // ========================================================================
    // 状态查询
    // ========================================================================

    /**
     * 模型是否已加载完成
     *
     * @return true 如果模型已加载
     */
    public boolean isModelReady() {
        return modelInitialized;
    }

    /**
     * 是否正在识别中
     *
     * @return true 如果正在监听
     */
    public boolean isListening() {
        return isListening;
    }

    // ========================================================================
    // 资源释放
    // ========================================================================

    /**
     * 释放所有资源
     *
     * 停止识别并释放模型、识别器等资源。
     * 调用后不应再使用此实例。
     */
    public void destroy() {
        stopListening();

        if (recognizer != null) {
            recognizer.close();
            recognizer = null;
        }

        if (model != null) {
            model.close();
            model = null;
        }

        modelInitialized = false;
        Log.i(TAG, "VoskSpeechRecognizer destroyed");
    }
}

