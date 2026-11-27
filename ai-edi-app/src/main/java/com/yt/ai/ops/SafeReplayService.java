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
        ReplayStatus finalStatus;
        String detail;
        try {
            DispatchOutcome outcome = executeResendOutsideTx(current, cleanReason);
            finalStatus = outcome.success() ? ReplayStatus.SUCCEEDED : ReplayStatus.FAILED;
            detail = truncate(outcome.detail(), 1000);
        } catch (Exception ex) {
            finalStatus = ReplayStatus.FAILED;
            detail = truncate(Objects.toString(ex.getMessage(), ex.getClass().getSimpleName()), 1000);
            log.warn("安全重放执行异常 exceptionId={} stage={}: {}", current.id(), current.sourceStage(), detail);
        }

        long completedAt = clock.millis();
        repository.completeReplay(accepted.id(), finalStatus, detail, completedAt);
        ExceptionCase latestCase = current;
        if (finalStatus == ReplayStatus.SUCCEEDED) {
            latestCase = repository.updateCase(
                            RbacModels.DEFAULT_ORG_ID,
                            current.id(),
                            ExceptionStatus.RESOLVED,
                            principal.account(),
                            truncate("安全重放完成（" + cleanReason + "）：" + detail, 1024),
                            completedAt)
                    .orElse(current);
        } else if (current.status() == ExceptionStatus.OPEN) {
            latestCase = repository.updateCase(
                            RbacModels.DEFAULT_ORG_ID,
                            current.id(),
                            ExceptionStatus.IN_PROGRESS,
                            principal.account(),
                            truncate("重放未成功：" + detail, 1024),
                            completedAt)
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
                finalStatus,
                detail,
                accepted.createdAt(),
                completedAt);
        return new ReplayResult(finished, latestCase, false);
    }

    private DispatchOutcome executeResendOutsideTx(ExceptionCase item, String reason) throws Exception {
        String stage = Objects.toString(item.sourceStage(), "").trim().toUpperCase(Locale.ROOT);
        switch (stage) {
            case "REST_PUSH", "ORDER_850" -> {
                var job = order850.push(item.partnerCode(), item.sourceRefId(), true);
                boolean ok = !"ERROR".equalsIgnoreCase(job.status()) && !"UNCONFIRMED".equalsIgnoreCase(job.status());
                return new DispatchOutcome(ok, "850状态=" + job.status() + " · " + Objects.toString(job.detail(), ""));
            }
            case "INVENTORY_846", "INVENTORY846", "846" -> {
                var job = inventory846.queue(item.partnerCode(), item.sourceRefId(), true);
                boolean ok = !"ERROR".equalsIgnoreCase(job.status())
                        && !"SEND_FAILED".equalsIgnoreCase(job.status())
                        && !"UNCONFIRMED".equalsIgnoreCase(job.status());
                return new DispatchOutcome(ok, "846状态=" + job.status() + " · " + Objects.toString(job.detail(), ""));
            }
            case "ORDER_855", "855" -> {
                var job = order855.queue(item.partnerCode(), item.sourceRefId(), true, reason);
                boolean ok = !"FAILED".equalsIgnoreCase(job.status())
                        && !"SEND_FAILED".equalsIgnoreCase(job.status())
                        && !"UNCONFIRMED".equalsIgnoreCase(job.status());
                return new DispatchOutcome(ok, "855状态=" + job.status() + " · " + Objects.toString(job.detail(), ""));
            }
            case "ORDER_856", "856" -> {
                var job = order856.queue(item.partnerCode(), item.sourceRefId(), true, reason);
                boolean ok = !"FAILED".equalsIgnoreCase(job.status())
                        && !"SEND_FAILED".equalsIgnoreCase(job.status())
                        && !"UNCONFIRMED".equalsIgnoreCase(job.status());
                return new DispatchOutcome(ok, "856状态=" + job.status() + " · " + Objects.toString(job.detail(), ""));
            }
            case "INVOICE_810", "810" -> {
                if (invoice810 == null) {
                    throw new IllegalStateException("810发票服务未挂载");
                }
                var job = invoice810.queue(item.partnerCode(), item.sourceRefId(), true, reason);
                boolean ok = !"ERROR".equalsIgnoreCase(job.status())
                        && !"SEND_FAILED".equalsIgnoreCase(job.status())
                        && !"UNCONFIRMED".equalsIgnoreCase(job.status());
                return new DispatchOutcome(ok, "810状态=" + job.status() + " · " + Objects.toString(job.detail(), ""));
            }
            case "AS2_TX" -> {
                var outbound = as2Exchanges.outbound(item.sourceRefId());
                if (outbound == null || outbound.payload() == null || outbound.payload().length == 0) {
                    throw new IllegalStateException("未找到历史出站报文载荷，无法执行 AS2 重放");
                }
                var event = as2.send(item.partnerCode(), outbound.payload(), true);
                boolean ok = Set.of("MDN_VERIFIED", "SENT_NO_MDN", "WAITING_MDN")
                        .contains(Objects.toString(event.status(), "").toUpperCase(Locale.ROOT));
                return new DispatchOutcome(ok, "AS2状态=" + event.status() + " · " + Objects.toString(event.detail(), ""));
            }
            default -> throw new IllegalStateException("来源阶段 " + stage + " 暂不支持自动安全重放，请参照处置手册人工核实");
        }
    }

    private record DispatchOutcome(boolean success, String detail) {}

    private static String truncate(String val, int maxLen) {
        if (val == null) {
            return "";
        }
        String clean = val.replaceAll("[\\r\\n]+", " ").trim();
        return clean.length() <= maxLen ? clean : clean.substring(0, maxLen);
    }
}
