package com.yt.ai.ops;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.reconcile.model.ReconcileModels.IssueStatus;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssue;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssuePage;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileReport;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileRuleCode;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileSummary;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ScanResult;
import com.yt.ai.governance.AuditLogService;
import com.yt.ai.governance.RbacInterceptor;
import com.yt.ai.governance.RbacService;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 跨单据全链路对账（850 ↔ 855 ↔ 856 ↔ 810 ↔ 997）运维接口。 */
@RestController
@RequestMapping("/api/admin/ops/reconcile")
public class DocumentReconcileController {

    public record ResolveRequest(String note) {}

    private final DocumentReconcileService reconcile;
    private final RbacService rbac;
    private final AuditLogService audit;

    public DocumentReconcileController(
            DocumentReconcileService reconcile,
            RbacService rbac,
            AuditLogService audit) {
        this.reconcile = reconcile;
        this.rbac = rbac;
        this.audit = audit;
    }

    @GetMapping("/summary")
    @RequirePermission(PermissionCode.VIEW)
    public Response<ReconcileSummary> summary() {
        return ok(reconcile.summary(currentActor()));
    }

    @GetMapping("/issues")
    @RequirePermission(PermissionCode.VIEW)
    public Response<ReconcileIssuePage> issues(
            @RequestParam(required = false) String partner,
            @RequestParam(required = false) String poNumber,
            @RequestParam(required = false) ReconcileRuleCode ruleCode,
            @RequestParam(required = false) IssueStatus status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ok(reconcile.pageIssues(currentActor(), partner, poNumber, ruleCode, status, page, size));
    }

    @PostMapping("/scan")
    @RequirePermission(
            value = PermissionCode.EXCEPTION_HANDLE,
            auditAction = "RECONCILE_SCAN",
            resourceType = "RECONCILE")
    public Response<ScanResult> scan() {
        requireAllPartners(currentActor());
        return ok(reconcile.runScan());
    }

    @PostMapping("/issues/{id}/resolve")
    @RequirePermission(
            value = PermissionCode.EXCEPTION_HANDLE,
            auditAction = "RECONCILE_RESOLVE",
            resourceType = "RECONCILE_ISSUE")
    public Response<ReconcileIssue> resolve(
            @PathVariable String id,
            @RequestBody(required = false) ResolveRequest body,
            HttpServletRequest request) {
        AdminPrincipal actor = currentActor();
        ReconcileIssue resolved = reconcile.resolveIssue(actor, id, body == null ? "" : body.note());
        request.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        audit.record(
                actor,
                "RECONCILE_RESOLVE",
                "RECONCILE_ISSUE",
                resolved.id(),
                resolved.partnerCode(),
                "status=OPEN",
                "status=RESOLVED",
                "SUCCESS");
        return ok(resolved);
    }

    @GetMapping("/reports")
    @RequirePermission(PermissionCode.VIEW)
    public Response<List<ReconcileReport>> reports(@RequestParam(defaultValue = "14") int limit) {
        requireAllPartners(currentActor());
        return ok(reconcile.listReports(limit));
    }

    @PostMapping("/reports/generate")
    @RequirePermission(
            value = PermissionCode.EXCEPTION_HANDLE,
            auditAction = "RECONCILE_REPORT_GENERATE",
            resourceType = "RECONCILE_REPORT")
    public Response<ReconcileReport> generateReport() {
        requireAllPartners(currentActor());
        return ok(reconcile.generateDailyReport());
    }

    private static void requireAllPartners(AdminPrincipal actor) {
        if (actor == null || !actor.allPartners()) {
            throw new OpsForbiddenException("全链路全局扫描与日报仅限拥有全伙伴权限的账号操作");
        }
    }

    private AdminPrincipal currentActor() {
        return AdminPrincipalContext.current().orElseGet(rbac::localDevPrincipal);
    }

    private static <T> Response<T> ok(T data) {
        return new Response<>("0000", "成功", data);
    }
}
