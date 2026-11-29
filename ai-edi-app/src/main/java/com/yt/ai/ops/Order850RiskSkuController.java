package com.yt.ai.ops;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.ops.model.P2AiModels.RiskGateRecord;
import com.yt.ai.domain.ops.model.P2AiModels.RiskStatus;
import com.yt.ai.domain.ops.model.P2AiModels.SkuMapping;
import com.yt.ai.domain.ops.model.P2AiModels.SkuMappingStatus;
import com.yt.ai.domain.ops.model.P2AiModels.SkuSuggestion;
import com.yt.ai.governance.RbacService;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.security.RequirePermission;
import java.util.List;
import org.springframework.web.bind.annotation.*;

/** P2-3 850 入单前智能风控队列与 SKU 智能匹配管理接口。 */
@RestController
@RequestMapping("/api/admin")
public class Order850RiskSkuController {

    public record DecisionRequest(String note) {}

    public record SuggestSkuRequest(String partnerCode, String externalSku, String upc, String itemName) {}

    public record ConfirmSkuRequest(
            String partnerCode, String externalSku, String upc, String internalSku, String itemName) {}

    private final Order850RiskService riskService;
    private final RbacService rbac;

    public Order850RiskSkuController(Order850RiskService riskService, RbacService rbac) {
        this.riskService = riskService;
        this.rbac = rbac;
    }

    @GetMapping("/order850/risks")
    @RequirePermission(PermissionCode.VIEW)
    public Response<List<RiskGateRecord>> listRisks(
            @RequestParam(required = false) String partner,
            @RequestParam(required = false) RiskStatus status,
            @RequestParam(defaultValue = "50") int limit) {
        return ok(riskService.listRisks(actor(), partner, status, limit));
    }

    @PostMapping("/order850/risks/{jobId}/approve")
    @RequirePermission(
            value = PermissionCode.EXCEPTION_HANDLE,
            auditAction = "ORDER850_RISK_APPROVE",
            resourceType = "ORDER_850")
    public Response<RiskGateRecord> approve(
            @PathVariable String jobId, @RequestBody(required = false) DecisionRequest body) {
        String note = body == null ? "" : body.note();
        return ok(riskService.decideRisk(actor(), jobId, true, note));
    }

    @PostMapping("/order850/risks/{jobId}/reject")
    @RequirePermission(
            value = PermissionCode.EXCEPTION_HANDLE,
            auditAction = "ORDER850_RISK_REJECT",
            resourceType = "ORDER_850")
    public Response<RiskGateRecord> reject(
            @PathVariable String jobId, @RequestBody(required = false) DecisionRequest body) {
        String note = body == null ? "" : body.note();
        return ok(riskService.decideRisk(actor(), jobId, false, note));
    }

    @GetMapping("/sku-mappings")
    @RequirePermission(PermissionCode.VIEW)
    public Response<List<SkuMapping>> listSkus(
            @RequestParam(required = false) String partner,
            @RequestParam(required = false) SkuMappingStatus status,
            @RequestParam(defaultValue = "100") int limit) {
        return ok(riskService.listSkuMappings(actor(), partner, status, limit));
    }

    @PostMapping("/sku-mappings/suggest")
    @RequirePermission(PermissionCode.VIEW)
    public Response<List<SkuSuggestion>> suggestSkus(@RequestBody SuggestSkuRequest body) {
        if (body == null) throw new IllegalArgumentException("请求体不能为空");
        return ok(riskService.suggestSku(
                actor(), body.partnerCode(), body.externalSku(), body.upc(), body.itemName()));
    }

    @PostMapping("/sku-mappings/confirm")
    @RequirePermission(
            value = PermissionCode.PARTNER_CONFIG,
            auditAction = "SKU_MAPPING_CONFIRM",
            resourceType = "PARTNER")
    public Response<SkuMapping> confirmSku(@RequestBody ConfirmSkuRequest body) {
        if (body == null) throw new IllegalArgumentException("请求体不能为空");
        return ok(riskService.confirmSku(
                actor(),
                body.partnerCode(),
                body.externalSku(),
                body.upc(),
                body.internalSku(),
                body.itemName()));
    }

    private AdminPrincipal actor() {
        return AdminPrincipalContext.current().orElseGet(rbac::localDevPrincipal);
    }

    private static <T> Response<T> ok(T value) {
        return new Response<>("0000", "成功", value);
    }
}
