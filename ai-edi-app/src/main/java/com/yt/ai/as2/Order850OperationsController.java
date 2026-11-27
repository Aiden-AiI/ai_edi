package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.api.response.Response;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.ops.DocumentReconcileService;
import com.yt.ai.order855.Order855Service;
import com.yt.ai.order856.Order856Service;
import com.yt.ai.types.enums.OrderResolution;
import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

/**
 * Additive APIs; legacy partner-bound array endpoints remain available.
 */
@RestController
@RequestMapping("/api/admin/order850")
public class Order850OperationsController {

    private final Order850Database db;

    private final Order850Runtime runtime;

    private final PartnerConfigurationService partners;

    private final As2Runtime as2;
    private final Order855Service confirmations;
    private final ObjectMapper json;
    private final Order856Service shipments;
    private volatile DocumentReconcileService reconcile;

    public Order850OperationsController(Order850Database db, Order850Runtime runtime, PartnerConfigurationService partners, As2Runtime as2, Order855Service confirmations, ObjectMapper json, Order856Service shipments) {
        this.shipments=shipments; this.db = db;
        this.runtime = runtime;
        this.partners = partners;
        this.as2 = as2;
        this.confirmations = confirmations;
        this.json = json;
    }

    @Autowired(required = false)
    void attachReconcile(DocumentReconcileService reconcile) {
        this.reconcile = reconcile;
    }

    private <T> Response<T> ok(T value) {
        return new Response<>("0000", "成功", value);
    }

    private void partner(String code) {
        if (code != null && !code.isBlank())
            partners.get(code);
    }

    @GetMapping("/jobs")
    public Response<IOrder850Repository.Page<ObjectNode>> jobs(@RequestParam(required = false) String partner, @RequestParam(required = false) String status, @RequestParam(required = false) String query, @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        partner(partner);
        com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);
        if (com.yt.ai.governance.PartnerScopeFilter.isEmptyDenied()) {
            return ok(new IOrder850Repository.Page<>(java.util.List.of(), 0, page, size, Map.of()));
        }
        var result = db.jobs(partner, status, query, page, size);
        var scopedJobs = com.yt.ai.governance.PartnerScopeFilter.filter(result.items(), j -> j.partnerCode());
        var states = confirmations.currentStates(scopedJobs);
        var shipmentStates=shipments.currentStates(scopedJobs);
        var badges = reconcile == null ? Map.<String, Object>of() : reconcile.badgesForOrders(scopedJobs);
        var items = scopedJobs.stream().map(job -> {
            ObjectNode value = json.valueToTree(job);
            value.set("shipmentState",json.valueToTree(shipmentStates.get(job.id())));
            value.set("currentState", json.valueToTree(states.get(job.id())));
            if (badges.containsKey(job.id())) {
                value.set("reconcileBadge", json.valueToTree(badges.get(job.id())));
            }
            return value;
        }).toList();
        return ok(new IOrder850Repository.Page<>(items, scopedJobs.size() == result.items().size() ? result.total() : scopedJobs.size(), result.page(), result.size(), result.counts()));
    }

    @GetMapping("/sources")
    public Response<IOrder850Repository.Page<Order850Runtime.Source>> sources(@RequestParam(required = false) String partner, @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "10") int size) {
        partner(partner);
        com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);
        if (com.yt.ai.governance.PartnerScopeFilter.isEmptyDenied()) {
            return ok(new IOrder850Repository.Page<>(java.util.List.of(), 0, page, size, Map.of()));
        }
        var res = db.sources(partner, page, size);
        var scoped = com.yt.ai.governance.PartnerScopeFilter.filter(res.items(), s -> s.partnerCode());
        return ok(new IOrder850Repository.Page<>(scoped, scoped.size() == res.items().size() ? res.total() : scoped.size(), res.page(), res.size(), res.counts()));
    }

    @GetMapping("/runs/{id}")
    public Response<Order850Runtime.Run> run(@PathVariable String id, @RequestParam String partner) throws Exception {
        com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);
        return ok(runtime.run(partner, id));
    }

    @GetMapping("/jobs/{id}/trace")
    public Response<Order850Runtime.OrderTrace> trace(@PathVariable String id, @RequestParam String partner) throws Exception {
        return ok(runtime.orderTrace(partner, id));
    }

    public record Reconcile(boolean delivered, boolean confirmed, String evidence) {
    }

    @PostMapping("/jobs/{id}/reconcile")
    public Response<Order850Runtime.Job> reconcile(@PathVariable String id, @RequestParam String partner, @RequestBody Reconcile request) {
        partner(partner);
        if (!request.confirmed() || request.evidence() == null || request.evidence().trim().length() < 5 || request.evidence().length() > 1024)
            throw new IllegalArgumentException("请确认已核对内部系统并填写5至1024字核对依据");
        return ok(db.resolve(partner, id, OrderResolution.fromConfirmedDelivery(request.delivered()), request.evidence().trim()));
    }

    @PostMapping("/jobs/{id}/refresh-result")
    public Response<Order850Runtime.Job> refreshResult(@PathVariable String id, @RequestParam String partner, @RequestBody Reconcile request) throws Exception {
        partner(partner);
        if (!request.confirmed())
            throw new IllegalArgumentException("请确认按已保存接口响应重新判定");
        return ok(runtime.refreshResponse(partner, id));
    }

    @GetMapping("/metrics")
    public Response<Map<String, Object>> metrics() {
        var metrics = new LinkedHashMap<>(runtime.metrics());
        metrics.putAll(as2.metrics());
        metrics.put("heapUsedBytes", ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
        return ok(metrics);
    }
}
