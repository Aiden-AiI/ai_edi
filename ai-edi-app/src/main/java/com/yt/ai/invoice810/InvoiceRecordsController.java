package com.yt.ai.invoice810;

import com.yt.ai.api.response.Response;
import com.yt.ai.as2.FunctionalAckQueryService;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 跨伙伴 810 发票记录台账查询接口（受 RBAC partnerScopes 范围自动过滤，并关联 997 状态）。 */
@RestController
@RequestMapping("/api/admin/invoices")
public class InvoiceRecordsController {

    private final Invoice810Service service;
    private final FunctionalAckQueryService acks;

    public InvoiceRecordsController(Invoice810Service service) {
        this(service, null);
    }

    @Autowired
    public InvoiceRecordsController(
            Invoice810Service service,
            @Autowired(required = false) FunctionalAckQueryService acks) {
        this.service = service;
        this.acks = acks;
    }

    @GetMapping
    public Response<Invoice810Controller.Page> page(
            @RequestParam(required = false) String partner,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String invoiceNo,
            @RequestParam(required = false) String poNumber,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String environment) {
        AdminPrincipal principal = AdminPrincipalContext.current().orElse(null);
        Set<String> allowed = principal == null ? Set.of() : principal.partnerScopes();
        var result = service.browse(partner, page, pageSize, invoiceNo, poNumber, status, environment, allowed);
        Map<String, FunctionalAckQueryService.View> ackMap = Map.of();
        if (acks != null && !result.items().isEmpty()) {
            List<String> events = result.items().stream()
                    .map(IInvoice810Repository.Job::eventId)
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();
            if (!events.isEmpty()) {
                ackMap = acks.events(events);
            }
        }
        var finalAckMap = ackMap;
        return new Response<>(
                "0000",
                "成功",
                new Invoice810Controller.Page(
                        result.items().stream().map(j -> Invoice810Controller.Summary.from(j, finalAckMap)).toList(),
                        result.total(),
                        result.page(),
                        result.pageSize()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new Response<>("400", e.getMessage(), null));
    }
}
