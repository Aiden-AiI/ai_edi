package com.yt.ai.as2;

import com.yt.ai.auth.AdminAuthController;
import com.yt.ai.auth.AdminAuthSettings;
import com.yt.ai.auth.AdminSessionStore;
import com.yt.ai.config.As2Settings;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.governance.RbacService;
import com.yt.ai.types.enums.RbacRole;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 管理接口访问控制。
 *
 * <p>三条放行通道，按优先级：
 * <ol>
 *   <li><b>OA 登录会话</b>（HttpOnly Cookie）——生产主通道</li>
 *   <li><b>静态访问令牌</b>（Bearer）——机器调用与应急通道</li>
 *   <li><b>本机直连</b>——仅在既没配 OA、也没配令牌时生效，供本地开发</li>
 * </ol>
 * 登录接口本身不经过本过滤器。
 */
@Component
public class AdminAccessFilter extends OncePerRequestFilter {

    private final String token;
    private final AdminSessionStore sessions;
    private final boolean oaConfigured;
    private final boolean localAuthEnabled;
    private volatile RbacService rbac;
    private volatile com.yt.ai.auth.LocalAuthService localAuth;

    @Autowired
    public AdminAccessFilter(As2Settings settings, AdminAuthSettings auth, AdminSessionStore sessions,
                             Environment environment) {
        this.token = settings.getAdminToken() == null ? "" : settings.getAdminToken();
        this.sessions = sessions;
        this.oaConfigured = auth.configured();
        this.localAuthEnabled = auth.isLocalEnabled();
        // 生产既无 OA 也无令牌 = 管理接口裸奔（回环/同源都不是认证）。宁可不启动。
        if (environment.matchesProfiles("prod") && !oaConfigured) {
            if (token.isEmpty())
                throw new IllegalStateException("生产环境必须启用统一身份登录（EDI_OA_BASE_URL）或配置 EDI_AS2_ADMIN_TOKEN（至少 24 个字符）");
            if (token.length() < 24)
                throw new IllegalStateException("EDI_AS2_ADMIN_TOKEN 至少 24 个字符，否则永远无法通过认证");
        }
    }

    /** 兼容既有测试：只认令牌，不启用会话与本机放行之外的通道。 */
    public AdminAccessFilter(String token) {
        this.token = token == null ? "" : token;
        this.sessions = null;
        this.oaConfigured = false;
        this.localAuthEnabled = true;
    }

    @Autowired(required = false)
    public void attachRbac(RbacService rbac) {
        this.rbac = rbac;
    }

    @Autowired(required = false)
    public void attachLocalAuth(com.yt.ai.auth.LocalAuthService localAuth) {
        this.localAuth = localAuth;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest r) {
        String uri = r.getRequestURI();
        String context = r.getContextPath();
        // 仅匿名放行登录/注册/登出/自查身份，修改密码等操作仍须经过同源与会话校验。
        // 当 edi.auth.local.enabled=false 时，本地匿名入口不放行，进入 doFilterInternal 直接返回 403。
        if (uri.equals(context + "/api/admin/auth/login")
                || uri.equals(context + "/api/admin/auth/logout")
                || uri.equals(context + "/api/admin/auth/me")
                || uri.startsWith(context + "/api/admin/auth/dingtalk/")) {
            return true;
        }
        if (localAuthEnabled && isLocalAnonymousPath(uri, context)) {
            return true;
        }
        return !uri.startsWith(context + "/api/admin/");
    }

    private static boolean isLocalAnonymousPath(String uri, String context) {
        return uri.equals(context + "/api/admin/auth/local/login")
                || uri.equals(context + "/api/admin/auth/local/register")
                || uri.equals(context + "/api/admin/auth/local/register-invite");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest r, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        String uri = r.getRequestURI();
        String context = r.getContextPath();
        if (!localAuthEnabled && isLocalAnonymousPath(uri, context)) {
            response.setStatus(403);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\":\"8005\",\"info\":\"独立本地账号认证未启用\",\"data\":null}");
            return;
        }
        if (sameOrigin(r)) {
            var session = sessionValid(r);
            AdminPrincipal principal = authenticate(r, session);
            if (principal != null) {
                if (session != null
                        && com.yt.ai.auth.LocalAuthService.AUTH_SOURCE_LOCAL.equals(session.authSource())
                        && localAuth != null
                        && localAuth.mustChangePassword(principal.account())
                        && !uri.equals(context + "/api/admin/auth/local/change-password")) {
                    response.setStatus(403);
                    response.setContentType("application/json;charset=UTF-8");
                    response.getWriter().write("{\"code\":\"8006\",\"info\":\"首次登录或密码已重置，请先修改密码\",\"data\":null}");
                    return;
                }
                AdminPrincipalContext.set(principal);
                try {
                    chain.doFilter(r, response);
                } finally {
                    AdminPrincipalContext.clear();
                }
                return;
            }
        }
        response.setStatus(403);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":\"8002\",\"info\":\"未登录或无权访问管理接口；请登录或提供访问令牌\",\"data\":null}");
    }

    private AdminPrincipal authenticate(HttpServletRequest r, AdminSessionStore.Session session) {
        if (session != null) {
            return rbac != null
                    ? rbac.resolveSessionPrincipal(session.account(), session.displayName(), session.authSource())
                    : new AdminPrincipal(
                            RbacModels.DEFAULT_ORG_ID,
                            session.account(),
                            session.displayName(),
                            RbacRole.VIEWER,
                            Set.of(),
                            session.authSource());
        }
        if (tokenValid(r)) {
            return rbac != null
                    ? rbac.resolveTokenPrincipal()
                    : new AdminPrincipal(
                            RbacModels.DEFAULT_ORG_ID,
                            RbacService.TOKEN_ACCOUNT,
                            "API 访问令牌",
                            RbacRole.ADMIN,
                            Set.of("*"),
                            "BEARER_TOKEN");
        }
        if (localDevelopment(r)) {
            return rbac != null
                    ? rbac.localDevPrincipal()
                    : new AdminPrincipal(
                            RbacModels.DEFAULT_ORG_ID,
                            RbacService.LOCAL_DEV_ACCOUNT,
                            "本地开发直连",
                            RbacRole.ADMIN,
                            Set.of("*"),
                            "LOCAL_DEV");
        }
        return null;
    }

    private AdminSessionStore.Session sessionValid(HttpServletRequest r) {
        if (sessions == null) return null;
        return sessions.find(AdminAuthController.readToken(r)).orElse(null);
    }

    private boolean tokenValid(HttpServletRequest r) {
        if (token.length() < 24) return false;
        String supplied = r.getHeader("Authorization");
        return supplied != null && MessageDigest.isEqual(
                ("Bearer " + token).getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8));
    }

    /** 本地开发逃生舱：既没配 OA 也没配令牌时，才允许本机 + 本机 Host 直接访问。 */
    private boolean localDevelopment(HttpServletRequest r) {
        if (oaConfigured || !token.isEmpty()) return false;
        boolean directLoopback = isLoopback(r.getRemoteAddr())
                && r.getHeader("Forwarded") == null
                && r.getHeader("X-Forwarded-For") == null;
        // Host 校验防 DNS rebinding：否则攻击者把域名解析到 127.0.0.1 即可借浏览器读管理接口。
        return directLoopback && loopbackHost(requestedHost(r));
    }

    private static boolean isLoopback(String remoteAddr) {
        if (remoteAddr == null) return false;
        try {
            return InetAddress.getByName(remoteAddr).isLoopbackAddress();
        } catch (Exception unresolved) {
            return false;
        }
    }

    private static boolean sameOrigin(HttpServletRequest r) {
        String origin = r.getHeader("Origin");
        if (origin == null) return true;
        try {
            return URI.create(origin).getRawAuthority().equalsIgnoreCase(requestedHost(r));
        } catch (Exception malformed) {
            return false;
        }
    }

    /**
     * 请求声称的主机名：优先 Host 头，缺失时回退到容器解析出的 serverName
     * （容器本身也由 Host 头推导，因此不构成绕过；测试与内嵌容器常不带 Host 头）。
     */
    private static String requestedHost(HttpServletRequest r) {
        String host = r.getHeader("Host");
        return host == null || host.isBlank() ? r.getServerName() : host;
    }

    /** Host 头是否为本机名；带端口也要识别。 */
    private static boolean loopbackHost(String host) {
        if (host == null) return false;
        String name = host.trim().toLowerCase(Locale.ROOT);
        if (name.startsWith("[")) {
            int end = name.indexOf(']');
            if (end > 0) name = name.substring(1, end);
        } else {
            int colon = name.lastIndexOf(':');
            if (colon > 0) name = name.substring(0, colon);
        }
        return Set.of("localhost", "127.0.0.1", "::1", "0:0:0:0:0:0:0:1").contains(name);
    }
}
