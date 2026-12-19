package com.yt.ai.ops;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.governance.RbacService;
import com.yt.ai.ops.CustomReconcileService.CreateSchemeRequest;
import com.yt.ai.ops.CustomReconcileService.CreateVersionRequest;
import com.yt.ai.ops.CustomReconcileService.DiffResolutionResult;
import com.yt.ai.ops.CustomReconcileService.ReconcileDiffItem;
import com.yt.ai.ops.CustomReconcileService.ReconcileRunSummary;
import com.yt.ai.ops.CustomReconcileService.ResolveDiffRequest;
import com.yt.ai.ops.CustomReconcileService.SchemeDetail;
import com.yt.ai.ops.CustomReconcileService.SchemeSummary;
import com.yt.ai.ops.CustomReconcileService.SchemeVersion;
import com.yt.ai.ops.CustomReconcileService.TriggerRunRequest;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.security.RequirePermission;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** M-B4 自定义业务对账控制接口（方案/不可变版本、受控运行与差异幂等处置）。 */
@RestController
@RequestMapping("/api/admin/ops/custom-reconcile")
public class CustomReconcileController {

    private final CustomReconcileService service;
    private final RbacService rbac;

    public CustomReconcileController(CustomReconcileService service, RbacService rbac) {
        this.service = service;
        this.rbac = rbac;
    }

    @GetMapping("/schemes")
    @RequirePermission(PermissionCode.VIEW)
    public Response<List<SchemeSummary>> listSchemes(@RequestParam(required = false) String partner) {
        return ok(service.listSchemes(currentActor(), partner));
    }

    @GetMapping("/schemes/{id}")
    @RequirePermission(PermissionCode.VIEW)
    public Response<SchemeDetail> getScheme(@PathVariable String id) {
        return ok(service.getScheme(currentActor(), id));
    }

    @PostMapping("/schemes")
    @RequirePermission(
            value = PermissionCode.PARTNER_CONFIG,
            auditAction = "CUSTOM_RECONCILE_SCHEME_CREATE",
            resourceType = "RECONCILE_SCHEME")
    public Response<SchemeSummary> createScheme(@RequestBody CreateSchemeRequest body) {
        return ok(service.createScheme(currentActor(), body));
    }

    @PostMapping("/schemes/{id}/versions")
    @RequirePermission(
            value = PermissionCode.PARTNER_CONFIG,
            auditAction = "CUSTOM_RECONCILE_VERSION_CREATE",
            resourceType = "RECONCILE_SCHEME_VERSION")
    public Response<SchemeVersion> createVersion(
            @PathVariable String id, @RequestBody CreateVersionRequest body) {
        return ok(service.createVersion(currentActor(), id, body));
    }

    @PostMapping("/schemes/{id}/versions/{v}/publish")
    @RequirePermission(
            value = PermissionCode.PARTNER_CONFIG,
            auditAction = "CUSTOM_RECONCILE_VERSION_PUBLISH",
            resourceType = "RECONCILE_SCHEME_VERSION")
    public Response<SchemeVersion> publishVersion(@PathVariable String id, @PathVariable int v) {
        return ok(service.publishVersion(currentActor(), id, v));
    }

    @GetMapping("/runs")
    @RequirePermission(PermissionCode.VIEW)
    public Response<List<ReconcileRunSummary>> listRuns(
            @RequestParam(required = false) String schemeId,
            @RequestParam(required = false) String partner) {
        return ok(service.listRuns(currentActor(), schemeId, partner));
    }

    @GetMapping("/runs/{id}")
    @RequirePermission(PermissionCode.VIEW)
    public Response<ReconcileRunSummary> getRun(@PathVariable String id) {
        return ok(service.getRun(currentActor(), id));
    }

    @GetMapping("/runs/{id}/diffs")
    @RequirePermission(PermissionCode.VIEW)
    public Response<List<ReconcileDiffItem>> listDiffs(
            @PathVariable String id,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String diffType) {
        return ok(service.listDiffs(currentActor(), id, status, diffType));
    }

    @PostMapping("/schemes/{id}/runs")
    @RequirePermission(
            value = PermissionCode.EXCEPTION_HANDLE,
            auditAction = "CUSTOM_RECONCILE_RUN",
            resourceType = "RECONCILE_RUN")
    public Response<ReconcileRunSummary> triggerRun(
            @PathVariable String id,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody TriggerRunRequest body) {
        return ok(service.triggerRun(currentActor(), id, idempotencyKey, body));
    }

    @PostMapping("/runs/{runId}/diffs/{diffId}/resolutions")
    @RequirePermission(
            value = PermissionCode.EXCEPTION_HANDLE,
            auditAction = "CUSTOM_RECONCILE_DIFF_RESOLVE",
            resourceType = "RECONCILE_DIFF")
    public Response<DiffResolutionResult> resolveDiff(
            @PathVariable String runId,
            @PathVariable String diffId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @RequestBody ResolveDiffRequest body) {
        return ok(service.resolveDiff(currentActor(), runId, diffId, idempotencyKey, ifMatch, body));
    }

    private AdminPrincipal currentActor() {
        return AdminPrincipalContext.current().orElseGet(rbac::localDevPrincipal);
    }

    private static <T> Response<T> ok(T data) {
        return new Response<>("0000", "成功", data);
    }
}
