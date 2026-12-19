package com.yt.ai.ops;

import com.yt.ai.as2.AiCapabilityRegistry;
import com.yt.ai.as2.AiGatewayService;
import com.yt.ai.as2.PartnerGuideService;
import com.yt.ai.domain.ai.model.AgentActionCard;
import com.yt.ai.domain.ai.service.AgentActionCardPolicy;
import com.yt.ai.domain.alert.model.AlertModels.AlertCategory;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;
import com.yt.ai.domain.alert.model.AlertModels.AlertSeverity;
import com.yt.ai.domain.governance.model.DataGovernanceModels.DataGovernancePolicy;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.DataGovernanceRedactor;
import com.yt.ai.domain.ops.adapter.repository.IExceptionHubRepository;
import com.yt.ai.governance.DataGovernanceService;
import com.yt.ai.domain.ops.model.OpsModels.ErrorCodePlaybook;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionCase;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionPage;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionQuery;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.ops.model.OpsModels.ReplayAudit;
import com.yt.ai.domain.ops.model.OpsModels.ReplayStatus;
import com.yt.ai.domain.ops.model.OpsModels.UpsertOutcome;
import com.yt.ai.domain.ops.service.ErrorCodePlaybookCatalog;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** 统一异常中心服务：失败幂等聚拢、确定性处置手册装配、伙伴范围隔离与新异常告警触发。 */
@Slf4j
@Service
public class ExceptionHubService {

    public record ExceptionDetailView(
            ExceptionCase item,
            ErrorCodePlaybook playbook,
            List<ReplayAudit> replays,
            boolean aiDiagnosisAvailable) {}

    public record ContextualDiagnosisView(
            String exceptionId,
            boolean aiUsed,
            String modeLabel,
            List<String> extractedHints,
            String partnerGuideSummary,
            String diagnosisText,
            List<AgentActionCard> actionCards) {}

    private static final Pattern AK_HINT_PATTERN =
            Pattern.compile("(?i)(?:AK3|AK4|BEG|N1|PO1|CTT|BAK|BSN|HL|BIA|LIN|QTY|BIG|IT1|TDS)(?:\\d{2})?");

    private final IExceptionHubRepository repository;
    private final AlertDispatchService alerts;
    private final Clock clock;
    private volatile AiGatewayService aiGateway;
    private volatile PartnerGuideService partnerGuides;
    private volatile DataGovernanceService dataGovernance;
    private volatile OpsWorkItemService workItems;

    @Autowired
    public ExceptionHubService(IExceptionHubRepository repository, AlertDispatchService alerts) {
        this(repository, alerts, Clock.systemUTC());
    }

    public ExceptionHubService(IExceptionHubRepository repository, AlertDispatchService alerts, Clock clock) {
        this.repository = repository;
        this.alerts = alerts;
        this.clock = clock;
    }

    @Autowired(required = false)
    void attachAiGateway(AiGatewayService aiGateway) {
        this.aiGateway = aiGateway;
    }

    @Autowired(required = false)
    void attachPartnerGuides(PartnerGuideService partnerGuides) {
        this.partnerGuides = partnerGuides;
    }

    @Autowired(required = false)
    void attachDataGovernance(DataGovernanceService dataGovernance) {
        this.dataGovernance = dataGovernance;
    }

    @Autowired(required = false)
    void attachWorkItems(OpsWorkItemService workItems) {
        this.workItems = workItems;
    }

    /** 幂等写入/聚拢异常单；若为首次触发或已关闭后复发，则派发运维告警（绝不向主链路抛错）。 */
    public UpsertOutcome recordFailure(
            String partnerCode,
            String docType,
            String sourceStage,
            String sourceRefId,
            String orderNumber,
            String statusOrCode,
            String detail) {
        String cleanPartner = cleanField(partnerCode, "UNKNOWN", 64);
        String cleanDocType = cleanField(docType, "GENERAL", 32).toUpperCase(Locale.ROOT);
        String cleanStage = cleanField(sourceStage, "UNKNOWN", 32).toUpperCase(Locale.ROOT);
        String cleanRef = cleanField(sourceRefId, cleanPartner + ":" + clock.millis(), 128);
        String cleanOrder = cleanField(orderNumber, "", 128);
        String errorCode = ErrorCodePlaybookCatalog.classify(cleanStage, statusOrCode, detail);
        String severity = deriveSeverity(errorCode, statusOrCode);
        String summaryText = cleanSummary(detail, statusOrCode, errorCode);
        long now = clock.millis();

        ExceptionCase candidate = new ExceptionCase(
                UUID.randomUUID().toString(),
                RbacModels.DEFAULT_ORG_ID,
                cleanPartner,
                cleanDocType,
                cleanStage,
                cleanRef,
                cleanOrder,
                errorCode,
                severity,
                summaryText,
                ExceptionStatus.OPEN,
                "",
                "",
                now,
                now);
        UpsertOutcome outcome = repository.upsertOpen(candidate);
        projectWorkItemSafely(outcome.item());
        if (outcome.newlyTriggered() && alerts != null) {
            try {
                ErrorCodePlaybook pb = ErrorCodePlaybookCatalog.get(errorCode);
                AlertSeverity alertSeverity =
                        "CRITICAL".equals(severity) ? AlertSeverity.CRITICAL : AlertSeverity.WARN;
                String dedupKey = "EXC:" + cleanPartner + ":" + errorCode;
                String title = cleanPartner + " " + cleanDocType + " 异常：" + pb.title();
                String body = "错误码：" + errorCode
                        + "\n阶段：" + cleanStage
                        + (cleanOrder.isEmpty() ? "" : "\n单号：" + cleanOrder)
                        + "\n引用ID：" + cleanRef
                        + "\n摘要：" + summaryText;
                alerts.dispatch(new AlertMessage(
                        AlertCategory.EXCEPTION,
                        alertSeverity,
                        cleanPartner,
                        cleanDocType,
                        errorCode,
                        title,
                        body,
                        dedupKey,
                        "#/exceptions?id=" + outcome.item().id()));
            } catch (Exception ex) {
                log.warn("触发异常中心告警失败 id={} errorCode={}: {}", outcome.item().id(), errorCode, ex.getMessage());
            }
        }
        return outcome;
    }

    public ExceptionPage list(
            AdminPrincipal principal,
            String partner,
            String docType,
            ExceptionStatus status,
            String errorCode,
            int page,
            int size) {
        if (principal == null) {
            throw new OpsForbiddenException("未认证主体无权查看异常中心");
        }
        String cleanPartner = safeTrim(partner);
        if (!cleanPartner.isEmpty() && !canAccessPartner(principal, cleanPartner)) {
            throw new OpsForbiddenException("无权查看交易伙伴 " + cleanPartner + " 的异常单");
        }
        List<String> allowed = principal.allPartners()
                ? List.of("*")
                : List.copyOf(principal.partnerScopes());
        return repository.page(new ExceptionQuery(
                RbacModels.DEFAULT_ORG_ID,
                cleanPartner,
                safeTrim(docType),
                status,
                safeTrim(errorCode),
                allowed,
                page,
                size));
    }

    public ExceptionCase requireAccessibleCase(AdminPrincipal principal, String id) {
        if (principal == null) {
            throw new OpsForbiddenException("未认证主体无权操作异常单");
        }
        String cleanId = safeTrim(id);
        ExceptionCase item = repository.find(RbacModels.DEFAULT_ORG_ID, cleanId)
                .orElseThrow(() -> new NoSuchElementException("异常单不存在: " + cleanId));
        if (!canAccessPartner(principal, item.partnerCode())) {
            throw new OpsForbiddenException("无权访问交易伙伴 " + item.partnerCode() + " 的异常单");
        }
        return item;
    }

    public ExceptionDetailView detail(AdminPrincipal principal, String id) {
        ExceptionCase item = requireAccessibleCase(principal, id);
        ErrorCodePlaybook playbook = ErrorCodePlaybookCatalog.get(item.errorCode());
        List<ReplayAudit> replays = repository.listReplays(RbacModels.DEFAULT_ORG_ID, item.id());
        boolean aiAvail = aiGateway != null && aiGateway.isCapabilityAvailable(AiCapabilityRegistry.CAP_INCIDENT_ANALYSIS);
        return new ExceptionDetailView(item, playbook, replays, aiAvail);
    }

    /** P2-3 上下文感知根因诊断：融合错误码手册、AK3/AK4/段号结构提示与伙伴 IG 强制约束，严格脱敏并支持 AI_OFF 确定性回退。 */
    public ContextualDiagnosisView diagnose(AdminPrincipal principal, String id) {
        ExceptionCase item = requireAccessibleCase(principal, id);
        ErrorCodePlaybook playbook = ErrorCodePlaybookCatalog.get(item.errorCode());
        // 仅从原始摘要抽取不含数据值的固定段/元素标签名，确保脱敏剔除整段后仍保留定位线索
        List<String> hints = extractSegmentHints(item.summary());
        String redactedSummary = dataGovernance != null
                ? dataGovernance.sanitizeText(item.summary())
                : DataGovernanceRedactor.redact(
                                item.summary(), DataGovernancePolicy.defaults(RbacModels.DEFAULT_ORG_ID))
                        .sanitizedText();
        Optional<PartnerGuideSpec> guideOpt =
                partnerGuides == null
                        ? Optional.empty()
                        : partnerGuides.findActiveGuide(item.partnerCode(), item.docType(), "INBOUND")
                                .or(() -> partnerGuides.findActiveGuide(item.partnerCode(), item.docType(), "OUTBOUND"));
        String guideSummary =
                guideOpt.map(
                                g ->
                                        "v"
                                                + g.version()
                                                + " · 违规动作="
                                                + g.onViolation()
                                                + " · 必填段=["
                                                + String.join(",", g.requiredSegments())
                                                + "] · 字段规则数="
                                                + g.elementRules().size())
                        .orElse("未配置伙伴实施指南（使用系统默认 X12 约束）");

        List<AgentActionCard> cards =
                AgentActionCardPolicy.sanitize(
                        List.of(
                                new AgentActionCard(
                                        "diag-guide-" + item.id(),
                                        "PARTNER_GUIDE",
                                        "查看伙伴实施指南与规则",
                                        "核对强制段与元素码表约定。",
                                        "打开伙伴档案 →",
                                        "#/partners?partner=" + item.partnerCode(),
                                        "ACTION",
                                        item.partnerCode(),
                                        item.docType(),
                                        item.id()),
                                new AgentActionCard(
                                        "diag-flow-" + item.id(),
                                        "WORKFLOW_MAP",
                                        "前往工作流与 MAP 规则核对",
                                        "检查字段映射与转换逻辑。",
                                        "打开工作流 →",
                                        "#/flows?partner=" + item.partnerCode(),
                                        "ACTION",
                                        item.partnerCode(),
                                        item.docType(),
                                        item.id()),
                                new AgentActionCard(
                                        "diag-msg-" + item.id(),
                                        "MESSAGES",
                                        "在统一报文中心检索关联流水",
                                        "定位原始 AS2 Event 与 997 详情。",
                                        "打开报文中心 →",
                                        "#/messages?partner=" + item.partnerCode(),
                                        "INFO",
                                        item.partnerCode(),
                                        item.docType(),
                                        item.id())));

        String fallbackText =
                "【确定性根因与处置建议】\n"
                        + "- 错误归类：" + playbook.title() + "（" + item.errorCode() + "）\n"
                        + "- 提取段/位置线索：" + (hints.isEmpty() ? "摘要未包含具体 AK3/AK4 或段编号" : String.join("、", hints)) + "\n"
                        + "- 伙伴实施指南：" + guideSummary + "\n"
                        + "- 首要排查：" + String.join("；", playbook.checkSteps()) + "\n"
                        + "- 重放边界：" + playbook.replayHint();

        if (aiGateway != null && aiGateway.isCapabilityAvailable(AiCapabilityRegistry.CAP_INCIDENT_ANALYSIS)) {
            String prompt =
                    "伙伴=" + item.partnerCode()
                            + "\n单据类型=" + item.docType()
                            + "\n阶段=" + item.sourceStage()
                            + "\n错误码=" + item.errorCode() + "（" + playbook.title() + "）"
                            + "\n提取到的段/AK3/AK4线索=" + (hints.isEmpty() ? "无" : String.join(", ", hints))
                            + "\n伙伴实施指南基线=" + guideSummary
                            + "\n脱敏异常摘要=" + redactedSummary
                            + "\n请结合指南基线与段线索给出精确到段/元素的根因分析与手工核对步骤（不超过350字，严禁声称自动重发）。";
            var reply =
                    aiGateway.invoke(
                            new AiGatewayService.GatewayRequest(
                                    AiCapabilityRegistry.CAP_INCIDENT_ANALYSIS,
                                    "INCIDENT_CONTEXTUAL",
                                    "你是 EDI 上下文故障诊断助手。依据错误码手册、伙伴实施指南强制段要求和脱敏段位置线索给出精准修复方案，不直接改库或触发重发。",
                                    prompt,
                                    1024,
                                    0,
                                    "exc-diag:" + item.id() + ":" + item.updatedAt()));
            if (reply.isPresent() && !reply.get().content().isBlank()) {
                return new ContextualDiagnosisView(
                        item.id(),
                        true,
                        "AI 上下文增强诊断",
                        hints,
                        guideSummary,
                        reply.get().content().trim(),
                        cards);
            }
        }
        return new ContextualDiagnosisView(
                item.id(),
                false,
                "确定性规则与实施指南基线诊断（AI 未启用或降级）",
                hints,
                guideSummary,
                fallbackText,
                cards);
    }

    private static List<String> extractSegmentHints(String text) {
        if (text == null || text.isBlank()) return List.of();
        List<String> found = new ArrayList<>();
        Matcher m = AK_HINT_PATTERN.matcher(text);
        while (m.find() && found.size() < 12) {
            String tok = m.group().toUpperCase(Locale.ROOT);
            if (!found.contains(tok)) found.add(tok);
        }
        return List.copyOf(found);
    }

    public ExceptionCase updateCase(
            AdminPrincipal principal,
            String id,
            ExceptionStatus status,
            String assignee,
            String resolutionNote) {
        ExceptionCase current = requireAccessibleCase(principal, id);
        if (status == null) {
            throw new IllegalArgumentException("请指定目标状态");
        }
        String cleanAssignee = cleanField(assignee, "", 128);
        String cleanNote = cleanField(resolutionNote, "", 512);
        ExceptionCase saved = repository.updateCase(
                        RbacModels.DEFAULT_ORG_ID,
                        current.id(),
                        status,
                        cleanAssignee,
                        cleanNote,
                        clock.millis())
                .orElseThrow(() -> new NoSuchElementException("异常单不存在: " + current.id()));
        projectWorkItemSafely(saved);
        return saved;
    }

    /**
     * 接收异步单据（846/855/856/810）或异步 MDN 的真实投递终态，按 partnerCode 严格隔离并幂等闭环处于 DISPATCHED 的安全重放审计：
     * - 仅真实成功（MDN_VERIFIED / SENT_NO_MDN / 异步 MDN 验证通过）时将异常单推进为 RESOLVED；
     * - 后台发送或异步 MDN 失败时将审计标 FAILED，并将 IN_PROGRESS 异常单回退为 OPEN，严禁假关闭生产异常。
     */
    public void recordReplayDeliveryOutcome(
            String partnerCode, String sourceStage, String sourceRefId, boolean succeeded, String detail) {
        String cleanPartner = safeTrim(partnerCode);
        if (cleanPartner.isEmpty() || sourceRefId == null || sourceRefId.isBlank()) {
            return;
        }
        List<String> stages = stageAliases(sourceStage);
        if (stages.isEmpty()) {
            return;
        }
        long now = clock.millis();
        String cleanDetail = cleanField(
                Objects.toString(detail, "").replaceAll("[\\r\\n]+", " "),
                succeeded ? "后台发送及回执确认成功" : "后台发送或回执确认失败",
                1000);
        ReplayStatus terminal = succeeded ? ReplayStatus.SUCCEEDED : ReplayStatus.FAILED;
        List<String> affectedCases = repository.finalizeDispatchedReplays(
                RbacModels.DEFAULT_ORG_ID, cleanPartner, stages, sourceRefId.trim(), terminal, cleanDetail, now);
        for (String excId : affectedCases) {
            repository.find(RbacModels.DEFAULT_ORG_ID, excId).ifPresent(item -> {
                if (!Objects.equals(item.partnerCode(), cleanPartner)) {
                    return;
                }
                if (succeeded) {
                    if (item.status() == ExceptionStatus.OPEN || item.status() == ExceptionStatus.IN_PROGRESS) {
                        repository.updateCase(
                                RbacModels.DEFAULT_ORG_ID,
                                item.id(),
                                ExceptionStatus.RESOLVED,
                                item.assignee(),
                                cleanField("异步重放已真实送达确认：" + cleanDetail, "异步重放已送达", 512),
                                now)
                                .ifPresent(this::projectWorkItemSafely);
                    }
                } else {
                    if (item.status() == ExceptionStatus.IN_PROGRESS) {
                        repository.updateCase(
                                RbacModels.DEFAULT_ORG_ID,
                                item.id(),
                                ExceptionStatus.OPEN,
                                item.assignee(),
                                cleanField("异步重放后台发送失败（未关闭异常单）：" + cleanDetail, "异步重放失败", 512),
                                now)
                                .ifPresent(this::projectWorkItemSafely);
                    }
                }
            });
        }
    }

    private void projectWorkItemSafely(ExceptionCase item) {
        OpsWorkItemService svc = this.workItems;
        if (svc == null || item == null) {
            return;
        }
        // 待办投影同步属于衍生视图，失败仅记录告警，绝不回滚或阻断主异常中心写入。
        try {
            svc.projectException(item);
        } catch (Exception ex) {
            log.warn("同步待办投影失败 exceptionId={}: {}", item.id(), ex.getMessage());
        }
    }

    private static List<String> stageAliases(String sourceStage) {
        String s = safeTrim(sourceStage).toUpperCase(Locale.ROOT);
        return switch (s) {
            case "INVENTORY_846", "INVENTORY846", "846" -> List.of("INVENTORY_846", "INVENTORY846", "846");
            case "ORDER_855", "855" -> List.of("ORDER_855", "855");
            case "ORDER_856", "856" -> List.of("ORDER_856", "856");
            case "INVOICE_810", "810" -> List.of("INVOICE_810", "810");
            case "AS2_TX" -> List.of("AS2_TX");
            default -> s.isEmpty() ? List.of() : List.of(s);
        };
    }

    public static boolean canAccessPartner(AdminPrincipal principal, String partnerCode) {
        if (principal == null) {
            return false;
        }
        if (principal.allPartners()) {
            return true;
        }
        String p = safeTrim(partnerCode);
        if (p.isEmpty() || "*".equals(p) || "SELF".equalsIgnoreCase(p) || "UNKNOWN".equalsIgnoreCase(p)) {
            return false;
        }
        return principal.partnerScopes().contains(p);
    }

    private static String deriveSeverity(String errorCode, String statusOrCode) {
        String code = Objects.toString(errorCode, "").toUpperCase(Locale.ROOT);
        String raw = Objects.toString(statusOrCode, "").toUpperCase(Locale.ROOT);
        if (code.contains("UNCONFIRMED")
                || code.startsWith("AS2_MIC")
                || code.startsWith("AS2_CERT")
                || code.startsWith("AS2_DECRYPT")
                || code.startsWith("AS2_SIGN")
                || code.startsWith("GATE846")
                || "ACK997_REJECTED_AK5_R".equals(code)
                || "UNCONFIRMED".equals(raw)) {
            return "CRITICAL";
        }
        return "ERROR";
    }

    private static String cleanSummary(String detail, String statusOrCode, String errorCode) {
        String text = Objects.toString(detail, "").replaceAll("[\\r\\n]+", " ").trim();
        if (text.isEmpty()) {
            text = safeTrim(statusOrCode).isEmpty() ? errorCode : safeTrim(statusOrCode);
        }
        return text.length() <= 512 ? text : text.substring(0, 512);
    }

    private static String cleanField(String val, String fallback, int maxLen) {
        String text = safeTrim(val);
        if (text.isEmpty()) {
            return fallback;
        }
        return text.length() <= maxLen ? text : text.substring(0, maxLen);
    }

    private static String safeTrim(String val) {
        return val == null ? "" : val.trim();
    }
}
