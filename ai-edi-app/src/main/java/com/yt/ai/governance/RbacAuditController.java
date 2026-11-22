package com.yt.ai.governance;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.model.RbacModels.AuditLogPage;
import com.yt.ai.domain.governance.model.RbacModels.UserRoleBinding;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.enums.RbacRole;
import com.yt.ai.types.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 系统治理接口：当前主体权限查询、RBAC 角色维护与操作审计日志查询。 */
@RestController
@RequestMapping("/api/admin/governance")
public class RbacAuditController {

    private final RbacService rbac;
    private final AuditLogService audit;

    public RbacAuditController(RbacService rbac, AuditLogService audit) {
        this.rbac = rbac;
        this.audit = audit;
    }

    public record PrincipalView(
            String account,
            String displayName,
            String role,
            String roleLabel,
            List<String> partnerScopes,
            List<String> permissions,
            String authChannel) {}

    public record RoleRequest(RbacRole role, List<String> partnerScopes) {}

    @GetMapping("/principal")
    @RequirePermission(PermissionCode.VIEW)
    public Response<PrincipalView> principal() {
        AdminPrincipal p = AdminPrincipalContext.current().orElseGet(rbac::localDevPrincipal);
        return ok(new PrincipalView(
                p.account(),
                p.displayName(),
                p.role().name(),
                p.role().getLabel(),
                p.partnerScopes().stream().sorted().toList(),
                rbac.permissions(p.role()),
                p.authChannel()));
    }

    @GetMapping("/roles")
    @RequirePermission(PermissionCode.SYSTEM_ADMIN)
    public Response<List<UserRoleBinding>> roles() {
        return ok(rbac.listBindings());
    }

    @PutMapping("/roles/{account}")
    @RequirePermission(value = PermissionCode.SYSTEM_ADMIN, auditAction = "RBAC_UPSERT", resourceType = "RBAC_ROLE")
    public Response<UserRoleBinding> upsertRole(
            @PathVariable String account, @RequestBody RoleRequest body, HttpServletRequest request) {
        if (body == null || body.role() == null) {
            throw new IllegalArgumentException("请选择有效角色");
        }
        AdminPrincipal actor = AdminPrincipalContext.current().orElseGet(rbac::localDevPrincipal);
        var before = rbac.listBindings().stream()
                .filter(b -> b.account().equals(account.trim()))
                .findFirst()
                .map(b -> b.role().name() + ":" + String.join(",", b.partnerScopes()))
                .orElse("<未单独配置>");
        UserRoleBinding saved = rbac.saveBinding(account, body.role(), body.partnerScopes(), actor.account());
        request.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        audit.record(
                actor,
                "RBAC_UPSERT",
                "RBAC_ROLE",
                saved.account(),
                "",
                before,
                saved.role().name() + ":" + String.join(",", saved.partnerScopes()),
                "SUCCESS");
        return ok(saved);
    }

    @DeleteMapping("/roles/{account}")
    @RequirePermission(value = PermissionCode.SYSTEM_ADMIN, auditAction = "RBAC_DELETE", resourceType = "RBAC_ROLE")
    public Response<Void> deleteRole(@PathVariable String account, HttpServletRequest request) {
        AdminPrincipal actor = AdminPrincipalContext.current().orElseGet(rbac::localDevPrincipal);
        var before = rbac.listBindings().stream()
                .filter(b -> b.account().equals(account.trim()))
                .findFirst()
                .map(b -> b.role().name() + ":" + String.join(",", b.partnerScopes()))
                .orElse("<未配置>");
        rbac.deleteBinding(account, actor.account());
        request.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        audit.record(actor, "RBAC_DELETE", "RBAC_ROLE", account.trim(), "", before, "<已移除，回退默认角色>", "SUCCESS");
        return ok(null);
    }

    @GetMapping("/audit-logs")
    @RequirePermission(PermissionCode.SYSTEM_ADMIN)
    public Response<AuditLogPage> auditLogs(
            @RequestParam(required = false) String actor,
            @RequestParam(required = false) String partner,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) Long from,
            @RequestParam(required = false) Long to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ok(audit.page(actor, partner, action, from, to, page, size));
    }

    private static <T> Response<T> ok(T value) {
        return new Response<>("0000", "成功", value);
    }
}
