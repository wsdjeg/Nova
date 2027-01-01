package net.wsdjeg.nova;

import java.util.Locale;

/**
 * 服务器地址解析 / 格式化（host / port / scheme）
 *
 * Nova 的账号只存 host + port，协议按端口反推（443 -> https、80 -> http，
 * 其余 http）。这个约定有两个坑，都跟「用户在地址栏里写了什么」有关：
 *
 * 1. 用户在「服务器地址」里写了 scheme（{@code https://chat.example.com}）。
 *    保存后 host 里带着 scheme，拼 URL 时又补一次协议，变成
 *    {@code https://https://chat.example.com}，从此一直连不上；
 *    「测试连接」那一步自己会剥前缀，所以测试能通过，更容易误判。
 * 2. 端口留空落回 8080（http），想走 https 的人并不知道必须填 443。
 *
 * 这里把「用户输入 -> (host, port, scheme)」的解析集中到一处：
 * - 输入的 scheme 会被识别并保留（{@link Account#setScheme(String)}），不再丢；
 * - 端口留空时按 scheme 取默认（https -> 443、http -> 80），两者都没有才 8080；
 * - host 只保留裸域名 / IP（不含 scheme、路径、端口），旧数据里的写法会被剥掉；
 * - host 里带 {@code :port} 也能被识别（{@code example.com:8443}）。
 *
 * Android 端 {@code AccountEditActivity}、桌面端 {@code AccountEditorPane} 与
 * {@link Account} / {@code AccountStore} 都走这里，两端解析规则必须一致：
 * 账号保存下来的 (host, port, scheme) 决定了两台客户端连哪里。
 */
public final class ServerAddress {

    /** 裸主机（既没写 scheme 也没写端口）时的默认端口 */
    public static final int PORT_DEFAULT = 8080;
    public static final int PORT_HTTP = 80;
    public static final int PORT_HTTPS = 443;

    public static final String SCHEME_HTTP = "http";
    public static final String SCHEME_HTTPS = "https";

    private final String host;
    private final int port;
    private final String scheme;

    public ServerAddress(String host, int port, String scheme) {
        this.host = host == null ? "" : host.trim();
        this.port = normalizePort(port);
        this.scheme = normalizeScheme(scheme);
    }

    public String getHost() {
        return host;
    }

    public int getPort() {
        return port;
    }

    /**
     * 输入里显式写出的协议；没写时为 null（由端口反推）
     */
    public String getScheme() {
        return scheme;
    }

    /**
     * 实际会用的协议：显式协议优先，否则按端口反推
     */
    public String getEffectiveScheme() {
        return effectiveScheme(scheme, port);
    }

    /**
     * 拼出最后请求用的 baseUrl
     */
    public String getUrl() {
        return format(host, port, scheme);
    }

    @Override
    public String toString() {
        return "ServerAddress{host='" + host + "', port=" + port + ", scheme=" + scheme + '}';
    }

    // ==================== 解析 ====================

    /**
     * 解析编辑页的「服务器地址 + 端口」两个输入框
     *
     * 端口框非空时优先生效；否则取地址里的 {@code :port}；
     * 都没有时按 scheme 取默认（https 443 / http 80），裸主机为 8080。
     *
     * @throws IllegalArgumentException 端口不是 1-65535 的数字
     */
    public static ServerAddress parse(String hostInput, String portInput) {
        Dissected parts = dissect(hostInput);

        int port;
        if (portInput != null && !portInput.trim().isEmpty()) {
            port = parsePort(portInput.trim());
        } else if (parts.portText != null) {
            port = parsePort(parts.portText);
        } else {
            port = defaultPortForScheme(parts.scheme);
        }
        return new ServerAddress(parts.host, port, parts.scheme);
    }

    /**
     * 解析一条完整 URL 或旧数据里的 host 字段
     *
     * 与 {@link #parse(String, String)} 的区别只在「既没写 scheme 也没写端口」时：
     * 那种情况沿用调用方的端口（fallbackPort），而不是落回 8080 ——
     * 旧数据里 {@code host} 干净、端口在另一个字段里，不能被覆盖掉。
     *
     * @param rawUrl       带 scheme / 路径 / 端口的地址，或裸主机
     * @param fallbackPort 地址里没有端口时使用的端口
     * @throws IllegalArgumentException 端口不是 1-65535 的数字
     */
    public static ServerAddress parseUrl(String rawUrl, int fallbackPort) {
        Dissected parts = dissect(rawUrl);

        int port;
        if (parts.portText != null) {
            port = parsePort(parts.portText);
        } else if (parts.scheme != null) {
            port = defaultPortForScheme(parts.scheme);
        } else {
            port = fallbackPort;
        }
        return new ServerAddress(parts.host, port, parts.scheme);
    }

    /**
     * 只剥掉 scheme 与路径，留下主机（含可能的 {@code :port}）
     *
     * 供不需要完整解析的场景使用（例如账号显示名 / 旧数据兜底）。
     */
    public static String normalizeHost(String raw) {
        return dissect(raw).host;
    }

    /**
     * 修复已经存坏的 (host, port)：旧版本把用户输入的 scheme 原样存进了 host 字段
     *
     * 已经落盘的数据里 host 可能是 {@code https://chat.example.com}（用户照抄了地址栏），
     * 拼出来就是 {@code https://https://chat.example.com}，一直连不上。这里把 scheme
     * 从 host 里剥出来放进 scheme 字段，端口按「用户到底写没写过端口」来判断：
     *
     * - host 里写了 {@code :port}：以它为准（那是用户显式写的端口）；
     * - host 里只有 scheme，且已存端口恰好是 8080、scheme 是 https：改成 443。
     *   8080 是旧版端口输入框**预填**的默认值（不是用户敲进去的），而
     *   {@code https://host} + 8080 这个组合几乎不可能是用户的意图 —— 域名走
     *   https 就是 443；
     * - 其余情况端口一律不动：{@code http://host} + 8080 很可能是用户真实的
     *   选择（chat.nvim 的默认端口正是 8080），改端口会把一个「能连」的账号
     *   修坏，这比留一个「要手动改一次」的账号严重得多；
     * - host 干净（既没 scheme 也没端口）：原样返回，端口与 scheme 都不动。
     *
     * @param rawHost        已保存的 host 字段
     * @param savedPort      已保存的端口
     * @param savedScheme    已保存的 scheme（老数据没有该字段时为 null）
     */
    public static ServerAddress repairSaved(String rawHost, int savedPort, String savedScheme) {
        Dissected parts = dissect(rawHost);
        String scheme = parts.scheme != null ? parts.scheme : normalizeScheme(savedScheme);

        if (parts.portText == null) {
            int port = savedPort;
            if (SCHEME_HTTPS.equals(parts.scheme) && savedPort == PORT_DEFAULT) {
                port = PORT_HTTPS;
            }
            return new ServerAddress(parts.host, port, scheme);
        }

        int port;
        try {
            port = parsePort(parts.portText);
        } catch (IllegalArgumentException e) {
            // 地址里那一段根本不是端口（例如 host 里带了奇怪的后缀）：丢掉它
            port = savedPort;
        }
        return new ServerAddress(parts.host, port, scheme);
    }

    /**
     * 编辑页「服务器地址」输入框里应该显示的内容
     *
     * 只有「显式协议与端口反推出的协议不同」时才把 scheme 显示回去
     * （例如 https 跑在 8443），否则保持裸域名 —— 这是绝大多数账号的形态，
     * 而显示回去的 scheme 会被 {@link #parse(String, String)} 原样识别，
     * 编辑保存一轮不会丢协议。
     */
    public static String displayHost(String host, String scheme, int port) {
        if (host == null || host.trim().isEmpty()) {
            return "";
        }
        String explicit = normalizeScheme(scheme);
        if (explicit != null && !explicit.equals(defaultSchemeFor(port))) {
            return explicit + "://" + host;
        }
        return host;
    }

    // ==================== 协议 / 端口 ====================

    /** 端口反推出的协议：443 -> https，其余 http */
    public static String defaultSchemeFor(int port) {
        return port == PORT_HTTPS ? SCHEME_HTTPS : SCHEME_HTTP;
    }

    /** 协议对应的默认端口：https -> 443，http -> 80 */
    public static int defaultPortForScheme(String scheme) {
        if (SCHEME_HTTPS.equals(scheme)) {
            return PORT_HTTPS;
        }
        if (SCHEME_HTTP.equals(scheme)) {
            return PORT_HTTP;
        }
        return PORT_DEFAULT;
    }

    /** 显式协议合法就返回它，否则按端口反推 */
    public static String effectiveScheme(String explicitScheme, int port) {
        String normalized = normalizeScheme(explicitScheme);
        return normalized != null ? normalized : defaultSchemeFor(port);
    }

    /** 只接受 http / https，其余（含空串）一律视为「未指定」 */
    public static String normalizeScheme(String scheme) {
        if (scheme == null) {
            return null;
        }
        String lower = scheme.trim().toLowerCase(Locale.ROOT);
        if (SCHEME_HTTP.equals(lower) || SCHEME_HTTPS.equals(lower)) {
            return lower;
        }
        return null;
    }

    /** 端口非法（<= 0）时落回默认端口 */
    public static int normalizePort(int port) {
        return port > 0 && port <= 65535 ? port : PORT_DEFAULT;
    }

    /**
     * 规范化一条已经拼好的 baseUrl
     *
     * 用于那些只拿到「最终地址」的静态入口（{@code ServerApi.testConnection} /
     * {@code ProviderApi.getProviders}）：补上缺的协议、去掉路径与末尾斜杠、
     * 顺手收敛重复的 {@code https://https://}（旧版本保存下来的坏地址）。
     * 协议一定保留原样 —— 绝不会把 https 改写成 http。
     */
    public static String normalizeBaseUrl(String rawUrl) {
        if (rawUrl == null) {
            return "";
        }
        String text = rawUrl.trim();
        if (text.isEmpty()) {
            return "";
        }

        // 收敛重复的 scheme：https://https://host -> https://host
        // 取**最后一个**才是用户真正写的那个：坏地址是「拼接时在前面多加一层」
        // 造出来的（外层 http:// 由端口反推，内层才是 host 里带进来的原文），
        // 取第一个会把用户的 https 换成 http。
        String scheme = null;
        while (true) {
            int index = text.indexOf("://");
            if (index <= 0) {
                break;
            }
            String head = text.substring(0, index).trim().toLowerCase(Locale.ROOT);
            if (!SCHEME_HTTP.equals(head) && !SCHEME_HTTPS.equals(head)) {
                break;
            }
            scheme = head;
            text = text.substring(index + 3);
        }

        // 路径原样保留（反向代理挂在子路径上的部署），末尾斜杠去掉
        String path = "";
        int firstSlash = text.indexOf('/');
        if (firstSlash >= 0) {
            path = text.substring(firstSlash);
            text = text.substring(0, firstSlash);
        }
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }

        Dissected parts = dissect(text);
        if (parts.host.isEmpty()) {
            return "";
        }
        String effective = parts.scheme != null ? parts.scheme
                : (scheme != null ? scheme : SCHEME_HTTP);

        int port;
        if (parts.portText != null) {
            try {
                port = parsePort(parts.portText);
            } catch (IllegalArgumentException e) {
                // 端口段不是数字（地址里带了奇怪的后缀）：退回协议默认端口
                port = defaultPortForScheme(effective);
            }
        } else {
            port = defaultPortForScheme(effective);
        }
        return format(parts.host, port, effective) + path;
    }

    /**
     * 拼 URL
     *
     * 协议默认端口（http 80 / https 443）不写进 URL，其余带 {@code :port}。
     */
    public static String format(String host, int port, String scheme) {
        if (host == null || host.trim().isEmpty()) {
            return "";
        }
        String h = host.trim();
        int p = normalizePort(port);
        String s = effectiveScheme(scheme, p);
        boolean defaultPort = (SCHEME_HTTPS.equals(s) && p == PORT_HTTPS)
                || (SCHEME_HTTP.equals(s) && p == PORT_HTTP);
        return defaultPort ? s + "://" + h : s + "://" + h + ":" + p;
    }

    // ==================== 内部实现 ====================

    private static int parsePort(String text) {
        int port;
        try {
            port = Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid port: " + text);
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("port out of range: " + text);
        }
        return port;
    }

    private static final class Dissected {
        String host;
        String portText;
        String scheme;
    }

    /**
     * 拆分 {@code scheme://host:port/path} 形态的输入
     *
     * 只做一趟扫描，不做校验（非法端口留给 {@link #parsePort(String)} 抛）。
     */
    private static Dissected dissect(String raw) {
        Dissected result = new Dissected();
        String text = raw == null ? "" : raw.trim();

        int schemeIndex = text.indexOf("://");
        if (schemeIndex >= 0) {
            String head = text.substring(0, schemeIndex).trim().toLowerCase(Locale.ROOT);
            if (SCHEME_HTTP.equals(head) || SCHEME_HTTPS.equals(head)) {
                result.scheme = head;
            }
            text = text.substring(schemeIndex + 3);
        }

        int slash = text.indexOf('/');
        if (slash >= 0) {
            text = text.substring(0, slash);
        }
        text = text.trim();

        String hostOnly = text;
        String portText = null;
        if (text.startsWith("[")) {
            // IPv6 字面量：[::1] 或 [::1]:8080
            int close = text.indexOf(']');
            if (close > 0) {
                hostOnly = text.substring(0, close + 1);
                String rest = text.substring(close + 1).trim();
                if (rest.startsWith(":")) {
                    portText = rest.substring(1).trim();
                }
            }
        } else {
            int first = text.indexOf(':');
            if (first > 0 && first == text.lastIndexOf(':')) {
                // 只有一个冒号 -> host:port；多个冒号是裸 IPv6，原样当主机
                hostOnly = text.substring(0, first);
                portText = text.substring(first + 1).trim();
            }
        }

        if (portText != null && portText.isEmpty()) {
            portText = null;
        }
        result.host = hostOnly.trim();
        result.portText = portText;
        return result;
    }
}

