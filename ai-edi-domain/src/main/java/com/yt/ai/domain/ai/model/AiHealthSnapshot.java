package com.yt.ai.domain.ai.model;

import java.time.Instant;
import java.util.List;

/** AI 网关健康状态与预算快照，供前端全局状态条与配置页消费。 */
public record AiHealthSnapshot(
        AiGatewayState state,
        String reason,
        long dailyTokensUsed,
        long dailyTokenBudget,
        Instant nextProbeAt,
        int consecutiveFailures,
        List<CapabilityHealth> capabilities) {

    public AiHealthSnapshot {
        capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
    }

    public record CapabilityHealth(
            String id,
            String name,
            String featureFlag,
            boolean enabled,
            String deterministicFallback,
            String verificationGate,
            boolean readOnly) {}
}
