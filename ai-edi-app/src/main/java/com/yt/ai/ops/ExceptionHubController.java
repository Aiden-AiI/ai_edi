package com.yt.ai.ops;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.ops.model.OpsModels.ErrorCodePlaybook;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionCase;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionPage;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.ops.service.ErrorCodePlaybookCatalog;
import com.yt.ai.governance.AuditLogService;
import com.yt.ai.governance.RbacInterceptor;
import com.yt.ai.governance.RbacService;
import com.yt.ai.ops.ExceptionHubService.ContextualDiagnosisView;
import com.yt.ai.ops.ExceptionHubService.ExceptionDetailView;
import com.yt.ai.ops.SafeReplayService.ReplayResult;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 统一异常中心、确定性错误码处置手册与安全重放控制接口。 */
@RestController
@RequestMapping("/api/admin/ops")
public class ExceptionHubController {

    public record UpdateExceptionRequest(ExceptionStatus status, String assignee, String resolutionNote) {}

    public record ReplayRequest(String idempotencyKey, String reason, boolean confirmed) {}

    private final ExceptionHubService hub;
    private final SafeReplayService replay;
    private final RbacService rbac;
    private final AuditLogService audit;

    public ExceptionHubController(
            ExceptionHubService hub,
            SafeReplayService replay,
            RbacService rbac,
            AuditLogService audit) {
        this.hub = hub;
        this.replay = replay;
        this.rbac = rbac;
        this.audit = audit;
    }

    @GetMapping("/exceptions")
    @RequirePermission(PermissionCode.VIEW)
    public Response<ExceptionPage> list(
            @RequestParam(required = false) String partner,
            @RequestParam(required = false) String docType,
            @RequestParam(required = false) ExceptionStatus status,
            @RequestParam(required = false) String errorCode,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ok(hub.list(currentActor(), partner, docType, status, errorCode, page, size));
    }

    @GetMapping("/exceptions/{id}")
    @RequirePermission(PermissionCode.VIEW)
    public Response<ExceptionDetailView> detail(@PathVariable String id) {
        return ok(hub.detail(currentActor(), id));
    }

    @PostMapping("/exceptions/{id}/diagnose")
    @RequirePermission(PermissionCode.EXCEPTION_HANDLE)
    public Response<ContextualDiagnosisView> diagnose(@PathVariable String id) {
        return ok(hub.diagnose(currentActor(), id));
    }

    @PutMapping("/exceptions/{id}")
    @RequirePermission(
            value = PermissionCode.EXCEPTION_HANDLE,
            auditAction = "EXCEPTION_UPDATE",
            resourceType = "EXCEPTION_CASE")
    public Response<ExceptionCase> update(
            @PathVariable String id,
            @RequestBody UpdateExceptionRequest body,
            HttpServletRequest request) {
        AdminPrincipal actor = currentActor();
        if (body == null || body.status() == null) {
            throw new IllegalArgumentException("请提供有效的异常状态");
        }
        ExceptionCase before = hub.requireAccessibleCase(actor, id);
        ExceptionCase saved = hub.updateCase(actor, id, body.status(), body.assignee(), body.resolutionNote());
        request.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        audit.record(
                actor,
                "EXCEPTION_UPDATE",
                "EXCEPTION_CASE",
                saved.id(),
                saved.partnerCode(),
                "status=" + before.status() + " assignee=" + before.assignee(),
                "status=" + saved.status() + " assignee=" + saved.assignee(),
                "SUCCESS");
        return ok(saved);
    }

    @PostMapping("/exceptions/{id}/replay")
    @RequirePermission(
            value = PermissionCode.EXCEPTION_HANDLE,
            auditAction = "EXCEPTION_REPLAY",
            resourceType = "EXCEPTION_CASE")
    public Response<ReplayResult> replay(
            @PathVariable String id,
            @RequestBody ReplayRequest body,
            HttpServletRequest request) {
        AdminPrincipal actor = currentActor();
        if (body == null) {
            throw new IllegalArgumentException("请提交重放确认参数");
        }
        ReplayResult result = replay.replay(
                actor, id, body.idempotencyKey(), body.reason(), body.confirmed());
        request.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        audit.record(
                actor,
                "EXCEPTION_REPLAY",
                "EXCEPTION_CASE",
                result.exceptionCase().id(),
                result.exceptionCase().partnerCode(),
                "idempotencyKey=" + result.audit().idempotencyKey()
                        + (result.deduplicated() ? " (DEDUPLICATED)" : ""),
                "replayStatus=" + result.audit().status() + " caseStatus=" + result.exceptionCase().status(),
                result.audit().status().name().equals("FAILED") ? "FAILED" : "SUCCESS");
        return ok(result);
    }

    @GetMapping("/playbooks")
    @RequirePermission(PermissionCode.VIEW)
    public Response<List<ErrorCodePlaybook>> playbooks() {
        return ok(List.copyOf(ErrorCodePlaybookCatalog.all().values()));
    }

    private AdminPrincipal currentActor() {
        return AdminPrincipalContext.current().orElseGet(rbac::localDevPrincipal);
    }

    private static <T> Response<T> ok(T value) {
        return new Response<>("0000", "成功", value);
    }
}
