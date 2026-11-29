package com.yt.ai.as2;

import com.yt.ai.api.response.Response;
import com.yt.ai.as2.PartnerGuideService.GuideDiffView;
import com.yt.ai.as2.PartnerGuideService.PartnerGuideView;
import com.yt.ai.as2.PartnerGuideService.SavePartnerGuideRequest;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.translation.model.valobj.X12ReadableDocument;
import com.yt.ai.governance.RbacInterceptor;
import com.yt.ai.governance.RbacService;
import com.yt.ai.ops.OpsForbiddenException;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.NoSuchElementException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 伙伴级 X12 实施指南配置与干跑测试接口。 */
@RestController
@RequestMapping("/api/admin/partners/{code}/guides")
public class PartnerGuideController {

    public record DryRunRequest(
            String x12Text,
            String direction,
            SavePartnerGuideRequest guide,
            Integer maxSegments) {}

    public record DiffRequest(
            String direction,
            SavePartnerGuideRequest candidateGuide,
            String sampleX12) {}

    private final PartnerGuideService service;
    private final RbacService rbac;

    public PartnerGuideController(PartnerGuideService service, RbacService rbac) {
        this.service = service;
        this.rbac = rbac;
    }

    @GetMapping
    @RequirePermission(PermissionCode.VIEW)
    public Response<List<PartnerGuideView>> list(@PathVariable String code) {
        AdminPrincipal actor = AdminPrincipalContext.current().orElseGet(rbac::localDevPrincipal);
        return new Response<>("0000", "成功", service.list(actor, code));
    }

    @GetMapping("/{docType}")
    @RequirePermission(PermissionCode.VIEW)
    public Response<PartnerGuideView> get(
            @PathVariable String code,
            @PathVariable String docType,
            @RequestParam(defaultValue = "INBOUND") String direction) {
        AdminPrincipal actor = AdminPrincipalContext.current().orElseGet(rbac::localDevPrincipal);
        return new Response<>("0000", "成功", service.get(actor, code, docType, direction));
    }

    @PutMapping("/{docType}")
    @RequirePermission(
            value = PermissionCode.PARTNER_CONFIG,
            auditAction = "PARTNER_GUIDE_UPDATE",
            resourceType = "PARTNER_GUIDE")
    public Response<PartnerGuideView> save(
            @PathVariable String code,
            @PathVariable String docType,
            @RequestBody SavePartnerGuideRequest request,
            HttpServletRequest httpRequest) {
        AdminPrincipal actor = AdminPrincipalContext.current().orElseGet(rbac::localDevPrincipal);
        httpRequest.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        return new Response<>("0000", "成功", service.save(actor, code, docType, request));
    }

    @PostMapping("/{docType}/dry-run")
    @RequirePermission(PermissionCode.VIEW)
    public Response<X12ReadableDocument> dryRun(
            @PathVariable String code,
            @PathVariable String docType,
            @RequestBody DryRunRequest request) {
        AdminPrincipal actor = AdminPrincipalContext.current().orElseGet(rbac::localDevPrincipal);
        String dir = request == null ? "INBOUND" : request.direction();
        String x12 = request == null ? "" : request.x12Text();
        SavePartnerGuideRequest guide = request == null ? null : request.guide();
        Integer maxSegments = request == null ? null : request.maxSegments();
        return new Response<>(
                "0000", "成功", service.dryRun(actor, code, docType, dir, x12, guide, maxSegments));
    }

    @PostMapping("/{docType}/diff")
    @RequirePermission(PermissionCode.PARTNER_CONFIG)
    public Response<GuideDiffView> diff(
            @PathVariable String code,
            @PathVariable String docType,
            @RequestBody(required = false) DiffRequest request) {
        AdminPrincipal actor = AdminPrincipalContext.current().orElseGet(rbac::localDevPrincipal);
        String dir = request == null ? "INBOUND" : request.direction();
        SavePartnerGuideRequest cand = request == null ? null : request.candidateGuide();
        String sample = request == null ? "" : request.sampleX12();
        return new Response<>("0000", "成功", service.diffAndAssist(actor, code, docType, dir, cand, sample));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Response<Void>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest()
                .body(new Response<>(ResponseCode.ILLEGAL_PARAMETER.getCode(), ex.getMessage(), null));
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Response<Void>> notFound(NoSuchElementException ex) {
        return ResponseEntity.status(404)
                .body(new Response<>(ResponseCode.UN_ERROR.getCode(), ex.getMessage(), null));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Response<Void>> conflict(IllegalStateException ex) {
        return ResponseEntity.status(409)
                .body(new Response<>(ResponseCode.UN_ERROR.getCode(), ex.getMessage(), null));
    }

    @ExceptionHandler(OpsForbiddenException.class)
    public ResponseEntity<Response<Void>> forbidden(OpsForbiddenException ex) {
        return ResponseEntity.status(403)
                .body(new Response<>("4030", ex.getMessage(), null));
    }
}
