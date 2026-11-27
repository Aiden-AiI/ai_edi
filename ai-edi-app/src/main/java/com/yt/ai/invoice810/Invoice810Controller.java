package com.yt.ai.invoice810;

import com.yt.ai.api.response.Response;
import com.yt.ai.as2.FunctionalAckQueryService;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository;
import com.yt.ai.webhook.WebhookNodeService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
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
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/as2/partners/{code}/invoice810")
public class Invoice810Controller {

    private final Invoice810Service service;
    private final WebhookNodeService webhook;
    private final FunctionalAckQueryService acks;

    public Invoice810Controller(Invoice810Service service) {
        this(service, null, null);
    }

    @Autowired
    public Invoice810Controller(
            Invoice810Service service,
            @Autowired(required = false) WebhookNodeService webhook,
            @Autowired(required = false) FunctionalAckQueryService acks) {
        this.service = service;
        this.webhook = webhook;
        this.acks = acks;
    }

    public record SendRequest(boolean confirmed, String reviewNote) {}

    public record Summary(
            String id,
            String partnerCode,
            String invoiceNo,
            String poNumber,
            String asnNumber,
            String environment,
            String status,
            String eventId,
            BigDecimal totalAmount,
            String currencyCode,
            int lineCount,
            String detail,
            long createdAt,
            long updatedAt,
            FunctionalAckQueryService.View functionalAck) {
        public static Summary from(IInvoice810Repository.Job j, Map<String, FunctionalAckQueryService.View> ackMap) {
            return new Summary(
                    j.id(),
                    j.partnerCode(),
                    j.invoiceNo(),
                    j.poNumber(),
                    j.asnNumber(),
                    j.environment(),
                    j.status(),
                    j.eventId(),
                    j.totalAmount(),
                    j.currencyCode(),
                    j.lineCount(),
                    j.detail(),
                    j.createdAt(),
                    j.updatedAt(),
                    j.eventId() == null || ackMap == null ? null : ackMap.get(j.eventId()));
        }
    }

    public record Page(List<Summary> items, long total, int page, int pageSize) {}

    @GetMapping("/config")
    public Response<Invoice810Service.ConfigurationView> config(@PathVariable String code) {
        return ok(service.configuration(code));
    }

    @PutMapping("/config")
    public Response<Invoice810Service.ConfigurationView> configure(
            @PathVariable String code, @RequestBody Invoice810Service.ConfigurationInput input) {
        service.configure(code, input);
        if (webhook != null) {
            webhook.configureLegacy(code, "810", input.enabled(), input.autoSend(), input.webhookToken());
        }
        return ok(service.configuration(code));
    }

    @PostMapping("/preview")
    public Response<Invoice810Service.Preview> preview(@PathVariable String code, @RequestBody String body) {
        return ok(service.preview(code, body));
    }

    @GetMapping("/jobs")
    public Response<Page> page(
            @PathVariable String code,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        var result = service.page(code, page, pageSize);
        var ackMap = resolveAcks(result.items());
        return ok(new Page(
                result.items().stream().map(j -> Summary.from(j, ackMap)).toList(),
                result.total(),
                result.page(),
                result.pageSize()));
    }

    @GetMapping("/jobs/{id}")
    public Response<IInvoice810Repository.Job> get(@PathVariable String code, @PathVariable String id) {
        return ok(service.get(code, id));
    }

    @GetMapping("/jobs/{id}/attempts")
    public Response<List<IInvoice810Repository.Attempt>> attempts(
            @PathVariable String code, @PathVariable String id) {
        return ok(service.attempts(code, id));
    }

    @PostMapping("/jobs/{id}/send")
    public Response<Summary> send(
            @PathVariable String code, @PathVariable String id, @RequestBody SendRequest request) {
        var updated = service.queue(code, id, request != null && request.confirmed(), request == null ? null : request.reviewNote());
        return ok(Summary.from(updated, resolveAcks(List.of(updated))));
    }

    Map<String, FunctionalAckQueryService.View> resolveAcks(List<IInvoice810Repository.Job> jobs) {
        if (acks == null || jobs == null || jobs.isEmpty()) {
            return Map.of();
        }
        List<String> eventIds = jobs.stream().map(IInvoice810Repository.Job::eventId).filter(Objects::nonNull).distinct().toList();
        return eventIds.isEmpty() ? Map.of() : acks.events(eventIds);
    }

    private static <T> Response<T> ok(T data) {
        return new Response<>("0000", "成功", data);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new Response<>("400", e.getMessage(), null));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Response<Void>> status(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode())
                .body(new Response<>(String.valueOf(e.getStatusCode().value()), e.getReason(), null));
    }
}
