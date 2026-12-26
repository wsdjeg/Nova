package net.wsdjeg.nova;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 服务端语音识别能力清单（GET /asr 的响应）
 *
 * 对应 chat.nvim 响应：
 * {
 *   "engines": [ { "name": "deepseek", "display_name": "DeepSeek",
 *                  "available": true, "reason": null, "is_default": true }, ... ],
 *   "default": "deepseek",
 *   "engine_override": true,
 *   "max_bytes": 26214400,
 *   "default_language": "zh"
 * }
 *
 * engine_override 是**能力标志**：旧服务端整个 GET /asr 是 404，新服务端但
 * 不支持 ?engine= 时该字段缺失/false。Nova 用它决定「每会话 ASR 引擎选择器」
 * 是否可用，不靠猜。
 *
 * 该接口只用于「选引擎」：不暴露 asr.model（whisper_cpp 的 model 是文件路径，
 * 开放给请求方等于任意文件读）。
 */
public class AsrCapabilities {

    private final List<AsrEngine> engines;
    private final String defaultEngine;
    private final boolean engineOverride;
    private final long maxBytes;
    private final String defaultLanguage;

    public AsrCapabilities(List<AsrEngine> engines, String defaultEngine, boolean engineOverride,
                           long maxBytes, String defaultLanguage) {
        this.engines = engines != null
                ? Collections.unmodifiableList(new ArrayList<>(engines))
                : Collections.emptyList();
        this.defaultEngine = defaultEngine != null ? defaultEngine : "";
        this.engineOverride = engineOverride;
        this.maxBytes = maxBytes;
        this.defaultLanguage = defaultLanguage != null ? defaultLanguage : "";
    }

    /** 服务端已安装的 ASR 引擎清单（服务端顺序） */
    public List<AsrEngine> getEngines() {
        return engines;
    }

    /** 服务端配置的默认引擎（asr.engine），可能为空串 */
    public String getDefaultEngine() {
        return defaultEngine;
    }

    /** 服务端是否支持 POST /asr?engine=（false 时不要显示引擎选择器） */
    public boolean isEngineOverride() {
        return engineOverride;
    }

    /** 服务端接受的音频大小上限（字节），未给出时为 0 */
    public long getMaxBytes() {
        return maxBytes;
    }

    /** 服务端默认识别语言（如 "zh"），未给出时为空串 */
    public String getDefaultLanguage() {
        return defaultLanguage;
    }

    /** 引擎名是否在清单里 */
    public boolean containsEngine(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        for (AsrEngine engine : engines) {
            if (name.equals(engine.getName())) {
                return true;
            }
        }
        return false;
    }

    /** 按引擎名查条目，找不到返回 null */
    public AsrEngine findEngine(String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        for (AsrEngine engine : engines) {
            if (name.equals(engine.getName())) {
                return engine;
            }
        }
        return null;
    }

    /** 渲染用：引擎展示名（找不到时原样返回 name） */
    public String displayName(String name) {
        AsrEngine engine = findEngine(name);
        if (engine != null) {
            return engine.getDisplayName();
        }
        return name != null ? name : "";
    }
}

