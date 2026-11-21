package com.yt.ai.inventory846;
import com.yt.ai.api.response.Response;
import com.yt.ai.as2.FunctionalAckQueryService;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository.*;
import com.yt.ai.domain.inventory846.service.Inventory846Profile;
import com.yt.ai.infrastructure.storage.Inventory846Files;
import com.yt.ai.webhook.WebhookNodeService;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class Inventory846Controller {
    public record Update(int revision, boolean enabled, Inventory846Profile profile) {}

    public record Send(boolean confirmed) {}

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
            FunctionalAckQueryService.View functionalAck) {}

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
        return ok(service.configuration(partner));
    }

    @PutMapping("/api/admin/inventory846/partners/{partner}/configuration")
    public Response<Configuration> save(@PathVariable String partner, @RequestBody Update input) {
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
        var jobs = service.page(partner, search, page, size);
        var ack = acks.events(eventIds(jobs.items()));
        return ok(
                new PageView(
                        jobs.items().stream().map(j -> view(j, ack)).toList(),
                        jobs.total(),
                        page,
                        size));
    }

    @PostMapping("/api/admin/inventory846/partners/{partner}/jobs/{id}/send")
    public Response<View> send(
            @PathVariable String partner, @PathVariable String id, @RequestBody Send input) {
        return ok(view(service.queue(partner, id, input.confirmed()), Map.of()));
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

    private static List<String> eventIds(List<Job> jobs) {
        return jobs.stream().map(Job::eventId).filter(Objects::nonNull).distinct().toList();
    }

    private static View view(Job j, Map<String, FunctionalAckQueryService.View> acks) {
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
                j.eventId() == null ? null : acks.get(j.eventId()));
    }

    private static <T> Response<T> ok(T value) {
        return new Response<>("0000", "成功", value);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new Response<>("400", e.getMessage(), null));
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
