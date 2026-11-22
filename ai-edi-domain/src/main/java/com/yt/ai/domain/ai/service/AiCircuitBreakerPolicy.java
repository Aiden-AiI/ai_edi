package com.yt.ai.domain.ai.service;

import com.yt.ai.domain.ai.model.AiGatewayState;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 纯内存四态熔断策略：连续或窗口内高频失败时自动切换为 DEGRADED（规则模式），
 * 冷却后放行单次探测请求（HALF_OPEN）。
 */
public class AiCircuitBreakerPolicy {

    private final Clock clock;
    private final int windowSize;
    private final int failureThreshold;
    private final Duration cooldown;

    private final Deque<Boolean> recentOutcomes = new ArrayDeque<>();
    private AiGatewayState state = AiGatewayState.AI_ON;
    private Instant openUntil;
    private boolean probeInFlight;
    private int consecutiveFailures;
    private String lastReason = "";

    public AiCircuitBreakerPolicy() {
        this(Clock.systemUTC(), 5, 3, Duration.ofSeconds(60));
    }

    public AiCircuitBreakerPolicy(Clock clock, int windowSize, int failureThreshold, Duration cooldown) {
        if (windowSize < 1 || failureThreshold < 1 || failureThreshold > windowSize) {
            throw new IllegalArgumentException("熔断窗口与阈值参数无效");
        }
        this.clock = clock;
        this.windowSize = windowSize;
        this.failureThreshold = failureThreshold;
        this.cooldown = cooldown;
    }

    public synchronized boolean tryAcquire() {
        Instant now = clock.instant();
        return switch (state) {
            case AI_ON -> true;
            case AI_OFF -> false;
            case DEGRADED -> {
                if (openUntil != null && now.isBefore(openUntil)) {
                    yield false;
                }
                state = AiGatewayState.HALF_OPEN;
                probeInFlight = true;
                yield true;
            }
            case HALF_OPEN -> {
                if (probeInFlight) {
                    yield false;
                }
                probeInFlight = true;
                yield true;
            }
        };
    }

    public synchronized void onSuccess() {
        consecutiveFailures = 0;
        if (state == AiGatewayState.HALF_OPEN || state == AiGatewayState.DEGRADED) {
            recentOutcomes.clear();
            state = AiGatewayState.AI_ON;
            openUntil = null;
            probeInFlight = false;
            lastReason = "";
            return;
        }
        recordOutcome(false);
        lastReason = "";
    }

    public synchronized void onFailure(String reason) {
        consecutiveFailures++;
        lastReason = reason == null ? "" : reason;
        if (state == AiGatewayState.HALF_OPEN) {
            tripDegraded(lastReason);
            return;
        }
        if (state == AiGatewayState.AI_ON) {
            recordOutcome(true);
            long failures = recentOutcomes.stream().filter(Boolean::booleanValue).count();
            if (failures >= failureThreshold) {
                tripDegraded(lastReason);
            }
        }
    }

    public synchronized void resetToHalfOpen() {
        recentOutcomes.clear();
        consecutiveFailures = 0;
        openUntil = null;
        probeInFlight = false;
        state = AiGatewayState.HALF_OPEN;
        lastReason = "已手工重置熔断器，等待下次探测";
    }

    public synchronized CircuitStatus status() {
        Instant now = clock.instant();
        AiGatewayState visible = state;
        Instant probeAt = openUntil;
        if (state == AiGatewayState.DEGRADED && openUntil != null && !now.isBefore(openUntil)) {
            visible = AiGatewayState.HALF_OPEN;
            probeAt = null;
        }
        return new CircuitStatus(visible, lastReason, probeAt, consecutiveFailures);
    }

    private void recordOutcome(boolean failed) {
        recentOutcomes.addLast(failed);
        while (recentOutcomes.size() > windowSize) {
            recentOutcomes.removeFirst();
        }
    }

    private void tripDegraded(String reason) {
        state = AiGatewayState.DEGRADED;
        openUntil = clock.instant().plus(cooldown);
        probeInFlight = false;
        recentOutcomes.clear();
        lastReason = reason == null || reason.isBlank() ? "模型连续调用失败，已自动降级为规则模式" : reason;
    }

    public record CircuitStatus(
            AiGatewayState state,
            String reason,
            Instant nextProbeAt,
            int consecutiveFailures) {}
}
