package com.yt.ai.ops;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.as2.adapter.repository.IAs2AsyncMdnRepository;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.AsyncMdnStatus;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.PendingAsyncMdn;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846GateRepository;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateRecord;
import com.yt.ai.domain.ops.adapter.repository.IExceptionHubRepository;
import com.yt.ai.domain.ops.adapter.repository.IP2AiRepository;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionCase;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionPage;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionQuery;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.ops.model.P2AiModels.RiskGateRecord;
import com.yt.ai.domain.ops.model.P2AiModels.RiskStatus;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository.Attempt;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.reconcile.adapter.repository.IDocumentReconcileRepository;
import com.yt.ai.domain.reconcile.adapter.repository.IDocumentReconcileRepository.PartnerOrderKey;
import com.yt.ai.domain.reconcile.model.ReconcileModels.IssueStatus;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssue;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssuePage;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssueQuery;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.SourceType;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.WorkItemStatus;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository.Expected;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository.Receipt;
import com.yt.ai.infrastructure.dao.OpsWorkItemMapper;
import com.yt.ai.infrastructure.dao.OpsWorkItemMapper.Cursor;
import com.yt.ai.infrastructure.dao.OpsWorkItemMapper.WorkItemCountsRow;
import com.yt.ai.infrastructure.dao.OpsWorkItemMapper.WorkItemRow;
import com.yt.ai.types.enums.PermissionCode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * M-B1 统一待办投影服务：游标队列查询、7 层独立事实核对详情、异常投影同步与全量幂等重建。
 * 核心不变量：MDN、997、OMS HTTP 投递回执与 OMS 落单确认四层相互独立，绝不互相冒充 VERIFIED。
 */
@Slf4j
@Service
public class OpsWorkItemService {

    public static final String LAYER_AS2_TRANSPORT = "AS2_TRANSPORT";
    public static final String LAYER_MDN = "MDN";
    public static final String LAYER_X12_PARSE = "X12_PARSE";
    public static final String LAYER_ACK_997 = "ACK_997";
    public static final String LAYER_OMS_DELIVERY = "OMS_DELIVERY";
    public static final String LAYER_OMS_PERSISTENCE = "OMS_PERSISTENCE";
    public static final String LAYER_RECONCILIATION = "RECONCILIATION";

    public static final List<String> EVIDENCE_LAYER_ORDER = List.of(
            LAYER_AS2_TRANSPORT,
            LAYER_MDN,
            LAYER_X12_PARSE,
            LAYER_ACK_997,
            LAYER_OMS_DELIVERY,
            LAYER_OMS_PERSISTENCE,
            LAYER_RECONCILIATION);

    private static final long HOUR_MS = 3_600_000L;
    private static final long EXPIRING_WINDOW_MS = 24L * HOUR_MS;
    private static final int REBUILD_PAGE_SIZE = 100;
    private static final int MAX_REBUILD_PAGES = 100;
    private static final int MAX_CURSOR_LEN = 512;
    private static final int MAX_FILTER_LEN = 64;
    private static final int MAX_ATTEMPT_ID_LEN = 128;
    private static final Pattern SAFE_WORK_ITEM_ID = Pattern.compile("[A-Za-z0-9_:-]{1,64}");
    private static final Pattern HEX64 = Pattern.compile("[a-f0-9]{64}");
    private static final List<String> ACTIVE_STATUSES =
            List.of(WorkItemStatus.OPEN.name(), WorkItemStatus.IN_PROGRESS.name());
    private static final List<String> ALL_STATUSES = List.of(
            WorkItemStatus.OPEN.name(),
            WorkItemStatus.IN_PROGRESS.name(),
            WorkItemStatus.RESOLVED.name(),
            WorkItemStatus.IGNORED.name());
    private static final Set<String> ALLOWED_VIEWS = Set.of("all", "mine", "unclaimed", "expiring");

    public enum EvidenceLayerState {
        VERIFIED,
        PENDING,
        REJECTED,
        MISSING,
        UNAVAILABLE,
        NOT_APPLICABLE
    }

    public record WorkItemSummary(
            String workItemId,
            String orgId,
            String partnerCode,
            String environment,
            String sourceType,
            String sourceId,
            String businessRef,
            String docType,
            int riskRank,
            String status,
            String assignee,
            Long dueAt,
            long firstSeenAt,
            Long lastEvidenceAt,
            long sourceVersion,
            String summary,
            long updatedAt) {}

    public record WorkItemCounts(long open, long inProgress, long mine, long unclaimed, long expiring) {
        public static final WorkItemCounts ZERO = new WorkItemCounts(0L, 0L, 0L, 0L, 0L);
    }

    public record WorkItemPage(
            List<WorkItemSummary> items, String nextCursor, boolean hasMore, long asOfMs, WorkItemCounts counts) {
        public WorkItemPage {
            items = items == null ? List.of() : List.copyOf(items);
            counts = counts == null ? WorkItemCounts.ZERO : counts;
        }
    }

    public record EvidenceLayer(
            String layer,
            String label,
            EvidenceLayerState state,
            String headline,
            String detail,
            Long observedAt,
            String sourceRef) {}

    public record AttemptSummary(
            String attemptId, String status, Long startedAt, Long finishedAt, String detail) {}

    public record AllowedAction(
            String action, String label, String href, boolean enabled, String disabledReason) {}

    public record AllowedCommand(
            String outcome,
            String label,
            boolean danger,
            boolean requiresNote,
            boolean externalSend,
            boolean enabled,
            String disabledReason) {}

    public record WorkItemDetail(
            WorkItemSummary item,
            String attemptId,
            long asOfMs,
            String blockingLayer,
            String businessImpact,
            String recommendedNextStep,
            List<EvidenceLayer> evidenceLayers,
            List<String> missingSources,
            List<AttemptSummary> attempts,
            List<AllowedAction> allowedActions,
            List<AllowedCommand> allowedCommands) {
        public WorkItemDetail(
                WorkItemSummary item,
                String attemptId,
                long asOfMs,
                String blockingLayer,
                String businessImpact,
                String recommendedNextStep,
                List<EvidenceLayer> evidenceLayers,
                List<String> missingSources,
                List<AttemptSummary> attempts,
                List<AllowedAction> allowedActions) {
            this(
                    item,
                    attemptId,
                    asOfMs,
                    blockingLayer,
                    businessImpact,
                    recommendedNextStep,
                    evidenceLayers,
                    missingSources,
                    attempts,
                    allowedActions,
                    List.of());
        }

        public WorkItemDetail {
            evidenceLayers = evidenceLayers == null ? List.of() : List.copyOf(evidenceLayers);
            missingSources = missingSources == null ? List.of() : List.copyOf(missingSources);
            attempts = attempts == null ? List.of() : List.copyOf(attempts);
            allowedActions = allowedActions == null ? List.of() : List.copyOf(allowedActions);
            allowedCommands = allowedCommands == null ? List.of() : List.copyOf(allowedCommands);
        }
    }

    public record RebuildResult(
            int scanned, int upserted, long durationMs, List<String> sources, List<String> warnings) {}

    private final OpsWorkItemMapper mapper;
    private final Clock clock;
    private volatile IExceptionHubRepository exceptionRepo;
    private volatile IOrder850Repository order850Repo;
    private volatile IEventIndexRepository eventIndexRepo;
    private volatile IAs2AsyncMdnRepository asyncMdnRepo;
    private volatile IX12ProtocolRepository x12Repo;
    private volatile IDocumentReconcileRepository reconcileRepo;
    private volatile IP2AiRepository p2AiRepo;
    private volatile IInventory846GateRepository gate846Repo;
    private volatile ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    public OpsWorkItemService(OpsWorkItemMapper mapper) {
        this(mapper, Clock.systemUTC());
    }

    public OpsWorkItemService(OpsWorkItemMapper mapper, Clock clock) {
        this.mapper = Objects.requireNonNull(mapper, "mapper must not be null");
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

    @Autowired(required = false)
    public void attachEventIndexRepository(IEventIndexRepository eventIndexRepo) {
        this.eventIndexRepo = eventIndexRepo;
    }

    @Autowired(required = false)
    public void attachAs2AsyncMdnRepository(IAs2AsyncMdnRepository asyncMdnRepo) {
        this.asyncMdnRepo = asyncMdnRepo;
    }

    @Autowired(required = false)
    public void attachX12ProtocolRepository(IX12ProtocolRepository x12Repo) {
        this.x12Repo = x12Repo;
    }

    @Autowired(required = false)
    public void attachDocumentReconcileRepository(IDocumentReconcileRepository reconcileRepo) {
        this.reconcileRepo = reconcileRepo;
    }

    @Autowired(required = false)
    public void attachP2AiRepository(IP2AiRepository p2AiRepo) {
        this.p2AiRepo = p2AiRepo;
    }

    @Autowired(required = false)
    public void attachInventory846GateRepository(IInventory846GateRepository gate846Repo) {
        this.gate846Repo = gate846Repo;
    }

    @Autowired(required = false)
    public void attachObjectMapper(ObjectMapper objectMapper) {
        if (objectMapper != null) {
            this.objectMapper = objectMapper;
        }
    }

    /** 只读游标队列查询：严格执行伙伴隔离、参数白名单与作用域绑定游标校验。 */
    public WorkItemPage list(
            AdminPrincipal actor,
            String view,
            String partner,
            String sourceType,
            String status,
            String cursorToken,
            int limit) {
        if (actor == null) {
            throw new OpsForbiddenException("未认证主体无权查看待办队列");
        }
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("分页大小须在 1 至 100 之间");
        }
        String normalizedView = validateView(view);
        String cleanPartner = validatePartnerFilter(partner);
        String cleanSourceType = validateSourceType(sourceType);
        List<String> statuses = validateStatuses(status);

        if (!cleanPartner.isEmpty() && !ExceptionHubService.canAccessPartner(actor, cleanPartner)) {
            throw new OpsForbiddenException("无权查看交易伙伴 " + cleanPartner + " 的待办");
        }

        long now = clock.millis();
        long expiringBeforeMs = now + EXPIRING_WINDOW_MS;
        String orgId = RbacModels.DEFAULT_ORG_ID;
        String assignee = actor.account() == null ? "" : actor.account().trim();

        // Fail-closed：非全伙伴主体且伙伴范围为空时直接返回空页，不触发任何数据库扫描。
        if (!actor.allPartners() && actor.partnerScopes().isEmpty()) {
            return new WorkItemPage(List.of(), null, false, now, WorkItemCounts.ZERO);
        }

        Set<String> allowedPartners = actor.allPartners() ? null : actor.partnerScopes();
        String scopeHash = computeScopeHash(
                orgId, actor, cleanPartner, cleanSourceType, statuses, normalizedView, assignee);
        Cursor cursor = decodeCursor(cursorToken, scopeHash);

        List<WorkItemRow> fetched = mapper.list(
                orgId,
                allowedPartners,
                cleanPartner,
                cleanSourceType,
                statuses,
                normalizedView,
                assignee,
                expiringBeforeMs,
                cursor,
                limit + 1);
        boolean hasMore = fetched.size() > limit;
        List<WorkItemRow> pageRows = hasMore ? fetched.subList(0, limit) : fetched;
        String nextCursor = null;
        if (hasMore && !pageRows.isEmpty()) {
            WorkItemRow last = pageRows.get(pageRows.size() - 1);
            nextCursor = encodeCursor(last, scopeHash);
        }
        WorkItemCountsRow cnt = mapper.counts(orgId, allowedPartners, cleanPartner, assignee, expiringBeforeMs);
        return new WorkItemPage(
                pageRows.stream().map(OpsWorkItemService::toSummary).toList(),
                nextCursor,
                hasMore,
                now,
                new WorkItemCounts(cnt.open(), cnt.inProgress(), cnt.mine(), cnt.unclaimed(), cnt.expiring()));
    }

    /** 7 层独立事实核对详情：不存在与跨伙伴访问统一返回 404，防止跨伙伴枚举存在性。 */
    public WorkItemDetail detail(AdminPrincipal actor, String workItemId, String attemptId) {
        if (actor == null) {
            throw new OpsForbiddenException("未认证主体无权查看待办详情");
        }
        if (!actor.allPartners() && actor.partnerScopes().isEmpty()) {
            throw new NoSuchElementException("待办不存在");
        }
        String cleanId = safeTrim(workItemId);
        if (cleanId.isEmpty() || cleanId.length() > 64) {
            throw new NoSuchElementException("待办不存在");
        }
        String cleanAttemptId = sanitizeAttemptId(attemptId);
        String orgId = RbacModels.DEFAULT_ORG_ID;

        WorkItemRow row = mapper.findById(orgId, cleanId)
                .filter(item -> ExceptionHubService.canAccessPartner(actor, item.partnerCode()))
                .orElseThrow(() -> new NoSuchElementException("待办不存在"));

        long asOfMs = clock.millis();
        Set<String> missingSources = new LinkedHashSet<>();
        Map<String, EvidenceLayer> layers = initDefaultLayers();
        List<AttemptSummary> attempts = new ArrayList<>();

        ExceptionCase exc = loadExceptionCase(orgId, row, missingSources);
        GateRecord gate846 = loadGate846(orgId, row, missingSources);
        RiskGateRecord risk850 = loadRisk850(orgId, row, missingSources);

        boolean is846Only = SourceType.GATE_846.name().equals(row.sourceType())
                || "846".equals(row.docType())
                || (exc != null && "846".equals(exc.docType()));

        OrderEvidence orderEvidence = is846Only
                ? OrderEvidence.empty()
                : loadOrder850Evidence(row, exc, cleanAttemptId, attempts, layers, missingSources);

        String eventId = resolveEventId(row, exc, orderEvidence.source());
        String messageId = orderEvidence.source() == null ? null : orderEvidence.source().messageId();

        loadAs2AndMdnEvidence(row, eventId, messageId, layers, missingSources);
        load997Evidence(row, eventId, orderEvidence.source(), layers, missingSources);
        loadReconcileEvidence(orgId, row, exc, layers, missingSources);

        if (is846Only) {
            layers.put(
                    LAYER_OMS_DELIVERY,
                    new EvidenceLayer(
                            LAYER_OMS_DELIVERY,
                            "OMS 投递",
                            EvidenceLayerState.NOT_APPLICABLE,
                            "不适用（846 出站库存）",
                            "846 库存通知为出站报文，不涉及 OMS 入单投递。",
                            null,
                            null));
            layers.put(
                    LAYER_OMS_PERSISTENCE,
                    new EvidenceLayer(
                            LAYER_OMS_PERSISTENCE,
                            "OMS 落单确认",
                            EvidenceLayerState.NOT_APPLICABLE,
                            "不适用（846 出站库存）",
                            "846 库存通知不适用 OMS 落单确认。",
                            null,
                            null));
            if (gate846 != null) {
                layers.put(
                        LAYER_RECONCILIATION,
                        mapGate846Layer(gate846));
            }
        }

        // 若专用事实表暂无记录但异常单明确记录了某层错误，则仅在该层仍为 MISSING 时补充异常事实，绝不覆盖已核实的独立事实。
        applyExceptionFallbackIfMissing(exc, risk850, layers);

        List<EvidenceLayer> orderedLayers = EVIDENCE_LAYER_ORDER.stream()
                .map(layers::get)
                .toList();

        String blockingLayer = deriveBlockingLayer(orderedLayers);
        String businessImpact = deriveBusinessImpact(row, exc, gate846, risk850, blockingLayer, orderedLayers);
        String recommendedNextStep = deriveRecommendedNextStep(row, blockingLayer, layers.get(blockingLayer));
        List<AllowedAction> actions = buildAllowedActions(row, exc, orderEvidence.job(), is846Only);
        List<AllowedCommand> commands = buildAllowedCommands(actor, row, exc, orderEvidence.job());

        return new WorkItemDetail(
                toSummary(row),
                cleanAttemptId.isEmpty() ? null : cleanAttemptId,
                asOfMs,
                blockingLayer,
                businessImpact,
                recommendedNextStep,
                orderedLayers,
                List.copyOf(missingSources),
                List.copyOf(attempts),
                actions,
                commands);
    }

    /** 将异常单幂等投影到 edi_ops_work_item（供 ExceptionHubService 增量同步调用）。 */
    public WorkItemRow projectException(ExceptionCase item) {
        if (item == null) {
            return null;
        }
        return mapper.upsert(toRow(item));
    }

    /** 仅 SYSTEM_ADMIN 可触发的分批全量幂等重建（有界分页，避免内存峰值）。 */
    public RebuildResult rebuildFromSources(AdminPrincipal actor) {
        if (actor == null
                || !actor.allPartners()
                || !PermissionCode.permissionsOf(actor.role()).contains(PermissionCode.SYSTEM_ADMIN)) {
            throw new OpsForbiddenException("仅系统管理员可执行待办投影重建");
        }
        long start = clock.millis();
        int scanned = 0;
        int upserted = 0;
        List<String> sources = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        String orgId = RbacModels.DEFAULT_ORG_ID;

        if (exceptionRepo != null) {
            sources.add("edi_exception_case");
            try {
                for (int page = 1; page <= MAX_REBUILD_PAGES; page++) {
                    ExceptionPage res = exceptionRepo.page(new ExceptionQuery(
                            orgId, "", "", null, "", List.of("*"), page, REBUILD_PAGE_SIZE));
                    List<ExceptionCase> items = res.items();
                    if (items.isEmpty()) {
                        break;
                    }
                    scanned += items.size();
                    List<WorkItemRow> rows = items.stream().map(OpsWorkItemService::toRow).toList();
                    upserted += mapper.upsertBatch(rows);
                    if (page * (long) REBUILD_PAGE_SIZE >= res.total()) {
                        break;
                    }
                }
            } catch (Exception ex) {
                log.warn("重建异常单待办投影失败: {}", ex.getMessage());
                warnings.add("edi_exception_case 读取失败");
            }
        } else {
            warnings.add("edi_exception_case 未装配");
        }

        if (p2AiRepo != null) {
            sources.add("edi_order850_risk_gate");
            try {
                List<RiskGateRecord> gates = p2AiRepo.listRiskGates(orgId, null, null, Set.of("*"), 500);
                List<WorkItemRow> rows = new ArrayList<>();
                for (RiskGateRecord gate : gates) {
                    if (gate.status() == RiskStatus.PASSED) {
                        continue;
                    }
                    scanned++;
                    rows.add(toRow(gate));
                }
                if (!rows.isEmpty()) {
                    upserted += mapper.upsertBatch(rows);
                }
            } catch (Exception ex) {
                log.warn("重建850风控闸门待办投影失败: {}", ex.getMessage());
                warnings.add("edi_order850_risk_gate 读取失败");
            }
        }

        if (reconcileRepo != null) {
            sources.add("edi_doc_reconcile_issue");
            try {
                for (int page = 1; page <= MAX_REBUILD_PAGES; page++) {
                    ReconcileIssuePage res = reconcileRepo.pageIssues(new ReconcileIssueQuery(
                            orgId, null, null, null, null, List.of("*"), page, REBUILD_PAGE_SIZE));
                    List<ReconcileIssue> items = res.items();
                    if (items.isEmpty()) {
                        break;
                    }
                    scanned += items.size();
                    List<WorkItemRow> rows = items.stream().map(OpsWorkItemService::toRow).toList();
                    upserted += mapper.upsertBatch(rows);
                    if (page * (long) REBUILD_PAGE_SIZE >= res.total()) {
                        break;
                    }
                }
            } catch (Exception ex) {
                log.warn("重建对账差异待办投影失败: {}", ex.getMessage());
                warnings.add("edi_doc_reconcile_issue 读取失败");
            }
        }

        long durationMs = Math.max(0L, clock.millis() - start);
        return new RebuildResult(scanned, upserted, durationMs, List.copyOf(sources), List.copyOf(warnings));
    }

    public static String workItemIdFor(String orgId, SourceType sourceType, String sourceId) {
        String cleanOrg = orgId == null || orgId.isBlank() ? RbacModels.DEFAULT_ORG_ID : orgId.trim();
        return "wi_" + sha256Hex(cleanOrg + ":" + sourceType.name() + ":" + sourceId.trim()).substring(0, 32);
    }

    static WorkItemRow toRow(ExceptionCase item) {
        String orgId = item.orgId() == null || item.orgId().isBlank() ? RbacModels.DEFAULT_ORG_ID : item.orgId();
        WorkItemStatus status = mapExceptionStatus(item.status());
        int riskRank = computeExceptionRiskRank(item, status);
        Long dueAt = isActive(status) ? item.createdAt() + slaWindowMs(riskRank) : null;
        String summary = safeTrim(item.summary());
        if (summary.isEmpty()) {
            summary = safeTrim(item.errorCode()).isEmpty() ? "运维异常待办" : item.errorCode();
        }
        return new WorkItemRow(
                workItemIdFor(orgId, SourceType.EXCEPTION, item.id()),
                orgId,
                safeTrim(item.partnerCode()).isEmpty() ? "UNKNOWN" : item.partnerCode().trim(),
                "P",
                SourceType.EXCEPTION.name(),
                item.id(),
                blankToNull(item.orderNumber()),
                blankToNull(item.docType()),
                riskRank,
                status.name(),
                blankToNull(item.assignee()),
                dueAt,
                item.createdAt(),
                item.updatedAt(),
                Math.max(0L, item.updatedAt()),
                summary,
                item.updatedAt());
    }

    static WorkItemRow toRow(RiskGateRecord gate) {
        String orgId = gate.orgId() == null || gate.orgId().isBlank() ? RbacModels.DEFAULT_ORG_ID : gate.orgId();
        WorkItemStatus status = (gate.status() == RiskStatus.BLOCKED || gate.status() == RiskStatus.WARNED)
                ? WorkItemStatus.OPEN
                : WorkItemStatus.RESOLVED;
        int riskRank = gate.status() == RiskStatus.BLOCKED ? 0 : (gate.status() == RiskStatus.WARNED ? 1 : 3);
        long updatedAt = gate.decidedAt() != null && gate.decidedAt() > 0 ? gate.decidedAt() : gate.createdAt();
        Long dueAt = isActive(status) ? gate.createdAt() + slaWindowMs(riskRank) : null;
        String summary = gate.violations().isEmpty()
                ? "850 风控闸门状态：" + gate.status().name()
                : "850 风控拦截：" + gate.violations().get(0).message();
        return new WorkItemRow(
                workItemIdFor(orgId, SourceType.RISK_850, gate.jobId()),
                orgId,
                gate.partnerCode(),
                "P",
                SourceType.RISK_850.name(),
                gate.jobId(),
                blankToNull(gate.orderId()),
                "850",
                riskRank,
                status.name(),
                blankToNull(gate.decidedBy()),
                dueAt,
                gate.createdAt(),
                updatedAt,
                Math.max(0L, updatedAt),
                summary,
                updatedAt);
    }

    static WorkItemRow toRow(ReconcileIssue issue) {
        String orgId = issue.orgId() == null || issue.orgId().isBlank() ? RbacModels.DEFAULT_ORG_ID : issue.orgId();
        WorkItemStatus status = issue.status() == IssueStatus.OPEN ? WorkItemStatus.OPEN : WorkItemStatus.RESOLVED;
        int riskRank = issue.status() != IssueStatus.OPEN
                ? 3
                : ("CRITICAL".equalsIgnoreCase(issue.severity()) ? 0 : 1);
        Long dueAt = isActive(status) ? issue.detectedAt() + slaWindowMs(riskRank) : null;
        String summary = safeTrim(issue.actualSummary()).isEmpty()
                ? "业务对账差异：" + issue.ruleCode().name()
                : issue.ruleCode().name() + " · " + issue.actualSummary();
        String env = "T".equalsIgnoreCase(issue.environment()) ? "T" : "P";
        return new WorkItemRow(
                workItemIdFor(orgId, SourceType.RECONCILE_DIFF, issue.id()),
                orgId,
                issue.partnerCode(),
                env,
                SourceType.RECONCILE_DIFF.name(),
                issue.id(),
                blankToNull(issue.poNumber()),
                blankToNull(issue.sourceDocType()),
                riskRank,
                status.name(),
                null,
                dueAt,
                issue.detectedAt(),
                issue.updatedAt(),
                Math.max(0L, issue.updatedAt()),
                summary,
                issue.updatedAt());
    }

    private ExceptionCase loadExceptionCase(String orgId, WorkItemRow row, Set<String> missingSources) {
        if (!SourceType.EXCEPTION.name().equals(row.sourceType())) {
            return null;
        }
        IExceptionHubRepository repo = this.exceptionRepo;
        if (repo == null) {
            missingSources.add("exception_hub");
            return null;
        }
        try {
            return repo.find(orgId, row.sourceId())
                    .filter(item -> Objects.equals(row.partnerCode(), item.partnerCode()))
                    .orElse(null);
        } catch (Exception ex) {
            log.warn("读取异常单源事实失败 workItemId={} error={}", row.workItemId(), ex.getMessage());
            missingSources.add("exception_hub");
            return null;
        }
    }

    private GateRecord loadGate846(String orgId, WorkItemRow row, Set<String> missingSources) {
        if (!SourceType.GATE_846.name().equals(row.sourceType())) {
            return null;
        }
        IInventory846GateRepository repo = this.gate846Repo;
        if (repo == null) {
            missingSources.add("gate_846");
            return null;
        }
        try {
            return repo.findByBatchId(orgId, row.sourceId())
                    .filter(item -> Objects.equals(row.partnerCode(), item.partnerCode()))
                    .orElse(null);
        } catch (Exception ex) {
            log.warn("读取846质量闸门事实失败 workItemId={} error={}", row.workItemId(), ex.getMessage());
            missingSources.add("gate_846");
            return null;
        }
    }

    private RiskGateRecord loadRisk850(String orgId, WorkItemRow row, Set<String> missingSources) {
        if (!SourceType.RISK_850.name().equals(row.sourceType())) {
            return null;
        }
        IP2AiRepository repo = this.p2AiRepo;
        if (repo == null) {
            missingSources.add("risk_850");
            return null;
        }
        try {
            return repo.findRiskGateByJob(orgId, row.sourceId())
                    .filter(item -> Objects.equals(row.partnerCode(), item.partnerCode()))
                    .orElse(null);
        } catch (Exception ex) {
            log.warn("读取850风控事实失败 workItemId={} error={}", row.workItemId(), ex.getMessage());
            missingSources.add("risk_850");
            return null;
        }
    }

    private OrderEvidence loadOrder850Evidence(
            WorkItemRow row,
            ExceptionCase exc,
            String requestedAttemptId,
            List<AttemptSummary> attemptsOut,
            Map<String, EvidenceLayer> layers,
            Set<String> missingSources) {
        IOrder850Repository repo = this.order850Repo;
        boolean expects850 = SourceType.RISK_850.name().equals(row.sourceType())
                || "850".equals(row.docType())
                || (exc != null && ("850".equals(exc.docType()) || isOrderStage(exc.sourceStage())));
        if (repo == null) {
            if (expects850) {
                missingSources.add("order850");
                layers.put(LAYER_OMS_DELIVERY, unavailableLayer(LAYER_OMS_DELIVERY, "OMS 投递", "order850 仓储未装配"));
                layers.put(LAYER_OMS_PERSISTENCE, unavailableLayer(LAYER_OMS_PERSISTENCE, "OMS 落单确认", "order850 仓储未装配"));
            }
            return OrderEvidence.empty();
        }
        try {
            Order850Models.Job job = null;
            String candidateJobId = SourceType.RISK_850.name().equals(row.sourceType())
                    ? row.sourceId()
                    : (exc != null && isOrderStage(exc.sourceStage()) ? exc.sourceRefId() : null);
            if (candidateJobId != null && !candidateJobId.isBlank()) {
                Order850Models.Job found = repo.job(candidateJobId.trim());
                if (found != null && Objects.equals(row.partnerCode(), found.partnerCode())) {
                    job = found;
                }
            }
            if (job == null && row.businessRef() != null && !row.businessRef().isBlank() && expects850) {
                List<Order850Models.Job> exact =
                        repo.exactOrderJobs(row.partnerCode(), row.businessRef(), Set.of(row.partnerCode()));
                if (!exact.isEmpty() && Objects.equals(row.partnerCode(), exact.get(0).partnerCode())) {
                    job = exact.get(0);
                }
            }
            if (job == null) {
                return OrderEvidence.empty();
            }

            Order850Models.Source src = null;
            if (job.sourceId() != null && !job.sourceId().isBlank()) {
                Order850Models.Source candidateSrc = repo.source(job.sourceId());
                if (candidateSrc != null && Objects.equals(row.partnerCode(), candidateSrc.partnerCode())) {
                    src = candidateSrc;
                    layers.put(LAYER_X12_PARSE, mapX12ParseLayer(src));
                }
            }

            List<Attempt> rawAttempts = List.of();
            if (HEX64.matcher(job.id()).matches()) {
                rawAttempts = repo.attempts(row.partnerCode(), job.id());
            }
            Attempt selectedAttempt = null;
            for (Attempt a : rawAttempts) {
                attemptsOut.add(new AttemptSummary(
                        a.id(),
                        a.status(),
                        parseIsoMs(a.startedAt()),
                        parseIsoMs(a.finishedAt()),
                        safeTrim(a.detail())));
                if (!requestedAttemptId.isEmpty() && requestedAttemptId.equals(a.id())) {
                    selectedAttempt = a;
                }
            }
            if (!requestedAttemptId.isEmpty() && selectedAttempt == null) {
                missingSources.add("attempt:" + requestedAttemptId);
            }

            // 关键业务不变量：HTTP 2xx / SYNCED 仅证实 OMS_DELIVERY，绝不自动升级 OMS_PERSISTENCE。
            layers.put(LAYER_OMS_DELIVERY, mapOmsDeliveryLayer(job, selectedAttempt));
            layers.put(LAYER_OMS_PERSISTENCE, mapOmsPersistenceLayer(job, rawAttempts));
            return new OrderEvidence(job, src);
        } catch (Exception ex) {
            log.warn("读取850订单证据失败 workItemId={} error={}", row.workItemId(), ex.getMessage());
            missingSources.add("order850");
            if (expects850) {
                layers.put(LAYER_OMS_DELIVERY, unavailableLayer(LAYER_OMS_DELIVERY, "OMS 投递", "读取 850 任务失败，请稍后重试"));
                layers.put(LAYER_OMS_PERSISTENCE, unavailableLayer(LAYER_OMS_PERSISTENCE, "OMS 落单确认", "读取 850 任务失败，请稍后重试"));
            }
            return OrderEvidence.empty();
        }
    }

    private void loadAs2AndMdnEvidence(
            WorkItemRow row,
            String eventId,
            String messageId,
            Map<String, EvidenceLayer> layers,
            Set<String> missingSources) {
        if (eventId != null && !eventId.isBlank()) {
            IEventIndexRepository events = this.eventIndexRepo;
            if (events == null) {
                missingSources.add("as2_event");
            } else {
                try {
                    String rawJson = events.current(eventId);
                    if (rawJson != null && !rawJson.isBlank()) {
                        JsonNode node = objectMapper.readTree(rawJson);
                        String eventPartner = node.path("partnerCode").asText(node.path("partner").asText(""));
                        if (Objects.equals(row.partnerCode(), eventPartner)) {
                            String status = node.path("status").asText("").toUpperCase(Locale.ROOT);
                            long ts = node.path("eventTime").asLong(0L);
                            Long observed = ts > 0 ? ts : null;
                            layers.put(LAYER_AS2_TRANSPORT, mapAs2TransportLayer(status, eventId, observed));
                            // 仅当事件状态明确携带已校验 MDN 时才写入 MDN 层，绝不把 SENT/HTTP 200 当作 MDN。
                            if ("MDN_VERIFIED".equals(status) || node.path("mdnVerified").asBoolean(false)) {
                                layers.put(
                                        LAYER_MDN,
                                        new EvidenceLayer(
                                                LAYER_MDN,
                                                "MDN 回执",
                                                EvidenceLayerState.VERIFIED,
                                                "MDN 已验证",
                                                "AS2 通信事件已记录有效的 MDN 校验状态。",
                                                observed,
                                                "as2_event:" + eventId));
                            } else if ("SENT_NO_MDN".equals(status)) {
                                layers.put(
                                        LAYER_MDN,
                                        new EvidenceLayer(
                                                LAYER_MDN,
                                                "MDN 回执",
                                                EvidenceLayerState.NOT_APPLICABLE,
                                                "未要求 MDN",
                                                "当前传输策略未要求 MDN 回执。",
                                                observed,
                                                "as2_event:" + eventId));
                            }
                        }
                    }
                } catch (Exception ex) {
                    log.warn("读取AS2事件索引失败 workItemId={} error={}", row.workItemId(), ex.getMessage());
                    missingSources.add("as2_event");
                    layers.put(LAYER_AS2_TRANSPORT, unavailableLayer(LAYER_AS2_TRANSPORT, "AS2 传输", "读取 AS2 事件失败，请稍后重试"));
                }
            }
        }

        IAs2AsyncMdnRepository mdnRepo = this.asyncMdnRepo;
        if (mdnRepo == null) {
            return;
        }
        if ((eventId == null || eventId.isBlank()) && (messageId == null || messageId.isBlank())) {
            return;
        }
        try {
            Optional<PendingAsyncMdn> mdnOpt = Optional.empty();
            if (eventId != null && !eventId.isBlank()) {
                mdnOpt = mdnRepo.findByEventId(eventId);
            }
            if (mdnOpt.isEmpty() && messageId != null && !messageId.isBlank()) {
                mdnOpt = mdnRepo.findByPartnerAndMessageId(row.partnerCode(), messageId);
            }
            if (mdnOpt.isPresent() && Objects.equals(row.partnerCode(), mdnOpt.get().partnerCode())) {
                PendingAsyncMdn mdn = mdnOpt.get();
                layers.put(LAYER_MDN, mapAsyncMdnLayer(mdn));
            }
        } catch (Exception ex) {
            log.warn("读取异步MDN证据失败 workItemId={} error={}", row.workItemId(), ex.getMessage());
            missingSources.add("mdn");
            layers.put(LAYER_MDN, unavailableLayer(LAYER_MDN, "MDN 回执", "读取异步 MDN 记录失败，请稍后重试"));
        }
    }

    private void load997Evidence(
            WorkItemRow row,
            String eventId,
            Order850Models.Source source,
            Map<String, EvidenceLayer> layers,
            Set<String> missingSources) {
        IX12ProtocolRepository repo = this.x12Repo;
        if (repo == null) {
            return;
        }
        if ((eventId == null || eventId.isBlank()) && source == null) {
            return;
        }
        try {
            if (eventId != null && !eventId.isBlank()) {
                List<Expected> expected = repo.forEvents(List.of(eventId)).stream()
                        .filter(e -> Objects.equals(row.partnerCode(), e.partner()))
                        .toList();
                if (!expected.isEmpty()) {
                    layers.put(LAYER_ACK_997, mapExpected997Layer(expected.get(0)));
                    return;
                }
            }
            if (source != null) {
                Receipt receipt = repo.inboundReceipt(row.partnerCode(), source.id());
                if (receipt != null) {
                    layers.put(LAYER_ACK_997, mapInbound997Layer(receipt));
                }
            }
        } catch (Exception ex) {
            log.warn("读取997回执证据失败 workItemId={} error={}", row.workItemId(), ex.getMessage());
            missingSources.add("x12_997");
            layers.put(LAYER_ACK_997, unavailableLayer(LAYER_ACK_997, "997 功能回执", "读取 997 记录失败，请稍后重试"));
        }
    }

    private void loadReconcileEvidence(
            String orgId,
            WorkItemRow row,
            ExceptionCase exc,
            Map<String, EvidenceLayer> layers,
            Set<String> missingSources) {
        IDocumentReconcileRepository repo = this.reconcileRepo;
        if (repo == null) {
            if (SourceType.RECONCILE_DIFF.name().equals(row.sourceType())) {
                missingSources.add("reconcile");
                layers.put(LAYER_RECONCILIATION, unavailableLayer(LAYER_RECONCILIATION, "业务对账", "对账仓储未装配"));
            }
            return;
        }
        try {
            if (SourceType.RECONCILE_DIFF.name().equals(row.sourceType())) {
                Optional<ReconcileIssue> issueOpt = repo.findIssue(orgId, row.sourceId())
                        .filter(i -> Objects.equals(row.partnerCode(), i.partnerCode()));
                issueOpt.ifPresent(issue -> layers.put(LAYER_RECONCILIATION, mapReconcileIssueLayer(issue)));
                return;
            }
            String poNumber = row.businessRef();
            if ((poNumber == null || poNumber.isBlank()) && exc != null) {
                poNumber = exc.orderNumber();
            }
            if (poNumber == null || poNumber.isBlank()) {
                return;
            }
            List<ReconcileIssue> open = repo.openIssuesForOrders(
                            orgId, List.of(new PartnerOrderKey(row.partnerCode(), poNumber.trim())))
                    .stream()
                    .filter(i -> Objects.equals(row.partnerCode(), i.partnerCode()))
                    .toList();
            if (!open.isEmpty()) {
                layers.put(LAYER_RECONCILIATION, mapReconcileIssueLayer(open.get(0)));
            }
        } catch (Exception ex) {
            log.warn("读取对账证据失败 workItemId={} error={}", row.workItemId(), ex.getMessage());
            missingSources.add("reconcile");
            layers.put(LAYER_RECONCILIATION, unavailableLayer(LAYER_RECONCILIATION, "业务对账", "读取对账结果失败，请稍后重试"));
        }
    }

    private static EvidenceLayer mapOmsDeliveryLayer(Order850Models.Job job, Attempt selectedAttempt) {
        String status = safeTrim(job.status()).toUpperCase(Locale.ROOT);
        Long observed = parseIsoMs(job.timestamp());
        String attemptNote = selectedAttempt == null
                ? ""
                : "（聚焦尝试 " + selectedAttempt.id() + " 状态=" + selectedAttempt.status() + "）";
        String ref = "order850:" + job.id();
        return switch (status) {
            case "SYNCED" -> new EvidenceLayer(
                    LAYER_OMS_DELIVERY,
                    "OMS 投递",
                    EvidenceLayerState.VERIFIED,
                    "OMS 接口已接收（SYNCED）" + attemptNote,
                    "已记录 HTTP 2xx / SYNCED 投递回执；落单结果请以「OMS 落单确认」层为准。",
                    observed,
                    ref);
            case "UNCONFIRMED" -> new EvidenceLayer(
                    LAYER_OMS_DELIVERY,
                    "OMS 投递",
                    EvidenceLayerState.PENDING,
                    "投递结果未确认" + attemptNote,
                    safeTrim(job.detail()).isEmpty() ? "超时或中断导致结果未知，禁止自动重发。" : job.detail(),
                    observed,
                    ref);
            case "DISPATCHING", "READY", "PAUSED" -> new EvidenceLayer(
                    LAYER_OMS_DELIVERY,
                    "OMS 投递",
                    EvidenceLayerState.PENDING,
                    "待投递或投递中（" + status + "）" + attemptNote,
                    safeTrim(job.detail()),
                    observed,
                    ref);
            case "ERROR", "FAILED", "REJECTED" -> new EvidenceLayer(
                    LAYER_OMS_DELIVERY,
                    "OMS 投递",
                    EvidenceLayerState.REJECTED,
                    "OMS 投递失败（" + status + "）" + attemptNote,
                    safeTrim(job.detail()),
                    observed,
                    ref);
            default -> new EvidenceLayer(
                    LAYER_OMS_DELIVERY,
                    "OMS 投递",
                    EvidenceLayerState.MISSING,
                    "暂无明确投递回执",
                    "当前任务状态：" + status,
                    observed,
                    ref);
        };
    }

    /**
     * 关键事实边界：HTTP 2xx / SYNCED、MDN 与 997 均不证明 OMS 已实际落单。
     * 仅存在权威人工核对已送达记录（RECONCILED_DELIVERED 尝试或 Order850Repository.resolve 写入的「人工核对：」前缀）时，
     * 才标记 VERIFIED；严禁通过自由文本关键字正则推定已落单，避免错误/否定文本误导运营。
     */
    private static EvidenceLayer mapOmsPersistenceLayer(Order850Models.Job job, List<Attempt> attempts) {
        String status = safeTrim(job.status()).toUpperCase(Locale.ROOT);
        String detail = safeTrim(job.detail());
        Long observed = parseIsoMs(job.timestamp());
        String ref = "order850:" + job.id();

        Optional<Attempt> confirmedAttempt = attempts.stream()
                .filter(a -> "RECONCILED_DELIVERED".equalsIgnoreCase(a.status()))
                .findFirst();
        if ("SYNCED".equals(status) && confirmedAttempt.isPresent()) {
            return new EvidenceLayer(
                    LAYER_OMS_PERSISTENCE,
                    "OMS 落单确认",
                    EvidenceLayerState.VERIFIED,
                    "已通过人工核对确认落单",
                    safeTrim(confirmedAttempt.get().detail()),
                    parseIsoMs(confirmedAttempt.get().finishedAt()),
                    "attempt:" + confirmedAttempt.get().id());
        }
        if ("SYNCED".equals(status) && detail.startsWith("人工核对：")) {
            return new EvidenceLayer(
                    LAYER_OMS_PERSISTENCE,
                    "OMS 落单确认",
                    EvidenceLayerState.VERIFIED,
                    "已记录权威人工核对确认证据",
                    detail,
                    observed,
                    ref);
        }
        boolean rejectedByReview = attempts.stream()
                .anyMatch(a -> "RECONCILED_NOT_DELIVERED".equalsIgnoreCase(a.status()));
        if (rejectedByReview || ("ERROR".equals(status) && detail.startsWith("人工核对："))) {
            return new EvidenceLayer(
                    LAYER_OMS_PERSISTENCE,
                    "OMS 落单确认",
                    EvidenceLayerState.REJECTED,
                    "核对确认未落单",
                    detail,
                    observed,
                    ref);
        }
        return new EvidenceLayer(
                LAYER_OMS_PERSISTENCE,
                "OMS 落单确认",
                EvidenceLayerState.MISSING,
                "缺少独立落单回执",
                "HTTP 2xx / SYNCED 仅证明接口接收，尚未取得 OMS 落单确认凭证。",
                observed,
                ref);
    }

    private static EvidenceLayer mapX12ParseLayer(Order850Models.Source src) {
        String st = safeTrim(src.status()).toUpperCase(Locale.ROOT);
        Long observed = parseIsoMs(src.timestamp());
        EvidenceLayerState state = switch (st) {
            case "PARSED", "DONE", "COMPLETED", "VERIFIED" -> EvidenceLayerState.VERIFIED;
            case "ERROR", "FAILED", "REJECTED", "INVALID" -> EvidenceLayerState.REJECTED;
            default -> EvidenceLayerState.PENDING;
        };
        return new EvidenceLayer(
                LAYER_X12_PARSE,
                "X12 解析",
                state,
                "X12 解析状态：" + st,
                safeTrim(src.detail()),
                observed,
                "source850:" + src.id());
    }

    private static EvidenceLayer mapAs2TransportLayer(String status, String eventId, Long observed) {
        EvidenceLayerState state = switch (status) {
            case "RECEIVED", "SENT", "MDN_VERIFIED", "SENT_NO_MDN", "DELIVERED", "VERIFIED" ->
                    EvidenceLayerState.VERIFIED;
            case "FAILED", "ERROR", "NEGATIVE", "REJECTED", "MDN_NEGATIVE", "MDN_VERIFY_FAILED" ->
                    EvidenceLayerState.REJECTED;
            case "WAITING", "WAITING_MDN", "PENDING", "PROCESSING", "UNCONFIRMED" -> EvidenceLayerState.PENDING;
            default -> EvidenceLayerState.MISSING;
        };
        return new EvidenceLayer(
                LAYER_AS2_TRANSPORT,
                "AS2 传输",
                state,
                "AS2 传输状态：" + (status.isEmpty() ? "未知" : status),
                "来自 AS2 事件索引记录。",
                observed,
                "as2_event:" + eventId);
    }

    private static EvidenceLayer mapAsyncMdnLayer(PendingAsyncMdn mdn) {
        EvidenceLayerState state = switch (mdn.status()) {
            case MDN_VERIFIED -> EvidenceLayerState.VERIFIED;
            case WAITING_MDN -> EvidenceLayerState.PENDING;
            case MDN_NEGATIVE, MDN_VERIFY_FAILED, MDN_TIMEOUT -> EvidenceLayerState.REJECTED;
        };
        String headline = switch (mdn.status()) {
            case MDN_VERIFIED -> "异步 MDN 已验证";
            case WAITING_MDN -> "等待异步 MDN";
            case MDN_NEGATIVE -> "MDN 拒收";
            case MDN_VERIFY_FAILED -> "MDN 验签/MIC 失败";
            case MDN_TIMEOUT -> "异步 MDN 超时";
        };
        return new EvidenceLayer(
                LAYER_MDN,
                "MDN 回执",
                state,
                headline,
                safeTrim(mdn.detail()).isEmpty() ? safeTrim(mdn.disposition()) : mdn.detail(),
                mdn.updatedAt(),
                "async_mdn:" + mdn.id());
    }

    private static EvidenceLayer mapExpected997Layer(Expected expected) {
        String st = safeTrim(expected.status()).toUpperCase(Locale.ROOT);
        EvidenceLayerState state = switch (st) {
            case "ACK_RECEIVED", "ACK_ACCEPTED" -> EvidenceLayerState.VERIFIED;
            case "WAITING_997" -> EvidenceLayerState.PENDING;
            case "NOT_REQUIRED" -> EvidenceLayerState.NOT_APPLICABLE;
            case "ACK_TIMEOUT", "ACK_REJECTED", "ACK_PARTIAL", "ACK_ACCEPTED_WITH_ERRORS" ->
                    EvidenceLayerState.REJECTED;
            default -> EvidenceLayerState.MISSING;
        };
        return new EvidenceLayer(
                LAYER_ACK_997,
                "997 功能回执",
                state,
                "997 状态：" + st,
                safeTrim(expected.detail()),
                expected.updatedAt(),
                "x12_997:" + expected.id());
    }

    private static EvidenceLayer mapInbound997Layer(Receipt receipt) {
        String st = safeTrim(receipt.status()).toUpperCase(Locale.ROOT);
        EvidenceLayerState state = switch (st) {
            case "SENT", "MDN_VERIFIED", "SENT_NO_MDN" -> EvidenceLayerState.VERIFIED;
            case "READY", "PROCESSING", "WAITING" -> EvidenceLayerState.PENDING;
            case "FAILED", "ERROR", "REJECTED", "UNCONFIRMED" -> EvidenceLayerState.REJECTED;
            default -> EvidenceLayerState.MISSING;
        };
        return new EvidenceLayer(
                LAYER_ACK_997,
                "997 功能回执",
                state,
                "入站 997 应答：" + st,
                safeTrim(receipt.detail()),
                receipt.updatedAt(),
                "x12_997_task:" + receipt.id());
    }

    private static EvidenceLayer mapReconcileIssueLayer(ReconcileIssue issue) {
        EvidenceLayerState state;
        String headline;
        if (issue.status() == IssueStatus.RESOLVED) {
            state = EvidenceLayerState.VERIFIED;
            headline = "对账差异已核销（" + issue.ruleCode().name() + "）";
        } else if (issue.ruleCode().name().contains("OVERDUE")) {
            state = EvidenceLayerState.PENDING;
            headline = "对账超时待跟进（" + issue.ruleCode().name() + "）";
        } else {
            state = EvidenceLayerState.REJECTED;
            headline = "发现对账差异（" + issue.ruleCode().name() + "）";
        }
        return new EvidenceLayer(
                LAYER_RECONCILIATION,
                "业务对账",
                state,
                headline,
                safeTrim(issue.actualSummary()).isEmpty() ? safeTrim(issue.detail()) : issue.actualSummary(),
                issue.updatedAt(),
                "reconcile:" + issue.id());
    }

    private static EvidenceLayer mapGate846Layer(GateRecord gate) {
        EvidenceLayerState state = switch (gate.status()) {
            case PASSED, APPROVED -> EvidenceLayerState.VERIFIED;
            case WARNED -> EvidenceLayerState.PENDING;
            case BLOCKED, REJECTED -> EvidenceLayerState.REJECTED;
        };
        return new EvidenceLayer(
                LAYER_RECONCILIATION,
                "业务对账",
                state,
                "846 质量闸门：" + gate.status().name(),
                gate.violations().isEmpty() ? safeTrim(gate.decisionNote()) : gate.violations().get(0).message(),
                gate.decidedAt() != null ? gate.decidedAt() : gate.createdAt(),
                "gate846:" + gate.id());
    }

    private static void applyExceptionFallbackIfMissing(
            ExceptionCase exc, RiskGateRecord risk850, Map<String, EvidenceLayer> layers) {
        if (exc != null) {
            String code = safeTrim(exc.errorCode()).toUpperCase(Locale.ROOT);
            String target = null;
            EvidenceLayerState targetState = EvidenceLayerState.REJECTED;
            if (code.startsWith("AS2_MDN") || code.contains("MDN_")) {
                target = LAYER_MDN;
            } else if (code.startsWith("AS2_")) {
                target = LAYER_AS2_TRANSPORT;
            } else if (code.startsWith("X12_PARSE") || code.startsWith("PARSE_")) {
                target = LAYER_X12_PARSE;
            } else if (code.startsWith("ACK997") || code.startsWith("997_")) {
                target = LAYER_ACK_997;
            } else if (code.contains("UNCONFIRMED")) {
                target = LAYER_OMS_DELIVERY;
                targetState = EvidenceLayerState.PENDING;
            } else if (code.startsWith("HTTP_") || code.startsWith("OMS_")) {
                target = LAYER_OMS_DELIVERY;
            }
            if (target != null && layers.get(target).state() == EvidenceLayerState.MISSING) {
                EvidenceLayer prev = layers.get(target);
                layers.put(
                        target,
                        new EvidenceLayer(
                                prev.layer(),
                                prev.label(),
                                targetState,
                                "异常记录：" + code,
                                safeTrim(exc.summary()),
                                exc.updatedAt(),
                                "exception:" + exc.id()));
            }
        }
        if (risk850 != null && layers.get(LAYER_RECONCILIATION).state() == EvidenceLayerState.MISSING) {
            EvidenceLayerState st = switch (risk850.status()) {
                case PASSED, APPROVED -> EvidenceLayerState.VERIFIED;
                case WARNED -> EvidenceLayerState.PENDING;
                case BLOCKED, REJECTED -> EvidenceLayerState.REJECTED;
            };
            String msg = risk850.violations().isEmpty()
                    ? safeTrim(risk850.decidedNote())
                    : risk850.violations().get(0).message();
            layers.put(
                    LAYER_RECONCILIATION,
                    new EvidenceLayer(
                            LAYER_RECONCILIATION,
                            "业务对账",
                            st,
                            "850 风控闸门：" + risk850.status().name(),
                            msg,
                            risk850.decidedAt() != null ? risk850.decidedAt() : risk850.createdAt(),
                            "risk850:" + risk850.jobId()));
        }
    }

    private static Map<String, EvidenceLayer> initDefaultLayers() {
        Map<String, EvidenceLayer> map = new LinkedHashMap<>();
        map.put(LAYER_AS2_TRANSPORT, missingLayer(LAYER_AS2_TRANSPORT, "AS2 传输", "暂无关联 AS2 传输证据"));
        map.put(LAYER_MDN, missingLayer(LAYER_MDN, "MDN 回执", "暂无关联 MDN 回执证据"));
        map.put(LAYER_X12_PARSE, missingLayer(LAYER_X12_PARSE, "X12 解析", "暂无 X12 解析证据"));
        map.put(LAYER_ACK_997, missingLayer(LAYER_ACK_997, "997 功能回执", "暂无关联 997 回执证据"));
        map.put(LAYER_OMS_DELIVERY, missingLayer(LAYER_OMS_DELIVERY, "OMS 投递", "暂无 OMS 投递回执"));
        map.put(LAYER_OMS_PERSISTENCE, missingLayer(LAYER_OMS_PERSISTENCE, "OMS 落单确认", "缺少独立落单回执"));
        map.put(LAYER_RECONCILIATION, missingLayer(LAYER_RECONCILIATION, "业务对账", "暂无对账核验结论"));
        return map;
    }

    private static EvidenceLayer missingLayer(String layer, String label, String headline) {
        return new EvidenceLayer(layer, label, EvidenceLayerState.MISSING, headline, "", null, null);
    }

    private static EvidenceLayer unavailableLayer(String layer, String label, String detail) {
        return new EvidenceLayer(layer, label, EvidenceLayerState.UNAVAILABLE, "暂时无法核对", detail, null, null);
    }

    private static String deriveBlockingLayer(List<EvidenceLayer> layers) {
        for (EvidenceLayerState target : List.of(
                EvidenceLayerState.REJECTED,
                EvidenceLayerState.PENDING,
                EvidenceLayerState.MISSING,
                EvidenceLayerState.UNAVAILABLE)) {
            for (EvidenceLayer layer : layers) {
                if (layer.state() == target) {
                    return layer.layer();
                }
            }
        }
        return null;
    }

    private static String deriveBusinessImpact(
            WorkItemRow row,
            ExceptionCase exc,
            GateRecord gate846,
            RiskGateRecord risk850,
            String blockingLayer,
            List<EvidenceLayer> layers) {
        if (WorkItemStatus.RESOLVED.name().equals(row.status())
                || WorkItemStatus.IGNORED.name().equals(row.status())) {
            return "当前待办已关闭，可保留证据链备查。";
        }
        if (gate846 != null && row.sourceType().equals(SourceType.GATE_846.name())) {
            return "846 库存批次 " + gate846.batchId() + " 处于 " + gate846.status().name() + " 状态，下游库存同步已暂停。";
        }
        if (risk850 != null && row.sourceType().equals(SourceType.RISK_850.name())) {
            return "订单 " + Objects.toString(row.businessRef(), row.sourceId()) + " 触发风控闸门（" + risk850.status().name() + "），待人工复核。";
        }
        if (LAYER_OMS_DELIVERY.equals(blockingLayer)) {
            return "订单可能尚未送达或投递结果不明，需先核实以免重复建单或漏单。";
        }
        if (LAYER_OMS_PERSISTENCE.equals(blockingLayer)) {
            boolean deliveryOk = layers.stream()
                    .anyMatch(l -> LAYER_OMS_DELIVERY.equals(l.layer()) && l.state() == EvidenceLayerState.VERIFIED);
            if (deliveryOk) {
                return "OMS 接口已接收，但尚未取得独立落单凭证；在确认前请勿重复投递。";
            }
        }
        if (LAYER_ACK_997.equals(blockingLayer)) {
            return "997 功能回执未闭环，伙伴可能尚未接受或已拒收报文。";
        }
        if (LAYER_MDN.equals(blockingLayer)) {
            return "MDN 传输回执未确认，不能认定伙伴已安全接收。";
        }
        if (exc != null && !safeTrim(exc.summary()).isEmpty()) {
            return exc.summary();
        }
        return row.summary();
    }

    private static String deriveRecommendedNextStep(
            WorkItemRow row, String blockingLayer, EvidenceLayer layer) {
        if (WorkItemStatus.RESOLVED.name().equals(row.status())
                || WorkItemStatus.IGNORED.name().equals(row.status())) {
            return "无需操作；如后续复发将自动重新激活并保留历史记录。";
        }
        if (blockingLayer == null || layer == null) {
            return "7 层事实已齐全，可核对业务终态。";
        }
        if (layer.state() == EvidenceLayerState.UNAVAILABLE) {
            return "事实源暂时不可用，请稍后刷新或联系管理员检查数据源。";
        }
        return switch (blockingLayer) {
            case LAYER_AS2_TRANSPORT -> "前往报文中心核查 AS2 连接、证书与传输日志。";
            case LAYER_MDN -> "等待异步 MDN 回推或核对伙伴 MDN 回调地址与签验结果。";
            case LAYER_X12_PARSE -> "检查原始 X12 结构与伙伴实施指南必填段约束。";
            case LAYER_ACK_997 -> "核查 997 AK5/AK9 状态，确认是否存在语法或业务拒收。";
            case LAYER_OMS_DELIVERY -> "核对 OMS 接口响应与尝试记录；UNCONFIRMED 严禁直接重发。";
            case LAYER_OMS_PERSISTENCE -> "在 OMS 侧检索对应单号确认是否实际落单，并登记核对凭证。";
            case LAYER_RECONCILIATION -> "进入对账或风控视图核实差异明细并完成处置确认。";
            default -> "逐层核对证据链后按既有运维流程处置。";
        };
    }

    private static List<AllowedCommand> buildAllowedCommands(
            AdminPrincipal actor, WorkItemRow row, ExceptionCase exc, Order850Models.Job job) {
        if (!WorkItemStatus.OPEN.name().equals(row.status())
                && !WorkItemStatus.IN_PROGRESS.name().equals(row.status())) {
            return List.of();
        }
        boolean canResolve = actor != null
                && PermissionCode.permissionsOf(actor.role()).contains(PermissionCode.EXCEPTION_HANDLE);
        String disabledReason = canResolve ? null : "需要异常处理权限";
        if (job != null && "UNCONFIRMED".equalsIgnoreCase(job.status())) {
            return List.of(
                    new AllowedCommand("DELIVERED", "确认已落单", false, true, false, canResolve, disabledReason),
                    new AllowedCommand("NOT_DELIVERED", "确认未落单", true, true, false, canResolve, disabledReason));
        }
        if (exc != null
                && (exc.status() == ExceptionStatus.OPEN || exc.status() == ExceptionStatus.IN_PROGRESS)) {
            return List.of(
                    new AllowedCommand("RESOLVE_EXCEPTION", "标记已解决", false, true, false, canResolve, disabledReason),
                    new AllowedCommand("IGNORE_EXCEPTION", "忽略此异常", true, true, false, canResolve, disabledReason));
        }
        return List.of();
    }

    private static List<AllowedAction> buildAllowedActions(
            WorkItemRow row, ExceptionCase exc, Order850Models.Job job, boolean is846Only) {
        List<AllowedAction> actions = new ArrayList<>();
        String partner = encodeParam(row.partnerCode());
        if (exc != null) {
            actions.add(new AllowedAction(
                    "OPEN_EXCEPTION",
                    "查看异常单",
                    "#/exceptions?id=" + encodeParam(exc.id()),
                    true,
                    null));
        }
        String orderRef = job != null ? job.orderId() : row.businessRef();
        if (!is846Only && orderRef != null && !orderRef.isBlank()) {
            actions.add(new AllowedAction(
                    "OPEN_ORDER_SYNC",
                    "核对订单流水",
                    "#/order-sync?partner=" + partner + "&query=" + encodeParam(orderRef),
                    true,
                    null));
        }
        if (SourceType.RECONCILE_DIFF.name().equals(row.sourceType())) {
            actions.add(new AllowedAction(
                    "OPEN_RECONCILE",
                    "查看对账差异",
                    // 控制台对账视图挂载在异常工单子标签 #/exceptions?tab=reconcile 下，无独立顶层 #/reconcile 路由。
                    "#/exceptions?tab=reconcile&partner=" + partner,
                    true,
                    null));
        }
        actions.add(new AllowedAction(
                "OPEN_MESSAGES",
                "查看通信报文",
                "#/messages?partner=" + partner,
                true,
                null));
        return List.copyOf(actions);
    }

    private static String resolveEventId(WorkItemRow row, ExceptionCase exc, Order850Models.Source source) {
        if (exc != null && isAs2Stage(exc.sourceStage()) && !safeTrim(exc.sourceRefId()).isEmpty()) {
            return exc.sourceRefId().trim();
        }
        if (source != null && !safeTrim(source.id()).isEmpty()) {
            return source.id().trim();
        }
        return null;
    }

    private static boolean isOrderStage(String stage) {
        String s = safeTrim(stage).toUpperCase(Locale.ROOT);
        return s.equals("ORDER_850") || s.equals("850") || s.equals("OMS") || s.equals("ORDER850");
    }

    private static boolean isAs2Stage(String stage) {
        String s = safeTrim(stage).toUpperCase(Locale.ROOT);
        return s.equals("AS2") || s.equals("AS2_TX") || s.equals("MDN");
    }

    private static WorkItemSummary toSummary(WorkItemRow row) {
        return new WorkItemSummary(
                row.workItemId(),
                row.orgId(),
                row.partnerCode(),
                row.environment(),
                row.sourceType(),
                row.sourceId(),
                row.businessRef(),
                row.docType(),
                row.riskRank(),
                row.status(),
                row.assignee(),
                row.dueAt(),
                row.firstSeenAt(),
                row.lastEvidenceAt(),
                row.sourceVersion(),
                row.summary(),
                row.updatedAt());
    }

    private static WorkItemStatus mapExceptionStatus(ExceptionStatus status) {
        if (status == null) {
            return WorkItemStatus.OPEN;
        }
        return switch (status) {
            case OPEN -> WorkItemStatus.OPEN;
            case IN_PROGRESS -> WorkItemStatus.IN_PROGRESS;
            case RESOLVED -> WorkItemStatus.RESOLVED;
            case IGNORED -> WorkItemStatus.IGNORED;
        };
    }

    private static int computeExceptionRiskRank(ExceptionCase item, WorkItemStatus status) {
        if (!isActive(status)) {
            return 3;
        }
        String sev = safeTrim(item.severity()).toUpperCase(Locale.ROOT);
        String code = safeTrim(item.errorCode()).toUpperCase(Locale.ROOT);
        if ("CRITICAL".equals(sev) || code.contains("UNCONFIRMED")) {
            return 0;
        }
        if ("ERROR".equals(sev) || "HIGH".equals(sev) || "WARN".equals(sev)) {
            return 1;
        }
        return 2;
    }

    private static boolean isActive(WorkItemStatus status) {
        return status == WorkItemStatus.OPEN || status == WorkItemStatus.IN_PROGRESS;
    }

    private static long slaWindowMs(int riskRank) {
        if (riskRank <= 0) {
            return 2L * HOUR_MS;
        }
        if (riskRank == 1) {
            return 12L * HOUR_MS;
        }
        return 24L * HOUR_MS;
    }

    private static String validateView(String view) {
        String clean = safeTrim(view).toLowerCase(Locale.ROOT);
        if (clean.isEmpty()) {
            return "all";
        }
        if (!ALLOWED_VIEWS.contains(clean)) {
            throw new IllegalArgumentException("不支持的待办视图: " + clean);
        }
        return clean;
    }

    private static String validatePartnerFilter(String partner) {
        String clean = safeTrim(partner);
        if (clean.length() > MAX_FILTER_LEN) {
            throw new IllegalArgumentException("交易伙伴筛选参数过长");
        }
        return clean;
    }

    private static String validateSourceType(String sourceType) {
        String clean = safeTrim(sourceType).toUpperCase(Locale.ROOT);
        if (clean.isEmpty()) {
            return null;
        }
        try {
            return SourceType.valueOf(clean).name();
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("不支持的待办来源类型: " + clean);
        }
    }

    private static List<String> validateStatuses(String status) {
        String clean = safeTrim(status).toUpperCase(Locale.ROOT);
        if (clean.isEmpty() || "ACTIVE".equals(clean)) {
            return ACTIVE_STATUSES;
        }
        if ("ALL".equals(clean)) {
            return ALL_STATUSES;
        }
        try {
            return List.of(WorkItemStatus.valueOf(clean).name());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("不支持的待办状态: " + clean);
        }
    }

    private static String sanitizeAttemptId(String attemptId) {
        String clean = safeTrim(attemptId);
        if (clean.length() > MAX_ATTEMPT_ID_LEN) {
            throw new IllegalArgumentException("尝试ID过长");
        }
        return clean;
    }

    private static String computeScopeHash(
            String orgId,
            AdminPrincipal actor,
            String partner,
            String sourceType,
            List<String> statuses,
            String view,
            String assignee) {
        String scopes;
        if (actor.allPartners()) {
            scopes = "*";
        } else {
            scopes = String.join(",", new TreeSet<>(actor.partnerScopes()));
        }
        List<String> sortedStatuses = new ArrayList<>(statuses);
        Collections.sort(sortedStatuses);
        String canonical = orgId
                + "|"
                + scopes
                + "|"
                + partner
                + "|"
                + Objects.toString(sourceType, "")
                + "|"
                + String.join(",", sortedStatuses)
                + "|"
                + view
                + "|"
                + assignee;
        return sha256Hex(canonical).substring(0, 16);
    }

    private static String encodeCursor(WorkItemRow last, String scopeHash) {
        long dueOrMax = last.dueAt() == null ? OpsWorkItemMapper.DUE_AT_MAX : last.dueAt();
        String raw = last.riskRank() + "|" + dueOrMax + "|" + last.firstSeenAt() + "|" + last.workItemId() + "|" + scopeHash;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static Cursor decodeCursor(String token, String expectedScopeHash) {
        String clean = safeTrim(token);
        if (clean.isEmpty()) {
            return null;
        }
        if (clean.length() > MAX_CURSOR_LEN) {
            throw new IllegalArgumentException("无效或已失效的分页游标");
        }
        String decoded;
        try {
            decoded = new String(Base64.getUrlDecoder().decode(clean), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("无效或已失效的分页游标", ex);
        }
        String[] parts = decoded.split("\\|", -1);
        if (parts.length != 5) {
            throw new IllegalArgumentException("无效或已失效的分页游标");
        }
        // 使用常量时间比较校验游标作用域哈希，防止跨伙伴或篡改筛选条件的游标重放。
        if (!MessageDigest.isEqual(
                parts[4].getBytes(StandardCharsets.UTF_8),
                expectedScopeHash.getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalArgumentException("分页游标与当前筛选或权限范围不匹配");
        }
        try {
            int riskRank = Integer.parseInt(parts[0]);
            long dueAtOrMax = Long.parseLong(parts[1]);
            long firstSeenAt = Long.parseLong(parts[2]);
            String workItemId = parts[3];
            if (riskRank < 0 || riskRank > 127 || dueAtOrMax < 0 || firstSeenAt < 0
                    || !SAFE_WORK_ITEM_ID.matcher(workItemId).matches()) {
                throw new IllegalArgumentException("无效或已失效的分页游标");
            }
            return new Cursor(riskRank, dueAtOrMax, firstSeenAt, workItemId);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("无效或已失效的分页游标", ex);
        }
    }

    private static Long parseIsoMs(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(iso.trim()).toEpochMilli();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String encodeParam(String val) {
        return URLEncoder.encode(Objects.toString(val, ""), StandardCharsets.UTF_8).replace("+", "%20");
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

    private static String blankToNull(String val) {
        String clean = safeTrim(val);
        return clean.isEmpty() ? null : clean;
    }

    private record OrderEvidence(Order850Models.Job job, Order850Models.Source source) {
        static OrderEvidence empty() {
            return new OrderEvidence(null, null);
        }
    }
}
