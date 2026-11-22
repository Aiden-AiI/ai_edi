package com.yt.ai.governance;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.governance.model.DataGovernanceModels.RedactionPreviewResult;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.governance.DataGovernanceService.DataGovernanceView;
import com.yt.ai.governance.DataGovernanceService.UpdatePolicyRequest;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 数据治理策略管理接口（保留期、PII 脱敏、AI 外发白名单与预览）。 */
@RestController
@RequestMapping("/api/admin/governance/data-policy")
public class DataGovernanceController {

    public record PreviewRequest(String sampleText, UpdatePolicyRequest policy) {}

    private final DataGovernanceService service;
    private final RbacService rbac;

    public DataGovernanceController(DataGovernanceService service, RbacService rbac) {
        this.service = service;
        this.rbac = rbac;
    }

    @GetMapping
    @RequirePermission(PermissionCode.VIEW)
    public Response<DataGovernanceView> get() {
        return new Response<>("0000", "成功", service.view());
    }

    @PutMapping
    @RequirePermission(
            value = PermissionCode.SYSTEM_ADMIN,
            auditAction = "DATA_GOVERNANCE_UPDATE",
            resourceType = "DATA_GOVERNANCE_POLICY")
    public Response<DataGovernanceView> save(
            @RequestBody UpdatePolicyRequest request, HttpServletRequest httpRequest) {
        AdminPrincipal actor = AdminPrincipalContext.current().orElseGet(rbac::localDevPrincipal);
        httpRequest.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        return new Response<>("0000", "成功", service.save(actor, request));
    }

    @PostMapping("/preview-redaction")
    @RequirePermission(PermissionCode.VIEW)
    public Response<RedactionPreviewResult> preview(@RequestBody PreviewRequest request) {
        String sample = request == null ? "" : request.sampleText();
        UpdatePolicyRequest override = request == null ? null : request.policy();
        return new Response<>("0000", "成功", service.previewRedaction(sample, override));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Response<Void>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest()
                .body(new Response<>(ResponseCode.ILLEGAL_PARAMETER.getCode(), ex.getMessage(), null));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Response<Void>> conflict(IllegalStateException ex) {
        return ResponseEntity.status(409)
                .body(new Response<>(ResponseCode.UN_ERROR.getCode(), ex.getMessage(), null));
    }
}
