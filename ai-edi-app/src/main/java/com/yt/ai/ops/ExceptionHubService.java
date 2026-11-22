package com.yt.ai.ops;

import com.yt.ai.as2.AiCapabilityRegistry;
import com.yt.ai.as2.AiGatewayService;
import com.yt.ai.domain.alert.model.AlertModels.AlertCategory;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;
import com.yt.ai.domain.alert.model.AlertModels.AlertSeverity;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.ops.adapter.repository.IExceptionHubRepository;
import com.yt.ai.domain.ops.model.OpsModels.ErrorCodePlaybook;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionCase;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionPage;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionQuery;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.ops.model.OpsModels.ReplayAudit;
import com.yt.ai.domain.ops.model.OpsModels.UpsertOutcome;
import com.yt.ai.domain.ops.service.ErrorCodePlaybookCatalog;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.UUID;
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

    private final IExceptionHubRepository repository;
    private final AlertDispatchService alerts;
    private final Clock clock;
    private volatile AiGatewayService aiGateway;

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
        String cleanNote = cleanField(resolutionNote, "", 1024);
        return repository.updateCase(
                        RbacModels.DEFAULT_ORG_ID,
                        current.id(),
                        status,
                        cleanAssignee,
                        cleanNote,
                        clock.millis())
                .orElseThrow(() -> new NoSuchElementException("异常单不存在: " + current.id()));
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
        return text.length() <= 1000 ? text : text.substring(0, 1000);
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
