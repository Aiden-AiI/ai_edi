package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.api.response.Response;
import com.yt.ai.domain.security.InputValidation;
import com.yt.ai.governance.PartnerScopeFilter;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/ai")
public class EdiReadToolController {

    private final Order850Database orders;

    private final OpenObserveLogService logs;

    private final McpReadToolsService mcp;

    public EdiReadToolController(Order850Database orders, OpenObserveLogService logs, McpReadToolsService mcp) {
        this.orders = orders;
        this.logs = logs;
        this.mcp = mcp;
    }

    private <T> Response<T> ok(T data) {
        return new Response<>("0000", "成功", data);
    }

    @GetMapping("/connectors/mcp")
    public Response<McpReadToolsService.View> view() {
        return ok(mcp.view());
    }

    @PutMapping("/connectors/mcp")
    public Response<McpReadToolsService.View> save(@RequestBody McpReadToolsService.Config value) {
        return ok(mcp.save(value));
    }

    @PostMapping("/connectors/mcp/tools")
    public Response<List<McpReadToolsService.Tool>> tools() throws Exception {
        return ok(mcp.tools());
    }

    @PostMapping("/connectors/mcp/order-logs")
    public Response<OpenObserveLogService.Result> gatewayLogs(@RequestBody AiWorkbenchController.LogQuery q) throws Exception {
        if (q == null) {
            throw new IllegalArgumentException("查询参数不能为空");
        }
        String order = InputValidation.requireText(q.order(), "订单号", 128);
        AiActivityService.requireOrderLogAccess(orders, order);
        var result = mcp.call("edi_search_order_logs", Map.of("order", order, "start", q.start(), "end", q.end()));
        return ok(new ObjectMapper().treeToValue(result, OpenObserveLogService.Result.class));
    }

    public record Query(String partner, String order) {
    }

    @PostMapping("/tools/order")
    public Response<List<Order850Runtime.Job>> order(@RequestBody Query value) {
        if (value == null) {
            throw new IllegalArgumentException("查询参数不能为空");
        }
        String order = InputValidation.requireText(value.order(), "订单号", 128);
        String partner = InputValidation.optionalText(value.partner(), "伙伴编码", 64);
        PartnerScopeFilter.requirePartner(partner);
        var allowed = PartnerScopeFilter.allowedPartners();
        var items = orders.exactOrderJobs(partner.isEmpty() ? null : partner, order, allowed);
        return ok(items
                .stream()
                .filter(j -> j.orderId().equals(order) && PartnerScopeFilter.allows(j.partnerCode()))
                .toList());
    }

    @PostMapping("/tools/order-logs")
    public Response<OpenObserveLogService.Result> logs(@RequestBody AiWorkbenchController.LogQuery value) throws Exception {
        if (value == null) {
            throw new IllegalArgumentException("查询参数不能为空");
        }
        String order = InputValidation.requireText(value.order(), "订单号", 128);
        AiActivityService.requireOrderLogAccess(orders, order);
        return ok(logs.search(order, value.start(), value.end()));
    }
}
