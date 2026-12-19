package com.yt.ai.ops;

import com.yt.ai.as2.As2Runtime;
import com.yt.ai.as2.Order850Runtime;
import com.yt.ai.domain.as2.adapter.repository.IAs2ExchangeRepository;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.RbacPolicy;
import com.yt.ai.domain.ops.adapter.repository.IExceptionHubRepository;
import com.yt.ai.domain.ops.model.OpsModels.ErrorCodePlaybook;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionCase;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.ops.model.OpsModels.ReplayAudit;
import com.yt.ai.domain.ops.model.OpsModels.ReplayInsertResult;
import com.yt.ai.domain.ops.model.OpsModels.ReplayStatus;
import com.yt.ai.domain.ops.service.ErrorCodePlaybookCatalog;
import com.yt.ai.inventory846.Inventory846Service;
import com.yt.ai.invoice810.Invoice810Service;
import com.yt.ai.order855.Order855Service;
import com.yt.ai.order856.Order856Service;
import com.yt.ai.types.enums.PermissionCode;
import java.time.Clock;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 幂等安全重放编排服务。
 *
 * <p>工程硬约束：
 * <ol>
 *   <li>仅允许确定性错误码手册标明 {@code replayable=true} 的异常单执行重放，严禁自动重放 UNCONFIRMED / 质量闸门拦截单。</li>
 *   <li>高风险写前必须以 {@code (org_id, idempotency_key)} 唯一键抢占 ACCEPTED 审计记录，阻止并发双击重复投递。</li>
 *   <li>所有外部 HTTP/AS2/队列调用严禁包裹在数据库长事务内。</li>
 * </ol>
 */
@Slf4j
@Service
public class SafeReplayService {

    private static final Pattern IDEMPOTENCY_PATTERN = Pattern.compile("[A-Za-z0-9._:-]{6,128}");

    public record ReplayResult(ReplayAudit audit, ExceptionCase exceptionCase, boolean deduplicated) {}

    private final ExceptionHubService hub;
    private final IExceptionHubRepository repository;
    private final Order850Runtime order850;
    private final Inventory846Service inventory846;
    private final Order855Service order855;
    private final Order856Service order856;
    private final As2Runtime as2;
    private final IAs2ExchangeRepository as2Exchanges;
    private final Clock clock;
    private volatile Invoice810Service invoice810;

    @Autowired(required = false)
    public void attachInvoice810(Invoice810Service invoice810) {
        this.invoice810 = invoice810;
    }

    @Autowired
    public SafeReplayService(
            ExceptionHubService hub,
            IExceptionHubRepository repository,
            Order850Runtime order850,
            Inventory846Service inventory846,
            Order855Service order855,
            Order856Service order856,
            As2Runtime as2,
            IAs2ExchangeRepository as2Exchanges) {
        this(hub, repository, order850, inventory846, order855, order856, as2, as2Exchanges, Clock.systemUTC());
    }

    public SafeReplayService(
            ExceptionHubService hub,
            IExceptionHubRepository repository,
            Order850Runtime order850,
            Inventory846Service inventory846,
            Order855Service order855,
            Order856Service order856,
            As2Runtime as2,
            IAs2ExchangeRepository as2Exchanges,
            Clock clock) {
        this.hub = hub;
        this.repository = repository;
        this.order850 = order850;
        this.inventory846 = inventory846;
        this.order855 = order855;
        this.order856 = order856;
        this.as2 = as2;
        this.as2Exchanges = as2Exchanges;
        this.clock = clock;
    }

    public ReplayResult replay(
            AdminPrincipal principal,
            String exceptionId,
            String idempotencyKey,
            String reason,
            boolean confirmed) {
        if (principal == null) {
            throw new OpsForbiddenException("未认证主体无权执行重放");
        }
        ExceptionCase current = hub.requireAccessibleCase(principal, exceptionId);
        if (!RbacPolicy.canAccess(principal, PermissionCode.EXCEPTION_HANDLE, current.partnerCode())) {
            throw new OpsForbiddenException("无权重放交易伙伴 " + current.partnerCode() + " 的异常单");
        }
        ErrorCodePlaybook playbook = ErrorCodePlaybookCatalog.get(current.errorCode());
        if (!playbook.replayable()) {
            throw new IllegalStateException("错误码 " + current.errorCode() + " 不支持安全重放：" + playbook.replayHint());
        }
        if (!confirmed) {
            throw new IllegalArgumentException("请先勾选人工确认核对后再执行安全重放");
        }
        String cleanKey = Objects.toString(idempotencyKey, "").trim();
        if (!IDEMPOTENCY_PATTERN.matcher(cleanKey).matches()) {
            throw new IllegalArgumentException("idempotencyKey 须为 6 至 128 个安全字符");
        }
        String cleanReason = Objects.toString(reason, "").trim();
        if (cleanReason.length() < 3 || cleanReason.length() > 512) {
            throw new IllegalArgumentException("重放原因须为 3 至 512 个字符");
        }

        // 先落 ACCEPTED 幂等锁记录（独立短 SQL），并发/双击命中唯一键立即拦截返回，禁止多次外发
        ReplayInsertResult lock = repository.tryInsertAcceptedReplay(new ReplayAudit(
                null,
                RbacModels.DEFAULT_ORG_ID,
                cleanKey,
                current.id(),
                current.partnerCode(),
                current.sourceStage(),
                current.sourceRefId(),
                principal.account(),
                cleanReason,
                ReplayStatus.ACCEPTED,
                "已受理重放请求",
                clock.millis(),
                null));
        if (!lock.inserted()) {
            ReplayAudit existing = lock.audit();
            if (!Objects.equals(existing.exceptionId(), current.id())) {
                throw new IllegalArgumentException("幂等键已被其他异常单占用: " + cleanKey);
            }
            return new ReplayResult(existing, current, true);
        }

        ReplayAudit accepted = lock.audit();
        ReplayStatus targetStatus;
        String detail;
        String trackedRefId = null;
        try {
            DispatchOutcome outcome = executeResendOutsideTx(current, cleanReason);
            targetStatus = outcome.status();
            detail = truncate(outcome.detail(), 1000);
            trackedRefId = outcome.trackedRefId();
        } catch (Exception ex) {
            targetStatus = ReplayStatus.FAILED;
            detail = truncate(Objects.toString(ex.getMessage(), ex.getClass().getSimpleName()), 1000);
            log.warn("安全重放执行异常 exceptionId={} stage={}: {}", current.id(), current.sourceStage(), detail);
        }

        long now = clock.millis();
        if (targetStatus == ReplayStatus.DISPATCHED) {
            String note = truncate("已安全入队/发起异步发送，待后台回执终态确认（" + cleanReason + "）：" + detail, 512);
            boolean marked = repository.markReplayDispatched(
                    accepted.id(),
                    RbacModels.DEFAULT_ORG_ID,
                    current.id(),
                    principal.account(),
                    note,
                    detail,
                    now);
            if (marked && "AS2_TX".equalsIgnoreCase(current.sourceStage()) && trackedRefId != null && !trackedRefId.isBlank()) {
                as2.reconcileAsyncMdnIfFinalized(current.partnerCode(), trackedRefId);
            }
            // 重新读取最新持久化记录，防止异步发送线程或异步 MDN 已在窗口期内推进至终态
            ReplayAudit latestAudit = repository
                    .findReplayByIdempotency(RbacModels.DEFAULT_ORG_ID, cleanKey)
                    .orElse(new ReplayAudit(
                            accepted.id(),
                            accepted.orgId(),
                            accepted.idempotencyKey(),
                            accepted.exceptionId(),
                            accepted.partnerCode(),
                            accepted.sourceStage(),
                            accepted.sourceRefId(),
                            accepted.operatorAccount(),
                            accepted.confirmReason(),
                            ReplayStatus.DISPATCHED,
                            detail,
                            accepted.createdAt(),
                            null));
            ExceptionCase latestCase = repository
                    .find(RbacModels.DEFAULT_ORG_ID, current.id())
                    .orElse(current);
            return new ReplayResult(latestAudit, latestCase, false);
        }

        repository.completeReplay(accepted.id(), targetStatus, detail, now);
        ExceptionCase latestCase = current;
        if (targetStatus == ReplayStatus.SUCCEEDED) {
            latestCase = repository.updateCase(
                            RbacModels.DEFAULT_ORG_ID,
                            current.id(),
                            ExceptionStatus.RESOLVED,
                            principal.account(),
                            truncate("安全重放完成（" + cleanReason + "）：" + detail, 512),
                            now)
                    .orElse(current);
        } else if (current.status() == ExceptionStatus.OPEN) {
            latestCase = repository.updateCase(
                            RbacModels.DEFAULT_ORG_ID,
                            current.id(),
                            ExceptionStatus.IN_PROGRESS,
                            principal.account(),
                            truncate("重放未成功：" + detail, 512),
                            now)
                    .orElse(current);
        }

        ReplayAudit finished = new ReplayAudit(
                accepted.id(),
                accepted.orgId(),
                accepted.idempotencyKey(),
                accepted.exceptionId(),
                accepted.partnerCode(),
                accepted.sourceStage(),
                accepted.sourceRefId(),
                accepted.operatorAccount(),
                accepted.confirmReason(),
                targetStatus,
                detail,
                accepted.createdAt(),
                now);
        return new ReplayResult(finished, latestCase, false);
    }

    private DispatchOutcome executeResendOutsideTx(ExceptionCase item, String reason) throws Exception {
        String stage = Objects.toString(item.sourceStage(), "").trim().toUpperCase(Locale.ROOT);
        switch (stage) {
            case "REST_PUSH", "ORDER_850" -> {
                var job = order850.push(item.partnerCode(), item.sourceRefId(), true);
                // 仅允许明确终态 SYNCED 判定重放成功，未知/挂起/中间态一律 fail-closed 视为失败
                boolean ok = job != null && "SYNCED".equalsIgnoreCase(job.status());
                return new DispatchOutcome(
                        ok ? ReplayStatus.SUCCEEDED : ReplayStatus.FAILED,
                        "850状态=" + (job == null ? "NULL" : job.status()) + " · " + Objects.toString(job == null ? "" : job.detail(), ""),
                        null);
            }
            case "INVENTORY_846", "INVENTORY846", "846" -> {
                var job = inventory846.queue(item.partnerCode(), item.sourceRefId(), true);
                boolean queued = "QUEUED".equalsIgnoreCase(job.status());
                boolean alreadySent = "SENT".equalsIgnoreCase(job.status());
                ReplayStatus st = alreadySent
                        ? ReplayStatus.SUCCEEDED
                        : queued ? ReplayStatus.DISPATCHED : ReplayStatus.FAILED;
                return new DispatchOutcome(st, "846状态=" + job.status() + " · " + Objects.toString(job.detail(), ""), job.id());
            }
            case "ORDER_855", "855" -> {
                var existing855 = order855.get(item.partnerCode(), item.sourceRefId());
                if (existing855 != null) {
                    requireReplayableOutboundStatus("855", existing855.status());
                }
                var job = order855.queue(item.partnerCode(), item.sourceRefId(), true, reason);
                boolean queued = "QUEUED".equalsIgnoreCase(job.status());
                boolean alreadySent = "SENT".equalsIgnoreCase(job.status());
                ReplayStatus st = alreadySent
                        ? ReplayStatus.SUCCEEDED
                        : queued ? ReplayStatus.DISPATCHED : ReplayStatus.FAILED;
                return new DispatchOutcome(st, "855状态=" + job.status() + " · " + Objects.toString(job.detail(), ""), job.id());
            }
            case "ORDER_856", "856" -> {
                var existing856 = order856.get(item.partnerCode(), item.sourceRefId());
                if (existing856 != null) {
                    requireReplayableOutboundStatus("856", existing856.status());
                }
                var job = order856.queue(item.partnerCode(), item.sourceRefId(), true, reason);
                boolean queued = "QUEUED".equalsIgnoreCase(job.status());
                boolean alreadySent = "SENT".equalsIgnoreCase(job.status());
                ReplayStatus st = alreadySent
                        ? ReplayStatus.SUCCEEDED
                        : queued ? ReplayStatus.DISPATCHED : ReplayStatus.FAILED;
                return new DispatchOutcome(st, "856状态=" + job.status() + " · " + Objects.toString(job.detail(), ""), job.id());
            }
            case "INVOICE_810", "810" -> {
                if (invoice810 == null) {
                    throw new IllegalStateException("810发票服务未挂载");
                }
                var existing810 = invoice810.get(item.partnerCode(), item.sourceRefId());
                if (existing810 != null) {
                    requireReplayableOutboundStatus("810", existing810.status());
                }
                var job = invoice810.queue(item.partnerCode(), item.sourceRefId(), true, reason);
                boolean queued = "QUEUED".equalsIgnoreCase(job.status());
                boolean alreadySent = "SENT".equalsIgnoreCase(job.status());
                ReplayStatus st = alreadySent
                        ? ReplayStatus.SUCCEEDED
                        : queued ? ReplayStatus.DISPATCHED : ReplayStatus.FAILED;
                return new DispatchOutcome(st, "810状态=" + job.status() + " · " + Objects.toString(job.detail(), ""), job.id());
            }
            case "AS2_TX" -> {
                var outbound = as2Exchanges.outbound(item.sourceRefId());
                if (outbound == null || outbound.payload() == null || outbound.payload().length == 0) {
                    throw new IllegalStateException("未找到历史出站报文载荷，无法执行 AS2 重放");
                }
                if (!Objects.equals(outbound.partner(), item.partnerCode())) {
                    throw new IllegalStateException("历史出站报文归属伙伴与异常单不匹配，已拒绝重放");
                }
                // 走正式业务通道 replayOutbound（支持生产 usageIndicator=P 伙伴并关联原事件 ID）
                var event = as2.replayOutbound(item.partnerCode(), outbound.payload(), item.sourceRefId(), true);
                String evStatus = Objects.toString(event.status(), "").toUpperCase(Locale.ROOT);
                ReplayStatus st;
                if (Set.of("MDN_VERIFIED", "SENT_NO_MDN").contains(evStatus)) {
                    st = ReplayStatus.SUCCEEDED;
                } else if ("WAITING_MDN".equals(evStatus)) {
                    st = ReplayStatus.DISPATCHED;
                } else {
                    st = ReplayStatus.FAILED;
                }
                String detail = "AS2状态=" + event.status() + " · as2EventId=" + event.id() + " · " + Objects.toString(event.detail(), "");
                return new DispatchOutcome(st, detail, event.id());
            }
            default -> throw new IllegalStateException("来源阶段 " + stage + " 暂不支持自动安全重放，请参照处置手册人工核实");
        }
    }

    /** 安全重放严禁绕过 UNCONFIRMED / WAITING_MDN / SENT / 在途状态限制直接二次入队。 */
    private static void requireReplayableOutboundStatus(String docType, String status) {
        String s = Objects.toString(status, "").trim().toUpperCase(Locale.ROOT);
        if (Set.of("UNCONFIRMED", "WAITING_MDN", "SENT", "QUEUED", "SENDING").contains(s)) {
            throw new IllegalStateException(
                    docType + " 单据当前状态为 " + s + "，禁止通过安全重放直接二次入队；请人工核对回执后再决定");
        }
    }

    private record DispatchOutcome(ReplayStatus status, String detail, String trackedRefId) {}

    private static String truncate(String val, int maxLen) {
        if (val == null) {
            return "";
        }
        String clean = val.replaceAll("[\\r\\n]+", " ").trim();
        return clean.length() <= maxLen ? clean : clean.substring(0, maxLen);
    }
}
