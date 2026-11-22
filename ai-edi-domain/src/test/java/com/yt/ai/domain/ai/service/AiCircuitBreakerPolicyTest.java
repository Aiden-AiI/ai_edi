package com.yt.ai.domain.ai.service;

import static org.junit.jupiter.api.Assertions.*;

import com.yt.ai.domain.ai.model.AiCapabilitySpec;
import com.yt.ai.domain.ai.model.AiGatewayState;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class AiCircuitBreakerPolicyTest {

    @Test
    void tripsAfterThresholdAndAllowsSingleHalfOpenProbeAfterCooldown() {
        var now = new AtomicReference<>(Instant.parse("2026-11-21T00:00:00Z"));
        Clock clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        var policy = new AiCircuitBreakerPolicy(clock, 5, 3, Duration.ofSeconds(60));
        assertEquals(AiGatewayState.AI_ON, policy.status().state());
        assertTrue(policy.tryAcquire());

        policy.onFailure("timeout-1");
        policy.onSuccess();
        policy.onFailure("timeout-2");
        assertEquals(AiGatewayState.AI_ON, policy.status().state());

        // 窗口5次内第3次失败触发 DEGRADED
        policy.onFailure("timeout-3");
        assertEquals(AiGatewayState.DEGRADED, policy.status().state());
        assertFalse(policy.tryAcquire());

        // 冷却未到前保持降级
        now.set(now.get().plusSeconds(30));
        assertEquals(AiGatewayState.DEGRADED, policy.status().state());
        assertFalse(policy.tryAcquire());

        // 冷却到期后仅允许1个探测请求进入 HALF_OPEN
        now.set(now.get().plusSeconds(31));
        assertEquals(AiGatewayState.HALF_OPEN, policy.status().state());
        assertTrue(policy.tryAcquire());
        assertFalse(policy.tryAcquire(), "HALF_OPEN 探测期间不允许并发请求穿透");

        // 探测失败回到 DEGRADED
        policy.onFailure("still-down");
        assertEquals(AiGatewayState.DEGRADED, policy.status().state());
        assertFalse(policy.tryAcquire());

        // 手工复位进入 HALF_OPEN 后探测成功恢复 AI_ON
        policy.resetToHalfOpen();
        assertEquals(AiGatewayState.HALF_OPEN, policy.status().state());
        assertTrue(policy.tryAcquire());
        policy.onSuccess();
        assertEquals(AiGatewayState.AI_ON, policy.status().state());
        assertEquals(0, policy.status().consecutiveFailures());
    }

    @Test
    void capabilitySpecRejectsMissingFallbackOrGate() {
        assertThrows(IllegalArgumentException.class, () ->
                new AiCapabilitySpec("cap", "name", "flag", "", "gate", true));
        assertThrows(IllegalArgumentException.class, () ->
                new AiCapabilitySpec("cap", "name", "flag", "fallback", " ", true));
        assertDoesNotThrow(() ->
                new AiCapabilitySpec("cap", "name", "flag", "rule-kb", "schema-check", true));
    }
}
