package com.yt.ai.governance;

import com.yt.ai.archive.ArchiveService;
import com.yt.ai.domain.archive.adapter.repository.IArchiveRepository;
import com.yt.ai.domain.governance.adapter.repository.IDataGovernanceRepository;
import com.yt.ai.domain.governance.model.DataGovernanceModels.AiOutboundMode;
import com.yt.ai.domain.governance.model.DataGovernanceModels.DataGovernancePolicy;
import com.yt.ai.domain.governance.model.DataGovernanceModels.RedactionPreviewResult;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.DataGovernanceRedactor;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** 数据治理策略编排服务：统一数据保留周期、PII/凭据脱敏规则与 AI 模型外发白名单约束。 */
@Service
public class DataGovernanceService {

    public record DataGovernanceView(
            DataGovernancePolicy policy,
            ArchiveRuntimeSummary archive) {}

    public record ArchiveRuntimeSummary(
            boolean available,
            boolean enabled,
            int hotDays,
            int previewDays,
            boolean running,
            long lastRun) {}

    public record UpdatePolicyRequest(
            int revision,
            int hotRetentionDays,
            int coldArchiveDays,
            int auditRetentionDays,
            AiOutboundMode aiOutboundMode,
            boolean maskEmail,
            boolean maskPhone,
            boolean maskTaxId,
            boolean maskBankAccount,
            boolean allowRawPayloadToAi,
            boolean allowExternalWebSearch,
            List<String> allowedAiFields) {}

    private final IDataGovernanceRepository repository;
    private final AuditLogService audit;
    private final Clock clock;
    private volatile ArchiveService archiveService;

    @Autowired
    public DataGovernanceService(IDataGovernanceRepository repository, AuditLogService audit) {
        this(repository, audit, Clock.systemUTC());
    }

    public DataGovernanceService(
            IDataGovernanceRepository repository, AuditLogService audit, Clock clock) {
        this.repository = repository;
        this.audit = audit;
        this.clock = clock;
    }

    @Autowired(required = false)
    void attachArchiveService(ArchiveService archiveService) {
        this.archiveService = archiveService;
    }

    public DataGovernancePolicy currentPolicy() {
        return repository
                .find(RbacModels.DEFAULT_ORG_ID)
                .orElseGet(() -> DataGovernancePolicy.defaults(RbacModels.DEFAULT_ORG_ID));
    }

    public DataGovernanceView view() {
        DataGovernancePolicy policy = currentPolicy();
        ArchiveRuntimeSummary archiveSummary = readArchiveSummary();
        return new DataGovernanceView(policy, archiveSummary);
    }

    public DataGovernanceView save(AdminPrincipal actor, UpdatePolicyRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("数据治理策略请求体不能为空");
        }
        DataGovernancePolicy current = currentPolicy();
        int expectedRevision = req.revision() <= 0 ? current.revision() : req.revision();
        String operator = actor == null ? "system" : actor.account();
        DataGovernancePolicy candidate =
                new DataGovernancePolicy(
                        RbacModels.DEFAULT_ORG_ID,
                        expectedRevision + 1,
                        req.hotRetentionDays(),
                        req.coldArchiveDays(),
                        req.auditRetentionDays(),
                        req.aiOutboundMode() == null ? current.aiOutboundMode() : req.aiOutboundMode(),
                        req.maskEmail(),
                        req.maskPhone(),
                        req.maskTaxId(),
                        req.maskBankAccount(),
                        req.allowRawPayloadToAi(),
                        req.allowExternalWebSearch(),
                        DataGovernanceRedactor.normalizeFields(req.allowedAiFields()),
                        operator,
                        clock.millis());
        DataGovernanceRedactor.validatePolicy(candidate);
        if (!repository.save(candidate, expectedRevision)) {
            throw new IllegalStateException("数据治理策略已被其他管理员修改，请刷新后重试");
        }
        if (audit != null && actor != null) {
            audit.record(
                    actor,
                    "DATA_GOVERNANCE_UPDATE",
                    "DATA_GOVERNANCE_POLICY",
                    RbacModels.DEFAULT_ORG_ID,
                    "",
                    summarize(current),
                    summarize(candidate),
                    "SUCCESS");
        }
        return new DataGovernanceView(currentPolicy(), readArchiveSummary());
    }

    public RedactionPreviewResult previewRedaction(String sampleText, UpdatePolicyRequest override) {
        DataGovernancePolicy effective = currentPolicy();
        if (override != null) {
            effective =
                    new DataGovernancePolicy(
                            RbacModels.DEFAULT_ORG_ID,
                            effective.revision(),
                            override.hotRetentionDays() > 0 ? override.hotRetentionDays() : effective.hotRetentionDays(),
                            override.coldArchiveDays() > 0 ? override.coldArchiveDays() : effective.coldArchiveDays(),
                            override.auditRetentionDays() > 0 ? override.auditRetentionDays() : effective.auditRetentionDays(),
                            override.aiOutboundMode() == null ? effective.aiOutboundMode() : override.aiOutboundMode(),
                            override.maskEmail(),
                            override.maskPhone(),
                            override.maskTaxId(),
                            override.maskBankAccount(),
                            override.allowRawPayloadToAi(),
                            override.allowExternalWebSearch(),
                            DataGovernanceRedactor.normalizeFields(override.allowedAiFields()),
                            "preview",
                            clock.millis());
        }
        return DataGovernanceRedactor.redact(sampleText, effective);
    }

    public String sanitizeText(String raw) {
        if (raw == null || raw.isBlank()) {
            return Objects.toString(raw, "");
        }
        return DataGovernanceRedactor.redact(raw, currentPolicy()).sanitizedText();
    }

    public boolean isModelEndpointAllowed(String baseUrl) {
        return DataGovernanceRedactor.isOutboundModelAllowed(baseUrl, currentPolicy());
    }

    public boolean isWebSearchAllowed() {
        DataGovernancePolicy policy = currentPolicy();
        return policy.aiOutboundMode() != AiOutboundMode.LOCAL_ONLY && policy.allowExternalWebSearch();
    }

    private ArchiveRuntimeSummary readArchiveSummary() {
        var svc = this.archiveService;
        if (svc == null) {
            return new ArchiveRuntimeSummary(false, false, 90, 365, false, 0L);
        }
        try {
            IArchiveRepository.Status status = svc.status();
            return new ArchiveRuntimeSummary(
                    true,
                    status.policy().enabled(),
                    status.policy().hotDays(),
                    status.policy().previewDays(),
                    status.running(),
                    status.lastRun());
        } catch (Exception ignored) {
            return new ArchiveRuntimeSummary(false, false, 90, 365, false, 0L);
        }
    }

    private static String summarize(DataGovernancePolicy p) {
        return "rev="
                + p.revision()
                + ",hot="
                + p.hotRetentionDays()
                + ",cold="
                + p.coldArchiveDays()
                + ",audit="
                + p.auditRetentionDays()
                + ",aiMode="
                + p.aiOutboundMode()
                + ",webSearch="
                + p.allowExternalWebSearch()
                + ",rawToAi="
                + p.allowRawPayloadToAi();
    }
}
