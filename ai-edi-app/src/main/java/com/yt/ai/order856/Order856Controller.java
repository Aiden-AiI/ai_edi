package com.yt.ai.order856;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.domain.order856.service.ShipmentProgressPolicy;
import com.yt.ai.webhook.WebhookNodeService;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/as2/partners/{code}/order856")
public class Order856Controller {
    private final Order856Service service;
    private final WebhookNodeService webhook;
    public Order856Controller(Order856Service service) { this.service=service;this.webhook=null; }
    @Autowired
    public Order856Controller(Order856Service service,WebhookNodeService webhook) { this.service=service;this.webhook=webhook; }
    public record SendRequest(boolean confirmed, String reviewNote) {}
    public record Summary(String id, String partnerCode, String asnNumber, String purchaseOrder, String status, String eventId, String detail, long createdAt, long updatedAt, String mappingProfile, int packageCount, int itemCount,
                          ShipmentProgressPolicy.Notice shipment,
                          ShipmentProgressPolicy.Progress progress) {
        static Summary from(IOrder856Repository.Job j,ShipmentProgressPolicy.Progress progress) {
            var notice=ShipmentProgressPolicy.notice(j.x12());
            var preview=new ShipmentProgressPolicy.Notice(notice.asnNumber(),notice.purchaseOrder(),notice.usageIndicator(),notice.asnDate(),notice.packages().stream().limit(3).map(p -> new ShipmentProgressPolicy.Package(p.number(),p.trackingNumber(),p.carrier(),p.shipDate(),p.items().stream().limit(3).toList())).toList(),notice.error());
            var summary=progress==null?null:new ShipmentProgressPolicy.Progress(progress.status(),progress.label(),progress.notices(),List.of(),progress.issues().stream().limit(3).toList());
            return new Summary(j.id(),j.partnerCode(),j.asnNumber(),j.purchaseOrder(),j.status(),j.eventId(),j.detail(),j.createdAt(),j.updatedAt(),j.mappingProfile(),notice.packages().size(),notice.itemCount(),preview,summary);
        }
    }
    public record Detail(String id,String partnerCode,String asnNumber,String purchaseOrder,String payloadHash,String json,String x12,String status,String eventId,String detail,long createdAt,long updatedAt,String mappingProfile,
                         ShipmentProgressPolicy.Notice shipment,
                         ShipmentProgressPolicy.Progress progress) {
        static Detail from(Order856Service.ShipmentDetail d) {
            var j=d.job();
            return new Detail(j.id(),j.partnerCode(),j.asnNumber(),j.purchaseOrder(),j.payloadHash(),j.json(),j.x12(),j.status(),j.eventId(),j.detail(),j.createdAt(),j.updatedAt(),j.mappingProfile(),d.shipment(),d.progress());
        }
    }
    public record Page(List<Summary> items, long total, int page, int pageSize) {}
    @GetMapping("/config") public Response<Order856Service.ConfigurationView> config(@PathVariable String code) { return ok(service.configuration(code)); }
    @PutMapping("/config") public Response<Order856Service.ConfigurationView> configure(@PathVariable String code, @RequestBody Order856Service.ConfigurationInput input) { if(webhook==null) return ok(service.configure(code,input));
        webhook.configureLegacy(code,"856",input.enabled(),input.autoSend(),input.webhookToken());
        return ok(service.configuration(code)); }
    @PostMapping("/preview") public Response<Order856Service.Preview> preview(@PathVariable String code, @RequestBody String body) { return ok(service.preview(code, body)); }
    @GetMapping("/jobs") public Response<Page> page(@PathVariable String code, @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int pageSize, @RequestParam(required=false) String purchaseOrder, @RequestParam(required=false) String status) {
        var result = service.page(code, page, pageSize,purchaseOrder,status);
        return ok(summarize(service,result));
    }
    static Page summarize(Order856Service service,IOrder856Repository.Page result) {
        var progress=service.progress(result.items().stream().map(j -> new IOrder856Repository.OrderKey(j.partnerCode(),j.purchaseOrder())).distinct().toList());
        return new Page(result.items().stream().map(j -> Summary.from(j,progress.get(j.partnerCode()+"\u0000"+j.purchaseOrder()+"\u0000"+ShipmentProgressPolicy.notice(j.x12()).usageIndicator()))).toList(),result.total(),result.page(),result.pageSize());
    }
    @GetMapping("/jobs/{id}") public Response<Detail> get(@PathVariable String code, @PathVariable String id) { return ok(Detail.from(service.detail(code, id))); }
    @GetMapping("/jobs/{id}/attempts") public Response<List<IOrder856Repository.Attempt>> attempts(@PathVariable String code, @PathVariable String id) { return ok(service.attempts(code, id)); }
    @PostMapping("/jobs/{id}/send") public Response<Summary> send(@PathVariable String code, @PathVariable String id, @RequestBody SendRequest request) { return ok(Summary.from(service.queue(code, id, request.confirmed(), request.reviewNote()),null)); }
    private static <T> Response<T> ok(T data) { return new Response<>("0000", "成功", data); }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) { return ResponseEntity.badRequest().body(new Response<>("400", e.getMessage(), null)); }
    @ExceptionHandler(ResponseStatusException.class) public ResponseEntity<Response<Void>> status(ResponseStatusException e) { return ResponseEntity.status(e.getStatusCode()).body(new Response<>(String.valueOf(e.getStatusCode().value()), e.getReason(), null)); }
}
