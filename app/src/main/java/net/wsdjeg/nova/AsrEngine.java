package net.wsdjeg.nova;

import org.json.JSONObject;

/**
 * 一个服务端 ASR 引擎条目（GET /asr → engines[]）
 *
 * 对应 chat.nvim 的 chat.asr.engines() 输出：
 * { "name": "deepseek", "display_name": "DeepSeek", "available": true,
 *   "reason": null, "is_default": true }
 *
 * name 是主键（POST /asr?engine= 与 PUT /session/:id/asr 都用它），
 * display_name 只影响渲染，缺省回退到 name。
 *
 * available=false 表示该引擎在本机没配好（缺 api_key / 缺可执行文件等），
 * 服务端会在 reason 里给出原因。客户端仍允许选中它（会话可能就是要
 * 固定到这个引擎），真正调用时服务端会以 503 + 该 reason 回答。
 */
public class AsrEngine {

    private final String name;
    private final String displayName;
    private final boolean available;
    private final String reason;
    private final boolean isDefault;

    public AsrEngine(String name, String displayName, boolean available,
                     String reason, boolean isDefault) {
        this.name = name != null ? name : "";
        this.displayName = displayName != null ? displayName : "";
        this.available = available;
        this.reason = reason != null ? reason : "";
        this.isDefault = isDefault;
    }

    /** 引擎名：请求参数与 JSON 字段都用它 */
    public String getName() {
        return name;
    }

    /** 展示名：服务端未声明时回退到引擎名 */
    public String getDisplayName() {
        if (displayName != null && !displayName.isEmpty()) {
            return displayName;
        }
        return name;
    }

    /** 该引擎在本机是否可用（缺配置时为 false） */
    public boolean isAvailable() {
        return available;
    }

    /** 不可用原因（可用时为空串） */
    public String getReason() {
        return reason;
    }

    /** 是否为服务端配置的默认引擎（asr.engine） */
    public boolean isDefault() {
        return isDefault;
    }

    public static AsrEngine fromJson(JSONObject json) {
        if (json == null) {
            return new AsrEngine("", "", false, "", false);
        }
        return new AsrEngine(
                json.optString("name", ""),
                json.optString("display_name", ""),
                json.optBoolean("available", false),
                json.optString("reason", ""),
                json.optBoolean("is_default", false));
    }
}

