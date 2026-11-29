package com.yt.ai.ops;

import com.yt.ai.api.response.Response;
import com.yt.ai.governance.PartnerScopeFilter;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.security.RequirePermission;
import org.springframework.web.bind.annotation.*;

/** P2-1 运营 SLA 历史趋势查询控制器。 */
@RestController
@RequestMapping("/api/admin/monitoring")
public class MetricsRollupController {

    private final MetricsRollupService service;

    public MetricsRollupController(MetricsRollupService service) {
        this.service = service;
    }

    @GetMapping("/sla-trends")
    @RequirePermission(PermissionCode.VIEW)
    public Response<MetricsRollupService.SlaTrendView> slaTrends(
            @RequestParam(defaultValue = "24h") String range,
            @RequestParam(required = false) String partner) {
        PartnerScopeFilter.requirePartner(partner);
        return new Response<>(
                ResponseCode.SUCCESS.getCode(),
                ResponseCode.SUCCESS.getInfo(),
                service.trends(range, partner, PartnerScopeFilter.allowedPartners()));
    }
}
