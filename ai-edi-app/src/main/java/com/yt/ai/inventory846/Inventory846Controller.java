package com.yt.ai.inventory846;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.yt.ai.api.response.Response;
import com.yt.ai.as2.FunctionalAckQueryService;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository.*;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.*;
import com.yt.ai.domain.inventory846.service.Inventory846Profile;
import com.yt.ai.governance.RbacInterceptor;
import com.yt.ai.governance.RbacService;
import com.yt.ai.infrastructure.storage.Inventory846Files;
import com.yt.ai.ops.OpsForbiddenException;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.security.RequirePermission;
import com.yt.ai.webhook.WebhookNodeService;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class Inventory846Controller {
    public record Update(int revision, boolean enabled, Inventory846Profile profile) {}

    public record Send(boolean confirmed) {}

    public record GateDecisionRequest(String reason) {}

    public record GatePolicyRequest(
            GateMode mode, double skuDropPct, double qtyChangePct, double zeroRatioPct) {}

    public record GateSummaryView(
            String status,
            String mode,
            int skuCount,
            Integer prevSkuCount,
            long totalQty,
            Long prevTotalQty,
            double zeroSkuRatio,
            int violationCount,
            String decidedBy,
            String decisionNote) {}

    public record GateDecisionResponse(View job, GateRecord gate) {}

    public record View(
            String id,
            String partner,
            String filename,
            String requestKey,
            String sha256,
            long bytes,
            String status,
            long items,
            String detail,
            String eventId,
            long createdAt,
            long updatedAt,
            FunctionalAckQueryService.View functionalAck,
            @JsonInclude(JsonInclude.Include.NON_NULL) GateSummaryView gate) {
        public View(
                String id,
                String partner,
                String filename,
                String requestKey,
                String sha256,
                long bytes,
                String status,
                long items,
                String detail,
                String eventId,
                long createdAt,
                long updatedAt,
                FunctionalAckQueryService.View functionalAck) {
            this(
                    id,
                    partner,
                    filename,
                    requestKey,
                    sha256,
                    bytes,
                    status,
                    items,
                    detail,
                    eventId,
                    createdAt,
                    updatedAt,
                    functionalAck,
                    null);
        }
    }

    public record PageView(List<View> items, long total, int page, int size) {}

    public record FileView(
            String body,
            String base64,
            String sha256,
            long bytes,
            String note,
            String downloadUrl) {}

    private final Inventory846Service service;
    private final WebhookNodeService webhook;
    private final FunctionalAckQueryService acks;
    private final Inventory846Files files;
    private final InventoryFileDownloads downloads;
    private volatile Inventory846GateService gateService;
    private volatile RbacService rbac;

    public Inventory846Controller(
            Inventory846Service service,
            WebhookNodeService webhook,
            FunctionalAckQueryService acks,
            Inventory846Files files,
            InventoryFileDownloads downloads) {
        this.service = service;
        this.webhook = webhook;
        this.acks = acks;
        this.files = files;
        this.downloads = downloads;
    }

    @Autowired(required = false)
    void attachGateHooks(Inventory846GateService gateService, RbacService rbac) {
        this.gateService = gateService;
        this.rbac = rbac;
    }

    @PostMapping(
            value = "/api/webhooks/partners/{partner}/workflows/846/nodes/{node}",
            consumes = {"text/csv", "application/octet-stream"})
    public ResponseEntity<Response<View>> receive(
            @PathVariable String partner, @PathVariable String node, HttpServletRequest request)
            throws Exception {
        webhook.authenticate(
                partner,
                "846",
                node,
                request.getHeader("Authorization"),
                request.getRemoteAddr(),
                request.getHeader("X-Forwarded-For"));
        var job =
                service.receive(
                        partner,
                        request.getHeader("X-File-Name"),
                        request.getHeader("Idempotency-Key"),
                        request.getHeader("X-Content-SHA256"),
                        request.getContentLengthLong(),
                        request.getInputStream());
        return ResponseEntity.accepted()
                .body(new Response<>("0000", "完整CSV已持久化；后台异步转换，202不代表已发送", view(job, Map.of())));
    }

    /** Receives the same streamed CSV payload from the authenticated operations console. */
    @PostMapping(
            value = "/api/admin/inventory846/partners/{partner}/upload",
            consumes = {"text/csv", "application/octet-stream"})
    public ResponseEntity<Response<View>> upload(
            @PathVariable String partner, HttpServletRequest request) throws Exception {
        var job =
                service.receive(
                        partner,
                        request.getHeader("X-File-Name"),
                        request.getHeader("Idempotency-Key"),
                        request.getHeader("X-Content-SHA256"),
                        request.getContentLengthLong(),
                        request.getInputStream());
        return ResponseEntity.accepted()
                .body(new Response<>("0000", "完整CSV已持久化；后台异步转换，202不代表已发送", view(job, Map.of())));
    }

    @GetMapping("/api/webhooks/partners/{partner}/workflows/846/nodes/{node}/jobs/{id}")
    public Response<View> webhookStatus(
            @PathVariable String partner,
            @PathVariable String node,
            @PathVariable String id,
            HttpServletRequest request) {
        webhook.authenticate(
                partner,
                "846",
                node,
                request.getHeader("Authorization"),
                request.getRemoteAddr(),
                request.getHeader("X-Forwarded-For"));
        return ok(
                view(
                        service.get(partner, id),
                        acks.events(eventIds(List.of(service.get(partner, id))))));
    }

    @GetMapping("/api/admin/inventory846/partners/{partner}/configuration")
    public Response<Configuration> config(@PathVariable String partner) {
        com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);
        return ok(service.configuration(partner));
    }

    @PutMapping("/api/admin/inventory846/partners/{partner}/configuration")
    public Response<Configuration> save(@PathVariable String partner, @RequestBody Update input) {
        com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);
        var old = service.configuration(partner);
        return ok(
                service.configure(
                        partner,
                        input.revision(),
                        input.enabled(),
                        old.webhookEnabled(),
                        old.autoSend(),
                        input.profile()));
    }

    @GetMapping("/api/admin/inventory846")
    public Response<PageView> page(
            @RequestParam(defaultValue = "") String partner,
            @RequestParam(defaultValue = "") String search,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);
        if (com.yt.ai.governance.PartnerScopeFilter.isEmptyDenied()) {
            return ok(new PageView(List.of(), 0, page, size));
        }
        var jobs = service.page(partner, search, page, size);
        var scoped = com.yt.ai.governance.PartnerScopeFilter.filter(jobs.items(), Job::partner);
        var ack = acks.events(eventIds(scoped));
        var gates =
                gateService == null
                        ? Map.<String, GateRecord>of()
                        : gateService.mapByBatchIds(scoped.stream().map(Job::id).toList());
        return ok(
                new PageView(
                        scoped.stream()
                                .map(j -> view(j, ack, gates.get(j.id())))
                                .toList(),
                        scoped.size() == jobs.items().size() ? jobs.total() : scoped.size(),
                        page,
                        size));
    }

    @PostMapping("/api/admin/inventory846/partners/{partner}/jobs/{id}/send")
    public Response<View> send(
            @PathVariable String partner, @PathVariable String id, @RequestBody Send input) {
        com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);
        return ok(view(service.queue(partner, id, input.confirmed()), Map.of()));
    }

    @GetMapping({
        "/api/admin/inventory846/batches/{id}/gate",
        "/api/admin/inventory846/partners/{partner}/jobs/{id}/gate"
    })
    @RequirePermission(PermissionCode.VIEW)
    public Response<Inventory846GateService.GateDetailView> gateDetail(@PathVariable String id) {
        return ok(requireGateService().detail(currentPrincipal(), id));
    }

    @PostMapping({
        "/api/admin/inventory846/batches/{id}/gate/approve",
        "/api/admin/inventory846/partners/{partner}/jobs/{id}/gate/approve"
    })
    @RequirePermission(
            value = PermissionCode.EXCEPTION_HANDLE,
            auditAction = "GATE846_APPROVE",
            resourceType = "INVENTORY_846_GATE")
    public Response<GateDecisionResponse> approveGate(
            @PathVariable String id,
            @RequestBody(required = false) GateDecisionRequest body,
            HttpServletRequest request) {
        request.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        var res =
                requireGateService()
                        .approve(currentPrincipal(), id, body == null ? "" : body.reason());
        var ack = acks.events(eventIds(List.of(res.job())));
        return ok(new GateDecisionResponse(view(res.job(), ack, res.gate()), res.gate()));
    }

    @PostMapping({
        "/api/admin/inventory846/batches/{id}/gate/reject",
        "/api/admin/inventory846/partners/{partner}/jobs/{id}/gate/reject"
    })
    @RequirePermission(
            value = PermissionCode.EXCEPTION_HANDLE,
            auditAction = "GATE846_REJECT",
            resourceType = "INVENTORY_846_GATE")
    public Response<GateDecisionResponse> rejectGate(
            @PathVariable String id,
            @RequestBody(required = false) GateDecisionRequest body,
            HttpServletRequest request) {
        request.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        var res =
                requireGateService()
                        .reject(currentPrincipal(), id, body == null ? "" : body.reason());
        var ack = acks.events(eventIds(List.of(res.job())));
        return ok(new GateDecisionResponse(view(res.job(), ack, res.gate()), res.gate()));
    }

    @GetMapping("/api/admin/inventory846/partners/{partner}/gate-policy")
    @RequirePermission(value = PermissionCode.VIEW, partnerParam = "partner")
    public Response<GatePolicyConfig> getGatePolicy(@PathVariable String partner) {
        return ok(requireGateService().getPolicy(currentPrincipal(), partner));
    }

    @PutMapping("/api/admin/inventory846/partners/{partner}/gate-policy")
    @RequirePermission(
            value = PermissionCode.PARTNER_CONFIG,
            partnerParam = "partner",
            auditAction = "GATE846_POLICY_UPDATE",
            resourceType = "INVENTORY_846_GATE")
    public Response<GatePolicyConfig> saveGatePolicy(
            @PathVariable String partner,
            @RequestBody GatePolicyRequest body,
            HttpServletRequest request) {
        if (body == null) {
            throw new IllegalArgumentException("846 质量闸门策略不能为空");
        }
        request.setAttribute(RbacInterceptor.ATTR_EXPLICIT_AUDITED, Boolean.TRUE);
        return ok(
                requireGateService()
                        .savePolicy(
                                currentPrincipal(),
                                partner,
                                body.mode(),
                                body.skuDropPct(),
                                body.qtyChangePct(),
                                body.zeroRatioPct()));
    }

    @GetMapping("/api/admin/inventory846/partners/{partner}/jobs/{id}/files/{stage}")
    public Response<FileView> raw(
            @PathVariable String partner, @PathVariable String id, @PathVariable String stage)
            throws Exception {
        var a = service.artifact(partner, id, stage);
        return ok(
                new FileView(
                        new String(files.preview(a), StandardCharsets.UTF_8),
                        null,
                        a.sha256(),
                        a.bytes(),
                        "完整文件已保存；仅预览前64KiB，SHA-256与大小属于完整原文件",
                        downloads.issue(a)));
    }

    private Inventory846GateService requireGateService() {
        if (gateService == null) {
            throw new IllegalStateException("846 质量闸门服务未启用");
        }
        return gateService;
    }

    private AdminPrincipal currentPrincipal() {
        return AdminPrincipalContext.current()
                .orElseGet(() -> rbac != null ? rbac.localDevPrincipal() : null);
    }

    private static List<String> eventIds(List<Job> jobs) {
        return jobs.stream().map(Job::eventId).filter(Objects::nonNull).distinct().toList();
    }

    private static View view(Job j, Map<String, FunctionalAckQueryService.View> acks) {
        return view(j, acks, null);
    }

    private static View view(
            Job j, Map<String, FunctionalAckQueryService.View> acks, GateRecord gate) {
        GateSummaryView gateView =
                gate == null
                        ? null
                        : new GateSummaryView(
                                gate.status().name(),
                                gate.mode().name(),
                                gate.skuCount(),
                                gate.prevSkuCount(),
                                gate.totalQty(),
                                gate.prevTotalQty(),
                                gate.zeroSkuRatio(),
                                gate.violations().size(),
                                gate.decidedBy(),
                                gate.decisionNote());
        return new View(
                j.id(),
                j.partner(),
                j.filename(),
                j.requestKey(),
                j.sha256(),
                j.bytes(),
                j.status(),
                j.items(),
                j.detail(),
                j.eventId(),
                j.createdAt(),
                j.updatedAt(),
                j.eventId() == null ? null : acks.get(j.eventId()),
                gateView);
    }

    private static <T> Response<T> ok(T value) {
        return new Response<>("0000", "成功", value);
    }

    @ExceptionHandler(OpsForbiddenException.class)
    ResponseEntity<Response<Void>> forbidden(OpsForbiddenException e) {
        return ResponseEntity.status(403).body(new Response<>("8005", e.getMessage(), null));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new Response<>("400", e.getMessage(), null));
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Response<Void>> conflict(IllegalStateException e) {
        return ResponseEntity.status(409).body(new Response<>("409", e.getMessage(), null));
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Response<Void>> missing(NoSuchElementException e) {
        return ResponseEntity.status(404).body(new Response<>("404", e.getMessage(), null));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Response<Void>> status(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode())
                .body(
                        new Response<>(
                                String.valueOf(e.getStatusCode().value()), e.getReason(), null));
    }
}
