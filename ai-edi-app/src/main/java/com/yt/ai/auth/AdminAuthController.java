package com.yt.ai.auth;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.yt.ai.api.response.Response;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.workflow.webhook.WebhookAccessPolicy;
import com.yt.ai.governance.AuditLogService;
import com.yt.ai.governance.RbacService;
import com.yt.ai.types.enums.ResponseCode;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理台登录：OA 校验账号密码，ai-edi 签发自己的 HttpOnly 会话 Cookie。
 *
 * <p>与 business-metrics 的做法不同——那边的登录只存在于前端路由守卫，后端接口
 * {@code permitAll}；这里是**服务端**校验，绕过前端也无法访问管理接口。
 */
@RestController
@RequestMapping("/api/admin/auth")
public class AdminAuthController {

    private static final Logger log = LoggerFactory.getLogger(AdminAuthController.class);

    public static final String COOKIE_NAME = "EDI_SESSION";

    private final OaIdentityProvider provider;
    private final AdminSessionStore sessions;
    private final AdminAuthSettings settings;
    private volatile RbacService rbac;

    public AdminAuthController(OaIdentityProvider provider, AdminSessionStore sessions, AdminAuthSettings settings) {
        this.provider = provider;
        this.sessions = sessions;
        this.settings = settings;
    }

    private volatile LocalAuthService localAuth;
    private volatile AuditLogService audit;
    private volatile AuthRateLimiter rateLimiter;

    @Autowired(required = false)
    public void attachRbac(RbacService rbac) {
        this.rbac = rbac;
    }

    @Autowired(required = false)
    public void attachLocalAuth(LocalAuthService localAuth) {
        this.localAuth = localAuth;
    }

    @Autowired(required = false)
    public void attachAudit(AuditLogService audit) {
        this.audit = audit;
    }

    @Autowired(required = false)
    public void attachRateLimiter(AuthRateLimiter rateLimiter) {
        this.rateLimiter = rateLimiter;
    }

    public record Login(String account, String password) {}

    public record View(
            String account,
            String displayName,
            Instant expiresAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) String role,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<String> partnerScopes,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<String> permissions,
            boolean mustChangePassword) {
        public View(String account, String displayName, Instant expiresAt) {
            this(account, displayName, expiresAt, null, null, null, false);
        }
        public View(
                String account,
                String displayName,
                Instant expiresAt,
                String role,
                List<String> partnerScopes,
                List<String> permissions) {
            this(account, displayName, expiresAt, role, partnerScopes, permissions, false);
        }
    }

    public record DingTalkCode(String authCode) {}

    @PostMapping("/login")
    public ResponseEntity<Response<View>> login(@RequestBody(required = false) Login body,
                                                HttpServletRequest request, HttpServletResponse response) {
        if (!settings.configured())
            return ResponseEntity.ok(fail(ResponseCode.ADMIN_AUTH_NOT_CONFIGURED, "未启用统一身份登录，请配置 EDI_OA_BASE_URL 或使用访问令牌"));

        String account = body == null ? "" : trim(body.account());
        String password = body == null ? "" : (body.password() == null ? "" : body.password());
        if (account.isEmpty() || password.isEmpty())
            return ResponseEntity.ok(fail(ResponseCode.ILLEGAL_PARAMETER, "请输入账号和密码"));

        String clientIp = clientOf(request, settings);
        if (rateLimiter != null && !rateLimiter.tryAcquire("OA_LOGIN", clientIp, account)) {
            auditAuth(account, "AUTH_OA_LOGIN", "remote=" + clientIp, "RATE_LIMITED");
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header("Retry-After", String.valueOf(rateLimiter.retryAfterSeconds()))
                    .body(fail(ResponseCode.ADMIN_AUTH_FAILED, "登录尝试过于频繁，请稍后再试"));
        }

        OaAuthClient.Identity identity;
        try {
            identity = provider.signIn(account, password);
        } catch (OaAuthClient.OaRejectedException rejected) {
            // 不回显 OA 原始文案：避免"账号不存在/密码错误"被用来枚举工号。
            log.warn("Admin OA sign-in rejected account={} remote={}", account, clientIp);
            auditAuth(account, "AUTH_OA_LOGIN", "remote=" + clientIp, "DENIED");
            return ResponseEntity.ok(fail(ResponseCode.ADMIN_AUTH_FAILED, rejectionMessage(rejected)));
        } catch (OaAuthClient.OaUnavailableException unavailable) {
            log.warn("Admin OA unavailable: {}", unavailable.getMessage());
            auditAuth(account, "AUTH_OA_LOGIN", "remote=" + clientIp + " unavailable", "FAILED");
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(fail(ResponseCode.ADMIN_AUTH_UNAVAILABLE, "统一身份认证服务暂不可用，请稍后重试；不要连续重试以免账号被锁定"));
        }

        auditAuth(identity.account(), "AUTH_OA_LOGIN", "remote=" + clientIp, "SUCCESS");
        return signedIn(identity, request, response);
    }

    @GetMapping("/dingtalk/client-id")
    public ResponseEntity<Response<String>> dingTalkClientId() {
        if (!settings.configured()) return ResponseEntity.ok(fail(ResponseCode.ADMIN_AUTH_NOT_CONFIGURED, "未启用统一身份登录"));
        try {
            return ResponseEntity.ok(ok(provider.dingTalkClientId()));
        } catch (OaAuthClient.OaUnavailableException unavailable) {
            log.warn("Admin OA DingTalk config unavailable: {}", unavailable.getMessage());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(fail(ResponseCode.ADMIN_AUTH_UNAVAILABLE, "暂时无法加载扫码登录，请使用账号密码登录"));
        }
    }

    @PostMapping("/dingtalk/login")
    public ResponseEntity<Response<View>> dingTalkLogin(@RequestBody(required = false) DingTalkCode body,
                                                         HttpServletRequest request, HttpServletResponse response) {
        if (!settings.configured()) return ResponseEntity.ok(fail(ResponseCode.ADMIN_AUTH_NOT_CONFIGURED, "未启用统一身份登录"));
        String code = body == null ? "" : trim(body.authCode());
        if (code.isEmpty()) return ResponseEntity.ok(fail(ResponseCode.ILLEGAL_PARAMETER, "缺少钉钉授权码"));
        String clientIp = clientOf(request, settings);
        if (rateLimiter != null && !rateLimiter.tryAcquire("DINGTALK_LOGIN", clientIp, null)) {
            auditAuth("dingtalk", "AUTH_DINGTALK_LOGIN", "remote=" + clientIp, "RATE_LIMITED");
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header("Retry-After", String.valueOf(rateLimiter.retryAfterSeconds()))
                    .body(fail(ResponseCode.ADMIN_AUTH_FAILED, "扫码登录尝试过于频繁，请稍后再试"));
        }
        try {
            var identity = provider.signInWithDingTalk(code);
            auditAuth(identity.account(), "AUTH_DINGTALK_LOGIN", "remote=" + clientIp, "SUCCESS");
            return signedIn(identity, request, response);
        } catch (OaAuthClient.OaRejectedException rejected) {
            auditAuth("dingtalk", "AUTH_DINGTALK_LOGIN", "remote=" + clientIp, "DENIED");
            return ResponseEntity.ok(fail(ResponseCode.ADMIN_AUTH_FAILED, "扫码授权未通过，请重新扫码"));
        } catch (OaAuthClient.OaUnavailableException unavailable) {
            log.warn("Admin OA DingTalk login unavailable: {}", unavailable.getMessage());
            auditAuth("dingtalk", "AUTH_DINGTALK_LOGIN", "remote=" + clientIp + " unavailable", "FAILED");
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(fail(ResponseCode.ADMIN_AUTH_UNAVAILABLE, "扫码登录暂不可用，请稍后重试"));
        }
    }

    private ResponseEntity<Response<View>> signedIn(OaAuthClient.Identity identity,
                                                      HttpServletRequest request, HttpServletResponse response) {
        String token = sessions.create(identity.account(), identity.displayName(), "OA_SESSION");
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(token, sessions.ttl().toSeconds()).toString());
        log.info("Admin session created account={} source=OA_SESSION remote={}", identity.account(), clientOf(request, settings));
        return ResponseEntity.ok(ok(viewOf(identity.account(), identity.displayName(),
                Instant.now().plus(sessions.ttl()), "OA_SESSION")));
    }

    @PostMapping("/logout")
    public Response<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        String rawToken = readToken(request);
        String account = sessions.find(rawToken).map(AdminSessionStore.Session::account).orElse("anonymous");
        sessions.revoke(rawToken);
        auditAuth(account, "AUTH_LOGOUT", "remote=" + clientOf(request, settings), "SUCCESS");
        response.addHeader(HttpHeaders.SET_COOKIE, cookie("", 0).toString());
        return ok(null);
    }

    @GetMapping("/me")
    public ResponseEntity<Response<View>> me(HttpServletRequest request) {
        var session = sessions.find(readToken(request));
        if (session.isPresent()) {
            var s = session.get();
            return ResponseEntity.ok(ok(viewOf(s.account(), s.displayName(), s.expiresAt(), s.authSource())));
        }
        // 未启用统一身份时明确告知前端"不需要登录"，避免把人卡在永远登不进去的页面。
        if (!settings.configured())
            return ResponseEntity.ok(fail(ResponseCode.ADMIN_AUTH_NOT_CONFIGURED, "未启用统一身份登录"));
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(fail(ResponseCode.ADMIN_AUTH_REQUIRED, "未登录或会话已过期"));
    }

    private View viewOf(String account, String displayName, Instant expiresAt, String authSource) {
        boolean mustChange = LocalAuthService.AUTH_SOURCE_LOCAL.equals(authSource)
                && localAuth != null
                && localAuth.mustChangePassword(account);
        if (rbac == null) {
            return new View(account, displayName, expiresAt, null, null, null, mustChange);
        }
        var principal = rbac.resolveSessionPrincipal(account, displayName, authSource);
        return new View(
                account,
                displayName,
                expiresAt,
                principal.role().name(),
                principal.partnerScopes().stream().sorted().toList(),
                rbac.permissions(principal.role()),
                mustChange);
    }

    private void auditAuth(String account, String action, String detail, String result) {
        if (audit == null) return;
        String cleanAccount = (account == null || account.isBlank()) ? "anonymous" : account.trim();
        var actor = new AdminPrincipal(RbacModels.DEFAULT_ORG_ID, cleanAccount, cleanAccount, null, java.util.Set.of(), "OA_SESSION");
        audit.record(actor, action, "AUTH", cleanAccount, "", "", detail, result);
    }

    public static String readToken(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        for (Cookie cookie : cookies)
            if (COOKIE_NAME.equals(cookie.getName())) return cookie.getValue();
        return null;
    }

    private ResponseCookie cookie(String value, long maxAgeSeconds) {
        return ResponseCookie.from(COOKIE_NAME, value)
                .httpOnly(true)
                .sameSite("Strict")
                .path("/")
                .secure(settings.isCookieSecure())
                .maxAge(maxAgeSeconds)
                .build();
    }

    private static String rejectionMessage(OaAuthClient.OaRejectedException rejected) {
        String message = rejected.getMessage() == null ? "" : rejected.getMessage();
        if (message.contains("锁定") || message.toLowerCase().contains("lock"))
            return "账号已被锁定，请联系 OA 管理员解锁";
        return "OA 未接受账号或密码。请确认工号、密码及当前连接的 OA 环境（测试/正式）；连续错误 5 次将锁定账号";
    }

    public static String clientOf(HttpServletRequest request, AdminAuthSettings settings) {
        if (request == null) {
            return "unknown";
        }
        String remote = request.getRemoteAddr();
        if (settings == null || remote == null) {
            return remote == null ? "unknown" : remote;
        }
        try {
            return WebhookAccessPolicy.clientIp(remote, request.getHeader("X-Forwarded-For"), settings.trustedProxyList());
        } catch (IllegalArgumentException malformed) {
            return remote;
        }
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static <T> Response<T> ok(T value) {
        return new Response<>(ResponseCode.SUCCESS.getCode(), ResponseCode.SUCCESS.getInfo(), value);
    }

    private static <T> Response<T> fail(ResponseCode code, String message) {
        return new Response<>(code.getCode(), message, null);
    }
}
