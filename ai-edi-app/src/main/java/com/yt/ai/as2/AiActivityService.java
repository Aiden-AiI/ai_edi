package com.yt.ai.as2;

import com.yt.ai.prompt.PromptCatalog;
import com.yt.ai.as2.runtime.AgentTrace;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.governance.PartnerScopeFilter;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.ops.OpsForbiddenException;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class AiActivityService implements com.yt.ai.config.GracefulExecutors.Participant {

    public record Analysis(String id, String status, AiEvidenceRepository.Scope scope, String text, String error, String updatedAt, List<OpenObserveLogService.Result> evidence) {
    }

    private final AiEvidenceRepository evidence;

    private final Order850Database orders;

    private final AiModelService model;

    private final OpenObserveLogService logs;

    private volatile IncidentAiService autoSettings;

    @Autowired
    void attachAutomatic(IncidentAiService settings) {
        autoSettings = settings;
    }

    private final ExecutorService worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16), r -> {
        var t = new Thread(r, "edi-ai-workbench");
        t.setDaemon(true);
        return t;
    }, new ThreadPoolExecutor.AbortPolicy());

    public AiActivityService(AiEvidenceRepository evidence, Order850Database orders, AiModelService model, OpenObserveLogService logs) {
        this.evidence = evidence;
        this.orders = orders;
        this.model = model;
        this.logs = logs;
    }

    public AiEvidenceRepository.Activity activity(AiEvidenceRepository.Scope scope) {
        if (scope == null) {
            throw new IllegalArgumentException("活动查询参数不能为空");
        }
        PartnerScopeFilter.requirePartner(scope.partner());
        if (PartnerScopeFilter.isEmptyDenied()) {
            return new AiEvidenceRepository.Activity(scope, true, "", 0, 0, 0, 0, 0, 0, Map.of(), List.of(), List.of(), List.of());
        }
        var allowed = PartnerScopeFilter.allowedPartners();
        var raw = (allowed == null || (scope.partner() != null && !scope.partner().isBlank()))
                ? evidence.activity(scope, orders)
                : evidence.activity(scope, orders, allowed);
        if (allowed == null || (scope.partner() != null && !scope.partner().isBlank())) {
            return raw;
        }
        // 非全伙伴主体查全局窗口时，按授权伙伴集过滤事件、重复组与订单，并重算统计指标
        var events = raw.events().stream().filter(e -> PartnerScopeFilter.allows(e.partnerCode())).toList();
        var filteredOrders = raw.orders().stream().filter(j -> PartnerScopeFilter.allows(j.partnerCode())).toList();
        var duplicates = raw.duplicates().stream().filter(d -> PartnerScopeFilter.allows(d.partner())).toList();
        long incoming = events.stream().filter(e -> "IN".equals(e.direction())).count();
        long outgoing = events.stream().filter(e -> "OUT".equals(e.direction())).count();
        long dupReceipts = duplicates.stream().mapToLong(AiEvidenceRepository.Duplicate::extra).sum();
        long httpErrors = filteredOrders.stream().filter(j -> "ERROR".equals(j.status())).count();
        long unconfirmed = filteredOrders.stream().filter(j -> "UNCONFIRMED".equals(j.status())).count();
        var statuses = new LinkedHashMap<String, Long>();
        for (var e : events) {
            statuses.merge(Objects.toString(e.status(), "UNKNOWN"), 1L, Long::sum);
        }
        return new AiEvidenceRepository.Activity(
                scope, raw.indexComplete(), raw.indexError(),
                events.size(), incoming, outgoing, dupReceipts, httpErrors, unconfirmed,
                statuses, duplicates, events, filteredOrders);
    }

    public void requireOrderLogAccess(String order) {
        requireOrderLogAccess(orders, order);
    }

    /** 非全伙伴主体仅允许查询自己授权伙伴名下已存在订单的日志，使用精确 order_id 命中防止 LIKE 前缀翻页漏判。 */
    public static void requireOrderLogAccess(Order850Database orders, String order) {
        var allowed = PartnerScopeFilter.allowedPartners();
        if (allowed == null) {
            return;
        }
        if (allowed.isEmpty()) {
            throw new OpsForbiddenException("无权查询订单关联日志");
        }
        boolean owned = orders.exactOrderJobs(null, order, allowed)
                .stream()
                .anyMatch(j -> order.equals(j.orderId()) && PartnerScopeFilter.allows(j.partnerCode()));
        if (!owned) {
            throw new OpsForbiddenException("无权查询该订单的关联日志");
        }
    }

    public Analysis start(AiEvidenceRepository.Scope scope) {
        var facts = activity(scope);
        String id = UUID.randomUUID().toString();
        var a = new Analysis(id, "QUEUED", scope, "", "", Instant.now().toString(), List.of());
        evidence.put("ANALYSIS", id, scope.partner(), a);
        final AdminPrincipal caller = AdminPrincipalContext.current().orElse(null);
        try {
            worker.execute(() -> {
                if (caller != null) {
                    AdminPrincipalContext.set(caller);
                }
                try {
                    executeAnalysis(a, facts);
                } finally {
                    AdminPrincipalContext.clear();
                }
            });
        } catch (RejectedExecutionException e) {
            evidence.put("ANALYSIS", id, scope.partner(), new Analysis(id, "ERROR", scope, "", "分析队列已满", Instant.now().toString(), List.of()));
        }
        return get(id);
    }

    private volatile AiGatewayService gateway;

    @Autowired(required = false)
    void attachGateway(AiGatewayService gateway) {
        this.gateway = gateway;
    }

    private void executeAnalysis(Analysis queued, AiEvidenceRepository.Activity facts) {
        String id = queued.id();
        var scope = queued.scope();
        var running = new Analysis(id, "RUNNING", scope, "", "", Instant.now().toString(), List.of());
        if (!evidence.replace("ANALYSIS", id, queued, running))
            return;
        var external = new ArrayList<OpenObserveLogService.Result>();
        try {
            var payload = collectLocalEvidence(facts);
            collectExternalEvidence(facts, scope, external);
            appendExternalModelEvidence(payload, external);
            if (gateway != null) {
                if (!gateway.isCapabilityAvailable(AiCapabilityRegistry.CAP_ACTIVITY_ANALYSIS)) {
                    completeAnalysis(running, fallbackActivitySummary(facts), external);
                    return;
                }
                String encoded = evidence.encode(payload);
                String hash = As2FileStore.hash(encoded.getBytes(StandardCharsets.UTF_8));
                var reply = gateway.invoke(new AiGatewayService.GatewayRequest(
                        AiCapabilityRegistry.CAP_ACTIVITY_ANALYSIS,
                        "ACTIVITY",
                        PromptCatalog.ACTIVITY_SYSTEM.text(),
                        encoded,
                        4096,
                        0,
                        hash));
                completeAnalysis(running, reply.map(AiGatewayService.GatewayReply::content).orElseGet(() -> fallbackActivitySummary(facts)), external);
                return;
            }
            String answer = requestAnalysis(payload);
            completeAnalysis(running, answer, external);
        } catch (Exception ex) {
            failAnalysis(running, ex, external);
        }
    }

    private static String fallbackActivitySummary(AiEvidenceRepository.Activity facts) {
        return "### 规则聚合摘要（AI 暂不可用，已切换为确定性统计）\n\n"
                + "- 窗口总事件：" + facts.total()
                + "（入站 " + facts.incoming() + " · 出站 " + facts.outgoing() + "）\n"
                + "- 传输重复次数：" + facts.duplicateReceipts()
                + " · 重复分组数：" + facts.duplicates().size() + "\n"
                + "- HTTP 异常订单：" + facts.httpErrors()
                + " · 待核对订单：" + facts.unconfirmed() + "\n\n"
                + "以上数据完全由数据库全量聚合生成；请在左侧直接核对重复组与证据列表。";
    }

    private Map<String, Object> collectLocalEvidence(AiEvidenceRepository.Activity facts) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("receipts", facts.incoming());
        payload.put("outgoing", facts.outgoing());
        payload.put("duplicateReceipts", facts.duplicateReceipts());
        payload.put("statuses", facts.statuses());
        payload.put("indexComplete", facts.indexComplete());
        payload.put("httpErrors", facts.httpErrors());
        payload.put("unconfirmed", facts.unconfirmed());
        payload.put("duplicates", facts.duplicates().stream().map(d -> Map.of("kind", d.kind(), "receipts", d.receipts(), "extra", d.extra(), "messageIds", d.messageIds())).toList());
        payload.put("orderEvidence", IntStream.range(0, Math.min(20, facts.orders().size())).mapToObj(index -> {
            var job = facts.orders().get(index);
            var item = new LinkedHashMap<String, Object>(orderEvidence(job, orders.attempts(job.partnerCode(), job.id())));
            item.put("alias", "ORDER-" + (index + 1));
            return item;
        }).toList());
        return payload;
    }

    private void collectExternalEvidence(AiEvidenceRepository.Activity facts, AiEvidenceRepository.Scope scope, List<OpenObserveLogService.Result> external) {
        for (var job : facts.orders().stream().limit(3).toList()) {
            try {
                long at = Instant.parse(job.timestamp()).toEpochMilli();
                external.add(logs.search(job.orderId(), Math.max(0, at - 300000), Math.max(at, Math.min(System.currentTimeMillis(), at + 1800000))));
            } catch (Exception ex) {
                external.add(new OpenObserveLogService.Result(job.orderId(), scope.start(), scope.end(), "QUERY_ERROR", Objects.toString(ex.getMessage(), "查询失败"), List.of(), "", false));
            }
        }
    }

    private static void appendExternalModelEvidence(Map<String, Object> payload, List<OpenObserveLogService.Result> external) {
        // Identifiers stay local; the configured model for this phase receives the sanitized evidence.
        payload.put("externalEvidence", IntStream.range(0, external.size()).mapToObj(index -> {
            var item = new LinkedHashMap<String, Object>(modelEvidence(external.get(index)));
            item.put("orderAlias", "ORDER-" + (index + 1));
            return item;
        }).toList());
    }

    private String requestAnalysis(Map<String, Object> payload) throws Exception {
        try (var role = AgentTrace.scopedPhase("ACTIVITY")) {
            return model.completeForHost(PromptCatalog.ACTIVITY_SYSTEM.text(), evidence.encode(payload), null, 4096);
        }
    }

    private void completeAnalysis(Analysis running, String answer, List<OpenObserveLogService.Result> external) {
        evidence.replace("ANALYSIS", running.id(), running, new Analysis(running.id(), "COMPLETED", running.scope(), answer, "", Instant.now().toString(), List.copyOf(external)));
    }

    private void failAnalysis(Analysis running, Exception error, List<OpenObserveLogService.Result> external) {
        evidence.replace("ANALYSIS", running.id(), running, new Analysis(running.id(), "ERROR", running.scope(), "", Objects.toString(error.getMessage(), "分析失败"), Instant.now().toString(), List.copyOf(external)));
    }

    static Map<String, Object> orderEvidence(Order850Runtime.Job job, List<IOrder850Repository.Attempt> attempts) {
        var result = new LinkedHashMap<String, Object>();
        result.put("alias", "ORDER");
        result.put("currentHttpStatus", job.status());
        result.put("currentHttpSummary", IncidentAiService.summarize(job.detail()));
        result.put("omsFinalStatus", "PENDING_VERIFICATION");
        result.put("latestHttpAttempt", attempts.isEmpty() ? Map.of() : attemptEvidence(attempts.get(0)));
        result.put("historicalHttpAttempts", attempts.stream().skip(1).map(AiActivityService::attemptEvidence).toList());
        return result;
    }

    private static Map<String, Object> attemptEvidence(IOrder850Repository.Attempt attempt) {
        return Map.of("status", attempt.status(), "summary", IncidentAiService.summarize(attempt.detail()));
    }

    public Analysis get(String id) {
        var a = evidence.get("ANALYSIS", id, Analysis.class);
        if (a == null)
            throw new IllegalArgumentException("分析任务不存在");
        requireAnalysisAccess(a);
        return a;
    }

    private static void requireAnalysisAccess(Analysis a) {
        var allowed = PartnerScopeFilter.allowedPartners();
        if (allowed == null) {
            return;
        }
        String partner = a.scope() == null ? "" : Objects.toString(a.scope().partner(), "").trim();
        if (partner.isEmpty()) {
            throw new OpsForbiddenException("全局分析记录仅限全伙伴权限账号查看");
        }
        PartnerScopeFilter.requirePartner(partner);
    }

    static Map<String, Object> modelEvidence(OpenObserveLogService.Result result) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("status", IncidentAiService.safeStatus(result.status()));
        payload.put("truncated", result.truncated());
        payload.put("logCount", result.logs().size());
        payload.put("omsFailureEvidenceCount", result.logs().stream().filter(x -> x.summary().contains("发现内部接口OMS同步失败日志")).count());
        payload.put("skuMissingEvidenceCount", result.logs().stream().filter(x -> x.summary().contains("SKU基础资料未维护或不存在")).count());
        payload.put("successTextEvidenceCount", result.logs().stream().filter(x -> x.summary().contains("发现含成功文案的日志")).count());
        var serviceAliases = new LinkedHashMap<String, String>();
        var traceAliases = new LinkedHashMap<String, String>();
        var logs = new ArrayList<Map<String, Object>>();
        for (var item : result.logs().stream().sorted(Comparator.comparing(OpenObserveLogService.Evidence::timestamp)).limit(30).toList()) {
            String diagnostic = AiLogSanitizer.diagnostic(item.diagnostic() == null || item.diagnostic().isBlank() ? item.summary() : item.diagnostic());
            // Sanitize again at the outbound boundary, including old stored evidence. Never export actual IDs or services.
            logs.add(Map.of("sequence", logs.size() + 1, "serviceAlias", serviceAliases.computeIfAbsent(item.service(), k -> "SERVICE-" + (serviceAliases.size() + 1)), "traceAlias", item.trace().isBlank() ? "" : traceAliases.computeIfAbsent(item.trace(), k -> "TRACE-" + (traceAliases.size() + 1)), "level", IncidentAiService.safeStatus(item.level()), "diagnostic", diagnostic));
        }
        payload.put("sanitizedLogs", logs);
        payload.put("sampledLogCount", logs.size());
        return payload;
    }

    public record Automatic(String fingerprint, String analysisId) {
    }

    @Scheduled(initialDelay = 45000, fixedDelay = 60000)
    public void automatic() {
        try {
            if (!automaticEnabled())
                return;
            long end = System.currentTimeMillis();
            var scope = new AiEvidenceRepository.Scope("", end - 86400000, end, "", "", 1, 20);
            var facts = activity(scope);
            if (facts.total() == 0 && facts.httpErrors() == 0 && facts.unconfirmed() == 0)
                return;
            String fingerprint = automaticFingerprint(facts);
            var prior = evidence.get("AUTOMATIC", "recent-activity", Automatic.class);
            if (prior != null && shouldSkipAutomatic(prior, get(prior.analysisId()), fingerprint, end))
                return;
            var next = start(scope);
            evidence.put("AUTOMATIC", "recent-activity", "", new Automatic(fingerprint, next.id()));
        } catch (Exception ignored) {
        }
    }

    private boolean automaticEnabled() throws Exception {
        if(autoSettings==null || !autoSettings.view(null).automatic()) return false;
        var selected=businessModelView();
        return selected.keyConfigured() && selected.enabled();
    }

    private String automaticFingerprint(AiEvidenceRepository.Activity facts) throws Exception {
        var selected=businessModelView();
        var snapshot = Map.of("total", facts.total(), "statuses", facts.statuses(), "errors", facts.httpErrors(), "unknown", facts.unconfirmed(), "modelRevision", selected.revision(), "model", selected.model(), "contextTokens",selected.contextTokens(), "maxOutputTokens",selected.maxOutputTokens(), "jobs", facts.orders().stream().map(job -> Map.of("id", job.id(), "status", job.status(), "timestamp", job.timestamp())).toList());
        return As2FileStore.hash(evidence.encode(snapshot).getBytes(StandardCharsets.UTF_8));
    }

    private AiModelService.View businessModelView() throws Exception {
        try(var role=AgentTrace.scopedPhase("ACTIVITY")) {
            return model.taskView();
        }
    }

    static boolean shouldSkipAutomatic(Automatic prior, Analysis previous, String fingerprint, long now) {
        if (Set.of("QUEUED", "RUNNING").contains(previous.status()))
            return true;
        long age = now - Instant.parse(previous.updatedAt()).toEpochMilli();
        if (age < 300000)
            return true;
        return prior.fingerprint().equals(fingerprint) && age < 1800000;
    }

    public List<Analysis> recent(String partner) {
        PartnerScopeFilter.requirePartner(partner);
        var list = evidence.list("ANALYSIS", partner, Analysis.class);
        var allowed = PartnerScopeFilter.allowedPartners();
        if (allowed == null) {
            return list;
        }
        if (allowed.isEmpty()) {
            return List.of();
        }
        return list.stream()
                .filter(a -> {
                    String p = a.scope() == null ? "" : Objects.toString(a.scope().partner(), "").trim();
                    return !p.isEmpty() && PartnerScopeFilter.allows(p);
                })
                .toList();
    }

    @Override
    public java.util.List<com.yt.ai.config.GracefulExecutors.Pool> managedExecutors() {
        return java.util.List.of(com.yt.ai.config.GracefulExecutors.primary("ai-activity-worker", worker));
    }

    @PreDestroy
    public void stop() {
        com.yt.ai.config.GracefulExecutors.shutdown(worker, "ai-activity-worker", 5);
    }
}
