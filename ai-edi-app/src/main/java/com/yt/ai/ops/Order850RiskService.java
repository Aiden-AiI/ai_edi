package com.yt.ai.ops;

import com.fasterxml.jackson.databind.JsonNode;
import com.yt.ai.as2.AiCapabilityRegistry;
import com.yt.ai.as2.AiGatewayService;
import com.yt.ai.as2.Order850Database;
import com.yt.ai.domain.governance.model.DataGovernanceModels.DataGovernancePolicy;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.DataGovernanceRedactor;
import com.yt.ai.governance.DataGovernanceService;
import com.yt.ai.domain.ops.adapter.repository.IP2AiRepository;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.ops.model.P2AiModels.HistoricalSkuBaseline;
import com.yt.ai.domain.ops.model.P2AiModels.OrderLineMetric;
import com.yt.ai.domain.ops.model.P2AiModels.RiskGateRecord;
import com.yt.ai.domain.ops.model.P2AiModels.RiskStatus;
import com.yt.ai.domain.ops.model.P2AiModels.RiskViolation;
import com.yt.ai.domain.ops.model.P2AiModels.SkuMapping;
import com.yt.ai.domain.ops.model.P2AiModels.SkuMappingStatus;
import com.yt.ai.domain.ops.model.P2AiModels.SkuSuggestion;
import com.yt.ai.domain.ops.service.Order850RiskPolicy;
import com.yt.ai.domain.ops.service.SkuMatchingPolicy;
import com.yt.ai.domain.order.model.Order850Models.Job;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** P2-3 850 入单前智能风控闸门与 SKU 智能匹配服务。 */
@Slf4j
@Service
public class Order850RiskService {

    private static final long THIRTY_DAYS_MS = 30L * 24 * 3600 * 1000;

    private final IP2AiRepository repository;
    private final Order850Database orderDb;
    private final Clock clock;
    private volatile ExceptionHubService exceptionHub;
    private volatile AiGatewayService aiGateway;
    private volatile DataGovernanceService dataGovernance;

    @Autowired
    public Order850RiskService(IP2AiRepository repository, Order850Database orderDb) {
        this(repository, orderDb, Clock.systemUTC());
    }

    public Order850RiskService(IP2AiRepository repository, Order850Database orderDb, Clock clock) {
        this.repository = repository;
        this.orderDb = orderDb;
        this.clock = clock;
    }

    @Autowired(required = false)
    void attachExceptionHub(ExceptionHubService exceptionHub) {
        this.exceptionHub = exceptionHub;
    }

    @Autowired(required = false)
    void attachAiGateway(AiGatewayService aiGateway) {
        this.aiGateway = aiGateway;
    }

    @Autowired(required = false)
    void attachDataGovernance(DataGovernanceService dataGovernance) {
        this.dataGovernance = dataGovernance;
    }

    /** 评估 850 订单风险（纯规则先验 + WARN/BLOCK 时由 AI 网关生成脱敏解释；AI_OFF 时回退确定性摘要）。 */
    public RiskGateRecord evaluate(Job job) {
        String partner = job.partnerCode();
        List<OrderLineMetric> lines = extractLines(job.body());
        JsonNode shipping = job.body().path("yt_order").path("yt_shipping_info");
        boolean addressPresent = shipping.isObject() && !shipping.isEmpty();
        boolean addressMissing =
                addressPresent
                        && (shipping.path("postal_code").asText("").isBlank()
                                || shipping.path("country").asText("").isBlank());

        boolean hasCatalog = repository.hasConfirmedSkuCatalog(RbacModels.DEFAULT_ORG_ID, partner);
        List<SkuMapping> partnerConfirmed =
                repository.listSkuMappings(
                        RbacModels.DEFAULT_ORG_ID, partner, SkuMappingStatus.CONFIRMED, null, 500);
        Set<String> knownSkus = new HashSet<>();
        for (SkuMapping m : partnerConfirmed) knownSkus.add(m.externalSku());

        Map<String, List<OrderLineMetric>> histLinesBySku = new HashMap<>();
        List<OrderLineMetric> histAllLines = new ArrayList<>();
        if (orderDb != null) {
            long now = clock.millis();
            var page = orderDb.receivedJobs(partner, now - THIRTY_DAYS_MS, now, null, 1, 100);
            for (Job prev : page.items()) {
                if (Objects.equals(prev.id(), job.id())) continue;
                for (OrderLineMetric hm : extractLines(prev.body())) {
                    histAllLines.add(hm);
                    if (!hm.sku().isBlank()) {
                        histLinesBySku.computeIfAbsent(hm.sku(), k -> new ArrayList<>()).add(hm);
                    }
                }
            }
        }
        Map<String, HistoricalSkuBaseline> baselineBySku = new HashMap<>();
        for (var e : histLinesBySku.entrySet()) {
            baselineBySku.put(e.getKey(), toBaseline(e.getValue()));
        }
        HistoricalSkuBaseline overall = toBaseline(histAllLines);

        var eval =
                Order850RiskPolicy.evaluate(
                        lines, addressPresent, addressMissing, hasCatalog, knownSkus, baselineBySku, overall);

        if (eval.status() == RiskStatus.BLOCKED || eval.status() == RiskStatus.WARNED) {
            seedSuggestedSkus(partner, lines, knownSkus);
        }

        String explanation = buildExplanation(partner, eval.status(), eval.violations(), lines.size());
        return new RiskGateRecord(
                UUID.randomUUID().toString(),
                RbacModels.DEFAULT_ORG_ID,
                job.id(),
                partner,
                job.orderId(),
                eval.status(),
                eval.violations(),
                explanation,
                "",
                "",
                clock.millis(),
                null);
    }

    public RiskGateRecord evaluateAndPersist(Job job) {
        RiskGateRecord evaluated = evaluate(job);
        if (evaluated.status() == RiskStatus.PASSED && repository.findRiskGateByJob(RbacModels.DEFAULT_ORG_ID, job.id()).isEmpty()) {
            return evaluated;
        }
        RiskGateRecord saved = repository.saveRiskGate(evaluated);
        if (saved.status() == RiskStatus.BLOCKED && exceptionHub != null) {
            String code = saved.violations().isEmpty() ? "RISK850_BLOCKED" : saved.violations().get(0).errorCode();
            try {
                exceptionHub.recordFailure(
                        job.partnerCode(),
                        "850",
                        "RISK_850",
                        job.id(),
                        job.orderId(),
                        code,
                        saved.aiExplanation());
            } catch (Exception ex) {
                log.warn("写入 850 风控异常单失败 job={}: {}", job.id(), ex.getMessage());
            }
        }
        return saved;
    }

    public boolean isBlocked(String jobId) {
        return repository
                .findRiskGateByJob(RbacModels.DEFAULT_ORG_ID, jobId)
                .map(r -> r.status() == RiskStatus.BLOCKED || r.status() == RiskStatus.REJECTED)
                .orElse(false);
    }

    public void assertDispatchAllowed(Job job) {
        Optional<RiskGateRecord> existing = repository.findRiskGateByJob(RbacModels.DEFAULT_ORG_ID, job.id());
        RiskGateRecord record = existing.orElseGet(() -> evaluateAndPersist(job));
        if (record.status() == RiskStatus.BLOCKED || record.status() == RiskStatus.REJECTED) {
            throw new IllegalStateException("订单 " + job.orderId() + " 触发 850 智能风控拦截，请先在风险队列人工核对放行");
        }
    }

    public List<RiskGateRecord> listRisks(
            AdminPrincipal actor, String partner, RiskStatus status, int limit) {
        String cleanPartner = Objects.toString(partner, "").trim();
        if (!cleanPartner.isEmpty() && actor != null && !ExceptionHubService.canAccessPartner(actor, cleanPartner)) {
            throw new OpsForbiddenException("无权查看交易伙伴 " + cleanPartner + " 的风控队列");
        }
        Set<String> allowed =
                actor == null ? Set.of("*") : (actor.allPartners() ? Set.of("*") : actor.partnerScopes());
        return repository.listRiskGates(RbacModels.DEFAULT_ORG_ID, cleanPartner, status, allowed, limit);
    }

    public RiskGateRecord decideRisk(
            AdminPrincipal actor, String jobId, boolean approve, String note) {
        RiskGateRecord current =
                repository
                        .findRiskGateByJob(RbacModels.DEFAULT_ORG_ID, jobId)
                        .orElseThrow(() -> new NoSuchElementException("风控记录不存在: " + jobId));
        if (actor != null && !ExceptionHubService.canAccessPartner(actor, current.partnerCode())) {
            throw new OpsForbiddenException("无权操作交易伙伴 " + current.partnerCode() + " 的风控拦截");
        }
        String cleanNote = Objects.toString(note, "").trim();
        if (cleanNote.length() < 3) {
            throw new IllegalArgumentException("请填写至少 3 个字的人工核对说明");
        }
        String operator = actor == null ? "operator" : actor.account();
        RiskStatus target = approve ? RiskStatus.APPROVED : RiskStatus.REJECTED;
        RiskGateRecord decided =
                repository
                        .decideRiskGate(RbacModels.DEFAULT_ORG_ID, jobId, target, operator, cleanNote, clock.millis())
                        .orElseThrow(() -> new NoSuchElementException("风控记录不存在: " + jobId));
        closeRiskException(actor, current.partnerCode(), jobId, approve, cleanNote);
        return decided;
    }

    public List<SkuMapping> listSkuMappings(
            AdminPrincipal actor, String partner, SkuMappingStatus status, int limit) {
        String cleanPartner = Objects.toString(partner, "").trim();
        if (!cleanPartner.isEmpty() && actor != null && !ExceptionHubService.canAccessPartner(actor, cleanPartner)) {
            throw new OpsForbiddenException("无权查看交易伙伴 " + cleanPartner + " 的 SKU 映射");
        }
        Set<String> allowed =
                actor == null ? Set.of("*") : (actor.allPartners() ? Set.of("*") : actor.partnerScopes());
        return repository.listSkuMappings(RbacModels.DEFAULT_ORG_ID, cleanPartner, status, allowed, limit);
    }

    public List<SkuSuggestion> suggestSku(
            AdminPrincipal actor, String partnerCode, String externalSku, String upc, String itemName) {
        if (actor != null
                && partnerCode != null
                && !partnerCode.isBlank()
                && !ExceptionHubService.canAccessPartner(actor, partnerCode)) {
            throw new OpsForbiddenException("无权检索交易伙伴 " + partnerCode + " 的 SKU 匹配");
        }
        List<SkuMapping> catalog =
                repository.listSkuMappings(RbacModels.DEFAULT_ORG_ID, "", SkuMappingStatus.CONFIRMED, null, 500);
        return SkuMatchingPolicy.suggestTopMatches(externalSku, upc, itemName, catalog, 3);
    }

    public SkuMapping confirmSku(
            AdminPrincipal actor,
            String partnerCode,
            String externalSku,
            String upc,
            String internalSku,
            String itemName) {
        String cleanPartner = Objects.toString(partnerCode, "").trim();
        String cleanExt = Objects.toString(externalSku, "").trim();
        String cleanInt = Objects.toString(internalSku, "").trim();
        if (cleanPartner.isEmpty() || cleanExt.isEmpty() || cleanInt.isEmpty()) {
            throw new IllegalArgumentException("partnerCode、externalSku、internalSku 均不能为空");
        }
        if (actor != null && !ExceptionHubService.canAccessPartner(actor, cleanPartner)) {
            throw new OpsForbiddenException("无权维护交易伙伴 " + cleanPartner + " 的 SKU 映射");
        }
        String operator = actor == null ? "operator" : actor.account();
        return repository.upsertSkuMapping(new SkuMapping(
                RbacModels.DEFAULT_ORG_ID,
                cleanPartner,
                cleanExt,
                Objects.toString(upc, "").trim(),
                cleanInt,
                Objects.toString(itemName, "").trim(),
                SkuMappingStatus.CONFIRMED,
                1.0,
                operator,
                clock.millis()));
    }

    private void seedSuggestedSkus(String partner, List<OrderLineMetric> lines, Set<String> knownSkus) {
        List<SkuMapping> globalCatalog =
                repository.listSkuMappings(RbacModels.DEFAULT_ORG_ID, "", SkuMappingStatus.CONFIRMED, null, 500);
        if (globalCatalog.isEmpty()) return;
        for (OrderLineMetric line : lines) {
            String sku = line.sku();
            if (sku.isBlank() || knownSkus.contains(sku)) continue;
            if (repository.findSkuMapping(RbacModels.DEFAULT_ORG_ID, partner, sku).isPresent()) continue;
            List<SkuSuggestion> matches =
                    SkuMatchingPolicy.suggestTopMatches(sku, line.upc(), line.itemName(), globalCatalog, 1);
            if (!matches.isEmpty()) {
                SkuSuggestion top = matches.get(0);
                repository.upsertSkuMapping(new SkuMapping(
                        RbacModels.DEFAULT_ORG_ID,
                        partner,
                        sku,
                        line.upc(),
                        top.internalSku(),
                        line.itemName().isBlank() ? top.itemName() : line.itemName(),
                        SkuMappingStatus.SUGGESTED,
                        top.confidence(),
                        "",
                        clock.millis()));
            }
        }
    }

    private String buildExplanation(
            String partner, RiskStatus status, List<RiskViolation> violations, int lineCount) {
        if (violations.isEmpty()) {
            return "通过 850 入单前确定性风控检查（共 " + lineCount + " 行明细）。";
        }
        String detSummary =
                String.join(
                        "；",
                        violations.stream().map(v -> "[" + v.lineRef() + "] " + v.message()).toList());
        String redactedDet = dataGovernance != null
                ? dataGovernance.sanitizeText(detSummary)
                : DataGovernanceRedactor.redact(detSummary, DataGovernancePolicy.defaults(RbacModels.DEFAULT_ORG_ID))
                        .sanitizedText();
        AiGatewayService gw = this.aiGateway;
        if (gw != null && gw.isCapabilityAvailable(AiCapabilityRegistry.CAP_INCIDENT_ANALYSIS)) {
            String userPrompt =
                    "伙伴编码="
                            + partner
                            + "\n风控状态="
                            + status
                            + "\n订单行数="
                            + lineCount
                            + "\n脱敏规则命中列表="
                            + redactedDet
                            + "\n请用120字以内中文总结风险重点与运营核对动作，不要臆测未提供的数据。";
            var reply =
                    gw.invoke(
                            new AiGatewayService.GatewayRequest(
                                    AiCapabilityRegistry.CAP_INCIDENT_ANALYSIS,
                                    "ORDER850_RISK",
                                    "你是 EDI 850 订单风控辅助顾问。仅依据脱敏规则命中输出简明中文核对建议，不自动修改任何订单。",
                                    userPrompt,
                                    512,
                                    0,
                                    "risk850:" + partner + ":" + status + ":" + Integer.toHexString(redactedDet.hashCode())));
            if (reply.isPresent() && !reply.get().content().isBlank()) {
                return redactedDet + "\n[AI 风险说明] " + reply.get().content().trim();
            }
        }
        return redactedDet;
    }

    private void closeRiskException(
            AdminPrincipal actor, String partner, String jobId, boolean approved, String note) {
        if (exceptionHub == null || actor == null) return;
        try {
            var page = exceptionHub.list(actor, partner, "850", ExceptionStatus.OPEN, null, 1, 50);
            for (var item : page.items()) {
                if ("RISK_850".equals(item.sourceStage()) && jobId.equals(item.sourceRefId())) {
                    exceptionHub.updateCase(
                            actor,
                            item.id(),
                            approved ? ExceptionStatus.RESOLVED : ExceptionStatus.IGNORED,
                            actor.account(),
                            (approved ? "风控人工放行：" : "风控人工驳回：") + note);
                }
            }
        } catch (Exception ex) {
            log.warn("更新 850 风控异常单状态失败 job={}: {}", jobId, ex.getMessage());
        }
    }

    static List<OrderLineMetric> extractLines(JsonNode body) {
        if (body == null || body.isNull()) return List.of();
        JsonNode details = body.path("yt_order").path("yt_order_detail");
        List<JsonNode> nodes = new ArrayList<>();
        if (details.isObject()) {
            nodes.add(details);
        } else if (details.isArray()) {
            details.forEach(nodes::add);
        }
        List<OrderLineMetric> out = new ArrayList<>(nodes.size());
        for (JsonNode n : nodes) {
            String sku = firstNonBlank(n.path("distributor_sku").asText(""), n.path("aces_part_name").asText(""));
            String upc = firstNonBlank(n.path("upc").asText(""), n.path("gtin").asText(""));
            String desc = n.path("description").asText("");
            double qty = parseNumber(n.path("quantity").asText("0"));
            double price = parseNumber(n.path("unit_price").asText("0"));
            out.add(new OrderLineMetric(sku, upc, desc, qty, price));
        }
        return out;
    }

    private static HistoricalSkuBaseline toBaseline(List<OrderLineMetric> lines) {
        if (lines == null || lines.isEmpty()) return new HistoricalSkuBaseline(0, 0, 0);
        double priceSum = 0;
        int priceCount = 0;
        double qtySum = 0;
        for (OrderLineMetric l : lines) {
            qtySum += l.quantity();
            if (l.unitPrice() > 0) {
                priceSum += l.unitPrice();
                priceCount++;
            }
        }
        return new HistoricalSkuBaseline(
                lines.size(), priceCount == 0 ? 0 : priceSum / priceCount, qtySum / lines.size());
    }

    private static double parseNumber(String raw) {
        try {
            return new BigDecimal(Objects.toString(raw, "0").trim()).doubleValue();
        } catch (Exception ignored) {
            return 0.0;
        }
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a.trim() : Objects.toString(b, "").trim();
    }
}
