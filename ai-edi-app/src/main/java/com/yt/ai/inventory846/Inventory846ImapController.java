package com.yt.ai.inventory846;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.ImapQuarantineRecord;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.QuarantinePage;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.QuarantineStatus;
import com.yt.ai.ops.OpsForbiddenException;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.security.RequirePermission;
import java.io.IOException;
import java.util.List;
import java.util.NoSuchElementException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/inventory846/imap")
public class Inventory846ImapController {

    private final Inventory846ImapService service;

    public Inventory846ImapController(Inventory846ImapService service) {
        this.service = service;
    }

    public record AssignRequest(String partnerCode, String note) {}

    public record DiscardRequest(String note) {}

    @GetMapping("/channels")
    @RequirePermission(PermissionCode.VIEW)
    public Response<List<Inventory846ImapService.ChannelView>> listChannels() {
        requireAllPartners(currentPrincipal());
        return ok(service.listChannels());
    }

    @PostMapping("/channels")
    @RequirePermission(value = PermissionCode.PARTNER_CONFIG, auditAction = "IMAP846_CHANNEL_SAVE", resourceType = "INVENTORY_846")
    public Response<Inventory846ImapService.ChannelView> createChannel(
            @RequestBody Inventory846ImapService.ChannelRequest req) {
        requireAllPartners(currentPrincipal());
        return ok(service.upsertChannel(req, currentActor()));
    }

    @PutMapping("/channels/{id}")
    @RequirePermission(value = PermissionCode.PARTNER_CONFIG, auditAction = "IMAP846_CHANNEL_UPDATE", resourceType = "INVENTORY_846")
    public Response<Inventory846ImapService.ChannelView> updateChannel(
            @PathVariable String id,
            @RequestBody Inventory846ImapService.ChannelRequest req) {
        requireAllPartners(currentPrincipal());
        var withId = new Inventory846ImapService.ChannelRequest(
                id, req.name(), req.host(), req.port(), req.sslMode(), req.username(), req.password(),
                req.folder(), req.pollIntervalSeconds(), req.allowedSenders(), req.allowedExtensions(),
                req.maxAttachmentBytes(), req.subjectRules(), req.enabled());
        return ok(service.upsertChannel(withId, currentActor()));
    }

    @DeleteMapping("/channels/{id}")
    @RequirePermission(value = PermissionCode.PARTNER_CONFIG, auditAction = "IMAP846_CHANNEL_DELETE", resourceType = "INVENTORY_846")
    public Response<Void> deleteChannel(@PathVariable String id) {
        requireAllPartners(currentPrincipal());
        service.deleteChannel(id);
        return ok(null);
    }

    @PostMapping("/channels/{id}/test")
    @RequirePermission(value = PermissionCode.PARTNER_CONFIG, auditAction = "IMAP846_CHANNEL_TEST", resourceType = "INVENTORY_846")
    public Response<Inventory846ImapService.TestResult> testChannel(@PathVariable String id) {
        requireAllPartners(currentPrincipal());
        return ok(service.testChannel(id));
    }

    @PostMapping("/channels/{id}/poll")
    @RequirePermission(value = PermissionCode.EXCEPTION_HANDLE, auditAction = "IMAP846_CHANNEL_POLL", resourceType = "INVENTORY_846")
    public Response<Inventory846ImapService.PollSummary> pollChannel(@PathVariable String id) {
        requireAllPartners(currentPrincipal());
        return ok(service.pollChannel(id));
    }

    @GetMapping("/quarantine")
    @RequirePermission(PermissionCode.VIEW)
    public Response<QuarantinePage> quarantine(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        requireAllPartners(currentPrincipal());
        QuarantineStatus parsed = (status == null || status.isBlank()) ? null : QuarantineStatus.valueOf(status.trim());
        return ok(service.pageQuarantine(parsed, page, size));
    }

    @PostMapping("/quarantine/{id}/assign")
    @RequirePermission(value = PermissionCode.EXCEPTION_HANDLE, auditAction = "IMAP846_QUARANTINE_ASSIGN", resourceType = "INVENTORY_846")
    public Response<ImapQuarantineRecord> assign(
            @PathVariable String id, @RequestBody AssignRequest req) throws Exception {
        return ok(service.assignQuarantine(
                currentPrincipal(), id, req == null ? "" : req.partnerCode(), req == null ? "" : req.note()));
    }

    @PostMapping("/quarantine/{id}/discard")
    @RequirePermission(value = PermissionCode.EXCEPTION_HANDLE, auditAction = "IMAP846_QUARANTINE_DISCARD", resourceType = "INVENTORY_846")
    public Response<ImapQuarantineRecord> discard(
            @PathVariable String id, @RequestBody(required = false) DiscardRequest req) throws IOException {
        requireAllPartners(currentPrincipal());
        return ok(service.discardQuarantine(currentPrincipal(), id, req == null ? "" : req.note()));
    }

    private static void requireAllPartners(AdminPrincipal principal) {
        if (principal != null && !principal.allPartners()) {
            throw new OpsForbiddenException("跨伙伴 846 IMAP 通道与全局隔离区仅限拥有全伙伴权限的账号操作");
        }
    }

    private AdminPrincipal currentPrincipal() {
        return AdminPrincipalContext.current().orElse(null);
    }

    private String currentActor() {
        return AdminPrincipalContext.current().map(AdminPrincipal::account).orElse("system");
    }

    private static <T> Response<T> ok(T data) {
        return new Response<>("0000", "成功", data);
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
}
