package com.yt.ai.ops;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.ops.adapter.repository.IExceptionHubRepository;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionCase;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.CommandStatus;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.SourceType;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.WorkItemStatus;
import com.yt.ai.infrastructure.dao.OpsCommandMapper;
import com.yt.ai.infrastructure.dao.OpsCommandMapper.CommandRow;
import com.yt.ai.infrastructure.dao.OpsWorkItemMapper;
import com.yt.ai.infrastructure.dao.OpsWorkItemMapper.WorkItemRow;
import com.yt.ai.types.enums.OrderResolution;
import com.yt.ai.types.enums.PermissionCode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * M-B2 运维人工处置命令服务（仅本地状态核对与结案，externalSend 恒为 false）。
 * 幂等键、If-Match 乐观锁与业务表变更在同一短 DB 事务内原子提交，事务内绝不发起任何网络请求。
 */
@Slf4j
@Service
public class OpsCommandService {

    public static final String COMMAND_TYPE_RESOLUTION = "RESOLUTION";

    private static final int MAX_IDEMPOTENCY_LEN = 128;
    private static final int MAX_NOTE_LEN = 500;
    private static final int MAX_ATTEMPT_ID_LEN = 128;
    private static final Pattern IDEMPOTENCY_KEY_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");
    private static final Pattern ATTEMPT_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]{0,128}$");
    private static final Pattern IF_MATCH_PATTERN = Pattern.compile("^(?:W/)?\"?(\\d{1,19})\"?$");
    private static final Set<String> SUPPORTED_OUTCOMES = Set.of(
            "DELIVERED", "NOT_DELIVERED", "RESOLVE_EXCEPTION", "IGNORE_EXCEPTION");

    /** 412 Precondition Failed：客户端 If-Match 版本落后或并发 CAS 竞争失败。 */
    public static class PreconditionFailedException extends RuntimeException {
        public PreconditionFailedException(String message) {
            super(message);
        }
    }

    public record ResolutionRequest(String outcome, String note, String attemptId) {}

    public record WorkItemResolutionResult(
            String commandId,
            String workItemId,
            String outcome,
            boolean idempotentReplay,
            String previousStatus,
            String newStatus,
            long sourceVersion,
            boolean externalSend,
            String message,
            long executedAt) {}

    private final OpsCommandMapper commandMapper;
    private final OpsWorkItemMapper workItemMapper;
    private final ObjectMapper json;
    private final Clock clock;
    private volatile IExceptionHubRepository exceptionRepo;
    private volatile IOrder850Repository order850Repo;

    @Autowired
    public OpsCommandService(
            OpsCommandMapper commandMapper,
            OpsWorkItemMapper workItemMapper,
            ObjectMapper json) {
        this(commandMapper, workItemMapper, json, Clock.systemUTC());
    }

    public OpsCommandService(
            OpsCommandMapper commandMapper,
            OpsWorkItemMapper workItemMapper,
            ObjectMapper json,
            Clock clock) {
        this.commandMapper = Objects.requireNonNull(commandMapper, "commandMapper must not be null");
        this.workItemMapper = Objects.requireNonNull(workItemMapper, "workItemMapper must not be null");
        this.json = json == null ? new ObjectMapper() : json;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    @Autowired(required = false)
    public void attachExceptionHubRepository(IExceptionHubRepository exceptionRepo) {
        this.exceptionRepo = exceptionRepo;
    }

    @Autowired(required = false)
    public void attachOrder850Repository(IOrder850Repository order850Repo) {
        this.order850Repo = order850Repo;
    }

    /**
     * 执行待办人工处置命令：
     * 1) 先校验主体权限与伙伴归属（不存在/跨伙伴统一 404，防止存在性与幂等键枚举）；
     * 2) 优先按幂等键+请求摘要重放历史成功结果（忽略已过期的 If-Match）；
     * 3) 新命令校验 If-Match 并在单短事务内原子认领幂等行、CAS 推进版本号并执行本地状态变更。
     */
    public WorkItemResolutionResult resolveWorkItem(
            AdminPrincipal actor,
            String workItemId,
            String idempotencyKeyHeader,
            String ifMatchHeader,
            ResolutionRequest request) {
        if (actor == null) {
            throw new OpsForbiddenException("未认证主体无权处置待办");
        }
        if (!PermissionCode.permissionsOf(actor.role()).contains(PermissionCode.EXCEPTION_HANDLE)) {
            throw new OpsForbiddenException("无权执行待办人工处置，需要异常处理权限");
        }
        if (!actor.allPartners() && actor.partnerScopes().isEmpty()) {
            throw new NoSuchElementException("待办不存在");
        }

        String cleanId = safeTrim(workItemId);
        if (cleanId.isEmpty() || cleanId.length() > 64) {
            throw new NoSuchElementException("待办不存在");
        }

        String idempotencyKey = parseIdempotencyKey(idempotencyKeyHeader);
        long expectedVersion = parseIfMatchVersion(ifMatchHeader);
        if (request == null) {
            throw new IllegalArgumentException("请提交处置参数");
        }
        String outcome = parseOutcome(request.outcome());
        String cleanNote = parseNote(request.note());
        String cleanAttemptId = parseAttemptId(request.attemptId());
        String orgId = RbacModels.DEFAULT_ORG_ID;

        // 必须先按伙伴范围确认待办归属，避免跨伙伴探测他方 Idempotency-Key 是否存在。
        WorkItemRow workItem = workItemMapper.findById(orgId, cleanId)
                .filter(row -> ExceptionHubService.canAccessPartner(actor, row.partnerCode()))
                .orElseThrow(() -> new NoSuchElementException("待办不存在"));

        // 请求摘要故意不含 If-Match，确保首单推进 sourceVersion 后同命令重试仍可幂等返回 200。
        String requestHash = sha256Hex(
                orgId + "|" + cleanId + "|" + outcome + "|" + cleanNote + "|" + cleanAttemptId);

        Optional<CommandRow> existing =
                commandMapper.findByIdempotency(orgId, COMMAND_TYPE_RESOLUTION, idempotencyKey);
        if (existing.isPresent()) {
            return handleExistingCommand(existing.get(), requestHash);
        }

        if (workItem.sourceVersion() != expectedVersion) {
            throw new PreconditionFailedException(
                    "该待办已被更新（当前版本=" + workItem.sourceVersion() + "），请刷新后重新核对");
        }

        String commandId = "cmd_" + UUID.randomUUID().toString().replace("-", "");
        long now = clock.millis();
        String actorAccount = safeTrim(actor.account()).isEmpty() ? "unknown" : safeTrim(actor.account());

        try {
            return commandMapper.inTransaction(() -> {
                CommandRow pending = new CommandRow(
                        commandId,
                        orgId,
                        COMMAND_TYPE_RESOLUTION,
                        idempotencyKey,
                        requestHash,
                        cleanId,
                        actorAccount,
                        CommandStatus.PENDING.name(),
                        null,
                        null,
                        now,
                        null);
                if (!commandMapper.insertPending(pending)) {
                    throw new ConcurrentIdempotencyException();
                }

                // 在同一事务内先通过 source_version CAS 获取行锁并递增版本，避免与并发更新或投影回写互相覆盖。
                String nextWorkItemStatus = "IGNORE_EXCEPTION".equals(outcome)
                        ? WorkItemStatus.IGNORED.name()
                        : WorkItemStatus.RESOLVED.name();
                String nextAssignee = safeTrim(workItem.assignee()).isEmpty()
                        ? actorAccount
                        : workItem.assignee();
                int casRows = commandMapper.casUpdateWorkItem(
                        orgId,
                        cleanId,
                        expectedVersion,
                        nextWorkItemStatus,
                        nextAssignee,
                        null,
                        now);
                if (casRows != 1) {
                    throw new PreconditionFailedException("该待办已被他人更新，请刷新后重新核对");
                }

                String message = applyDomainMutation(
                        orgId, actorAccount, workItem, outcome, cleanNote, now);

                WorkItemResolutionResult result = new WorkItemResolutionResult(
                        commandId,
                        cleanId,
                        outcome,
                        false,
                        workItem.status(),
                        nextWorkItemStatus,
                        expectedVersion + 1L,
                        false,
                        message,
                        now);
                String encoded = encodeResult(result);
                if (commandMapper.completeSucceeded(orgId, commandId, "OK", encoded, now) != 1) {
                    throw new IllegalStateException("命令状态收口失败，已回滚");
                }
                return result;
            });
        } catch (ConcurrentIdempotencyException | DuplicateKeyException race) {
            CommandRow winner = commandMapper
                    .findByIdempotency(orgId, COMMAND_TYPE_RESOLUTION, idempotencyKey)
                    .orElseThrow(() -> new IllegalStateException("幂等命令并发冲突，请稍后重试"));
            return handleExistingCommand(winner, requestHash);
        }
    }

    private String applyDomainMutation(
            String orgId,
            String actorAccount,
            WorkItemRow workItem,
            String outcome,
            String cleanNote,
            long now) {
        if (!isActiveStatus(workItem.status())) {
            throw new IllegalStateException("待办已关闭，无法重复处置");
        }
        ExceptionCase exc = loadLinkedException(orgId, workItem);
        Order850Models.Job job = loadLinkedOrder850Job(workItem, exc);

        if ("DELIVERED".equals(outcome) || "NOT_DELIVERED".equals(outcome)) {
            if (order850Repo == null || job == null) {
                throw new IllegalStateException("未找到可核对的 850 订单任务");
            }
            if (!"UNCONFIRMED".equalsIgnoreCase(job.status())) {
                throw new IllegalStateException("仅 UNCONFIRMED 850 订单支持人工核对落单结果");
            }
            OrderResolution resolution = "DELIVERED".equals(outcome)
                    ? OrderResolution.DELIVERED
                    : OrderResolution.NOT_DELIVERED;
            // 复用领域标准核对路径：写入 RECONCILED_DELIVERED / RECONCILED_NOT_DELIVERED 尝试与 "人工核对：" 证据。
            order850Repo.resolve(workItem.partnerCode(), job.id(), resolution, cleanNote);
            if (exc != null && exceptionRepo != null) {
                exceptionRepo.updateCase(
                        orgId,
                        exc.id(),
                        ExceptionStatus.RESOLVED,
                        actorAccount,
                        "人工核对(" + outcome + ")：" + cleanNote,
                        now);
            }
            return "DELIVERED".equals(outcome)
                    ? "已登记人工核对：确认订单已落单（未触发外发）"
                    : "已登记人工核对：确认订单未落单（未触发外发）";
        }

        // RESOLVE_EXCEPTION / IGNORE_EXCEPTION：不得绕过 UNCONFIRMED 订单的人工落单核对结论。
        if (job != null && "UNCONFIRMED".equalsIgnoreCase(job.status())) {
            throw new IllegalStateException("UNCONFIRMED 850 订单须使用 DELIVERED 或 NOT_DELIVERED 登记核对结论");
        }
        if (exc == null || exceptionRepo == null) {
            throw new IllegalStateException("未找到可处置的异常单记录");
        }
        ExceptionStatus targetExcStatus = "IGNORE_EXCEPTION".equals(outcome)
                ? ExceptionStatus.IGNORED
                : ExceptionStatus.RESOLVED;
        exceptionRepo.updateCase(orgId, exc.id(), targetExcStatus, actorAccount, cleanNote, now)
                .orElseThrow(() -> new IllegalStateException("关联异常单不存在或已变更"));
        return "IGNORE_EXCEPTION".equals(outcome)
                ? "已忽略该异常待办（未触发外发）"
                : "已标记异常待办为已解决（未触发外发）";
    }

    private ExceptionCase loadLinkedException(String orgId, WorkItemRow workItem) {
        if (!SourceType.EXCEPTION.name().equals(workItem.sourceType()) || exceptionRepo == null) {
            return null;
        }
        return exceptionRepo.find(orgId, workItem.sourceId())
                .filter(c -> Objects.equals(workItem.partnerCode(), c.partnerCode()))
                .orElse(null);
    }

    private Order850Models.Job loadLinkedOrder850Job(WorkItemRow workItem, ExceptionCase exc) {
        if (order850Repo == null) {
            return null;
        }
        String candidateJobId = null;
        if (SourceType.RISK_850.name().equals(workItem.sourceType())) {
            candidateJobId = workItem.sourceId();
        } else if (exc != null && isOrderStage(exc.sourceStage())) {
            candidateJobId = exc.sourceRefId();
        }
        if (candidateJobId != null && !candidateJobId.isBlank()) {
            Order850Models.Job found = order850Repo.job(candidateJobId.trim());
            if (found != null && Objects.equals(workItem.partnerCode(), found.partnerCode())) {
                return found;
            }
        }
        if (workItem.businessRef() != null
                && !workItem.businessRef().isBlank()
                && "850".equals(workItem.docType())) {
            var exact = order850Repo.exactOrderJobs(
                    workItem.partnerCode(), workItem.businessRef(), Set.of(workItem.partnerCode()));
            if (!exact.isEmpty() && Objects.equals(workItem.partnerCode(), exact.get(0).partnerCode())) {
                return exact.get(0);
            }
        }
        return null;
    }

    private WorkItemResolutionResult handleExistingCommand(CommandRow existing, String requestHash) {
        if (!MessageDigest.isEqual(
                existing.requestHash().getBytes(StandardCharsets.UTF_8),
                requestHash.getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalStateException("幂等键已被不同请求内容使用");
        }
        if (CommandStatus.SUCCEEDED.name().equals(existing.status())) {
            WorkItemResolutionResult stored = decodeResult(existing.resultJson());
            return new WorkItemResolutionResult(
                    stored.commandId(),
                    stored.workItemId(),
                    stored.outcome(),
                    true,
                    stored.previousStatus(),
                    stored.newStatus(),
                    stored.sourceVersion(),
                    stored.externalSend(),
                    stored.message(),
                    stored.executedAt());
        }
        if (CommandStatus.PENDING.name().equals(existing.status())) {
            throw new IllegalStateException("命令正在处理中，请稍后重试");
        }
        throw new IllegalStateException("历史命令执行失败，请刷新待办并使用新幂等键重试");
    }

    private String encodeResult(WorkItemResolutionResult result) {
        try {
            return json.writeValueAsString(result);
        } catch (Exception ex) {
            throw new IllegalStateException("命令结果序列化失败", ex);
        }
    }

    private WorkItemResolutionResult decodeResult(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("历史命令结果缺失，请联系管理员核查");
        }
        try {
            return json.readValue(raw, WorkItemResolutionResult.class);
        } catch (Exception ex) {
            throw new IllegalStateException("历史命令结果损坏，请联系管理员核查", ex);
        }
    }

    public static String parseIdempotencyKey(String header) {
        String clean = safeTrim(header);
        if (clean.isEmpty() || clean.length() > MAX_IDEMPOTENCY_LEN
                || !IDEMPOTENCY_KEY_PATTERN.matcher(clean).matches()) {
            throw new IllegalArgumentException("无效的 Idempotency-Key 请求头（须为 1-128 位字母、数字或 . _ : -）");
        }
        return clean;
    }

    public static long parseIfMatchVersion(String header) {
        String clean = safeTrim(header);
        if (clean.isEmpty()) {
            throw new IllegalArgumentException("缺少必填请求头: If-Match");
        }
        var matcher = IF_MATCH_PATTERN.matcher(clean);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("无效的 If-Match 版本号");
        }
        boolean startsQuote = clean.startsWith("\"") || clean.startsWith("W/\"");
        boolean endsQuote = clean.endsWith("\"");
        if (startsQuote != endsQuote) {
            throw new IllegalArgumentException("无效的 If-Match 版本号");
        }
        try {
            long version = Long.parseLong(matcher.group(1));
            if (version < 0L) {
                throw new IllegalArgumentException("无效的 If-Match 版本号");
            }
            return version;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("无效的 If-Match 版本号", ex);
        }
    }

    private static String parseOutcome(String raw) {
        String clean = safeTrim(raw).toUpperCase(Locale.ROOT);
        if (clean.isEmpty() || !SUPPORTED_OUTCOMES.contains(clean)) {
            throw new IllegalArgumentException("不支持的处置动作: " + (clean.isEmpty() ? "空" : clean));
        }
        return clean;
    }

    private static String parseNote(String raw) {
        String clean = safeTrim(raw);
        if (clean.isEmpty()) {
            throw new IllegalArgumentException("请填写处置说明");
        }
        if (clean.length() > MAX_NOTE_LEN) {
            throw new IllegalArgumentException("处置说明不能超过 500 个字符");
        }
        return clean;
    }

    private static String parseAttemptId(String raw) {
        String clean = safeTrim(raw);
        if (clean.length() > MAX_ATTEMPT_ID_LEN || !ATTEMPT_ID_PATTERN.matcher(clean).matches()) {
            throw new IllegalArgumentException("无效的 attemptId 参数");
        }
        return clean;
    }

    private static boolean isActiveStatus(String status) {
        return WorkItemStatus.OPEN.name().equals(status)
                || WorkItemStatus.IN_PROGRESS.name().equals(status);
    }

    private static boolean isOrderStage(String stage) {
        String s = safeTrim(stage).toUpperCase(Locale.ROOT);
        return "ORDER_850".equals(s) || "850".equals(s) || "OMS".equals(s) || "ORDER850".equals(s);
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String safeTrim(String val) {
        return val == null ? "" : val.trim();
    }

    /** 事务内部用于触发回滚并转入幂等键重读分支的信号异常。 */
    private static final class ConcurrentIdempotencyException extends RuntimeException {}
}
