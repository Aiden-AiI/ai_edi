package com.yt.ai.as2;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.ai.adapter.repository.IAiUsageRepository;
import com.yt.ai.domain.ai.model.AiHealthSnapshot;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.security.RequirePermission;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** AI 网关健康状态、能力兜底清单与熔断手工复位接口。 */
@RestController
@RequestMapping("/api/admin/ai")
public class AiHealthController {

    private final AiGatewayService gateway;

    public AiHealthController(AiGatewayService gateway) {
        this.gateway = gateway;
    }

    @GetMapping("/health")
    @RequirePermission(PermissionCode.VIEW)
    public Response<AiHealthSnapshot> health() {
        return new Response<>("0000", "成功", gateway.health());
    }

    @GetMapping("/usage/today")
    @RequirePermission(PermissionCode.VIEW)
    public Response<List<IAiUsageRepository.DailyCapabilityUsage>> todayUsage() {
        return new Response<>("0000", "成功", gateway.todayBreakdown());
    }

    @PostMapping("/circuit/reset")
    @RequirePermission(value = PermissionCode.SYSTEM_ADMIN, auditAction = "AI_CIRCUIT_RESET", resourceType = "AI_GATEWAY")
    public Response<AiHealthSnapshot> resetCircuit() {
        gateway.resetCircuit();
        return new Response<>("0000", "熔断器已复位，等待下次探测", gateway.health());
    }
}
