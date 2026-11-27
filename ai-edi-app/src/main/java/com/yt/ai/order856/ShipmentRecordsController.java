package com.yt.ai.order856;

import com.yt.ai.api.response.Response;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** The ASN register includes notices without an original 850 order. */
@RestController
@RequestMapping("/api/admin/shipments")
public class ShipmentRecordsController {
    private final Order856Service service;
    public ShipmentRecordsController(Order856Service service) { this.service=service; }
    @GetMapping
    public Response<Order856Controller.Page> page(@RequestParam(required=false) String partner,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int pageSize,
            @RequestParam(required=false) String purchaseOrder, @RequestParam(required=false) String status,
            @RequestParam(required=false) String environment) {
        com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);
        if (com.yt.ai.governance.PartnerScopeFilter.isEmptyDenied()) {
            return new Response<>("0000", "成功", new Order856Controller.Page(java.util.List.of(), 0, page, pageSize));
        }
        var res = service.browse(partner, page, pageSize, purchaseOrder, status, environment);
        var scoped = com.yt.ai.governance.PartnerScopeFilter.filter(res.items(), r -> r.partnerCode());
        var filteredPage = new com.yt.ai.domain.order856.adapter.repository.IOrder856Repository.Page(scoped, scoped.size() == res.items().size() ? res.total() : scoped.size(), res.page(), res.pageSize());
        return new Response<>("0000","成功",Order856Controller.summarize(service,filteredPage));
    }
    public Response<Order856Controller.Page> page(String partner,int page,int pageSize,String purchaseOrder,String status) { return page(partner,page,pageSize,purchaseOrder,status,null); }
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new Response<>("400",e.getMessage(),null));
    }
}
