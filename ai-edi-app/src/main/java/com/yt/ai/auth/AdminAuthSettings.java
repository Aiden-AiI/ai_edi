package com.yt.ai.auth;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** 公司 OA（统一身份）接入配置。未启用时管理接口维持既有本机/令牌方式。 */
@Data
@Component
@ConfigurationProperties(prefix = "edi.auth")
public class AdminAuthSettings {

    /** 总开关；关闭时 /api/admin/auth/login 返回"未启用"。 */
    private boolean enabled = false;

    /** 例如 https://ytoms-api.cht-group.net ；为空视为未配置。 */
    private String oaBaseUrl = "";

    private int connectTimeoutMs = 5000;

    private int readTimeoutMs = 10000;

    /** 登录后再调 OA 复核一次，确认签名有效。 */
    private boolean recheckEnabled = true;

    /** 会话有效期（分钟），默认 8 小时。 */
    private int sessionTtlMinutes = 480;

    private int maxSessions = 5000;

    /**
     * OA 约定的口令加盐值：loginpw = md5(cryptKey + password + cryptKey)。
     * 默认值与 OA 既有实现一致；该方案只是静态盐 MD5，等同于明文口令，切勿记录 loginpw。
     */
    private String cryptKey = "%^&*f1l5ds%3#cx";

    /** TLS 在 nginx 终止时 request.isSecure() 为 false，需显式开启 Secure Cookie。 */
    private boolean cookieSecure = false;

    public boolean configured() {
        return enabled && oaBaseUrl != null && !oaBaseUrl.isBlank();
    }
}
