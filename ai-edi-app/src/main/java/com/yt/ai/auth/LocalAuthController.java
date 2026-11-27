package com.yt.ai.auth;

import com.yt.ai.api.response.Response;
import com.yt.ai.types.enums.RbacRole;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.AuthInviteRecord;
import com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.AuthUserRecord;
import com.yt.ai.governance.RbacService;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 独立本地账号认证与管理控制器。 */
@RestController
public class LocalAuthController {

    private final LocalAuthService service;
    private final AdminSessionStore sessions;
    private final AdminAuthSettings settings;
    private final RbacService rbac;

    public LocalAuthController(
            LocalAuthService service,
            AdminSessionStore sessions,
            AdminAuthSettings settings,
            RbacService rbac) {
        this.service = service;
        this.sessions = sessions;
        this.settings = settings;
        this.rbac = rbac;
    }

    public record RegisterRequest(String account, String password, String displayName, String email, String inviteCode) {}
    public record LoginRequest(String account, String password) {}
    public record ChangePasswordRequest(String oldPassword, String newPassword) {}
    public record ApproveRequest(RbacRole role, List<String> partnerScopes) {}
    public record StatusRequest(String status) {}
    public record ResetPasswordRequest(String temporaryPassword) {}
    public record InviteRequest(RbacRole role, List<String> partnerScopes, int maxUses, int ttlHours) {}

    @PostMapping("/api/admin/auth/local/register")
    public Response<AuthUserRecord> register(@RequestBody RegisterRequest body) {
        return ok(service.register(body.account(), body.password(), body.displayName(), body.email()));
    }

    @PostMapping("/api/admin/auth/local/register-invite")
    public Response<AuthUserRecord> registerWithInvite(@RequestBody RegisterRequest body) {
        return ok(service.registerWithInvite(
                body.account(), body.password(), body.displayName(), body.email(), body.inviteCode()));
    }

    @PostMapping("/api/admin/auth/local/login")
    public ResponseEntity<Response<AdminAuthController.View>> login(
            @RequestBody LoginRequest body, HttpServletResponse response) {
        AuthUserRecord user = service.login(body.account(), body.password());
        String token = sessions.create(user.account(), user.displayName(), LocalAuthService.AUTH_SOURCE_LOCAL);
        ResponseCookie cookie = ResponseCookie.from(AdminAuthController.COOKIE_NAME, token)
                .httpOnly(true)
                .sameSite("Strict")
                .path("/")
                .secure(settings.isCookieSecure())
                .maxAge(sessions.ttl().toSeconds())
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        var principal = rbac.resolveOaPrincipal(user.account(), user.displayName());
        var view = new AdminAuthController.View(
                user.account(),
                user.displayName(),
                Instant.now().plus(sessions.ttl()),
                principal.role().name(),
                principal.partnerScopes().stream().sorted().toList(),
                rbac.permissions(principal.role()));
        return ResponseEntity.ok(ok(view));
    }

    @PostMapping("/api/admin/auth/local/change-password")
    public Response<Void> changePassword(@RequestBody ChangePasswordRequest body, HttpServletRequest request) {
        var session = sessions.find(AdminAuthController.readToken(request))
                .orElseThrow(() -> new IllegalArgumentException("请先登录"));
        service.changePassword(session.account(), body.oldPassword(), body.newPassword());
        return ok(null);
    }

    @GetMapping("/api/admin/governance/local-users")
    @RequirePermission(PermissionCode.SYSTEM_ADMIN)
    public Response<List<AuthUserRecord>> listUsers(@RequestParam(required = false) String status) {
        return ok(service.listUsers(status));
    }

    @PostMapping("/api/admin/governance/local-users/{id}/approve")
    @RequirePermission(PermissionCode.SYSTEM_ADMIN)
    public Response<Void> approve(@PathVariable String id, @RequestBody ApproveRequest body) {
        var actor = AdminPrincipalContext.current().orElse(null);
        service.approveUser(id, actor == null ? "admin" : actor.account(), body.role(), body.partnerScopes());
        return ok(null);
    }

    @PostMapping("/api/admin/governance/local-users/{id}/status")
    @RequirePermission(PermissionCode.SYSTEM_ADMIN)
    public Response<Void> updateStatus(@PathVariable String id, @RequestBody StatusRequest body) {
        var actor = AdminPrincipalContext.current().orElse(null);
        service.updateUserStatus(id, body.status(), actor == null ? "admin" : actor.account());
        return ok(null);
    }

    @PostMapping("/api/admin/governance/local-users/{id}/reset-password")
    @RequirePermission(PermissionCode.SYSTEM_ADMIN)
    public Response<Void> resetPassword(@PathVariable String id, @RequestBody ResetPasswordRequest body) {
        service.resetPassword(id, body.temporaryPassword());
        return ok(null);
    }

    @GetMapping("/api/admin/governance/invites")
    @RequirePermission(PermissionCode.SYSTEM_ADMIN)
    public Response<List<AuthInviteRecord>> listInvites() {
        return ok(service.listInvites());
    }

    @PostMapping("/api/admin/governance/invites")
    @RequirePermission(PermissionCode.SYSTEM_ADMIN)
    public Response<LocalAuthService.CreatedInvite> createInvite(@RequestBody InviteRequest body) {
        var actor = AdminPrincipalContext.current().orElse(null);
        return ok(service.createInvite(
                body.role(), body.partnerScopes(), body.maxUses(), body.ttlHours(),
                actor == null ? "admin" : actor.account()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Response<Void>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new Response<>(ResponseCode.ILLEGAL_PARAMETER.getCode(), e.getMessage(), null));
    }

    private static <T> Response<T> ok(T data) {
        return new Response<>(ResponseCode.SUCCESS.getCode(), ResponseCode.SUCCESS.getInfo(), data);
    }
}
