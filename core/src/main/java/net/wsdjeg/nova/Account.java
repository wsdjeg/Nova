package net.wsdjeg.nova;

import java.util.UUID;

import net.wsdjeg.nova.core.AccountTagColors;

/**
 * 账号模型类
 * 支持多服务器账号管理
 *
 * 地址（host / port / scheme）：
 * - host 只存裸主机（不含 scheme、不含路径、不含端口）；
 * - port 决定默认协议（443 -> https，其余 http），这是历史约定；
 * - scheme 只在用户显式写了协议时非空（例如 https 跑在 8443），此时它优先于
 *   端口反推，{@link #getUrl()} 不会再无条件补一个 http:// 出来。
 * 解析 / 拼装统一走 {@link ServerAddress}，两端（Android / 桌面）规则一致。
 *
 * enabled（启用 / 禁用）：
 * - 禁用后该账号不参与会话列表聚合，也不再被自动刷新去请求（离线服务器不会再
 *   让 5 秒一轮的刷新一直超时）；
 * - 本地会话不会被删除（禁用 ≠ 删除），重新启用后照常出现；
 * - 默认（当前）账号必须是启用状态：禁用当前账号时默认账号会交给第一个仍启用
 *   的账号（见 AccountStore#setAccountEnabled）。
 */
public class Account {
    private String id;          // 唯一标识
    private String name;        // 显示名称
    private String host;        // 服务器地址（不含端口）
    private int port;           // 服务器端口
    private String scheme;      // 显式协议（http / https），null = 按端口反推
    private String apiKey;      // API密钥（可选）
    private boolean isDefault;  // 是否为默认账号
    private long createdAt;     // 创建时间
    private long lastUsedAt;    // 最后使用时间
    private int colorIndex;     // 颜色索引，-1表示使用全局设置
    private boolean enabled;    // 是否启用（老数据缺省为启用）

    public Account() {
        this.id = UUID.randomUUID().toString();
        this.createdAt = System.currentTimeMillis();
        this.lastUsedAt = System.currentTimeMillis();
        this.port = ServerAddress.PORT_DEFAULT;  // 默认端口
        this.colorIndex = -1;  // 默认使用全局设置
        this.enabled = true;   // 新账号默认启用
    }

    public Account(String name, String host, int port) {
        this();
        this.name = name;
        this.host = host;
        this.port = port;
    }

    public Account(String name, String host, int port, String apiKey) {
        this(name, host, port);
        this.apiKey = apiKey;
    }

    // 兼容旧代码的构造函数
    public Account(String name, String url) {
        this();
        this.name = name;
        // 解析 URL 提取 host 和 port
        parseUrl(url);
    }

    public Account(String name, String url, String apiKey) {
        this(name, url);
        this.apiKey = apiKey;
    }

    /**
     * 解析 URL 提取 host / port / scheme
     *
     * 这里必须剥掉用户误填的 scheme（否则保存后拼出
     * {@code https://https://host}），同时把协议留在 scheme 字段里，
     * 而不是把它丢掉再由端口猜一个 http 回来。
     */
    private void parseUrl(String url) {
        if (url == null || url.isEmpty()) {
            this.host = "";
            this.port = ServerAddress.PORT_DEFAULT;
            this.scheme = null;
            return;
        }

        try {
            // 旧实现：地址里既没 scheme 也没端口时端口按 80（http）算，
            // 这里用 PORT_HTTP 当兜底，老数据的目标地址不会被悄悄改掉
            ServerAddress address = ServerAddress.parseUrl(url, ServerAddress.PORT_HTTP);
            this.host = address.getHost();
            this.port = address.getPort();
            this.scheme = address.getScheme();
        } catch (Exception e) {
            // 端口非法等异常输入：原样留下主机（已剥掉 scheme），端口回落默认
            this.host = ServerAddress.normalizeHost(url);
            this.port = ServerAddress.PORT_HTTP;
            this.scheme = null;
        }
    }

    // Getters
    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getHost() {
        return host;
    }

    public int getPort() {
        return port;
    }

    /**
     * 显式协议（http / https）
     *
     * @return 用户显式写过协议时返回它，否则 null（按端口反推）
     */
    public String getScheme() {
        return ServerAddress.normalizeScheme(scheme);
    }

    /**
     * 获取完整URL（兼容旧代码）
     *
     * 协议取显式 scheme，其次按端口反推（443 -> https），端口为协议默认端口时
     * 不写进 URL（443 不再拼成 {@code https://host:443}）。
     */
    public String getUrl() {
        if (host == null || host.isEmpty()) {
            return "";
        }
        return ServerAddress.format(host, port, scheme);
    }

    public String getApiKey() {
        return apiKey;
    }

    /**
     * 是否为默认账号
     */
    public boolean isDefault() {
        return isDefault;
    }
    
    /**
     * 兼旧代码的别名方法
     */
    public boolean isActive() {
        return isDefault();
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public long getLastUsedAt() {
        return lastUsedAt;
    }

    /**
     * 账号是否启用
     *
     * 禁用只是「不参与会话聚合 / 不被自动刷新请求」，本地会话与其它页面
     * （回收站 / 用量统计 / 服务端日志）都不受影响。
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * 获取颜色索引
     * @return 颜色索引，-1表示使用全局设置
     */
    public int getColorIndex() {
        return colorIndex;
    }

    /**
     * 是否使用自定义颜色
     */
    public boolean hasCustomColor() {
        return colorIndex >= 0 && colorIndex < AccountTagColors.COLORS.length;
    }

    // Setters
    public void setId(String id) {
        this.id = id;
    }

    public void setName(String name) {
        this.name = name;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public void setPort(int port) {
        this.port = port;
    }

    /**
     * 设置显式协议
     *
     * 只接受 http / https（大小写不敏感），其余值（含 null / 空串）等于
     * 「不指定」，由端口反推协议。
     */
    public void setScheme(String scheme) {
        this.scheme = ServerAddress.normalizeScheme(scheme);
    }

    /**
     * 设置URL（兼容旧代码）
     */
    public void setUrl(String url) {
        parseUrl(url);
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    /**
     * 设置是否为默认账号
     */
    public void setDefault(boolean isDefault) {
        this.isDefault = isDefault;
    }
    
    /**
     * 兼旧代码的别名方法
     */
    public void setActive(boolean active) {
        setDefault(active);
    }

    public void setCreatedAt(long createdAt) {
        this.createdAt = createdAt;
    }

    public void setLastUsedAt(long lastUsedAt) {
        this.lastUsedAt = lastUsedAt;
    }

    /**
     * 设置账号启用 / 禁用
     *
     * 这里只改标记本身：默认账号的交接需要看整个账号列表，放在
     * AccountStore#setAccountEnabled 里做。
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * 设置颜色索引
     * @param colorIndex 颜色索引，-1表示使用全局设置
     */
    public void setColorIndex(int colorIndex) {
        this.colorIndex = colorIndex;
    }

    /**
     * 更新最后使用时间
     */
    public void updateLastUsed() {
        this.lastUsedAt = System.currentTimeMillis();
    }

    /**
     * 获取显示名称（如果为空则返回 host:port）
     */
    public String getDisplayName() {
        if (name != null && !name.isEmpty()) {
            return name;
        }
        if (port == 80 || port == 443) {
            return host;
        }
        return host + ":" + port;
    }

    @Override
    public String toString() {
        return "Account{" +
                "id='" + id + '\'' +
                ", name='" + name + '\'' +
                ", host='" + host + '\'' +
                ", port=" + port +
                ", scheme='" + scheme + '\'' +
                ", colorIndex=" + colorIndex +
                ", isDefault=" + isDefault +
                ", enabled=" + enabled +
                '}';
    }
}

