package com.yt.ai.inventory846;

import com.yt.ai.domain.alert.model.AlertModels.AlertCategory;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;
import com.yt.ai.domain.alert.model.AlertModels.AlertSeverity;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.RbacPolicy;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846GateRepository;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository.Job;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateBaseline;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateMode;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GatePolicyConfig;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateRecord;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateStatus;
import com.yt.ai.domain.inventory846.service.Inventory846Converter.ConversionMetrics;
import com.yt.ai.domain.inventory846.service.Inventory846GatePolicy;
import com.yt.ai.domain.ops.adapter.repository.IExceptionHubRepository;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.governance.AuditLogService;
import com.yt.ai.ops.AlertDispatchService;
import com.yt.ai.ops.ExceptionHubService;
import com.yt.ai.ops.OpsForbiddenException;
import com.yt.ai.types.enums.PermissionCode;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 846 发送前质量闸门服务：流式指标对比历史成功基线、BLOCK/WARN_ONLY 策略执行、告警异常联动与人工审批放行/拒绝。
 */
@Slf4j
@Service
public class Inventory846GateService {

    public record GateDetailView(GateRecord record, GatePolicyConfig policy) {}

    public record DecisionResult(Job job, GateRecord gate) {}

    private final IInventory846GateRepository gateRepository;
    private final Inventory846Service inventory846;
    private final PartnerConfigurationService partners;
    private final Clock clock;
    private volatile AlertDispatchService alerts;
    private volatile ExceptionHubService exceptionHub;
    private volatile IExceptionHubRepository exceptionRepository;
    private volatile AuditLogService audit;

    @Autowired
    public Inventory846GateService(
            IInventory846GateRepository gateRepository,
            Inventory846Service inventory846,
            PartnerConfigurationService partners) {
        this(gateRepository, inventory846, partners, Clock.systemUTC());
    }

    public Inventory846GateService(
            IInventory846GateRepository gateRepository,
            Inventory846Service inventory846,
            PartnerConfigurationService partners,
            Clock clock) {
        this.gateRepository = gateRepository;
        this.inventory846 = inventory846;
        this.partners = partners;
        this.clock = clock;
    }

    @Autowired(required = false)
    void attachOpsHooks(
            AlertDispatchService alerts,
            ExceptionHubService exceptionHub,
            IExceptionHubRepository exceptionRepository,
            AuditLogService audit) {
        this.alerts = alerts;
        this.exceptionHub = exceptionHub;
        this.exceptionRepository = exceptionRepository;
        this.audit = audit;
    }

    public GateRecord evaluateBatch(Job job, ConversionMetrics metrics) {
        GatePolicyConfig policy =
                gateRepository.getConfig(RbacModels.DEFAULT_ORG_ID, job.partner());
        Optional<GateBaseline> baseline =
                gateRepository.findLatestBaseline(
                        RbacModels.DEFAULT_ORG_ID, job.partner(), job.id());
        var evaluation = Inventory846GatePolicy.evaluate(metrics, baseline, policy);
        long now = clock.millis();
        GateRecord record =
                new GateRecord(
                        UUID.randomUUID().toString(),
                        RbacModels.DEFAULT_ORG_ID,
                        job.partner(),
                        job.id(),
                        policy.mode(),
                        evaluation.status(),
                        (int) Math.min(Integer.MAX_VALUE, metrics.skuCount()),
                        baseline.map(b -> (int) Math.min(Integer.MAX_VALUE, b.skuCount())).orElse(null),
                        metrics.totalQty(),
                        baseline.map(GateBaseline::totalQty).orElse(null),
                        (int) Math.min(Integer.MAX_VALUE, metrics.zeroSkuCount()),
                        metrics.zeroSkuRatio(),
                        evaluation.violations(),
                        "",
                        "",
                        now,
                        null);
        GateRecord saved = gateRepository.saveRecord(record);
        if (saved.status() == GateStatus.BLOCKED || saved.status() == GateStatus.WARNED) {
            emitGateSignals(job, saved);
        }
        return saved;
    }

    private void emitGateSignals(Job job, GateRecord gate) {
        String primaryCode =
                gate.violations().isEmpty()
                        ? "GATE846_SKU_DROP"
                        : gate.violations().get(0).errorCode();
        String summary = Inventory846GatePolicy.summarizeViolations(gate.violations());
        boolean blocked = gate.status() == GateStatus.BLOCKED;

        var dispatcher = this.alerts;
        if (dispatcher != null) {
            try {
                String title =
                        blocked
                                ? job.partner() + " 846 库存触发质量闸门并已阻断发送"
                                : job.partner() + " 846 库存质量预警（WARN_ONLY）";
                String body =
                        "批次ID："
                                + job.id()
                                + "\n文件："
                                + job.filename()
                                + "\n当前SKU："
                                + gate.skuCount()
                                + (gate.prevSkuCount() != null ? "（基线 " + gate.prevSkuCount() + "）" : "")
                                + "\n当前总库存："
                                + gate.totalQty()
                                + (gate.prevTotalQty() != null ? "（基线 " + gate.prevTotalQty() + "）" : "")
                                + "\n零库存占比："
                                + String.format(java.util.Locale.ROOT, "%.1f%%", gate.zeroSkuRatio() * 100.0)
                                + "\n原因："
                                + summary;
                dispatcher.dispatch(
                        new AlertMessage(
                                AlertCategory.GATE846,
                                blocked ? AlertSeverity.CRITICAL : AlertSeverity.WARN,
                                job.partner(),
                                "846",
                                primaryCode,
                                title,
                                body,
                                "GATE846:" + job.partner() + ":" + primaryCode,
                                "#/inventory?partner=" + job.partner()));
            } catch (Exception ex) {
                log.warn("派发 846 质量闸门告警失败 batch={}: {}", job.id(), ex.getMessage());
            }
        }

        if (blocked && exceptionHub != null) {
            try {
                exceptionHub.recordFailure(
                        job.partner(),
                        "846",
                        "GATE_846",
                        job.id(),
                        "",
                        primaryCode,
                        summary);
            } catch (Exception ex) {
                log.warn("写入 846 质量闸门异常单失败 batch={}: {}", job.id(), ex.getMessage());
            }
        }
    }

    public Map<String, GateRecord> mapByBatchIds(List<String> batchIds) {
        return gateRepository.findByBatchIds(RbacModels.DEFAULT_ORG_ID, batchIds);
    }

    public GateDetailView detail(AdminPrincipal principal, String batchId) {
        String cleanBatch = Objects.toString(batchId, "").trim();
        GateRecord record =
                gateRepository
                        .findByBatchId(RbacModels.DEFAULT_ORG_ID, cleanBatch)
                        .orElseThrow(() -> new NoSuchElementException("未找到该 846 批次的质量闸门评估记录"));
        requirePartnerAccess(principal, PermissionCode.VIEW, record.partnerCode());
        GatePolicyConfig policy =
                gateRepository.getConfig(RbacModels.DEFAULT_ORG_ID, record.partnerCode());
        return new GateDetailView(record, policy);
    }

    public GatePolicyConfig getPolicy(AdminPrincipal principal, String partnerCode) {
        partners.get(partnerCode);
        requirePartnerAccess(principal, PermissionCode.VIEW, partnerCode);
        return gateRepository.getConfig(RbacModels.DEFAULT_ORG_ID, partnerCode);
    }

    public GatePolicyConfig savePolicy(
            AdminPrincipal principal,
            String partnerCode,
            GateMode mode,
            double skuDropPct,
            double qtyChangePct,
            double zeroRatioPct) {
        partners.get(partnerCode);
        requirePartnerAccess(principal, PermissionCode.PARTNER_CONFIG, partnerCode);
        Inventory846GatePolicy.validateConfig(mode, skuDropPct, qtyChangePct, zeroRatioPct);
        GatePolicyConfig before = gateRepository.getConfig(RbacModels.DEFAULT_ORG_ID, partnerCode);
        String actor = principal == null ? "system" : principal.account();
        GatePolicyConfig saved =
                gateRepository.saveConfig(
                        new GatePolicyConfig(
                                RbacModels.DEFAULT_ORG_ID,
                                partnerCode,
                                mode,
                                skuDropPct,
                                qtyChangePct,
                                zeroRatioPct,
                                actor,
                                clock.millis()));
        recordAudit(
                principal,
                "GATE846_POLICY_UPDATE",
                "INVENTORY_846_GATE",
                partnerCode,
                partnerCode,
                summarizePolicy(before),
                summarizePolicy(saved),
                "SUCCESS");
        return saved;
    }

    public DecisionResult approve(AdminPrincipal principal, String batchId, String reason) {
        String cleanReason = cleanDecisionReason(reason);
        GateRecord current = requirePendingBlockedRecord(principal, batchId);
        Job job = inventory846.get(current.partnerCode(), batchId);
        if (!"BLOCKED".equals(job.status())) {
            throw new IllegalStateException("846 批次当前状态为 " + job.status() + "，仅 BLOCKED 可审批放行");
        }
        String actor = principal == null ? "system" : principal.account();
        Job updatedJob =
                inventory846.releaseBlockedJob(current.partnerCode(), batchId, actor, cleanReason);
        GateRecord decided =
                gateRepository
                        .decide(
                                RbacModels.DEFAULT_ORG_ID,
                                batchId,
                                GateStatus.BLOCKED,
                                GateStatus.APPROVED,
                                actor,
                                cleanReason,
                                clock.millis())
                        .orElseThrow(() -> new IllegalStateException("闸门审批状态已并发变更，请刷新后核对"));
        closeGateException(current.partnerCode(), batchId, actor, "人工审批放行：" + cleanReason);
        recordAudit(
                principal,
                "GATE846_APPROVE",
                "INVENTORY_846_GATE",
                batchId,
                current.partnerCode(),
                "BLOCKED sku=" + current.skuCount() + " totalQty=" + current.totalQty(),
                "APPROVED reason=" + cleanReason,
                "SUCCESS");
        return new DecisionResult(updatedJob, decided);
    }

    public DecisionResult reject(AdminPrincipal principal, String batchId, String reason) {
        String cleanReason = cleanDecisionReason(reason);
        GateRecord current = requirePendingBlockedRecord(principal, batchId);
        String actor = principal == null ? "system" : principal.account();
        GateRecord decided =
                gateRepository
                        .decide(
                                RbacModels.DEFAULT_ORG_ID,
                                batchId,
                                GateStatus.BLOCKED,
                                GateStatus.REJECTED,
                                actor,
                                cleanReason,
                                clock.millis())
                        .orElseThrow(() -> new IllegalStateException("闸门审批状态已并发变更，请刷新后核对"));
        Job updatedJob =
                inventory846.rejectBlockedJob(current.partnerCode(), batchId, actor, cleanReason);
        closeGateException(current.partnerCode(), batchId, actor, "人工审批拦截拒绝：" + cleanReason);
        recordAudit(
                principal,
                "GATE846_REJECT",
                "INVENTORY_846_GATE",
                batchId,
                current.partnerCode(),
                "BLOCKED sku=" + current.skuCount() + " totalQty=" + current.totalQty(),
                "REJECTED reason=" + cleanReason,
                "SUCCESS");
        return new DecisionResult(updatedJob, decided);
    }

    private GateRecord requirePendingBlockedRecord(AdminPrincipal principal, String batchId) {
        String cleanBatch = Objects.toString(batchId, "").trim();
        GateRecord current =
                gateRepository
                        .findByBatchId(RbacModels.DEFAULT_ORG_ID, cleanBatch)
                        .orElseThrow(() -> new NoSuchElementException("未找到该 846 批次的质量闸门记录"));
        requirePartnerAccess(principal, PermissionCode.EXCEPTION_HANDLE, current.partnerCode());
        if (current.status() != GateStatus.BLOCKED) {
            throw new IllegalStateException("仅处于 BLOCKED 状态的 846 批次可执行审批放行或拒绝");
        }
        return current;
    }

    private void closeGateException(String partner, String batchId, String actor, String note) {
        var excRepo = this.exceptionRepository;
        if (excRepo == null) return;
        try {
            var page =
                    excRepo.page(
                            new com.yt.ai.domain.ops.model.OpsModels.ExceptionQuery(
                                    RbacModels.DEFAULT_ORG_ID,
                                    partner,
                                    "846",
                                    null,
                                    "",
                                    List.of("*"),
                                    1,
                                    50));
            for (var item : page.items()) {
                if ("GATE_846".equals(item.sourceStage())
                        && batchId.equals(item.sourceRefId())
                        && (item.status() == ExceptionStatus.OPEN
                                || item.status() == ExceptionStatus.IN_PROGRESS)) {
                    excRepo.updateCase(
                            RbacModels.DEFAULT_ORG_ID,
                            item.id(),
                            ExceptionStatus.RESOLVED,
                            actor,
                            note,
                            clock.millis());
                }
            }
        } catch (Exception ex) {
            log.warn("自动更新 846 闸门异常单状态失败 batch={}: {}", batchId, ex.getMessage());
        }
    }

    private void requirePartnerAccess(
            AdminPrincipal principal, PermissionCode permission, String partnerCode) {
        if (principal == null || !RbacPolicy.canAccess(principal, permission, partnerCode)) {
            throw new OpsForbiddenException("无权对交易伙伴 " + partnerCode + " 执行该 846 质量闸门操作");
        }
    }

    private void recordAudit(
            AdminPrincipal principal,
            String action,
            String resourceType,
            String resourceId,
            String partnerCode,
            String beforeSummary,
            String afterSummary,
            String result) {
        var svc = this.audit;
        if (svc == null || principal == null) return;
        svc.record(
                principal,
                action,
                resourceType,
                resourceId,
                partnerCode,
                beforeSummary,
                afterSummary,
                result);
    }

    private static String cleanDecisionReason(String reason) {
        String text = Objects.toString(reason, "").trim();
        if (text.isBlank() || text.length() > 512) {
            throw new IllegalArgumentException("必须填写 1 至 512 字符的人工核实审批原因");
        }
        return text;
    }

    private static String summarizePolicy(GatePolicyConfig cfg) {
        return "mode="
                + cfg.mode()
                + ",skuDrop="
                + cfg.skuDropPct()
                + ",qtyChange="
                + cfg.qtyChangePct()
                + ",zeroRatio="
                + cfg.zeroRatioPct();
    }
}
