package com.yt.ai.as2;

import com.yt.ai.as2.runtime.AgentTrace;
import com.yt.ai.config.AiGovernanceSettings;
import com.yt.ai.domain.ai.adapter.repository.IAiUsageRepository;
import com.yt.ai.domain.ai.model.AgentTelemetry;
import com.yt.ai.domain.ai.model.AiGatewayState;
import com.yt.ai.domain.ai.model.AiHealthSnapshot;
import com.yt.ai.domain.ai.model.AiHealthSnapshot.CapabilityHealth;
import com.yt.ai.domain.ai.service.AiCircuitBreakerPolicy;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.governance.DataGovernanceService;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 统一 AI 网关：四态熔断、能力开关、日预算、同证据缓存与自动降级。
 *
 * <p>核心原则：模型不可用或超预算时平稳返回空/降级，永不阻塞确定性 EDI 主链路。
 */
@Slf4j
@Service
public class AiGatewayService {

    public record GatewayRequest(
            String capabilityId,
            String phase,
            String systemPrompt,
            String userPrompt,
            Integer outputLimit,
            int timeoutMs,
            String cacheKey) {
        public GatewayRequest(String capabilityId, String phase, String systemPrompt, String userPrompt) {
            this(capabilityId, phase, systemPrompt, userPrompt, null, 0, "");
        }
    }

    public record GatewayReply(String content, String model, boolean cached, long promptTokens, long completionTokens) {}

    private record CacheEntry(GatewayReply reply, Instant expiresAt) {}

    private final AiModelService models;
    private final AiCapabilityRegistry registry;
    private final AiGovernanceSettings settings;
    private final IAiUsageRepository usageRepository;
    private final Clock clock;
    private final AiCircuitBreakerPolicy circuitBreaker;
    private final ConcurrentHashMap<String, CacheEntry> cache = new ConcurrentHashMap<>();
    private final ThreadLocal<Boolean> inGatewayCall = new ThreadLocal<>();
    private volatile DataGovernanceService dataGovernance;

    @Autowired(required = false)
    void attachDataGovernance(DataGovernanceService dataGovernance) {
        this.dataGovernance = dataGovernance;
    }

    @Autowired
    public AiGatewayService(
            AiModelService models,
            AiCapabilityRegistry registry,
            AiGovernanceSettings settings,
            IAiUsageRepository usageRepository) {
        this(models, registry, settings, usageRepository, Clock.systemUTC());
    }

    public AiGatewayService(
            AiModelService models,
            AiCapabilityRegistry registry,
            AiGovernanceSettings settings,
            IAiUsageRepository usageRepository,
            Clock clock) {
        this.models = models;
        this.registry = registry;
        this.settings = settings;
        this.usageRepository = usageRepository;
        this.clock = clock;
        this.circuitBreaker = new AiCircuitBreakerPolicy(
                clock,
                Math.max(1, settings.getCircuitWindowSize()),
                Math.max(1, Math.min(settings.getCircuitFailureThreshold(), settings.getCircuitWindowSize())),
                Duration.ofSeconds(Math.max(5, settings.getCircuitCooldownSeconds())));
        if (models != null) {
            models.attachDailyBudgetGuard(this::overDailyBudget, this::recordDirectModelCallUsage);
        }
    }

    public boolean isCapabilityAvailable(String capabilityId) {
        if (!settings.isEnabled() || !registry.isEnabled(capabilityId)) {
            return false;
        }
        if (overDailyBudget()) {
            return false;
        }
        if (!endpointConfigured()) {
            return false;
        }
        if (!isGovernanceEndpointAllowed()) {
            return false;
        }
        var status = circuitBreaker.status();
        return status.state() != AiGatewayState.DEGRADED;
    }

    public Optional<GatewayReply> invoke(GatewayRequest request) {
        if (request == null || !isCapabilityAvailable(request.capabilityId())) {
            return Optional.empty();
        }
        AiModelService.View view = safeTaskView();
        if (view == null || !view.enabled() || (!view.keyConfigured() && !AiModelService.isLoopbackHttpUrl(view.baseUrl()))) {
            return Optional.empty();
        }
        if (dataGovernance != null && !dataGovernance.isModelEndpointAllowed(view.baseUrl())) {
            log.warn("AI_GATEWAY_BLOCKED_LOCAL_ONLY capability={} baseUrl={}", request.capabilityId(), extractHost(view.baseUrl()));
            return Optional.empty();
        }
        String effectiveUserPrompt = dataGovernance == null
                ? request.userPrompt()
                : dataGovernance.sanitizeText(request.userPrompt());
        String cacheKey = buildCacheKey(request.capabilityId(), request.cacheKey(), view.model());
        if (cacheKey != null) {
            GatewayReply hit = getCached(cacheKey);
            if (hit != null) {
                return Optional.of(hit);
            }
        }
        if (!circuitBreaker.tryAcquire()) {
            return Optional.empty();
        }
        int effectiveTimeout = settings.getTimeoutMs();
        if (request.timeoutMs() > 0) {
            effectiveTimeout = Math.min(request.timeoutMs(), settings.getTimeoutMs());
        }
        String host = extractHost(view.baseUrl());
        inGatewayCall.set(Boolean.TRUE);
        try (var ignored = AgentTrace.scopedPhase(request.phase() == null || request.phase().isBlank() ? "DEFAULT" : request.phase())) {
            String answer = models.completeForHost(
                    request.systemPrompt(),
                    effectiveUserPrompt,
                    host,
                    request.outputLimit() == null ? 0 : request.outputLimit(),
                    effectiveTimeout);
            circuitBreaker.onSuccess();
            TokenCounts tokens = extractLatestUsage(request.systemPrompt(), effectiveUserPrompt, answer);
            persistUsage(safeText(view.provider(), "default"), request.capabilityId(), tokens.promptTokens(), tokens.completionTokens());
            var reply = new GatewayReply(answer, view.model(), false, tokens.promptTokens(), tokens.completionTokens());
            if (cacheKey != null) {
                putCache(cacheKey, new GatewayReply(answer, view.model(), true, tokens.promptTokens(), tokens.completionTokens()));
            }
            return Optional.of(reply);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            recordFailedGatewayCallUsage(view.provider(), request.capabilityId(), request.systemPrompt(), effectiveUserPrompt);
            circuitBreaker.onFailure("AI调用被中断");
            return Optional.empty();
        } catch (Exception ex) {
            recordFailedGatewayCallUsage(view.provider(), request.capabilityId(), request.systemPrompt(), effectiveUserPrompt);
            recordFailure(request.capabilityId(), ex);
            return Optional.empty();
        } finally {
            inGatewayCall.remove();
        }
    }

    private void recordFailedGatewayCallUsage(String providerId, String capabilityId, String sys, String user) {
        var snapshot = AgentTrace.snapshot();
        if (snapshot == null || snapshot.modelCalls().isEmpty()) {
            return;
        }
        var last = snapshot.modelCalls().get(snapshot.modelCalls().size() - 1);
        long promptTokens = last.usage() != null && last.usage().inputTokens() != null
                ? last.usage().inputTokens()
                : Math.max(1L, (Objects.toString(sys, "") + Objects.toString(user, "")).getBytes(StandardCharsets.UTF_8).length / 4L);
        long completionTokens = last.usage() != null && last.usage().outputTokens() != null
                ? last.usage().outputTokens()
                : 0L;
        recordUsageOnly(capabilityId, providerId, promptTokens, completionTokens);
    }

    private void recordDirectModelCallUsage(AgentTelemetry.ModelCall call) {
        if (Boolean.TRUE.equals(inGatewayCall.get()) || call == null) {
            return;
        }
        long promptTokens = call.usage() != null && call.usage().inputTokens() != null
                ? Math.max(0L, call.usage().inputTokens())
                : Math.max(1L, call.inputBytes() / 4L);
        long completionTokens = call.usage() != null && call.usage().outputTokens() != null
                ? Math.max(0L, call.usage().outputTokens())
                : 0L;
        String capability = call.phase() != null && call.phase().startsWith("INTENT")
                ? AiCapabilityRegistry.CAP_AGENT_INTENT
                : AiCapabilityRegistry.CAP_AGENT_CHAT;
        recordUsageOnly(capability, safeText(call.provider(), "agent"), promptTokens, completionTokens);
    }

    public void recordSuccess(String capabilityId, String providerId, long promptTokens, long completionTokens) {
        circuitBreaker.onSuccess();
        persistUsage(safeText(providerId, "default"), safeText(capabilityId, "unknown"), promptTokens, completionTokens);
    }

    /** 记录失败/中断前已实际消耗的 Token，防止异常退出绕过日预算上限。 */
    public void recordUsageOnly(String capabilityId, String providerId, long promptTokens, long completionTokens) {
        if (promptTokens <= 0 && completionTokens <= 0) {
            return;
        }
        persistUsage(safeText(providerId, "default"), safeText(capabilityId, "unknown"), promptTokens, completionTokens);
    }

    public void recordFailure(String capabilityId, Throwable error) {
        String reason = error == null
                ? "AI服务调用失败"
                : AiModelService.connectionFailure(error);
        log.warn("AI_GATEWAY_FAILURE capability={} reason={}", capabilityId, reason);
        circuitBreaker.onFailure(reason);
    }

    public void resetCircuit() {
        circuitBreaker.resetToHalfOpen();
        cache.clear();
    }

    public AiHealthSnapshot health() {
        long used = safeDailyTokens();
        long budget = settings.getDailyTokenBudget();
        boolean configured = endpointConfigured();
        var circuit = circuitBreaker.status();
        AiGatewayState effectiveState;
        String reason;
        if (!settings.isEnabled()) {
            effectiveState = AiGatewayState.AI_OFF;
            reason = "管理员已关闭 AI 总开关，当前运行于规则模式";
        } else if (budget > 0 && used >= budget) {
            effectiveState = AiGatewayState.AI_OFF;
            reason = "已达到今日 Token 预算上限（" + budget + "），已自动切换为规则模式";
        } else if (!configured) {
            effectiveState = AiGatewayState.AI_OFF;
            reason = "尚未启用模型或缺少供应商连接配置";
        } else if (!isGovernanceEndpointAllowed()) {
            effectiveState = AiGatewayState.AI_OFF;
            reason = "当前数据治理策略要求仅使用本地模型端点";
        } else {
            effectiveState = circuit.state();
            reason = circuit.reason();
        }
        List<CapabilityHealth> caps = registry.all().stream()
                .map(spec -> new CapabilityHealth(
                        spec.id(),
                        spec.name(),
                        spec.featureFlag(),
                        effectiveState == AiGatewayState.AI_ON && settings.capabilityEnabled(spec.featureFlag()),
                        spec.deterministicFallback(),
                        spec.verificationGate(),
                        spec.readOnly()))
                .toList();
        return new AiHealthSnapshot(
                effectiveState,
                reason,
                used,
                budget,
                effectiveState == AiGatewayState.DEGRADED ? circuit.nextProbeAt() : null,
                circuit.consecutiveFailures(),
                caps);
    }

    public List<IAiUsageRepository.DailyCapabilityUsage> todayBreakdown() {
        if (usageRepository == null) return List.of();
        try {
            return usageRepository.dailyBreakdown(todayKey(), currentOrgId());
        } catch (RuntimeException ex) {
            log.warn("读取今日AI用量明细失败: {}", ex.getMessage());
            return List.of();
        }
    }

    private boolean overDailyBudget() {
        long budget = settings.getDailyTokenBudget();
        return budget > 0 && safeDailyTokens() >= budget;
    }

    private long safeDailyTokens() {
        if (usageRepository == null) return 0L;
        try {
            return usageRepository.dailyTotalTokens(todayKey(), currentOrgId());
        } catch (RuntimeException ex) {
            log.warn("读取今日AI用量失败: {}", ex.getMessage());
            return 0L;
        }
    }

    private void persistUsage(String providerId, String capabilityId, long promptTokens, long completionTokens) {
        if (usageRepository == null) return;
        try {
            usageRepository.recordUsage(
                    todayKey(),
                    currentOrgId(),
                    providerId,
                    capabilityId,
                    promptTokens,
                    completionTokens,
                    clock.millis());
        } catch (RuntimeException ex) {
            log.warn("保存AI用量统计失败: {}", ex.getMessage());
        }
    }

    private boolean endpointConfigured() {
        var view = safeTaskView();
        if (view == null || !view.enabled()) return false;
        if (view.baseUrl() == null || view.baseUrl().isBlank()) return false;
        return view.keyConfigured() || AiModelService.isLoopbackHttpUrl(view.baseUrl());
    }

    private boolean isGovernanceEndpointAllowed() {
        if (dataGovernance == null) {
            return true;
        }
        var view = safeTaskView();
        if (view == null || view.baseUrl() == null || view.baseUrl().isBlank()) {
            return true;
        }
        return dataGovernance.isModelEndpointAllowed(view.baseUrl());
    }

    private AiModelService.View safeTaskView() {
        try {
            var v = models.taskView();
            return v != null ? v : models.view();
        } catch (Exception ex) {
            try {
                return models.view();
            } catch (Exception ignored) {
                return null;
            }
        }
    }

    private String todayKey() {
        return LocalDate.now(clock.withZone(ZoneOffset.UTC)).toString();
    }

    private static String currentOrgId() {
        return AdminPrincipalContext.current()
                .map(RbacModels.AdminPrincipal::orgId)
                .orElse(RbacModels.DEFAULT_ORG_ID);
    }

    private static String extractHost(String baseUrl) {
        try {
            String host = URI.create(Objects.toString(baseUrl, "")).getHost();
            return host == null ? "" : host;
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }

    private String buildCacheKey(String cap, String rawKey, String model) {
        if (settings.getCacheTtlSeconds() <= 0 || rawKey == null || rawKey.isBlank()) {
            return null;
        }
        return cap + ":" + safeText(model, "default") + ":" + rawKey;
    }

    private GatewayReply getCached(String key) {
        CacheEntry entry = cache.get(key);
        if (entry == null) return null;
        if (clock.instant().isAfter(entry.expiresAt())) {
            cache.remove(key, entry);
            return null;
        }
        return entry.reply();
    }

    private void putCache(String key, GatewayReply reply) {
        if (cache.size() >= 256) {
            Instant now = clock.instant();
            cache.entrySet().removeIf(e -> now.isAfter(e.getValue().expiresAt()));
            if (cache.size() >= 256) {
                cache.clear();
            }
        }
        cache.put(key, new CacheEntry(reply, clock.instant().plusSeconds(settings.getCacheTtlSeconds())));
    }

    private TokenCounts extractLatestUsage(String sys, String user, String answer) {
        var snapshot = AgentTrace.snapshot();
        if (snapshot != null && !snapshot.modelCalls().isEmpty()) {
            var last = snapshot.modelCalls().get(snapshot.modelCalls().size() - 1);
            if (last.usage() != null && last.usage().inputTokens() != null && last.usage().outputTokens() != null) {
                return new TokenCounts(last.usage().inputTokens(), last.usage().outputTokens());
            }
        }
        long estPrompt = Math.max(1L, (Objects.toString(sys, "") + Objects.toString(user, "")).getBytes(StandardCharsets.UTF_8).length / 4L);
        long estCompletion = Math.max(1L, Objects.toString(answer, "").getBytes(StandardCharsets.UTF_8).length / 4L);
        return new TokenCounts(estPrompt, estCompletion);
    }

    private static String safeText(String val, String fallback) {
        return val == null || val.isBlank() ? fallback : val.trim();
    }

    private record TokenCounts(long promptTokens, long completionTokens) {}
}
