package net.wsdjeg.nova;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 服务商信息
 *
 * 对应 GET /providers 响应中的一条记录：
 * { "name": "minimax_m_plan", "display_name": "MiniMax M Plan", "models": [...] }
 *
 * name（模块名）是所有接口的主键：保存在会话里、作为 api_key / key rotation /
 * quota 缓存的键、作为 PUT /session/:id/provider 的取值。display_name 只影响
 * 渲染层，服务端未声明（空值或非字符串）时回退到模块名。
 */
public class Provider {
    /** provider 模块名：所有接口的主键，不能用展示名替代 */
    public String name;
    /** 展示名（服务端可选声明），空表示回退到模块名 */
    public String displayName;
    public List<String> models;

    public Provider(String name, List<String> models) {
        this(name, "", models);
    }

    public Provider(String name, String displayName, List<String> models) {
        this.name = name;
        this.displayName = displayName != null ? displayName : "";
        this.models = models;
    }

    /**
     * 展示名：服务端声明了 display_name 时使用它，否则回退到模块名
     */
    public String getDisplayName() {
        if (displayName != null && !displayName.isEmpty()) {
            return displayName;
        }
        return name != null ? name : "";
    }

    /**
     * 把 provider 列表压缩成 "模块名 -> 展示名" 的映射，供渲染层查表替换
     *
     * 只保留真正声明了展示名且与模块名不同的条目：没有展示名时不写入，渲染层
     * 查不到就自然回退到模块名，因此映射可以保持很小、持久化也不会膨胀。
     */
    public static Map<String, String> toDisplayNameMap(List<Provider> providers) {
        Map<String, String> map = new HashMap<>();
        if (providers == null) {
            return map;
        }
        for (Provider provider : providers) {
            if (provider == null || provider.name == null || provider.name.isEmpty()) {
                continue;
            }
            String label = provider.getDisplayName();
            if (label != null && !label.isEmpty() && !label.equals(provider.name)) {
                map.put(provider.name, label);
            }
        }
        return map;
    }
}

