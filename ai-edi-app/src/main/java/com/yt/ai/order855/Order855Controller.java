package com.yt.ai.order855;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.webhook.WebhookNodeService;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/as2/partners/{code}/order855")
public class Order855Controller {
    private final Order855Service service;
    private final WebhookNodeService webhook;
    public Order855Controller(Order855Service service) { this.service=service;this.webhook=null; }
    @Autowired
    public Order855Controller(Order855Service service,WebhookNodeService webhook) { this.service=service;this.webhook=webhook; }
    public record SendRequest(boolean confirmed, String reviewNote) {}
    public record Summary(String id, String partnerCode, String orderId, String purchaseOrder, String status, String eventId, String detail, long createdAt, long updatedAt) {
        static Summary from(IOrder855Repository.Job j) { return new Summary(j.id(), j.partnerCode(), j.orderId(), j.purchaseOrder(), j.status(), j.eventId(), j.detail(), j.createdAt(), j.updatedAt()); }
    }
    public record Page(List<Summary> items, long total, int page, int pageSize) {}
    @GetMapping("/config") public Response<Order855Service.ConfigurationView> config(@PathVariable String code) { return ok(service.configuration(code)); }
    @PutMapping("/config") public Response<Order855Service.ConfigurationView> configure(@PathVariable String code, @RequestBody Order855Service.ConfigurationInput input) { if(webhook==null) return ok(service.configure(code,input));
        webhook.configureLegacy(code,"855",input.enabled(),input.autoSend(),input.webhookToken());
        return ok(service.configuration(code)); }
    @GetMapping("/map") public Response<Order855Service.MappingProfile> mapping(@PathVariable String code) { return ok(service.mapping(code)); }
    @PostMapping("/preview") public Response<Order855Service.Preview> preview(@PathVariable String code, @RequestBody String body) { return ok(service.preview(code, body)); }
    @GetMapping("/jobs") public Response<Page> page(@PathVariable String code, @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int pageSize) {
        var result = service.page(code, page, pageSize);
        return ok(new Page(result.items().stream().map(Summary::from).toList(), result.total(), result.page(), result.pageSize()));
    }
    @GetMapping("/jobs/{id}") public Response<IOrder855Repository.Job> get(@PathVariable String code, @PathVariable String id) { return ok(service.get(code, id)); }
    @GetMapping("/jobs/{id}/attempts") public Response<List<IOrder855Repository.Attempt>> attempts(@PathVariable String code, @PathVariable String id) { return ok(service.attempts(code, id)); }
    @PostMapping("/jobs/{id}/send") public Response<Summary> send(@PathVariable String code, @PathVariable String id, @RequestBody SendRequest request) { return ok(Summary.from(service.queue(code, id, request.confirmed(), request.reviewNote()))); }
    private static <T> Response<T> ok(T data) { return new Response<>("0000", "成功", data); }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) { return ResponseEntity.badRequest().body(new Response<>("400", e.getMessage(), null)); }
    @ExceptionHandler(ResponseStatusException.class) public ResponseEntity<Response<Void>> status(ResponseStatusException e) { return ResponseEntity.status(e.getStatusCode()).body(new Response<>(String.valueOf(e.getStatusCode().value()), e.getReason(), null)); }
}
