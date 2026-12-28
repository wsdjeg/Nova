package net.wsdjeg.nova;

/**
 * POST /asr 的一次响应（服务端语音识别结果）
 *
 * 服务端响应:
 * {
 *   "text": "今天天气怎么样",
 *   "language": "zh",
 *   "duration_ms": 1234,
 *   "engine": "baidu"
 * }
 *
 * text 可能为空串（录到了声音但没识别出内容），此时仍算成功 —— 由界面
 * 决定提示「未识别到语音内容」，而不是当成错误。language / duration_ms
 * 只做诊断用，客户端不依赖它们渲染。
 *
 * engine 是服务端实际使用的引擎名（回显）：请求时带了 ?engine= 但服务端
 * 忽略它时，这里会与请求值不同 —— 只做诊断，不参与渲染。
 */
public class AsrResult {

    private final String text;
    private final String language;
    private final long durationMs;
    private final String engine;

    public AsrResult(String text, String language, long durationMs) {
        this(text, language, durationMs, "");
    }

    public AsrResult(String text, String language, long durationMs, String engine) {
        this.text = text != null ? text : "";
        this.language = language != null ? language : "";
        this.durationMs = durationMs;
        this.engine = engine != null ? engine : "";
    }

    /** 识别出的文本（可能为空串） */
    public String getText() {
        return text;
    }

    /** 服务端判定/使用的语言，未知时为空串 */
    public String getLanguage() {
        return language;
    }

    /** 服务端侧的音频时长（毫秒），未给出时为 0 */
    public long getDurationMs() {
        return durationMs;
    }

    /** 服务端实际使用的 ASR 引擎名（回显，未给出时为空串） */
    public String getEngine() {
        return engine;
    }

    /** 是否没有识别出任何内容（空白也算空） */
    public boolean isEmpty() {
        return text.trim().isEmpty();
    }
}

