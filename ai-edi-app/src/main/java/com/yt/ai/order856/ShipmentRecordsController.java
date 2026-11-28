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
        var res = service.browse(partner, page, pageSize, purchaseOrder, status, environment,
                com.yt.ai.governance.PartnerScopeFilter.allowedPartners());
        return new Response<>("0000","成功",Order856Controller.summarize(service,res));
    }
    public Response<Order856Controller.Page> page(String partner,int page,int pageSize,String purchaseOrder,String status) { return page(partner,page,pageSize,purchaseOrder,status,null); }
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new Response<>("400",e.getMessage(),null));
    }
}
