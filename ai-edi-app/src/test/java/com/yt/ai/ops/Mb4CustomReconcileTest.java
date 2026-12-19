package com.yt.ai.ops;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.security.OutboundUrlGuard;
import com.yt.ai.governance.AuditLogService;
import com.yt.ai.governance.RbacInterceptor;
import com.yt.ai.governance.RbacService;
import com.yt.ai.infrastructure.adapter.repository.ExceptionHubRepository;
import com.yt.ai.infrastructure.dao.CustomReconcileMapper;
import com.yt.ai.infrastructure.dao.ExceptionHubMapper;
import com.yt.ai.infrastructure.dao.Ma1FoundationMapper;
import com.yt.ai.infrastructure.dao.OpsCommandMapper;
import com.yt.ai.infrastructure.dao.Order850Mapper;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.ops.CustomReconcileService.CreateSchemeRequest;
import com.yt.ai.ops.CustomReconcileService.CreateVersionRequest;
import com.yt.ai.ops.CustomReconcileService.ExternalPageResult;
import com.yt.ai.ops.CustomReconcileService.ExternalRecord;
import com.yt.ai.ops.CustomReconcileService.ReconcileDiffItem;
import com.yt.ai.ops.CustomReconcileService.ReconcileRunSummary;
import com.yt.ai.ops.CustomReconcileService.SampleRecord;
import com.yt.ai.ops.CustomReconcileService.SchemeSummary;
import com.yt.ai.ops.CustomReconcileService.TriggerRunRequest;
import com.yt.ai.types.enums.RbacRole;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class Mb4CustomReconcileTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-20T04:00:00Z");
    private static final long NOW_MS = FIXED_NOW.toEpochMilli();
    private static final long WIN_START = NOW_MS - 3_600_000L;
    private static final long WIN_END = NOW_MS;
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    private static final AdminPrincipal IMP_P1 = new AdminPrincipal(
            RbacModels.DEFAULT_ORG_ID, "E_IMP_P1", "P1实施", RbacRole.IMPLEMENTER, Set.of("P1"), "SESSION");
    private static final AdminPrincipal OP_P1 = new AdminPrincipal(
            RbacModels.DEFAULT_ORG_ID, "E_OP_P1", "P1运营", RbacRole.OPERATOR, Set.of("P1"), "SESSION");
    private static final AdminPrincipal IMP_P2 = new AdminPrincipal(
            RbacModels.DEFAULT_ORG_ID, "E_IMP_P2", "P2实施", RbacRole.IMPLEMENTER, Set.of("P2"), "SESSION");
    private static final AdminPrincipal VIEWER_P1 = new AdminPrincipal(
            RbacModels.DEFAULT_ORG_ID, "E_VIEW_P1", "P1只读", RbacRole.VIEWER, Set.of("P1"), "SESSION");

    private final ObjectMapper json = new ObjectMapper();
    private JdbcTemplate jdbc;
    private CustomReconcileMapper mapper;
    private ExceptionHubRepository excRepo;
    private CustomReconcileService service;
    private MockMvc mvc;
    private OutboundUrlGuard.Policy prevPolicy;

    @BeforeEach
    void setUp() {
        this.prevPolicy = OutboundUrlGuard.currentPolicy();
        OutboundUrlGuard.configure(OutboundUrlGuard.Policy.strictProd(List.of(), List.of()));

        var ds = new DriverManagerDataSource(
                "jdbc:h2:mem:mb4_rec_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        this.jdbc = new JdbcTemplate(ds);
        new Ma1FoundationMapper(ds, true);
        new Order850Mapper(ds, json, true);
        var excMapper = new ExceptionHubMapper(ds, true);
        this.excRepo = new ExceptionHubRepository(excMapper);
        this.mapper = new CustomReconcileMapper(ds, true);
        var cmdMapper = new OpsCommandMapper(ds);

        this.service = new CustomReconcileService(mapper, cmdMapper, json, FIXED_CLOCK);
        this.service.attachExceptionHubRepository(excRepo);

        RbacService rbac = mock(RbacService.class);
        when(rbac.localDevPrincipal()).thenReturn(IMP_P1);
        this.mvc = MockMvcBuilders.standaloneSetup(new CustomReconcileController(service, rbac))
                .setControllerAdvice(new OpsControllerAdvice())
                .addInterceptors(new RbacInterceptor(mock(AuditLogService.class)))
                .build();
    }

    @AfterEach
    void tearDown() {
        OutboundUrlGuard.configure(prevPolicy);
    }

    @Test
    void crossAccountMixingQuarantinedWithZeroForeignRowsPersisted() {
        seedBinding("P1", "P", "ACC_A", "OMS", "EXT_A", "PER_ACCOUNT");
        SchemeSummary scheme = createPublishedScheme("P1", "方案-跨账号隔离", "SNAPSHOT_CURSOR", "RECEIVED_AT", "EXT_A", false);

        insertLocal850("P1", "P", "ACC_A", "PO-SHARED", "SYNCED", NOW_MS - 1000L, NOW_MS, "{\"total_amount\":\"100.00\"}");

        service.setExternalPageFetcher(req -> new ExternalPageResult(
                List.of(
                        new ExternalRecord("ext-a-1", "EXT_A", "PO-SHARED", NOW_MS - 1000L, Map.of("total_amount", "100.00")),
                        new ExternalRecord("ext-b-leak", "EXT_B", "PO-SHARED", NOW_MS - 1000L, Map.of("total_amount", "999.00"))),
                null,
                false,
                "snap-1"));

        ReconcileRunSummary run = service.triggerRun(
                OP_P1, scheme.id(), "k-mix-1", new TriggerRunRequest("ACC_A", WIN_START, WIN_END, false, null, null, null));
        assertEquals("FAILED", run.status());
        assertEquals("UNAUTHORIZED_MIXED_DATA", run.completenessStatus());
        assertFalse(run.missingOrderAllowed());

        Integer leaked = jdbc.queryForObject(
                "SELECT COUNT(*) FROM edi_reconcile_staged_record WHERE run_id=? AND account_code='EXT_B'",
                Integer.class,
                run.id());
        assertEquals(0, leaked, "异账号数据绝不允许写入暂存表");
        assertTrue(service.listDiffs(OP_P1, run.id(), null, null).isEmpty());

        // dryRun 同样拦截混入账号
        ReconcileRunSummary dryMix = service.triggerRun(
                OP_P1, scheme.id(), "k-mix-dry",
                new TriggerRunRequest("ACC_A", WIN_START, WIN_END, true, null,
                        List.of(new SampleRecord("l1", "ACC_A", "PO-1", NOW_MS - 100L, Map.of("total_amount", "10"))),
                        List.of(new SampleRecord("e1", "EXT_B", "PO-1", NOW_MS - 100L, Map.of("total_amount", "10")))));
        assertEquals("UNAUTHORIZED_MIXED_DATA", dryMix.completenessStatus());
        assertEquals(0L, dryMix.externalCount());
    }

    @Test
    void fullSetDiffAndMultiCandidateDuplicatePoPreserved() {
        SchemeSummary scheme = createPublishedScheme("P1", "方案-全集差异", "SNAPSHOT_CURSOR", "RECEIVED_AT", "", false);

        // 本地 A(匹配, 数值100.00==100), B(金额差异), C(缺外部), DUP(两条不同source_record_id的重复PO)
        insertLocal850("P1", "P", "", "PO-A", "SYNCED", NOW_MS - 1000L, NOW_MS, "{\"total_amount\":\"100.00\",\"total_qty\":\"2\"}");
        insertLocal850("P1", "P", "", "PO-B", "SYNCED", NOW_MS - 1000L, NOW_MS, "{\"total_amount\":\"100.00\",\"total_qty\":\"2\"}");
        insertLocal850("P1", "P", "", "PO-C", "SYNCED", NOW_MS - 1000L, NOW_MS, "{\"total_amount\":\"50.00\",\"total_qty\":\"1\"}");
        insertLocal850("P1", "P", "", "PO-DUP", "SYNCED", NOW_MS - 1000L, NOW_MS, "{\"total_amount\":\"10\",\"total_qty\":\"1\"}");
        jdbc.update(
                "INSERT INTO edi_850_job(id,source_id,partner_code,order_id,usage_indicator,payload_hash,body_json,status,detail,updated_at,account_code,received_at) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                sha("job-dup-2"), sha("src-dup-2"), "P1", "PO-DUP", "T", sha("h-dup-2"),
                "{\"total_amount\":\"10\",\"total_qty\":\"1\"}", "SYNCED", "OK", NOW_MS, "", NOW_MS - 1000L);

        // 使用 dryRun 验证多候选（含同 PO 双外部记录）完整保留在 staged_record 中
        ReconcileRunSummary run = service.triggerRun(
                OP_P1, scheme.id(), "k-set-diff",
                new TriggerRunRequest("", WIN_START, WIN_END, true, null,
                        List.of(
                                new SampleRecord("l-a", "", "PO-A", NOW_MS - 500L, Map.of("total_amount", "100.00", "total_qty", "2")),
                                new SampleRecord("l-b", "", "PO-B", NOW_MS - 500L, Map.of("total_amount", "100.00", "total_qty", "2")),
                                new SampleRecord("l-c", "", "PO-C", NOW_MS - 500L, Map.of("total_amount", "50.00", "total_qty", "1")),
                                new SampleRecord("l-d1", "", "PO-DUP", NOW_MS - 500L, Map.of("total_amount", "10", "total_qty", "1")),
                                new SampleRecord("l-d2", "", "PO-DUP", NOW_MS - 500L, Map.of("total_amount", "12", "total_qty", "1"))),
                        List.of(
                                new SampleRecord("e-a", "", "PO-A", NOW_MS - 500L, Map.of("total_amount", "100", "total_qty", "2")),
                                new SampleRecord("e-b", "", "PO-B", NOW_MS - 500L, Map.of("total_amount", "120.00", "total_qty", "2")),
                                new SampleRecord("e-d", "", "PO-D", NOW_MS - 500L, Map.of("total_amount", "30", "total_qty", "1")),
                                new SampleRecord("e-dup", "", "PO-DUP", NOW_MS - 500L, Map.of("total_amount", "10", "total_qty", "1")))));

        assertEquals("COMPLETED", run.status());
        assertEquals("COMPLETE", run.completenessStatus());
        assertTrue(run.missingOrderAllowed());
        assertEquals(5L, run.localCount());
        assertEquals(4L, run.externalCount());
        assertEquals(1L, run.matchedCount(), "PO-A 数值 100.00 与 100 须判匹配");
        assertEquals(4L, run.diffCount());

        Integer dupStored = jdbc.queryForObject(
                "SELECT COUNT(*) FROM edi_reconcile_staged_record WHERE run_id=? AND side='LOCAL' AND biz_key='PO-DUP'",
                Integer.class,
                run.id());
        assertEquals(2, dupStored, "多候选重复 PO 必须完整保留两行暂存记录");

        Map<String, ReconcileDiffItem> byKey = service.listDiffs(OP_P1, run.id(), null, null).stream()
                .collect(Collectors.toMap(ReconcileDiffItem::bizKey, Function.identity()));
        assertEquals("FIELD_MISMATCH", byKey.get("PO-B").diffType());
        assertEquals("total_amount", byKey.get("PO-B").fieldDiffs().get(0).field());
        assertEquals("MISSING_EXTERNAL", byKey.get("PO-C").diffType());
        assertEquals("MISSING_LOCAL", byKey.get("PO-D").diffType());
        assertEquals("MULTI_CANDIDATE", byKey.get("PO-DUP").diffType());
    }

    @Test
    void largeMultiPageBatchingTimeoutIncompleteAndCheckpointResumeDedupe() {
        SchemeSummary scheme = createPublishedScheme("P1", "方案-分页断点", "SNAPSHOT_CURSOR", "RECEIVED_AT", "EXT_A", false);
        seedBinding("P1", "P", "ACC_A", "OMS", "EXT_A", "PER_ACCOUNT");

        // 构造 1,250 条外部记录（三页不同大小：500 / 400 / 350）
        List<ExternalRecord> allExt = new ArrayList<>(1250);
        for (int i = 0; i < 1250; i++) {
            allExt.add(new ExternalRecord("ext-" + i, "EXT_A", "PO-" + i, NOW_MS - 1000L, Map.of("total_amount", "10", "total_qty", "1")));
        }

        AtomicInteger attemptPhase = new AtomicInteger(1);
        service.setExternalPageFetcher(req -> {
            if (attemptPhase.get() == 1) {
                if (req.pageNum() == 1) {
                    return new ExternalPageResult(allExt.subList(0, 500), "c1", true, "snap-1250");
                }
                throw new IOException("simulated page-2 timeout");
            }
            // 续跑阶段故意重放 page 1 尾部 20 条记录，验证 uk_rec_stage_src 去重而不误报 MULTI_CANDIDATE
            if ("c1".equals(req.cursor())) {
                List<ExternalRecord> overlap = new ArrayList<>(allExt.subList(480, 900));
                return new ExternalPageResult(overlap, "c2", true, "snap-1250");
            }
            return new ExternalPageResult(allExt.subList(900, 1250), null, false, "snap-1250");
        });

        ReconcileRunSummary incomplete = service.triggerRun(
                OP_P1, scheme.id(), "k-big-1", new TriggerRunRequest("ACC_A", WIN_START, WIN_END, false, null, null, null));
        assertEquals("INCOMPLETE", incomplete.status());
        assertEquals("INCOMPLETE_EXTERNAL", incomplete.completenessStatus());
        assertFalse(incomplete.missingOrderAllowed());
        assertEquals(500L, incomplete.externalCount());
        assertEquals(0L, incomplete.diffCount(), "抓取不完整严禁产出缺失单差异");

        attemptPhase.set(2);
        ReconcileRunSummary resumed = service.triggerRun(
                OP_P1, scheme.id(), "k-big-2",
                new TriggerRunRequest("ACC_A", WIN_START, WIN_END, false, incomplete.id(), null, null));
        assertEquals("COMPLETED", resumed.status());
        assertEquals("COMPLETE", resumed.completenessStatus());
        assertTrue(resumed.missingOrderAllowed());
        assertEquals(1250L, resumed.externalCount());

        long multiCandCount = service.listDiffs(OP_P1, resumed.id(), null, "MULTI_CANDIDATE").size();
        assertEquals(0L, multiCandCount, "重复页重读应被 uk_rec_stage_src 幂等去重，不得误判为 MULTI_CANDIDATE");
    }

    @Test
    void trustTiersAndLegacyTimeGapFailClosed() {
        // 1) MUTABLE_PAGE_NUM -> UNPROVEN_TRUST_TIER + PRELIMINARY_MISSING
        SchemeSummary mutableScheme = createPublishedScheme("P1", "方案-可变分页", "MUTABLE_PAGE_NUM", "RECEIVED_AT", "", false);
        insertLocal850("P1", "P", "", "PO-MUT-1", "SYNCED", NOW_MS - 500L, NOW_MS, "{\"total_amount\":\"10\"}");
        service.setExternalPageFetcher(req -> new ExternalPageResult(List.of(), null, false, null));

        ReconcileRunSummary mutRun = service.triggerRun(
                OP_P1, mutableScheme.id(), "k-mut-1", new TriggerRunRequest("", WIN_START, WIN_END, false, null, null, null));
        assertEquals("UNPROVEN_TRUST_TIER", mutRun.completenessStatus());
        assertFalse(mutRun.missingOrderAllowed());
        List<ReconcileDiffItem> mutDiffs = service.listDiffs(OP_P1, mutRun.id(), null, null);
        assertEquals(1, mutDiffs.size());
        assertEquals("PRELIMINARY_MISSING", mutDiffs.get(0).diffType());

        // 2) FROZEN_PAGE_NUM 未确认冻结窗口 -> UNPROVEN_TRUST_TIER
        SchemeSummary frozenUnconfirmed = createPublishedScheme("P1", "方案-未确认冻结", "FROZEN_PAGE_NUM", "RECEIVED_AT", "", false);
        ReconcileRunSummary frRun = service.triggerRun(
                OP_P1, frozenUnconfirmed.id(), "k-fr-1", new TriggerRunRequest("", WIN_START, WIN_END, false, null, null, null));
        assertEquals("UNPROVEN_TRUST_TIER", frRun.completenessStatus());
        assertFalse(frRun.missingOrderAllowed());

        // 3) received_at IS NULL 的存量订单不得回退 updated_at，须计入 legacyGapCount 并标 INCOMPLETE_LEGACY_TIME_GAP
        SchemeSummary snapScheme = createPublishedScheme("P1", "方案-存量缺时间", "SNAPSHOT_CURSOR", "RECEIVED_AT", "", false);
        insertLocal850("P1", "P", "", "PO-GAP-1", "SYNCED", null, NOW_MS - 100L, "{\"total_amount\":\"10\"}");
        ReconcileRunSummary gapRun = service.triggerRun(
                OP_P1, snapScheme.id(), "k-gap-1", new TriggerRunRequest("", WIN_START, WIN_END, false, null, null, null));
        assertEquals("INCOMPLETE_LEGACY_TIME_GAP", gapRun.completenessStatus());
        assertEquals(1L, gapRun.legacyGapCount());
        assertFalse(gapRun.missingOrderAllowed());

        // 4) PER_ACCOUNT 缺失 accountCode fail-closed 拒绝
        seedBinding("P1", "P", "ACC_X", "OMS", "EXT_X", "PER_ACCOUNT");
        assertThrows(IllegalArgumentException.class, () -> service.triggerRun(
                OP_P1, snapScheme.id(), "k-peracc-blank", new TriggerRunRequest("", WIN_START, WIN_END, false, null, null, null)));
    }

    @Test
    void ssrfBlockedPartnerIsolation404DiffResolutionIdempotencyAndJobUntouched() throws Exception {
        SchemeSummary p1Scheme = service.createScheme(
                IMP_P1, new CreateSchemeRequest("P1", "P", "方案-安全", "ORDER_850", true));
        SchemeSummary p2Scheme = service.createScheme(
                IMP_P2, new CreateSchemeRequest("P2", "P", "方案-他方", "ORDER_850", true));

        // SSRF 拦截（保存期 + 连接期）与明文密钥引用拦截
        for (String badUrl : new String[]{
                "http://example.com/api",
                "https://169.254.169.254/latest/meta-data",
                "https://10.0.0.1/internal",
                "https://metadata.google.internal/computeMetadata/v1/"}) {
            assertThrows(IllegalArgumentException.class, () -> service.createVersion(
                    IMP_P1, p1Scheme.id(),
                    new CreateVersionRequest("RECEIVED_AT", 0, "SNAPSHOT_CURSOR", false, badUrl, "", "", null, null, null)));
        }
        assertThrows(IllegalArgumentException.class, () -> service.createVersion(
                IMP_P1, p1Scheme.id(),
                new CreateVersionRequest("RECEIVED_AT", 0, "SNAPSHOT_CURSOR", false, "https://example.com/api", "MYSQL_PWD", "", null, null, null)));

        CustomReconcileService.HttpExternalPageFetcher realFetcher = new CustomReconcileService.HttpExternalPageFetcher(json);
        assertThrows(IllegalArgumentException.class, () -> realFetcher.fetch(
                new CustomReconcileService.ExternalFetchRequest(
                        "https://169.254.169.254/latest/meta-data", "", "", "P", WIN_START, WIN_END, null, 1, null)));

        var ver = service.createVersion(
                IMP_P1, p1Scheme.id(),
                new CreateVersionRequest("RECEIVED_AT", 0, "SNAPSHOT_CURSOR", false,
                        "https://reconcile.example.com/orders", "EDI_REC_SECRET_TEST", "", null,
                        List.of("order_id"), List.of("total_amount")));
        service.publishVersion(IMP_P1, p1Scheme.id(), ver.version());
        assertThrows(IllegalStateException.class, () -> service.publishVersion(IMP_P1, p1Scheme.id(), ver.version()));

        // 创建一条含差异的 dryRun 与真实 850 订单，验证处置差异不改 edi_850_job.status 且幂等/412/409 严格生效
        String jobId = insertLocal850("P1", "P", "", "PO-KEEP-SYNCED", "SYNCED", NOW_MS - 1000L, NOW_MS, "{\"total_amount\":\"50\"}");
        ReconcileRunSummary run = service.triggerRun(
                OP_P1, p1Scheme.id(), "k-res-run",
                new TriggerRunRequest("", WIN_START, WIN_END, true, null,
                        List.of(new SampleRecord(jobId, "", "PO-KEEP-SYNCED", NOW_MS - 1000L, Map.of("total_amount", "50"))),
                        List.of(new SampleRecord("e-1", "", "PO-KEEP-SYNCED", NOW_MS - 1000L, Map.of("total_amount", "60")))));
        ReconcileDiffItem diff = service.listDiffs(OP_P1, run.id(), "OPEN", null).get(0);

        withPrincipal(OP_P1, () -> {
            // 跨伙伴 404 隐藏存在性
            mvc.perform(get("/api/admin/ops/custom-reconcile/schemes/{id}", p2Scheme.id()))
                    .andExpect(status().isNotFound());

            // 确认差异并创建异常单
            mvc.perform(post("/api/admin/ops/custom-reconcile/runs/{runId}/diffs/{diffId}/resolutions", run.id(), diff.id())
                            .header("Idempotency-Key", "k-diff-1")
                            .header("If-Match", "\"1\"")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"CONFIRM_DIFF\",\"note\":\"金额差10元已核实\",\"createException\":true}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value("0000"))
                    .andExpect(jsonPath("$.data.idempotentReplay").value(false))
                    .andExpect(jsonPath("$.data.newStatus").value("CONFIRMED"))
                    .andExpect(jsonPath("$.data.version").value(2))
                    .andExpect(jsonPath("$.data.externalSend").value(false));

            // 幂等重放（旧 If-Match 仍返回 200）
            mvc.perform(post("/api/admin/ops/custom-reconcile/runs/{runId}/diffs/{diffId}/resolutions", run.id(), diff.id())
                            .header("Idempotency-Key", "k-diff-1")
                            .header("If-Match", "\"1\"")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"CONFIRM_DIFF\",\"note\":\"金额差10元已核实\",\"createException\":true}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.idempotentReplay").value(true));

            // 同键异摘要 -> 409
            mvc.perform(post("/api/admin/ops/custom-reconcile/runs/{runId}/diffs/{diffId}/resolutions", run.id(), diff.id())
                            .header("Idempotency-Key", "k-diff-1")
                            .header("If-Match", "\"2\"")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"DISMISS_DIFF\",\"note\":\"篡改\",\"createException\":false}"))
                    .andExpect(status().isConflict());

            // 新键过期 If-Match -> 412
            mvc.perform(post("/api/admin/ops/custom-reconcile/runs/{runId}/diffs/{diffId}/resolutions", run.id(), diff.id())
                            .header("Idempotency-Key", "k-diff-stale")
                            .header("If-Match", "\"1\"")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"DISMISS_DIFF\",\"note\":\"过期版本\",\"createException\":false}"))
                    .andExpect(status().isPreconditionFailed());
        });

        String jobStatus = jdbc.queryForObject("SELECT status FROM edi_850_job WHERE id=?", String.class, jobId);
        assertEquals("SYNCED", jobStatus, "确认差异绝不得篡改 edi_850_job 交付状态");
        assertNotNull(service.listDiffs(OP_P1, run.id(), "CONFIRMED", null).get(0).exceptionCaseId());

        // VIEWER 无权写操作 -> 403 / 8005
        withPrincipal(VIEWER_P1, () -> mvc.perform(post("/api/admin/ops/custom-reconcile/schemes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"partnerCode\":\"P1\",\"environment\":\"P\",\"name\":\"越权方案\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("8005")));
    }

    @Test
    void crMb4001ConcurrentDuplicateIdempotencyLeavesNoOrphanRunningRow() throws Exception {
        SchemeSummary scheme = createPublishedScheme("P1", "方案-并发幂等", "SNAPSHOT_CURSOR", "RECEIVED_AT", "", false);
        service.setExternalPageFetcher(req -> {
            try {
                Thread.sleep(60L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            return new ExternalPageResult(
                    List.of(new ExternalRecord("ext-c1", "", "PO-C1", NOW_MS - 500L, Map.of("total_amount", "10"))),
                    null, false, null);
        });

        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var startGate = new java.util.concurrent.CountDownLatch(1);
        try {
            var f1 = pool.submit(() -> {
                startGate.await();
                try {
                    return service.triggerRun(OP_P1, scheme.id(), "k-race-same",
                            new TriggerRunRequest("", WIN_START, WIN_END, false, null, null, null));
                } catch (IllegalStateException inFlight) {
                    return null;
                }
            });
            var f2 = pool.submit(() -> {
                startGate.await();
                try {
                    return service.triggerRun(OP_P1, scheme.id(), "k-race-same",
                            new TriggerRunRequest("", WIN_START, WIN_END, false, null, null, null));
                } catch (IllegalStateException inFlight) {
                    return null;
                }
            });
            startGate.countDown();
            ReconcileRunSummary r1 = f1.get(5, java.util.concurrent.TimeUnit.SECONDS);
            ReconcileRunSummary r2 = f2.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertNotNull(r1 != null ? r1 : r2);
            if (r1 != null && r2 != null) {
                assertEquals(r1.id(), r2.id());
            }
        } finally {
            pool.shutdownNow();
        }
        Integer totalRuns = jdbc.queryForObject(
                "SELECT COUNT(*) FROM edi_reconcile_run WHERE scheme_id=?", Integer.class, scheme.id());
        Integer runningRuns = jdbc.queryForObject(
                "SELECT COUNT(*) FROM edi_reconcile_run WHERE scheme_id=? AND status='RUNNING'", Integer.class, scheme.id());
        assertEquals(1, totalRuns, "并发同幂等键仅允许创建一条运行记录");
        assertEquals(0, runningRuns, "严禁遗留孤儿 RUNNING 行");
    }

    @Test
    void crMb4002FrozenPageNumResumeFailClosedAndVersionAccountLocked() {
        SchemeSummary scheme = createPublishedScheme("P1", "方案-冻结续跑", "FROZEN_PAGE_NUM", "RECEIVED_AT", "EXT_A", true);
        seedBinding("P1", "P", "ACC_A", "OMS", "EXT_A", "PER_ACCOUNT");
        ExternalRecord p1Rec = new ExternalRecord("f-1", "EXT_A", "PO-F1", NOW_MS - 500L, Map.of("total_amount", "10"));
        ExternalRecord p2Rec = new ExternalRecord("f-2", "EXT_A", "PO-F2", NOW_MS - 500L, Map.of("total_amount", "20"));
        AtomicInteger phase = new AtomicInteger(1);
        service.setExternalPageFetcher(req -> {
            if (req.pageNum() == 1) {
                return new ExternalPageResult(List.of(p1Rec), "fc1", true, "up-snap-1");
            }
            if (phase.get() == 1) {
                throw new IOException("page-2 fail");
            }
            return new ExternalPageResult(List.of(p2Rec), null, false, "up-snap-1");
        });

        ReconcileRunSummary inc = service.triggerRun(
                OP_P1, scheme.id(), "k-fr-res-1",
                new TriggerRunRequest("ACC_A", WIN_START, WIN_END, false, null, null, null));
        assertEquals("INCOMPLETE", inc.status());

        // 发布 v2 并校验续跑锁定原 v1 版本、拒绝 dryRun 与异账号
        var v2 = service.createVersion(
                IMP_P1, scheme.id(),
                new CreateVersionRequest("RECEIVED_AT", 0, "SNAPSHOT_CURSOR", false,
                        "https://reconcile.example.com/v2", "", "EXT_A", null,
                        List.of("order_id"), List.of("total_amount")));
        service.publishVersion(IMP_P1, scheme.id(), v2.version());

        assertThrows(IllegalArgumentException.class, () -> service.triggerRun(
                OP_P1, scheme.id(), "k-fr-dry",
                new TriggerRunRequest("ACC_A", WIN_START, WIN_END, true, inc.id(), null, null)));
        assertThrows(IllegalArgumentException.class, () -> service.triggerRun(
                OP_P1, scheme.id(), "k-fr-acc",
                new TriggerRunRequest("ACC_OTHER", WIN_START, WIN_END, false, inc.id(), null, null)));

        // (a) 模拟缺失冻结摘要 -> 必须 fail-closed 降级 UNPROVEN_TRUST_TIER
        jdbc.update("UPDATE edi_reconcile_checkpoint SET snapshot_token='up-snap-1' WHERE run_id=? AND side='EXTERNAL'", inc.id());
        phase.set(2);
        ReconcileRunSummary lostDigest = service.triggerRun(
                OP_P1, scheme.id(), "k-fr-lost",
                new TriggerRunRequest("ACC_A", WIN_START, WIN_END, false, inc.id(), null, null));
        assertEquals(1, lostDigest.schemeVersion(), "续跑必须锁定原 v1 版本");
        assertEquals("UNPROVEN_TRUST_TIER", lostDigest.completenessStatus());
        assertFalse(lostDigest.missingOrderAllowed());

        // (b) 使用独立的 FROZEN_PAGE_NUM 方案保留持久化 fp1: 摘要 -> 续跑重读首页校验通过后方可标记 COMPLETE
        SchemeSummary frozenSchemeB = createPublishedScheme("P1", "方案-冻结续跑校验通过", "FROZEN_PAGE_NUM", "RECEIVED_AT", "EXT_A", true);
        phase.set(1);
        ReconcileRunSummary incWithDigest = service.triggerRun(
                OP_P1, frozenSchemeB.id(), "k-fr-ok-1",
                new TriggerRunRequest("ACC_A", WIN_START, WIN_END, false, null, null, null));
        String storedSnap = jdbc.queryForObject(
                "SELECT snapshot_token FROM edi_reconcile_checkpoint WHERE run_id=? AND side='EXTERNAL'",
                String.class, incWithDigest.id());
        assertTrue(storedSnap != null && storedSnap.startsWith("fp1:"));
        // 模拟 RUNNING 并发续跑被 CAS 拒绝
        jdbc.update("UPDATE edi_reconcile_run SET status='RUNNING' WHERE id=?", incWithDigest.id());
        assertThrows(IllegalStateException.class, () -> service.triggerRun(
                OP_P1, frozenSchemeB.id(), "k-fr-conc",
                new TriggerRunRequest("ACC_A", WIN_START, WIN_END, false, incWithDigest.id(), null, null)));
        jdbc.update("UPDATE edi_reconcile_run SET status='INCOMPLETE' WHERE id=?", incWithDigest.id());

        phase.set(2);
        ReconcileRunSummary okResumed = service.triggerRun(
                OP_P1, frozenSchemeB.id(), "k-fr-ok-2",
                new TriggerRunRequest("ACC_A", WIN_START, WIN_END, false, incWithDigest.id(), null, null));
        assertEquals("COMPLETE", okResumed.completenessStatus());
        assertTrue(okResumed.missingOrderAllowed());
    }

    @Test
    void crMb4003ListSchemesUsesBatchedMaxVersionQuery() {
        SchemeSummary s0 = service.createScheme(IMP_P1, new CreateSchemeRequest("P1", "P", "方案-0版本", "ORDER_850", true));
        SchemeSummary s2 = createPublishedScheme("P1", "方案-2版本", "SNAPSHOT_CURSOR", "RECEIVED_AT", "", false);
        service.createVersion(IMP_P1, s2.id(), new CreateVersionRequest(
                "RECEIVED_AT", 0, "SNAPSHOT_CURSOR", false, "https://reconcile.example.com/v2", "", "", null,
                List.of("order_id"), List.of("total_amount")));

        Map<String, Integer> latestById = service.listSchemes(OP_P1, "P1").stream()
                .collect(Collectors.toMap(SchemeSummary::id, SchemeSummary::latestVersion));
        assertEquals(0, latestById.get(s0.id()));
        assertEquals(2, latestById.get(s2.id()));
    }

    private SchemeSummary createPublishedScheme(
            String partner, String name, String trustTier, String timeField, String accountCode, boolean frozenConfirmed) {
        SchemeSummary s = service.createScheme(
                IMP_P1, new CreateSchemeRequest(partner, "P", name, "ORDER_850", true));
        var v = service.createVersion(
                IMP_P1, s.id(),
                new CreateVersionRequest(timeField, 0, trustTier, frozenConfirmed,
                        "https://reconcile.example.com/api", "", accountCode, null,
                        List.of("order_id"), List.of("total_amount", "total_qty")));
        service.publishVersion(IMP_P1, s.id(), v.version());
        return service.getScheme(IMP_P1, s.id()).scheme();
    }

    private void seedBinding(
            String partner, String env, String localAcc, String extSys, String extAcc, String scope) {
        jdbc.update(
                "INSERT INTO edi_partner_account_binding("
                        + "id,org_id,partner_code,usage_indicator,local_account_code,external_system,external_account_code,"
                        + "po_uniqueness_scope,enabled,created_at,updated_at"
                        + ") VALUES (?,?,?,?,?,?,?,?,1,?,?)",
                "pab_" + UUID.randomUUID().toString().replace("-", ""),
                RbacModels.DEFAULT_ORG_ID, partner, env, localAcc, extSys, extAcc, scope, NOW_MS, NOW_MS);
    }

    private String insertLocal850(
            String partner, String env, String accountCode, String orderId, String status,
            Long receivedAt, long updatedAt, String bodyJson) {
        String id = sha("job-" + partner + "-" + orderId + "-" + UUID.randomUUID());
        jdbc.update(
                "INSERT INTO edi_850_job("
                        + "id,source_id,partner_code,order_id,usage_indicator,payload_hash,body_json,status,detail,"
                        + "updated_at,account_code,received_at"
                        + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                id, sha("src-" + id), partner, orderId, env, sha("hash-" + id), bodyJson, status, "OK",
                updatedAt, accountCode, receivedAt);
        return id;
    }

    private static String sha(String input) {
        return As2FileStore.hash(input.getBytes(StandardCharsets.UTF_8));
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static void withPrincipal(AdminPrincipal principal, ThrowingRunnable action) throws Exception {
        AdminPrincipalContext.set(principal);
        try {
            action.run();
        } finally {
            AdminPrincipalContext.clear();
        }
    }
}
