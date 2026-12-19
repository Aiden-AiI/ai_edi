package com.yt.ai.ops;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.ops.adapter.repository.IExceptionHubRepository;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionCase;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.security.OutboundUrlGuard;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.CommandStatus;
import com.yt.ai.infrastructure.dao.CustomReconcileMapper;
import com.yt.ai.infrastructure.dao.CustomReconcileMapper.AccountBindingRow;
import com.yt.ai.infrastructure.dao.CustomReconcileMapper.CheckpointRow;
import com.yt.ai.infrastructure.dao.CustomReconcileMapper.DiffRow;
import com.yt.ai.infrastructure.dao.CustomReconcileMapper.LocalGapCounts;
import com.yt.ai.infrastructure.dao.CustomReconcileMapper.LocalOrder850Row;
import com.yt.ai.infrastructure.dao.CustomReconcileMapper.RunRow;
import com.yt.ai.infrastructure.dao.CustomReconcileMapper.SchemeRow;
import com.yt.ai.infrastructure.dao.CustomReconcileMapper.SchemeVersionRow;
import com.yt.ai.infrastructure.dao.CustomReconcileMapper.StagedRecordRow;
import com.yt.ai.infrastructure.dao.OpsCommandMapper;
import com.yt.ai.infrastructure.dao.OpsCommandMapper.CommandRow;
import com.yt.ai.types.enums.PermissionCode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
 * M-B4 自定义业务对账服务（纯确定性比对，零 AI 依赖）。
 * 安全与数据不变量：
 * 1) 外部 HTTP 调用严格在 DB 事务外执行，走 OutboundUrlGuard 防 SSRF、Redirect.NEVER、5 MiB 流式上限、10s/30s 超时与 <=3 次重试；
 * 2) 仅使用不可变业务时间列（received_at / business_created_at / oms_created_at），严禁回退 updated_at；
 * 3) 发现跨账号混入数据立即拦截隔离为 UNAUTHORIZED_MIXED_DATA，绝不落库异账号记录；
 * 4) 人工确认/忽略差异仅更新对账结果与可选异常单，externalSend 恒为 false，严禁修改 edi_850_job 交付状态。
 */
@Slf4j
@Service
public class CustomReconcileService {

    public static final String COMMAND_TYPE_RUN = "CUSTOM_RECONCILE_RUN";
    public static final String COMMAND_TYPE_DIFF_RES = "DIFF_RESOLUTION";

    public static final int MAX_PAGES = 500;
    public static final int MAX_BODY_BYTES = 5 * 1024 * 1024;
    public static final int MAX_RETRIES = 3;
    public static final int MAX_SAMPLE_SIZE = 200;
    private static final long STAGE_TTL_MS = 7L * 24 * 3_600_000L;
    private static final int LOCAL_SCAN_CHUNK = 200;
    private static final int DIFF_SCAN_CHUNK = 200;
    private static final int MAX_NOTE_LEN = 500;

    private static final Set<String> ALLOWED_ENVS = Set.of("P", "T");
    private static final Set<String> ALLOWED_TIME_FIELDS =
            Set.of("RECEIVED_AT", "BUSINESS_CREATED_AT", "OMS_CREATED_AT");
    private static final Set<String> ALLOWED_TRUST_TIERS = Set.of(
            "SNAPSHOT_CURSOR", "IMMUTABLE_KEY_CUTOFF", "FROZEN_PAGE_NUM", "MUTABLE_PAGE_NUM");
    private static final Set<String> ALLOWED_DIFF_OUTCOMES = Set.of("CONFIRM_DIFF", "DISMISS_DIFF");
    private static final Pattern SAFE_SECRET_REF = Pattern.compile("^EDI_REC_SECRET_[A-Z0-9_]{1,48}$");
    private static final Pattern SAFE_FIELD_NAME = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{0,47}$");

    private static final TypeReference<List<String>> LIST_STRING_TYPE = new TypeReference<>() {};
    private static final TypeReference<Map<String, String>> MAP_STRING_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<FieldDiff>> LIST_FIELD_DIFF_TYPE = new TypeReference<>() {};

    // ---------- 外部抓取契约（默认走严格 OutboundUrlGuard HttpClient；单测可注入模拟实现） ----------

    public record ExternalFetchRequest(
            String url,
            String secretKeyRef,
            String accountCode,
            String usageIndicator,
            long windowStart,
            long windowEnd,
            String cursor,
            int pageNum,
            String snapshotToken) {}

    public record ExternalRecord(
            String sourceRecordId,
            String accountCode,
            String bizKey,
            Long recordTime,
            Map<String, String> fields) {}

    public record ExternalPageResult(
            List<ExternalRecord> records,
            String nextCursor,
            boolean hasMore,
            String snapshotToken) {}

    public static class NonRetryableFetchException extends RuntimeException {
        public NonRetryableFetchException(String message) {
            super(message);
        }
    }

    @FunctionalInterface
    public interface ExternalPageFetcher {
        ExternalPageResult fetch(ExternalFetchRequest request) throws IOException;
    }

    // ---------- REST 契约记录（camelCase，与 M-B4 前端严格对齐） ----------

    public record CreateSchemeRequest(
            String partnerCode, String environment, String name, String datasetType, Boolean enabled) {}

    public record CreateVersionRequest(
            String timeField,
            Integer overlapMinutes,
            String paginationTrustTier,
            Boolean frozenWindowConfirmed,
            String externalUrl,
            String secretKeyRef,
            String accountCode,
            List<String> accountBindingIds,
            List<String> keyFields,
            List<String> compareFields) {}

    public record TriggerRunRequest(
            String accountCode,
            Long windowStart,
            Long windowEnd,
            Boolean dryRun,
            String resumeRunId,
            List<SampleRecord> sampleLocal,
            List<SampleRecord> sampleExternal) {}

    public record SampleRecord(
            String sourceRecordId,
            String accountCode,
            String bizKey,
            Long recordTime,
            Map<String, String> fields) {}

    public record ResolveDiffRequest(String outcome, String note, Boolean createException) {}

    public record SchemeSummary(
            String id,
            String partnerCode,
            String environment,
            String name,
            String datasetType,
            boolean enabled,
            int activeVersion,
            int latestVersion,
            long updatedAt) {}

    public record SchemeVersion(
            String id,
            String schemeId,
            int version,
            String status,
            String contentHash,
            String timeField,
            int overlapMinutes,
            String paginationTrustTier,
            String externalUrl,
            String accountCode,
            List<String> keyFields,
            List<String> compareFields,
            long createdAt,
            Long publishedAt) {}

    public record SchemeDetail(SchemeSummary scheme, List<SchemeVersion> versions) {}

    public record ReconcileRunSummary(
            String id,
            String schemeId,
            int schemeVersion,
            String partnerCode,
            String environment,
            String accountCode,
            long windowStart,
            long windowEnd,
            String timeField,
            int revision,
            String status,
            String completenessStatus,
            long localCount,
            long externalCount,
            long matchedCount,
            long diffCount,
            long legacyGapCount,
            boolean missingOrderAllowed,
            String errorSummary,
            long startedAt,
            Long finishedAt) {}

    public record FieldDiff(String field, String localValue, String externalValue) {}

    public record ReconcileDiffItem(
            String id,
            String runId,
            String partnerCode,
            String environment,
            String accountCode,
            String bizKey,
            String diffType,
            String severity,
            String status,
            long version,
            String localSnapshot,
            String externalSnapshot,
            List<FieldDiff> fieldDiffs,
            String exceptionCaseId,
            String note,
            String resolvedBy,
            Long resolvedAt,
            long updatedAt) {}

    public record DiffResolutionResult(
            String commandId,
            String diffId,
            String runId,
            String outcome,
            boolean idempotentReplay,
            String newStatus,
            long version,
            boolean externalSend,
            String message,
            long executedAt) {}

    private record ConnectionConfig(
            String externalUrl, String secretKeyRef, String accountCode, boolean frozenWindowConfirmed) {}

    private final CustomReconcileMapper mapper;
    private final OpsCommandMapper commandMapper;
    private final ObjectMapper json;
    private final Clock clock;
    private volatile ExternalPageFetcher pageFetcher;
    private volatile IExceptionHubRepository exceptionRepo;

    @Autowired
    public CustomReconcileService(
            CustomReconcileMapper mapper,
            OpsCommandMapper commandMapper,
            ObjectMapper json) {
        this(mapper, commandMapper, json, Clock.systemUTC());
    }

    public CustomReconcileService(
            CustomReconcileMapper mapper,
            OpsCommandMapper commandMapper,
            ObjectMapper json,
            Clock clock) {
        this.mapper = Objects.requireNonNull(mapper, "mapper must not be null");
        this.commandMapper = Objects.requireNonNull(commandMapper, "commandMapper must not be null");
        this.json = json == null ? new ObjectMapper() : json;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.pageFetcher = new HttpExternalPageFetcher(this.json);
    }

    @Autowired(required = false)
    public void attachExceptionHubRepository(IExceptionHubRepository exceptionRepo) {
        this.exceptionRepo = exceptionRepo;
    }

    public void setExternalPageFetcher(ExternalPageFetcher fetcher) {
        this.pageFetcher = Objects.requireNonNull(fetcher, "fetcher must not be null");
    }

    // ---------- 方案与不可变版本 ----------

    public List<SchemeSummary> listSchemes(AdminPrincipal actor, String partner) {
        requireAuthenticated(actor);
        String cleanPartner = safeTrim(partner);
        if (!cleanPartner.isEmpty() && !ExceptionHubService.canAccessPartner(actor, cleanPartner)) {
            throw new OpsForbiddenException("无权查看交易伙伴 " + cleanPartner + " 的对账方案");
        }
        if (!actor.allPartners() && actor.partnerScopes().isEmpty()) {
            return List.of();
        }
        Set<String> allowed = actor.allPartners() ? null : actor.partnerScopes();
        String orgId = RbacModels.DEFAULT_ORG_ID;
        List<SchemeRow> rows = mapper.listSchemes(orgId, allowed, cleanPartner);
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String, Integer> latestByScheme = mapper.maxVersionsBatch(
                orgId, rows.stream().map(SchemeRow::id).toList());
        List<SchemeSummary> result = new ArrayList<>(rows.size());
        for (SchemeRow row : rows) {
            result.add(toSchemeSummary(row, latestByScheme.getOrDefault(row.id(), 0)));
        }
        return result;
    }

    public SchemeDetail getScheme(AdminPrincipal actor, String schemeId) {
        SchemeRow scheme = requireAccessibleScheme(actor, schemeId);
        List<SchemeVersionRow> versions = mapper.listVersions(scheme.orgId(), scheme.id());
        int latest = versions.isEmpty() ? 0 : versions.get(0).version();
        return new SchemeDetail(
                toSchemeSummary(scheme, latest),
                versions.stream().map(this::toSchemeVersion).toList());
    }

    public SchemeSummary createScheme(AdminPrincipal actor, CreateSchemeRequest req) {
        requirePermission(actor, PermissionCode.PARTNER_CONFIG);
        if (req == null) {
            throw new IllegalArgumentException("请提交对账方案参数");
        }
        String partner = requireNonBlank(req.partnerCode(), "交易伙伴编码", 64);
        if (!ExceptionHubService.canAccessPartner(actor, partner)) {
            throw new OpsForbiddenException("无权配置交易伙伴 " + partner + " 的对账方案");
        }
        String env = normalizeEnv(req.environment());
        String name = requireNonBlank(req.name(), "方案名称", 128);
        String datasetType = safeTrim(req.datasetType()).isEmpty() ? "ORDER_850" : safeTrim(req.datasetType()).toUpperCase(Locale.ROOT);
        if (!Set.of("ORDER_850", "CUSTOM").contains(datasetType)) {
            throw new IllegalArgumentException("不支持的数据集类型: " + datasetType);
        }
        long now = clock.millis();
        String id = "rcs_" + UUID.randomUUID().toString().replace("-", "");
        SchemeRow row = new SchemeRow(
                id,
                RbacModels.DEFAULT_ORG_ID,
                partner,
                env,
                name,
                datasetType,
                req.enabled() == null || req.enabled(),
                0,
                actorAccount(actor),
                now,
                now);
        try {
            mapper.insertScheme(row);
        } catch (DuplicateKeyException dup) {
            throw new IllegalStateException("同名对账方案已存在: " + name);
        }
        return toSchemeSummary(row, 0);
    }

    public SchemeVersion createVersion(AdminPrincipal actor, String schemeId, CreateVersionRequest req) {
        requirePermission(actor, PermissionCode.PARTNER_CONFIG);
        SchemeRow scheme = requireAccessibleScheme(actor, schemeId);
        if (req == null) {
            throw new IllegalArgumentException("请提交方案版本参数");
        }
        String timeField = normalizeAllowlist(req.timeField(), ALLOWED_TIME_FIELDS, "RECEIVED_AT", "时间字段");
        String trustTier = normalizeAllowlist(req.paginationTrustTier(), ALLOWED_TRUST_TIERS, "MUTABLE_PAGE_NUM", "分页信任等级");
        int overlapMinutes = req.overlapMinutes() == null ? 0 : req.overlapMinutes();
        if (overlapMinutes < 0 || overlapMinutes > 1440) {
            throw new IllegalArgumentException("重叠窗口须在 0 至 1440 分钟之间");
        }
        String externalUrl = safeTrim(req.externalUrl());
        if (!externalUrl.isEmpty()) {
            // 保存期严格走 OutboundUrlGuard（强制 HTTPS，拦截内网/回环/云元数据地址）。
            OutboundUrlGuard.validateAtSave(externalUrl, false);
        }
        String secretKeyRef = safeTrim(req.secretKeyRef());
        if (!secretKeyRef.isEmpty() && !SAFE_SECRET_REF.matcher(secretKeyRef).matches()) {
            throw new IllegalArgumentException("secretKeyRef 仅允许引用 EDI_REC_SECRET_ 前缀的环境变量名，严禁存储明文密钥");
        }
        String accountCode = clampOptional(req.accountCode(), 64);
        List<String> keyFields = validateFieldList(req.keyFields(), List.of("order_id"), "主键字段");
        List<String> compareFields = validateFieldList(req.compareFields(), List.of("total_amount", "total_qty"), "比对字段");
        List<String> bindingIds = req.accountBindingIds() == null ? List.of() : req.accountBindingIds().stream()
                .map(CustomReconcileService::safeTrim)
                .filter(s -> !s.isEmpty() && s.length() <= 64)
                .distinct()
                .limit(20)
                .toList();

        ConnectionConfig conn = new ConnectionConfig(
                externalUrl,
                secretKeyRef,
                accountCode,
                Boolean.TRUE.equals(req.frozenWindowConfirmed()));
        String connJson = writeJson(conn);
        String bindingJson = writeJson(bindingIds);
        String keyJson = writeJson(keyFields);
        String fieldJson = writeJson(compareFields);
        String queryJson = writeJson(Map.of("datasetType", scheme.datasetType()));
        String contentHash = sha256Hex(
                timeField + "|" + overlapMinutes + "|" + trustTier + "|" + connJson + "|" + bindingJson + "|" + keyJson + "|" + fieldJson);

        long now = clock.millis();
        SchemeVersionRow created = mapper.inTransaction(() -> {
            int nextVer = mapper.maxVersion(scheme.orgId(), scheme.id()) + 1;
            SchemeVersionRow row = new SchemeVersionRow(
                    "rcv_" + UUID.randomUUID().toString().replace("-", ""),
                    scheme.id(),
                    scheme.orgId(),
                    nextVer,
                    "DRAFT",
                    contentHash,
                    bindingJson,
                    timeField,
                    overlapMinutes,
                    connJson,
                    queryJson,
                    trustTier,
                    keyJson,
                    fieldJson,
                    actorAccount(actor),
                    now,
                    null);
            mapper.insertVersion(row);
            return row;
        });
        return toSchemeVersion(created);
    }

    public SchemeVersion publishVersion(AdminPrincipal actor, String schemeId, int version) {
        requirePermission(actor, PermissionCode.PARTNER_CONFIG);
        SchemeRow scheme = requireAccessibleScheme(actor, schemeId);
        SchemeVersionRow target = mapper.findVersion(scheme.orgId(), scheme.id(), version)
                .orElseThrow(() -> new NoSuchElementException("方案版本不存在"));
        if (!"DRAFT".equals(target.status())) {
            throw new IllegalStateException("仅 DRAFT 版本允许发布，已发布版本不可变");
        }
        ConnectionConfig conn = readConnection(target.connectionRefJson());
        if (!conn.externalUrl().isEmpty()) {
            // 发布前再次校验 SSRF 策略，防止策略收紧后发布危险地址。
            OutboundUrlGuard.validateAtSave(conn.externalUrl(), false);
        }
        long now = clock.millis();
        if (!mapper.publishVersion(scheme.orgId(), scheme.id(), version, now)) {
            throw new IllegalStateException("版本状态已变更，发布失败");
        }
        return toSchemeVersion(mapper.findVersion(scheme.orgId(), scheme.id(), version).orElseThrow());
    }

    // ---------- 对账运行（含离线 dryRun 与断点续跑） ----------

    public ReconcileRunSummary triggerRun(
            AdminPrincipal actor, String schemeId, String idempotencyKeyHeader, TriggerRunRequest req) {
        requirePermission(actor, PermissionCode.EXCEPTION_HANDLE);
        SchemeRow scheme = requireAccessibleScheme(actor, schemeId);
        String idempotencyKey = OpsCommandService.parseIdempotencyKey(idempotencyKeyHeader);
        if (req == null) {
            throw new IllegalArgumentException("请提交对账运行参数");
        }
        String orgId = scheme.orgId();
        boolean dryRun = Boolean.TRUE.equals(req.dryRun());
        boolean resuming = req.resumeRunId() != null && !req.resumeRunId().isBlank();
        long now = clock.millis();

        RunRow prevRun = null;
        SchemeVersionRow ver;
        ConnectionConfig conn;
        long windowStart;
        long windowEnd;
        String accountCode;
        if (resuming) {
            if (dryRun) {
                throw new IllegalArgumentException("dryRun 模式不支持续跑历史对账记录");
            }
            prevRun = mapper.findRun(orgId, req.resumeRunId().trim())
                    .filter(r -> Objects.equals(r.schemeId(), scheme.id())
                            && Objects.equals(r.partnerCode(), scheme.partnerCode()))
                    .orElseThrow(() -> new NoSuchElementException("待续跑对账记录不存在"));
            if ("UNAUTHORIZED_MIXED_DATA".equals(prevRun.completenessStatus())) {
                throw new IllegalStateException("该运行因跨账号混入数据已被隔离，请排查上游接口后重新发起运行");
            }
            if (!Set.of("INCOMPLETE", "PAUSED", "FAILED").contains(prevRun.status())) {
                throw new IllegalStateException("仅 INCOMPLETE / PAUSED / FAILED 运行允许续跑");
            }
            String reqAccount = safeTrim(req.accountCode());
            if (!reqAccount.isEmpty() && !Objects.equals(reqAccount, prevRun.accountCode())) {
                throw new IllegalArgumentException("续跑请求 accountCode 与原运行不一致");
            }
            // CR-MB4-002：续跑必须锁定原运行的版本、账号与时间窗，禁止因方案发布新版本而发生语义漂移。
            ver = mapper.findVersion(orgId, scheme.id(), prevRun.schemeVersion())
                    .orElseThrow(() -> new IllegalStateException("原运行绑定的方案版本缺失"));
            conn = readConnection(ver.connectionRefJson());
            accountCode = prevRun.accountCode();
            windowStart = prevRun.windowStart();
            windowEnd = prevRun.windowEnd();
        } else {
            if (scheme.activeVersion() <= 0) {
                throw new IllegalStateException("方案尚未发布可用版本，请先发布版本");
            }
            ver = mapper.findVersion(orgId, scheme.id(), scheme.activeVersion())
                    .orElseThrow(() -> new IllegalStateException("已发布方案版本缺失"));
            conn = readConnection(ver.connectionRefJson());
            windowStart = req.windowStart() == null ? now - 24L * 3_600_000L : req.windowStart();
            windowEnd = req.windowEnd() == null ? now : req.windowEnd();
            if (windowEnd < windowStart || windowEnd - windowStart > 31L * 24 * 3_600_000L) {
                throw new IllegalArgumentException("对账时间窗须为 31 天以内且结束时间不早于开始时间");
            }
            accountCode = safeTrim(req.accountCode()).isEmpty() ? conn.accountCode() : safeTrim(req.accountCode());
            if (accountCode.length() > 64) {
                throw new IllegalArgumentException("账号编码过长");
            }
        }

        // 幂等校验（先完成伙伴权限校验，防止跨伙伴探测幂等键）。
        String requestHash = sha256Hex(
                orgId + "|" + scheme.id() + "|" + ver.version() + "|" + accountCode + "|" + windowStart + "|"
                        + windowEnd + "|" + dryRun + "|" + safeTrim(req.resumeRunId()));
        Optional<CommandRow> existingCmd = commandMapper.findByIdempotency(orgId, COMMAND_TYPE_RUN, idempotencyKey);
        if (existingCmd.isPresent()) {
            return replayRunCommand(existingCmd.get(), requestHash, orgId);
        }

        // 检查伙伴账号绑定与 PER_ACCOUNT fail-closed 就绪条件。
        List<AccountBindingRow> bindings = mapper.findAccountBindings(orgId, scheme.partnerCode(), scheme.environment());
        boolean requirePerAccount = bindings.stream()
                .anyMatch(b -> "PER_ACCOUNT".equalsIgnoreCase(b.poUniquenessScope()));
        if (requirePerAccount && accountCode.isEmpty()) {
            throw new IllegalArgumentException("当前伙伴为 PER_ACCOUNT 模式，必须显式指定 accountCode");
        }
        String expectedExternalAccount = resolveExpectedExternalAccount(bindings, accountCode);

        String runKey = sha256Hex(
                scheme.id() + "|" + ver.version() + "|" + accountCode + "|" + windowStart + "|" + windowEnd);
        String commandId = "cmd_" + UUID.randomUUID().toString().replace("-", "");
        String targetRunId = resuming ? prevRun.id() : "rcr_" + UUID.randomUUID().toString().replace("-", "");
        final RunRow lockedPrev = prevRun;
        final SchemeVersionRow lockedVer = ver;
        final String lockedAccount = accountCode;
        final long lockedStart = windowStart;
        final long lockedEnd = windowEnd;

        // CR-MB4-001/002：先在同一短事务内原子认领幂等命令，再执行 insertRun 或 CAS 抢占续跑，杜绝孤儿 RUNNING 行。
        RunRow run;
        try {
            run = mapper.inTransaction(() -> {
                if (!commandMapper.insertPending(new CommandRow(
                        commandId, orgId, COMMAND_TYPE_RUN, idempotencyKey, requestHash, targetRunId,
                        actorAccount(actor), CommandStatus.PENDING.name(), null, null, now, null))) {
                    throw new ConcurrentIdempotencyException();
                }
                if (resuming) {
                    if (mapper.casClaimResumeRun(orgId, lockedPrev.id(), now) != 1) {
                        throw new IllegalStateException("该对账运行已被并发续跑或状态已变更");
                    }
                    return mapper.findRun(orgId, lockedPrev.id()).orElseThrow();
                }
                if (!dryRun && mapper.findActiveRunByKey(orgId, runKey).isPresent()) {
                    throw new IllegalStateException("相同方案与时间窗存在进行中的对账运行，请勿重复提交");
                }
                int rev = mapper.maxRevisionByRunKey(orgId, runKey) + 1;
                RunRow created = new RunRow(
                        targetRunId, orgId, scheme.id(), lockedVer.version(), scheme.partnerCode(), scheme.environment(),
                        lockedAccount, lockedStart, lockedEnd, lockedVer.timeField(), runKey, rev,
                        "RUNNING", "COMPLETE", 0L, 0L, 0L, 0L, 0L, false, "",
                        actorAccount(actor), now, null, now);
                mapper.insertRun(created);
                return created;
            });
        } catch (ConcurrentIdempotencyException | DuplicateKeyException race) {
            CommandRow winner = commandMapper.findByIdempotency(orgId, COMMAND_TYPE_RUN, idempotencyKey)
                    .orElseThrow(() -> new IllegalStateException("幂等命令并发冲突"));
            return replayRunCommand(winner, requestHash, orgId);
        }

        List<String> compareFields = readList(ver.fieldRulesJson());
        try {
            RunRow finished;
            if (dryRun) {
                finished = executeDryRun(run, ver, req, expectedExternalAccount, compareFields);
            } else {
                finished = executeLiveRun(
                        run, ver, conn, expectedExternalAccount, requirePerAccount, compareFields, resuming);
            }
            ReconcileRunSummary summary = toRunSummary(finished);
            commandMapper.completeSucceeded(orgId, commandId, "OK", writeJson(summary), clock.millis());
            return summary;
        } catch (RuntimeException ex) {
            long failAt = clock.millis();
            mapper.updateRunProgress(
                    orgId, run.id(), "FAILED", "INCOMPLETE_EXTERNAL",
                    mapper.countStaged(run.id(), "LOCAL"),
                    mapper.countStaged(run.id(), "EXTERNAL"),
                    0L, 0L, run.legacyGapCount(), false,
                    clamp(ex.getMessage(), 512), failAt, failAt);
            commandMapper.completeFailed(orgId, commandId, "FAILED", writeJson(Map.of("error", clamp(ex.getMessage(), 200))), failAt);
            throw ex;
        }
    }

    private RunRow executeDryRun(
            RunRow run,
            SchemeVersionRow ver,
            TriggerRunRequest req,
            String expectedExternalAccount,
            List<String> compareFields) {
        List<SampleRecord> localSamples = req.sampleLocal() == null ? List.of() : req.sampleLocal();
        List<SampleRecord> extSamples = req.sampleExternal() == null ? List.of() : req.sampleExternal();
        if (localSamples.size() > MAX_SAMPLE_SIZE || extSamples.size() > MAX_SAMPLE_SIZE) {
            throw new IllegalArgumentException("dryRun 样本数量单侧不能超过 " + MAX_SAMPLE_SIZE + " 条");
        }
        long now = clock.millis();
        long expiresAt = now + STAGE_TTL_MS;

        // 跨账号混入校验在暂存落库前完成，保证零异账号记录落库。
        if (!expectedExternalAccount.isEmpty()) {
            for (SampleRecord ext : extSamples) {
                String recAcc = safeTrim(ext.accountCode());
                if (recAcc.isEmpty() || !Objects.equals(expectedExternalAccount, recAcc)) {
                    return finalizeMixedData(run, now);
                }
            }
        }

        List<StagedRecordRow> localRows = toSampleStaged(run, "LOCAL", localSamples, expiresAt, now);
        List<StagedRecordRow> extRows = toSampleStaged(run, "EXTERNAL", extSamples, expiresAt, now);
        mapper.saveStagedBatchAndCheckpoint(
                localRows,
                new CheckpointRow("cp_" + run.id() + "_L", run.id(), "LOCAL", null, 1, null, localRows.size(), null, "COMPLETED", now));
        mapper.saveStagedBatchAndCheckpoint(
                extRows,
                new CheckpointRow("cp_" + run.id() + "_E", run.id(), "EXTERNAL", null, 1, null, extRows.size(), null, "COMPLETED", now));

        String trustTier = ver.paginationTrustTier();
        boolean trustOk = "SNAPSHOT_CURSOR".equals(trustTier) || "IMMUTABLE_KEY_CUTOFF".equals(trustTier);
        String completeness = trustOk ? "COMPLETE" : "UNPROVEN_TRUST_TIER";
        boolean missingOrderAllowed = trustOk;
        return computeAndPersistDiffs(run, completeness, 0L, missingOrderAllowed, compareFields, "", "COMPLETED", now);
    }

    private RunRow executeLiveRun(
            RunRow run,
            SchemeVersionRow ver,
            ConnectionConfig conn,
            String expectedExternalAccount,
            boolean requirePerAccount,
            List<String> compareFields,
            boolean resuming) {
        long now = clock.millis();
        long expiresAt = now + STAGE_TTL_MS;
        long overlapMs = Math.max(0, ver.overlapMinutes()) * 60_000L;
        long fetchStart = Math.max(0L, run.windowStart() - overlapMs);
        long fetchEnd = run.windowEnd() + overlapMs;

        // 1) 本地 850 分块读取（续跑时若 LOCAL 已 COMPLETED 则跳过）。
        LocalGapCounts gaps = mapper.countLocal850Gaps(run.partnerCode(), run.environment(), run.timeField());
        long legacyGapCount = gaps.nullTimeCount() + (requirePerAccount ? gaps.blankAccountCount() : 0L);

        Optional<CheckpointRow> localCpOpt = mapper.findCheckpoint(run.id(), "LOCAL");
        if (!resuming || localCpOpt.isEmpty() || !"COMPLETED".equals(localCpOpt.get().status())) {
            stageLocalOrders(run, requirePerAccount, fetchStart, fetchEnd, expiresAt);
        }

        // 2) 外部接口分页抓取（严格在 DB 事务外执行；每页经跨账号校验后与检查点同事务提交）。
        if (conn.externalUrl().isEmpty()) {
            long end = clock.millis();
            mapper.updateRunProgress(
                    run.orgId(), run.id(), "INCOMPLETE", "INCOMPLETE_EXTERNAL",
                    mapper.countStaged(run.id(), "LOCAL"), 0L, 0L, 0L, legacyGapCount,
                    false, "方案未配置外部对账地址，已暂停", end, end);
            return mapper.findRun(run.orgId(), run.id()).orElseThrow();
        }

        ExternalStageOutcome extOutcome = stageExternalPages(run, ver, conn, expectedExternalAccount, fetchStart, fetchEnd, expiresAt);
        if (extOutcome.mixedData()) {
            return finalizeMixedData(run, clock.millis());
        }

        if (!extOutcome.completed()) {
            long end = clock.millis();
            long localCnt = mapper.countStaged(run.id(), "LOCAL");
            long extCnt = mapper.countStaged(run.id(), "EXTERNAL");
            mapper.updateRunProgress(
                    run.orgId(), run.id(), "INCOMPLETE", "INCOMPLETE_EXTERNAL",
                    localCnt, extCnt, 0L, 0L, legacyGapCount,
                    false, extOutcome.errorSummary(), end, end);
            return mapper.findRun(run.orgId(), run.id()).orElseThrow();
        }

        // 3) 判定完整性等级与 missingOrderAllowed（fail-closed：仅在信任等级与完整度均达标时允许缺失单告警）。
        String completeness = "COMPLETE";
        String trustTier = ver.paginationTrustTier();
        if (gaps.nullTimeCount() > 0) {
            completeness = "INCOMPLETE_LEGACY_TIME_GAP";
        } else if (requirePerAccount && gaps.blankAccountCount() > 0) {
            completeness = "INCOMPLETE_ACCOUNT_GAP";
        } else if ("MUTABLE_PAGE_NUM".equals(trustTier)) {
            completeness = "UNPROVEN_TRUST_TIER";
        } else if ("FROZEN_PAGE_NUM".equals(trustTier)
                && (!conn.frozenWindowConfirmed() || !extOutcome.frozenRereadMatched())) {
            completeness = "UNPROVEN_TRUST_TIER";
        }
        boolean missingOrderAllowed = "COMPLETE".equals(completeness);
        return computeAndPersistDiffs(
                run, completeness, legacyGapCount, missingOrderAllowed, compareFields, extOutcome.errorSummary(), "COMPLETED", clock.millis());
    }

    private void stageLocalOrders(
            RunRow run, boolean requirePerAccount, long fetchStart, long fetchEnd, long expiresAt) {
        Long afterTime = null;
        String afterId = null;
        int pageNum = 0;
        long fetched = 0L;
        while (true) {
            List<LocalOrder850Row> chunk = mapper.scanLocal850Chunk(
                    run.partnerCode(),
                    run.environment(),
                    requirePerAccount ? run.accountCode() : null,
                    run.timeField(),
                    fetchStart,
                    fetchEnd,
                    afterTime,
                    afterId,
                    LOCAL_SCAN_CHUNK);
            if (chunk.isEmpty()) {
                break;
            }
            pageNum++;
            long now = clock.millis();
            List<StagedRecordRow> staged = new ArrayList<>(chunk.size());
            for (LocalOrder850Row row : chunk) {
                afterTime = row.recordTime();
                afterId = row.id();
                // 重叠窗抓取后按规范 UTC 窗口归属，避免边界订单被重复计入相邻窗口。
                if (row.recordTime() < run.windowStart() || row.recordTime() > run.windowEnd()) {
                    continue;
                }
                Map<String, String> fields = extractLocalOrderFields(row);
                String normJson = writeJson(fields);
                staged.add(new StagedRecordRow(
                        "rcs_" + UUID.randomUUID().toString().replace("-", ""),
                        run.id(),
                        run.orgId(),
                        "LOCAL",
                        safeTrim(row.accountCode()),
                        row.id(),
                        row.orderId(),
                        row.recordTime(),
                        sha256Hex(normJson),
                        normJson,
                        writeJson(Map.of("status", row.status(), "orderId", row.orderId())),
                        expiresAt,
                        now));
                fetched++;
            }
            boolean done = chunk.size() < LOCAL_SCAN_CHUNK;
            mapper.saveStagedBatchAndCheckpoint(
                    staged,
                    new CheckpointRow(
                            "cp_" + run.id() + "_L",
                            run.id(),
                            "LOCAL",
                            afterTime + "|" + afterId,
                            pageNum,
                            null,
                            fetched,
                            afterId,
                            done ? "COMPLETED" : "ACTIVE",
                            now));
            if (done) {
                break;
            }
        }
        if (pageNum == 0) {
            long now = clock.millis();
            mapper.upsertCheckpoint(new CheckpointRow(
                    "cp_" + run.id() + "_L", run.id(), "LOCAL", null, 0, null, 0L, null, "COMPLETED", now));
        }
    }

    private ExternalStageOutcome stageExternalPages(
            RunRow run,
            SchemeVersionRow ver,
            ConnectionConfig conn,
            String expectedExternalAccount,
            long fetchStart,
            long fetchEnd,
            long expiresAt) {
        Optional<CheckpointRow> cpOpt = mapper.findCheckpoint(run.id(), "EXTERNAL");
        String cursor = cpOpt.map(CheckpointRow::cursorToken).orElse(null);
        int pageNum = cpOpt.map(CheckpointRow::pageNum).orElse(0);
        String storedSnapshot = cpOpt.map(CheckpointRow::snapshotToken).orElse(null);
        long fetched = cpOpt.map(CheckpointRow::fetchedCount).orElse(0L);
        boolean isFrozen = "FROZEN_PAGE_NUM".equals(ver.paginationTrustTier());
        // CR-MB4-002：在 checkpoint.snapshot_token 中持久化首页摘要（零 DDL 变更），续跑时恢复并在缺失时 fail-closed。
        String firstPageDigest = isFrozen ? extractFrozenDigest(storedSnapshot) : null;
        String snapshotToken = isFrozen ? extractUpstreamSnapshot(storedSnapshot) : storedSnapshot;

        while (pageNum < MAX_PAGES) {
            int nextPageNum = pageNum + 1;
            ExternalPageResult page;
            try {
                page = fetchWithRetry(new ExternalFetchRequest(
                        conn.externalUrl(),
                        conn.secretKeyRef(),
                        expectedExternalAccount.isEmpty() ? run.accountCode() : expectedExternalAccount,
                        run.environment(),
                        fetchStart,
                        fetchEnd,
                        cursor,
                        nextPageNum,
                        snapshotToken));
            } catch (Exception ex) {
                String msg = clamp("外部抓取在第 " + nextPageNum + " 页失败：" + ex.getMessage(), 512);
                log.warn("自定义对账外部抓取失败 runId={} page={}: {}", run.id(), nextPageNum, ex.getMessage());
                String failSnap = isFrozen ? encodeFrozenSnapshot(firstPageDigest, snapshotToken) : snapshotToken;
                mapper.upsertCheckpoint(new CheckpointRow(
                        "cp_" + run.id() + "_E",
                        run.id(),
                        "EXTERNAL",
                        cursor,
                        pageNum,
                        failSnap,
                        fetched,
                        null,
                        "FAILED",
                        clock.millis()));
                return new ExternalStageOutcome(false, false, false, msg);
            }

            List<ExternalRecord> recs = page.records() == null ? List.of() : page.records();
            // 跨账号混入硬隔离：整页预检，一旦发现任何异账号或缺失账号编码的记录立即中止，零数据落库。
            if (!expectedExternalAccount.isEmpty()) {
                for (ExternalRecord r : recs) {
                    String recAcc = safeTrim(r.accountCode());
                    if (recAcc.isEmpty() || !Objects.equals(expectedExternalAccount, recAcc)) {
                        return new ExternalStageOutcome(false, true, false, "检测到跨账号混入数据，已隔离并中止发布");
                    }
                }
            }

            if (nextPageNum == 1 && isFrozen) {
                firstPageDigest = digestPageIds(recs);
            }

            long now = clock.millis();
            List<StagedRecordRow> staged = new ArrayList<>(recs.size());
            String lastKey = null;
            for (ExternalRecord r : recs) {
                if (r.recordTime() != null && (r.recordTime() < run.windowStart() || r.recordTime() > run.windowEnd())) {
                    continue;
                }
                Map<String, String> cleanFields = r.fields() == null ? Map.of() : r.fields();
                String normJson = writeJson(cleanFields);
                String srcId = requireNonBlank(r.sourceRecordId(), "外部记录 sourceRecordId", 128);
                String bizKey = requireNonBlank(r.bizKey(), "外部记录 bizKey", 256);
                lastKey = bizKey;
                staged.add(new StagedRecordRow(
                        "rcs_" + UUID.randomUUID().toString().replace("-", ""),
                        run.id(),
                        run.orgId(),
                        "EXTERNAL",
                        safeTrim(r.accountCode()),
                        srcId,
                        bizKey,
                        r.recordTime(),
                        sha256Hex(normJson),
                        normJson,
                        writeJson(Map.of("sourceRecordId", srcId, "bizKey", bizKey)),
                        expiresAt,
                        now));
                fetched++;
            }

            cursor = page.nextCursor();
            snapshotToken = page.snapshotToken() != null ? page.snapshotToken() : snapshotToken;
            String persistedSnap = isFrozen ? encodeFrozenSnapshot(firstPageDigest, snapshotToken) : snapshotToken;
            pageNum = nextPageNum;
            boolean done = !page.hasMore();
            mapper.saveStagedBatchAndCheckpoint(
                    staged,
                    new CheckpointRow(
                            "cp_" + run.id() + "_E",
                            run.id(),
                            "EXTERNAL",
                            cursor,
                            pageNum,
                            persistedSnap,
                            fetched,
                            lastKey,
                            done ? "COMPLETED" : "ACTIVE",
                            now));
            if (done) {
                boolean frozenMatched = true;
                if (isFrozen) {
                    if (!conn.frozenWindowConfirmed() || firstPageDigest == null) {
                        // CR-MB4-002：缺少首页冻结摘要或未声明冻结假设一律 fail-closed，禁止误判 COMPLETE。
                        frozenMatched = false;
                    } else if (pageNum > 1) {
                        try {
                            ExternalPageResult reread = fetchWithRetry(new ExternalFetchRequest(
                                    conn.externalUrl(),
                                    conn.secretKeyRef(),
                                    expectedExternalAccount.isEmpty() ? run.accountCode() : expectedExternalAccount,
                                    run.environment(),
                                    fetchStart,
                                    fetchEnd,
                                    null,
                                    1,
                                    snapshotToken));
                            frozenMatched = Objects.equals(firstPageDigest, digestPageIds(reread.records()));
                        } catch (Exception ex) {
                            frozenMatched = false;
                        }
                    }
                }
                return new ExternalStageOutcome(true, false, frozenMatched, "");
            }
        }
        return new ExternalStageOutcome(false, false, false, "外部抓取超过最大页数上限 (" + MAX_PAGES + ")");
    }

    private ExternalPageResult fetchWithRetry(ExternalFetchRequest request) throws IOException {
        IOException lastIo = null;
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            try {
                return pageFetcher.fetch(request);
            } catch (NonRetryableFetchException ex) {
                throw ex;
            } catch (IOException ex) {
                lastIo = ex;
                if (attempt < MAX_RETRIES) {
                    try {
                        Thread.sleep(50L * attempt);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw ex;
                    }
                }
            }
        }
        throw lastIo == null ? new IOException("外部抓取失败") : lastIo;
    }

    private RunRow finalizeMixedData(RunRow run, long now) {
        String msg = "检测到跨账号混入数据，已隔离并中止发布（零异账号记录落库）";
        mapper.updateRunProgress(
                run.orgId(), run.id(), "FAILED", "UNAUTHORIZED_MIXED_DATA",
                mapper.countStaged(run.id(), "LOCAL"),
                mapper.countStaged(run.id(), "EXTERNAL"),
                0L, 0L, run.legacyGapCount(), false, msg, now, now);
        return mapper.findRun(run.orgId(), run.id()).orElseThrow();
    }

    /** 按 biz_key 有界分块流式归并比对（仅在内存中保留当前单个 biz_key 候选集合）。 */
    private RunRow computeAndPersistDiffs(
            RunRow run,
            String completeness,
            long legacyGapCount,
            boolean missingOrderAllowed,
            List<String> compareFields,
            String errorSummary,
            String finalStatus,
            long now) {
        mapper.deleteOpenDiffsForRun(run.orgId(), run.id());

        String afterKey = null;
        String afterSide = null;
        String afterSrcId = null;
        String currentKey = null;
        List<StagedRecordRow> localGroup = new ArrayList<>();
        List<StagedRecordRow> externalGroup = new ArrayList<>();
        List<DiffRow> diffBuffer = new ArrayList<>(DIFF_SCAN_CHUNK);
        long matchedCount = 0L;
        long diffCount = 0L;

        while (true) {
            List<StagedRecordRow> chunk =
                    mapper.readStagedChunkByKey(run.id(), afterKey, afterSide, afterSrcId, DIFF_SCAN_CHUNK);
            if (chunk.isEmpty()) {
                break;
            }
            for (StagedRecordRow row : chunk) {
                afterKey = row.bizKey();
                afterSide = row.side();
                afterSrcId = row.sourceRecordId();
                if (currentKey != null && !currentKey.equals(row.bizKey())) {
                    DiffRow d = evaluateKeyGroup(
                            run, currentKey, localGroup, externalGroup, missingOrderAllowed, compareFields, now);
                    if (d == null) {
                        matchedCount++;
                    } else {
                        diffCount++;
                        diffBuffer.add(d);
                        if (diffBuffer.size() >= DIFF_SCAN_CHUNK) {
                            mapper.insertDiffsBatch(diffBuffer);
                            diffBuffer.clear();
                        }
                    }
                    localGroup.clear();
                    externalGroup.clear();
                }
                currentKey = row.bizKey();
                if ("LOCAL".equals(row.side())) {
                    localGroup.add(row);
                } else {
                    externalGroup.add(row);
                }
            }
            if (chunk.size() < DIFF_SCAN_CHUNK) {
                break;
            }
        }
        if (currentKey != null) {
            DiffRow d = evaluateKeyGroup(
                    run, currentKey, localGroup, externalGroup, missingOrderAllowed, compareFields, now);
            if (d == null) {
                matchedCount++;
            } else {
                diffCount++;
                diffBuffer.add(d);
            }
        }
        if (!diffBuffer.isEmpty()) {
            mapper.insertDiffsBatch(diffBuffer);
        }

        long localCount = mapper.countStaged(run.id(), "LOCAL");
        long externalCount = mapper.countStaged(run.id(), "EXTERNAL");
        mapper.updateRunProgress(
                run.orgId(), run.id(), finalStatus, completeness,
                localCount, externalCount, matchedCount, diffCount, legacyGapCount,
                missingOrderAllowed, errorSummary, now, now);
        return mapper.findRun(run.orgId(), run.id()).orElseThrow();
    }

    private DiffRow evaluateKeyGroup(
            RunRow run,
            String bizKey,
            List<StagedRecordRow> localGroup,
            List<StagedRecordRow> externalGroup,
            boolean missingOrderAllowed,
            List<String> compareFields,
            long now) {
        String localSnap = localGroup.isEmpty() ? null : (localGroup.size() == 1
                ? localGroup.get(0).normalizedJson()
                : writeJson(localGroup.stream().map(StagedRecordRow::normalizedJson).toList()));
        String extSnap = externalGroup.isEmpty() ? null : (externalGroup.size() == 1
                ? externalGroup.get(0).normalizedJson()
                : writeJson(externalGroup.stream().map(StagedRecordRow::normalizedJson).toList()));

        if (localGroup.size() > 1 || externalGroup.size() > 1) {
            List<FieldDiff> detail = List.of(new FieldDiff(
                    "candidate_count", String.valueOf(localGroup.size()), String.valueOf(externalGroup.size())));
            return newDiff(run, bizKey, "MULTI_CANDIDATE", "WARN", localSnap, extSnap, detail, now);
        }
        if (localGroup.size() == 1 && externalGroup.isEmpty()) {
            String type = missingOrderAllowed ? "MISSING_EXTERNAL" : "PRELIMINARY_MISSING";
            String sev = missingOrderAllowed ? "ERROR" : "WARN";
            return newDiff(run, bizKey, type, sev, localSnap, null, List.of(), now);
        }
        if (localGroup.isEmpty() && externalGroup.size() == 1) {
            String type = missingOrderAllowed ? "MISSING_LOCAL" : "PRELIMINARY_MISSING";
            String sev = missingOrderAllowed ? "ERROR" : "WARN";
            return newDiff(run, bizKey, type, sev, null, extSnap, List.of(), now);
        }
        if (localGroup.isEmpty()) {
            return null;
        }
        Map<String, String> localFields = readMap(localGroup.get(0).normalizedJson());
        Map<String, String> extFields = readMap(externalGroup.get(0).normalizedJson());
        List<FieldDiff> diffs = new ArrayList<>();
        for (String field : compareFields) {
            String lv = localFields.getOrDefault(field, "");
            String ev = extFields.getOrDefault(field, "");
            if (!valuesEqual(lv, ev)) {
                diffs.add(new FieldDiff(field, lv, ev));
            }
        }
        if (diffs.isEmpty()) {
            return null;
        }
        return newDiff(run, bizKey, "FIELD_MISMATCH", "ERROR", localSnap, extSnap, diffs, now);
    }

    private DiffRow newDiff(
            RunRow run,
            String bizKey,
            String diffType,
            String severity,
            String localSnap,
            String extSnap,
            List<FieldDiff> fieldDiffs,
            long now) {
        return new DiffRow(
                "rcd_" + UUID.randomUUID().toString().replace("-", ""),
                run.id(),
                run.orgId(),
                run.partnerCode(),
                run.environment(),
                run.accountCode(),
                bizKey,
                diffType,
                severity,
                "OPEN",
                1L,
                localSnap,
                extSnap,
                writeJson(fieldDiffs),
                null,
                null,
                null,
                null,
                now,
                now);
    }

    // ---------- 查询与差异人工处置（externalSend 恒为 false） ----------

    public List<ReconcileRunSummary> listRuns(AdminPrincipal actor, String schemeId, String partner) {
        requireAuthenticated(actor);
        String cleanPartner = safeTrim(partner);
        if (!cleanPartner.isEmpty() && !ExceptionHubService.canAccessPartner(actor, cleanPartner)) {
            throw new OpsForbiddenException("无权查看交易伙伴 " + cleanPartner + " 的对账运行记录");
        }
        if (!actor.allPartners() && actor.partnerScopes().isEmpty()) {
            return List.of();
        }
        Set<String> allowed = actor.allPartners() ? null : actor.partnerScopes();
        return mapper.listRuns(RbacModels.DEFAULT_ORG_ID, allowed, schemeId, cleanPartner, 100)
                .stream()
                .map(this::toRunSummary)
                .toList();
    }

    public ReconcileRunSummary getRun(AdminPrincipal actor, String runId) {
        return toRunSummary(requireAccessibleRun(actor, runId));
    }

    public List<ReconcileDiffItem> listDiffs(AdminPrincipal actor, String runId, String status, String diffType) {
        RunRow run = requireAccessibleRun(actor, runId);
        Set<String> allowed = actor.allPartners() ? null : actor.partnerScopes();
        return mapper.listDiffs(run.orgId(), allowed, run.id(), status, diffType, 500)
                .stream()
                .map(this::toDiffItem)
                .toList();
    }

    /** 差异确认/忽略命令：幂等键 + If-Match 乐观锁，仅更新对账结果与可选异常单，绝不修改 edi_850_job 状态。 */
    public DiffResolutionResult resolveDiff(
            AdminPrincipal actor,
            String runId,
            String diffId,
            String idempotencyKeyHeader,
            String ifMatchHeader,
            ResolveDiffRequest req) {
        requirePermission(actor, PermissionCode.EXCEPTION_HANDLE);
        String idempotencyKey = OpsCommandService.parseIdempotencyKey(idempotencyKeyHeader);
        long expectedVersion = OpsCommandService.parseIfMatchVersion(ifMatchHeader);
        if (req == null) {
            throw new IllegalArgumentException("请提交差异处置参数");
        }
        String outcome = normalizeAllowlist(req.outcome(), ALLOWED_DIFF_OUTCOMES, "", "差异处置动作");
        String note = requireNonBlank(req.note(), "处置说明", MAX_NOTE_LEN);
        boolean createException = Boolean.TRUE.equals(req.createException());

        // 严格先校验 run 与 diff 伙伴归属（不存在/跨伙伴统一 404，防止探测幂等键）。
        RunRow run = requireAccessibleRun(actor, runId);
        DiffRow diff = mapper.findDiff(run.orgId(), run.id(), safeTrim(diffId))
                .filter(d -> ExceptionHubService.canAccessPartner(actor, d.partnerCode()))
                .orElseThrow(() -> new NoSuchElementException("对账差异不存在"));

        String requestHash = sha256Hex(
                run.orgId() + "|" + run.id() + "|" + diff.id() + "|" + outcome + "|" + note + "|" + createException);
        Optional<CommandRow> existing = commandMapper.findByIdempotency(run.orgId(), COMMAND_TYPE_DIFF_RES, idempotencyKey);
        if (existing.isPresent()) {
            return replayDiffCommand(existing.get(), requestHash);
        }
        if (diff.version() != expectedVersion) {
            throw new OpsCommandService.PreconditionFailedException(
                    "差异记录已被更新（当前版本=" + diff.version() + "），请刷新后重试");
        }
        if (!"OPEN".equals(diff.status())) {
            throw new IllegalStateException("该差异记录已关闭，无法重复处置");
        }

        String commandId = "cmd_" + UUID.randomUUID().toString().replace("-", "");
        long now = clock.millis();
        String actorName = actorAccount(actor);
        String nextStatus = "CONFIRM_DIFF".equals(outcome) ? "CONFIRMED" : "DISMISSED";

        try {
            return commandMapper.inTransaction(() -> {
                if (!commandMapper.insertPending(new CommandRow(
                        commandId, run.orgId(), COMMAND_TYPE_DIFF_RES, idempotencyKey, requestHash,
                        diff.id(), actorName, CommandStatus.PENDING.name(), null, null, now, null))) {
                    throw new ConcurrentIdempotencyException();
                }

                String exceptionCaseId = null;
                if ("CONFIRM_DIFF".equals(outcome) && createException && exceptionRepo != null) {
                    var upserted = exceptionRepo.upsertOpen(new ExceptionCase(
                            "exc_" + UUID.randomUUID().toString().replace("-", ""),
                            run.orgId(),
                            diff.partnerCode(),
                            "850",
                            "RECONCILE_CUSTOM",
                            diff.id(),
                            diff.bizKey(),
                            "REC_CUSTOM_" + diff.diffType(),
                            diff.severity(),
                            clamp("自定义对账差异确认：" + diff.diffType() + " · " + note, 512),
                            ExceptionStatus.OPEN,
                            "",
                            "",
                            now,
                            now));
                    exceptionCaseId = upserted.item().id();
                }

                if (mapper.casResolveDiff(
                        run.orgId(), run.id(), diff.id(), expectedVersion, nextStatus,
                        exceptionCaseId, note, actorName, now) != 1) {
                    throw new OpsCommandService.PreconditionFailedException("差异记录已被他人更新，请刷新后重试");
                }

                DiffResolutionResult res = new DiffResolutionResult(
                        commandId,
                        diff.id(),
                        run.id(),
                        outcome,
                        false,
                        nextStatus,
                        expectedVersion + 1L,
                        false,
                        "CONFIRM_DIFF".equals(outcome)
                                ? "已确认对账差异（未修改订单交付状态，未触发外发）"
                                : "已忽略对账差异（未修改订单交付状态，未触发外发）",
                        now);
                commandMapper.completeSucceeded(run.orgId(), commandId, "OK", writeJson(res), now);
                return res;
            });
        } catch (ConcurrentIdempotencyException | DuplicateKeyException race) {
            CommandRow winner = commandMapper.findByIdempotency(run.orgId(), COMMAND_TYPE_DIFF_RES, idempotencyKey)
                    .orElseThrow(() -> new IllegalStateException("幂等命令并发冲突"));
            return replayDiffCommand(winner, requestHash);
        }
    }

    // ---------- 严格 HttpClient 外部抓取实现（默认生产实现） ----------

    static final class HttpExternalPageFetcher implements ExternalPageFetcher {
        private final ObjectMapper json;
        private final HttpClient client;

        HttpExternalPageFetcher(ObjectMapper json) {
            this.json = json;
            // 严禁自动跟随重定向，防止通过 302 跳转绕过 OutboundUrlGuard。
            this.client = HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .connectTimeout(Duration.ofSeconds(10))
                    .build();
        }

        @Override
        public ExternalPageResult fetch(ExternalFetchRequest req) throws IOException {
            StringBuilder url = new StringBuilder(req.url());
            url.append(req.url().contains("?") ? "&" : "?");
            url.append("windowStart=").append(req.windowStart());
            url.append("&windowEnd=").append(req.windowEnd());
            url.append("&page=").append(req.pageNum());
            url.append("&env=").append(enc(req.usageIndicator()));
            if (req.accountCode() != null && !req.accountCode().isBlank()) {
                url.append("&accountCode=").append(enc(req.accountCode()));
            }
            if (req.cursor() != null && !req.cursor().isBlank()) {
                url.append("&cursor=").append(enc(req.cursor()));
            }
            if (req.snapshotToken() != null && !req.snapshotToken().isBlank()) {
                url.append("&snapshotToken=").append(enc(req.snapshotToken()));
            }
            URI uri = OutboundUrlGuard.validateBeforeConnect(URI.create(url.toString()), false);
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                    .GET()
                    .timeout(Duration.ofSeconds(30))
                    .header("Accept", "application/json");
            if (req.secretKeyRef() != null && !req.secretKeyRef().isBlank()
                    && SAFE_SECRET_REF.matcher(req.secretKeyRef()).matches()) {
                String token = System.getenv(req.secretKeyRef());
                if (token != null && !token.isBlank()) {
                    builder.header("Authorization", "Bearer " + token);
                }
            }
            try {
                HttpResponse<InputStream> response =
                        client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
                int status = response.statusCode();
                byte[] body;
                try (InputStream in = response.body()) {
                    body = readWithLimit(in, MAX_BODY_BYTES);
                }
                if (status >= 400 && status < 500) {
                    throw new NonRetryableFetchException("外部对账接口拒绝请求 HTTP " + status);
                }
                if (status >= 300 && status < 400) {
                    throw new NonRetryableFetchException("外部对账接口禁止重定向 HTTP " + status);
                }
                if (status < 200 || status >= 300) {
                    throw new IOException("外部对账接口异常 HTTP " + status);
                }
                JsonNode root = json.readTree(body);
                List<ExternalRecord> recs = new ArrayList<>();
                for (JsonNode n : root.path("records")) {
                    Map<String, String> fields = new LinkedHashMap<>();
                    if (n.has("fields") && n.get("fields").isObject()) {
                        n.get("fields").fields().forEachRemaining(e ->
                                fields.put(e.getKey(), e.getValue().isNull() ? "" : e.getValue().asText("")));
                    }
                    Long rt = n.hasNonNull("recordTime") ? n.get("recordTime").asLong() : null;
                    recs.add(new ExternalRecord(
                            n.path("sourceRecordId").asText(""),
                            n.path("accountCode").asText(""),
                            n.path("bizKey").asText(""),
                            rt,
                            fields));
                }
                String nextCursor = root.hasNonNull("nextCursor") ? root.get("nextCursor").asText(null) : null;
                boolean hasMore = root.path("hasMore").asBoolean(false);
                String snap = root.hasNonNull("snapshotToken") ? root.get("snapshotToken").asText(null) : null;
                return new ExternalPageResult(recs, nextCursor, hasMore, snap);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("外部对账请求被中断", ex);
            }
        }

        private static byte[] readWithLimit(InputStream in, int maxBytes) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int read;
            while ((read = in.read(buf)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new NonRetryableFetchException("外部对账响应超过 5 MiB 上限");
                }
                out.write(buf, 0, read);
            }
            return out.toByteArray();
        }

        private static String enc(String v) {
            return URLEncoder.encode(Objects.toString(v, ""), StandardCharsets.UTF_8);
        }
    }

    // ---------- 辅助方法 ----------

    private ReconcileRunSummary replayRunCommand(CommandRow existing, String requestHash, String orgId) {
        assertDigestMatch(existing, requestHash);
        if (CommandStatus.SUCCEEDED.name().equals(existing.status())) {
            try {
                return json.readValue(existing.resultJson(), ReconcileRunSummary.class);
            } catch (Exception ex) {
                return toRunSummary(mapper.findRun(orgId, existing.workItemId())
                        .orElseThrow(() -> new IllegalStateException("历史对账运行结果损坏")));
            }
        }
        if (CommandStatus.PENDING.name().equals(existing.status())) {
            throw new IllegalStateException("对账运行请求正在处理中，请稍后重试");
        }
        throw new IllegalStateException("历史对账运行失败，请使用新幂等键重试");
    }

    private DiffResolutionResult replayDiffCommand(CommandRow existing, String requestHash) {
        assertDigestMatch(existing, requestHash);
        if (CommandStatus.SUCCEEDED.name().equals(existing.status())) {
            try {
                DiffResolutionResult stored = json.readValue(existing.resultJson(), DiffResolutionResult.class);
                return new DiffResolutionResult(
                        stored.commandId(), stored.diffId(), stored.runId(), stored.outcome(),
                        true, stored.newStatus(), stored.version(), stored.externalSend(),
                        stored.message(), stored.executedAt());
            } catch (Exception ex) {
                throw new IllegalStateException("历史差异处置结果损坏");
            }
        }
        if (CommandStatus.PENDING.name().equals(existing.status())) {
            throw new IllegalStateException("差异处置命令正在处理中，请稍后重试");
        }
        throw new IllegalStateException("历史差异处置命令失败，请使用新幂等键重试");
    }

    private static void assertDigestMatch(CommandRow existing, String requestHash) {
        if (!MessageDigest.isEqual(
                existing.requestHash().getBytes(StandardCharsets.UTF_8),
                requestHash.getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalStateException("幂等键已被不同请求内容使用");
        }
    }

    private SchemeRow requireAccessibleScheme(AdminPrincipal actor, String schemeId) {
        requireAuthenticated(actor);
        if (!actor.allPartners() && actor.partnerScopes().isEmpty()) {
            throw new NoSuchElementException("对账方案不存在");
        }
        return mapper.findScheme(RbacModels.DEFAULT_ORG_ID, safeTrim(schemeId))
                .filter(s -> ExceptionHubService.canAccessPartner(actor, s.partnerCode()))
                .orElseThrow(() -> new NoSuchElementException("对账方案不存在"));
    }

    private RunRow requireAccessibleRun(AdminPrincipal actor, String runId) {
        requireAuthenticated(actor);
        if (!actor.allPartners() && actor.partnerScopes().isEmpty()) {
            throw new NoSuchElementException("对账运行记录不存在");
        }
        return mapper.findRun(RbacModels.DEFAULT_ORG_ID, safeTrim(runId))
                .filter(r -> ExceptionHubService.canAccessPartner(actor, r.partnerCode()))
                .orElseThrow(() -> new NoSuchElementException("对账运行记录不存在"));
    }

    private static void requireAuthenticated(AdminPrincipal actor) {
        if (actor == null) {
            throw new OpsForbiddenException("未认证主体无权访问自定义对账");
        }
    }

    private static void requirePermission(AdminPrincipal actor, PermissionCode perm) {
        requireAuthenticated(actor);
        if (!PermissionCode.permissionsOf(actor.role()).contains(perm)) {
            throw new OpsForbiddenException("无权执行此操作");
        }
    }

    private static String resolveExpectedExternalAccount(List<AccountBindingRow> bindings, String accountCode) {
        if (bindings == null || bindings.isEmpty()) {
            return safeTrim(accountCode);
        }
        if (!accountCode.isEmpty()) {
            return bindings.stream()
                    .filter(b -> Objects.equals(accountCode, b.localAccountCode())
                            || Objects.equals(accountCode, b.externalAccountCode()))
                    .map(AccountBindingRow::externalAccountCode)
                    .findFirst()
                    .orElse(accountCode);
        }
        return bindings.size() == 1 ? safeTrim(bindings.get(0).externalAccountCode()) : "";
    }

    private Map<String, String> extractLocalOrderFields(LocalOrder850Row row) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("order_id", row.orderId());
        fields.put("status", row.status());
        fields.put("account_code", safeTrim(row.accountCode()));
        if (row.bodyJson() != null && !row.bodyJson().isBlank()) {
            try {
                JsonNode root = json.readTree(row.bodyJson());
                copyText(root, fields, "total_amount");
                copyText(root, fields, "total_qty");
                copyText(root, fields, "currency");
                if (root.has("yt_order") && root.get("yt_order").isObject()) {
                    JsonNode yo = root.get("yt_order");
                    copyText(yo, fields, "total_amount");
                    copyText(yo, fields, "total_qty");
                    copyText(yo, fields, "currency");
                }
            } catch (Exception ignored) {
                // 非法 JSON 不阻断基础订单号/状态比对。
            }
        }
        return fields;
    }

    private static void copyText(JsonNode node, Map<String, String> target, String field) {
        if (node.hasNonNull(field)) {
            target.put(field, node.get(field).asText(""));
        }
    }

    private List<StagedRecordRow> toSampleStaged(
            RunRow run, String side, List<SampleRecord> samples, long expiresAt, long now) {
        List<StagedRecordRow> out = new ArrayList<>(samples.size());
        for (int i = 0; i < samples.size(); i++) {
            SampleRecord s = samples.get(i);
            String srcId = safeTrim(s.sourceRecordId()).isEmpty() ? side.toLowerCase(Locale.ROOT) + "-" + i : safeTrim(s.sourceRecordId());
            String bizKey = requireNonBlank(s.bizKey(), "样本 bizKey", 256);
            Map<String, String> fields = s.fields() == null ? Map.of() : s.fields();
            String normJson = writeJson(fields);
            out.add(new StagedRecordRow(
                    "rcs_" + UUID.randomUUID().toString().replace("-", ""),
                    run.id(),
                    run.orgId(),
                    side,
                    safeTrim(s.accountCode()),
                    srcId,
                    bizKey,
                    s.recordTime(),
                    sha256Hex(normJson),
                    normJson,
                    writeJson(Map.of("sourceRecordId", srcId, "bizKey", bizKey)),
                    expiresAt,
                    now));
        }
        return out;
    }

    private static boolean valuesEqual(String a, String b) {
        String sa = safeTrim(a);
        String sb = safeTrim(b);
        if (sa.equals(sb)) {
            return true;
        }
        if (sa.isEmpty() || sb.isEmpty()) {
            return false;
        }
        try {
            return new BigDecimal(sa).compareTo(new BigDecimal(sb)) == 0;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static String encodeFrozenSnapshot(String firstPageDigest, String upstreamToken) {
        String upstream = safeTrim(upstreamToken);
        if (firstPageDigest == null || firstPageDigest.isBlank()) {
            return upstream.isEmpty() ? null : upstream;
        }
        String packed = upstream.isEmpty()
                ? "fp1:" + firstPageDigest
                : "fp1:" + firstPageDigest + "|" + upstream;
        return packed.length() <= 256 ? packed : "fp1:" + firstPageDigest;
    }

    private static String extractFrozenDigest(String stored) {
        if (stored == null || !stored.startsWith("fp1:")) {
            return null;
        }
        String rest = stored.substring(4);
        int sep = rest.indexOf('|');
        String digest = sep >= 0 ? rest.substring(0, sep) : rest;
        return digest.length() == 64 ? digest : null;
    }

    private static String extractUpstreamSnapshot(String stored) {
        if (stored == null || stored.isBlank()) {
            return null;
        }
        if (!stored.startsWith("fp1:")) {
            return stored;
        }
        int sep = stored.indexOf('|');
        return sep >= 0 && sep + 1 < stored.length() ? stored.substring(sep + 1) : null;
    }

    private static String digestPageIds(List<ExternalRecord> recs) {
        if (recs == null || recs.isEmpty()) {
            return sha256Hex("");
        }
        StringBuilder sb = new StringBuilder();
        for (ExternalRecord r : recs) {
            sb.append(safeTrim(r.sourceRecordId())).append('|').append(safeTrim(r.bizKey())).append('\n');
        }
        return sha256Hex(sb.toString());
    }

    private SchemeSummary toSchemeSummary(SchemeRow row, int latestVersion) {
        return new SchemeSummary(
                row.id(), row.partnerCode(), row.environment(), row.name(),
                row.datasetType(), row.enabled(), row.activeVersion(), latestVersion, row.updatedAt());
    }

    private SchemeVersion toSchemeVersion(SchemeVersionRow row) {
        ConnectionConfig conn = readConnection(row.connectionRefJson());
        // 绝不向前端回传任何密钥引用之外的敏感值。
        return new SchemeVersion(
                row.id(), row.schemeId(), row.version(), row.status(), row.contentHash(),
                row.timeField(), row.overlapMinutes(), row.paginationTrustTier(),
                conn.externalUrl(), conn.accountCode(),
                readList(row.keyRulesJson()), readList(row.fieldRulesJson()),
                row.createdAt(), row.publishedAt());
    }

    private ReconcileRunSummary toRunSummary(RunRow r) {
        return new ReconcileRunSummary(
                r.id(), r.schemeId(), r.schemeVersion(), r.partnerCode(), r.environment(), r.accountCode(),
                r.windowStart(), r.windowEnd(), r.timeField(), r.revision(), r.status(), r.completenessStatus(),
                r.localCount(), r.externalCount(), r.matchedCount(), r.diffCount(), r.legacyGapCount(),
                r.missingOrderAllowed(), r.errorSummary(), r.startedAt(), r.finishedAt());
    }

    private ReconcileDiffItem toDiffItem(DiffRow d) {
        return new ReconcileDiffItem(
                d.id(), d.runId(), d.partnerCode(), d.environment(), d.accountCode(), d.bizKey(),
                d.diffType(), d.severity(), d.status(), d.version(), d.localSnapshotJson(),
                d.externalSnapshotJson(), readFieldDiffs(d.fieldDiffsJson()),
                d.exceptionCaseId(), d.note(), d.resolvedBy(), d.resolvedAt(), d.updatedAt());
    }

    private ConnectionConfig readConnection(String raw) {
        try {
            return json.readValue(raw, ConnectionConfig.class);
        } catch (Exception ex) {
            return new ConnectionConfig("", "", "", false);
        }
    }

    private List<String> readList(String raw) {
        try {
            return json.readValue(raw, LIST_STRING_TYPE);
        } catch (Exception ex) {
            return List.of();
        }
    }

    private Map<String, String> readMap(String raw) {
        try {
            return json.readValue(raw, MAP_STRING_TYPE);
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private List<FieldDiff> readFieldDiffs(String raw) {
        try {
            return json.readValue(raw, LIST_FIELD_DIFF_TYPE);
        } catch (Exception ex) {
            return List.of();
        }
    }

    private String writeJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("JSON 序列化失败", ex);
        }
    }

    private static List<String> validateFieldList(List<String> input, List<String> fallback, String label) {
        List<String> src = (input == null || input.isEmpty()) ? fallback : input;
        List<String> out = new ArrayList<>();
        for (String f : src) {
            String clean = safeTrim(f);
            if (!SAFE_FIELD_NAME.matcher(clean).matches()) {
                throw new IllegalArgumentException(label + "包含非法字段名: " + clean);
            }
            if (!out.contains(clean)) {
                out.add(clean);
            }
        }
        if (out.size() > 20) {
            throw new IllegalArgumentException(label + "最多配置 20 个字段");
        }
        return out;
    }

    private static String normalizeEnv(String env) {
        String clean = safeTrim(env).isEmpty() ? "P" : safeTrim(env).toUpperCase(Locale.ROOT);
        if (!ALLOWED_ENVS.contains(clean)) {
            throw new IllegalArgumentException("环境标识仅支持 P 或 T");
        }
        return clean;
    }

    private static String normalizeAllowlist(String raw, Set<String> allowed, String fallback, String label) {
        String clean = safeTrim(raw).isEmpty() ? fallback : safeTrim(raw).toUpperCase(Locale.ROOT);
        if (!allowed.contains(clean)) {
            throw new IllegalArgumentException("不支持的" + label + ": " + (clean.isEmpty() ? "空" : clean));
        }
        return clean;
    }

    private static String requireNonBlank(String raw, String label, int maxLen) {
        String clean = safeTrim(raw);
        if (clean.isEmpty()) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        if (clean.length() > maxLen) {
            throw new IllegalArgumentException(label + "长度不能超过 " + maxLen);
        }
        return clean;
    }

    private static String clampOptional(String raw, int maxLen) {
        String clean = safeTrim(raw);
        if (clean.length() > maxLen) {
            throw new IllegalArgumentException("字段长度不能超过 " + maxLen);
        }
        return clean;
    }

    private static String actorAccount(AdminPrincipal actor) {
        String acc = safeTrim(actor.account());
        return acc.isEmpty() ? "unknown" : acc;
    }

    private static String clamp(String raw, int maxLen) {
        if (raw == null) return "";
        return raw.length() <= maxLen ? raw : raw.substring(0, maxLen);
    }

    private static String safeTrim(String val) {
        return val == null ? "" : val.trim();
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private record ExternalStageOutcome(
            boolean completed, boolean mixedData, boolean frozenRereadMatched, String errorSummary) {}

    private static final class ConcurrentIdempotencyException extends RuntimeException {}
}
