package com.yt.ai.ops;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.governance.RbacService;
import com.yt.ai.ops.OpsCommandService.ResolutionRequest;
import com.yt.ai.ops.OpsCommandService.WorkItemResolutionResult;
import com.yt.ai.ops.OpsWorkItemService.RebuildResult;
import com.yt.ai.ops.OpsWorkItemService.WorkItemDetail;
import com.yt.ai.ops.OpsWorkItemService.WorkItemPage;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.security.RequirePermission;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** M-B1 统一待办队列（只读游标分页）、7 层独立事实详情与管理员重建接口。 */
@RestController
@RequestMapping("/api/admin/ops")
public class OpsWorkItemController {

    private final OpsWorkItemService workItems;
    private final RbacService rbac;
    private volatile OpsCommandService commands;

    public OpsWorkItemController(OpsWorkItemService workItems, RbacService rbac) {
        this.workItems = workItems;
        this.rbac = rbac;
    }

    @Autowired(required = false)
    void attachCommandService(OpsCommandService commands) {
        this.commands = commands;
    }

    @GetMapping("/work-items")
    @RequirePermission(PermissionCode.VIEW)
    public Response<WorkItemPage> list(
            @RequestParam(required = false) String view,
            @RequestParam(required = false) String partner,
            @RequestParam(required = false) String sourceType,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit) {
        return ok(workItems.list(currentActor(), view, partner, sourceType, status, cursor, limit));
    }

    @GetMapping("/work-items/{id}")
    @RequirePermission(PermissionCode.VIEW)
    public Response<WorkItemDetail> detail(
            @PathVariable String id,
            @RequestParam(required = false) String attemptId) {
        return ok(workItems.detail(currentActor(), id, attemptId));
    }

    @PostMapping("/work-items/{id}/resolutions")
    @RequirePermission(
            value = PermissionCode.EXCEPTION_HANDLE,
            auditAction = "OPS_WORK_ITEM_RESOLUTION",
            resourceType = "OPS_WORK_ITEM")
    public Response<WorkItemResolutionResult> resolve(
            @PathVariable String id,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @RequestBody ResolutionRequest body) {
        OpsCommandService svc = this.commands;
        if (svc == null) {
            throw new IllegalStateException("处置命令服务暂不可用");
        }
        return ok(svc.resolveWorkItem(currentActor(), id, idempotencyKey, ifMatch, body));
    }

    @PostMapping("/work-items/rebuild")
    @RequirePermission(
            value = PermissionCode.SYSTEM_ADMIN,
            auditAction = "OPS_WORK_ITEM_REBUILD",
            resourceType = "OPS_WORK_ITEM")
    public Response<RebuildResult> rebuild() {
        return ok(workItems.rebuildFromSources(currentActor()));
    }

    private AdminPrincipal currentActor() {
        return AdminPrincipalContext.current().orElseGet(rbac::localDevPrincipal);
    }

    private static <T> Response<T> ok(T data) {
        return new Response<>("0000", "成功", data);
    }
}
