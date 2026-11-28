package com.yt.ai.order855;

import com.yt.ai.api.response.Response;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Cross-partner confirmation register; does not depend on an original 850 order. */
@RestController
@RequestMapping("/api/admin/confirmations")
public class ConfirmationRecordsController {
    private final Order855Service service;
    public ConfirmationRecordsController(Order855Service service) { this.service = service; }
    @GetMapping
    public Response<Order855Controller.Page> page(@RequestParam(required=false) String partner,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int pageSize,
            @RequestParam(required=false) String purchaseOrder, @RequestParam(required=false) String status,
            @RequestParam(required=false) String environment) {
        com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);
        var result = service.browse(partner, page, pageSize, purchaseOrder, status, environment,
                com.yt.ai.governance.PartnerScopeFilter.allowedPartners());
        return new Response<>("0000", "成功", new Order855Controller.Page(result.items().stream()
                .map(Order855Controller.Summary::from).toList(),
                result.total(), result.page(), result.pageSize()));
    }
    public Response<Order855Controller.Page> page(String partner,int page,int pageSize,String purchaseOrder,String status) {
        return page(partner,page,pageSize,purchaseOrder,status,null);
    }
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new Response<>("400", e.getMessage(), null));
    }
}
