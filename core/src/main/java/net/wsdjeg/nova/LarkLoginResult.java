package net.wsdjeg.nova;

/**
 * 飞书（Lark）用户授权状态结果
 * 对应 GET /lark/login/status 返回的 JSON
 *
 * 与微信不同（二维码 + 手机确认），飞书的授权确认发生在飞书站点上：
 * 服务端返回的是 authorize_url（而不是二维码），用户打开链接同意后，
 * 客户端再通过 POST /lark/login/code 把回调里的 code 交回服务端。
 */
public class LarkLoginResult {
    /** 状态：wait, exchanging, confirmed, failed, connected, config_error */
    public String status = "";
    /** 消息（部分状态会带上服务端的可读文案） */
    public String message = "";
    /** 授权链接（wait / exchanging / confirmed 时返回），有效期 5 分钟 */
    public String authorizeUrl = "";
    /** 本次授权请求的 scope 列表 */
    public String scope = "";
    /** 本次流程使用的回调地址 */
    public String redirectUri = "";
    /** 流程启动时间（unix 毫秒） */
    public long startedAt = 0;
    /** authorize_url 是否仍在有效期内；false 时下一次 status 轮询会换发新的链接 */
    public boolean isFresh = false;
    /** 是否存有 access_token（connected 时返回） */
    public boolean hasAccessToken = false;
    /** access_token 剩余有效期（秒，connected 时返回） */
    public long expiresIn = 0;
    /** refresh_token 剩余有效期（秒，connected 时返回） */
    public long refreshExpiresIn = 0;
    /** 服务端保存授权的文件路径（connected 时返回） */
    public String path = "";
    /** 错误原因（failed / config_error 时返回） */
    public String error = "";

    public boolean isWaiting() {
        return "wait".equals(status);
    }

    public boolean isExchanging() {
        return "exchanging".equals(status);
    }

    public boolean isConfirmed() {
        return "confirmed".equals(status);
    }

    public boolean isFailed() {
        return "failed".equals(status);
    }

    public boolean isConnected() {
        return "connected".equals(status);
    }

    public boolean isConfigError() {
        return "config_error".equals(status);
    }
}

