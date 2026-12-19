package com.yt.ai.ops;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.as2.adapter.repository.IAs2AsyncMdnRepository;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.AsyncMdnStatus;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.PendingAsyncMdn;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.ops.adapter.repository.IExceptionHubRepository;
import com.yt.ai.domain.ops.adapter.repository.IP2AiRepository;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionCase;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.ops.model.P2AiModels.RiskGateRecord;
import com.yt.ai.domain.ops.model.P2AiModels.RiskStatus;
import com.yt.ai.domain.ops.model.P2AiModels.RiskViolation;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository.Attempt;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.reconcile.adapter.repository.IDocumentReconcileRepository;
import com.yt.ai.domain.reconcile.model.ReconcileModels.IssueStatus;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssue;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssuePage;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileRuleCode;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.SourceType;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.WorkItemStatus;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository.Expected;
import com.yt.ai.governance.AuditLogService;
import com.yt.ai.governance.RbacInterceptor;
import com.yt.ai.governance.RbacService;
import com.yt.ai.infrastructure.adapter.repository.ExceptionHubRepository;
import com.yt.ai.infrastructure.dao.ExceptionHubMapper;
import com.yt.ai.infrastructure.dao.Ma1FoundationMapper;
import com.yt.ai.infrastructure.dao.OpsWorkItemMapper;
import com.yt.ai.infrastructure.dao.OpsWorkItemMapper.WorkItemRow;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.ops.OpsWorkItemService.EvidenceLayer;
import com.yt.ai.ops.OpsWorkItemService.EvidenceLayerState;
import com.yt.ai.ops.OpsWorkItemService.RebuildResult;
import com.yt.ai.ops.OpsWorkItemService.WorkItemDetail;
import com.yt.ai.ops.OpsWorkItemService.WorkItemPage;
import com.yt.ai.ops.OpsWorkItemService.WorkItemSummary;
import com.yt.ai.types.enums.RbacRole;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class Mb1OpsWorkItemTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-20T02:00:00Z");
    private static final long NOW_MS = FIXED_NOW.toEpochMilli();
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    private static final AdminPrincipal ADMIN = new AdminPrincipal(
            RbacModels.DEFAULT_ORG_ID, "E_ADMIN", "系统管理员", RbacRole.ADMIN, Set.of("*"), "SESSION");
    private static final AdminPrincipal OP_P1 = new AdminPrincipal(
            RbacModels.DEFAULT_ORG_ID, "E_OP_P1", "P1运营", RbacRole.OPERATOR, Set.of("P1"), "SESSION");
    private static final AdminPrincipal OP_P2 = new AdminPrincipal(
            RbacModels.DEFAULT_ORG_ID, "E_OP_P2", "P2运营", RbacRole.OPERATOR, Set.of("P2"), "SESSION");
    private static final AdminPrincipal EMPTY_SCOPE = new AdminPrincipal(
            RbacModels.DEFAULT_ORG_ID, "E_EMPTY", "无伙伴账号", RbacRole.VIEWER, Set.of(), "SESSION");

    private OpsWorkItemMapper mapper;
    private ExceptionHubRepository excRepo;
    private OpsWorkItemService service;

    @BeforeEach
    void setUp() {
        var ds = new DriverManagerDataSource(
                "jdbc:h2:mem:mb1_wi_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        new Ma1FoundationMapper(ds, true);
        var excMapper = new ExceptionHubMapper(ds, true);
        this.excRepo = new ExceptionHubRepository(excMapper);
        this.mapper = new OpsWorkItemMapper(ds);
        this.service = new OpsWorkItemService(mapper, FIXED_CLOCK);
        this.service.attachExceptionHubRepository(excRepo);
        this.service.attachObjectMapper(new ObjectMapper());
    }

    @Test
    void cursorPaginationAcrossTiesHasZeroDupesSkipsAndRejectsTamperedOrCrossScopeCursor() {
        List<WorkItemRow> rows = new ArrayList<>();
        // 故意构造 risk_rank、due_at（含 NULL）、first_seen_at 多重并列，验证复合游标稳定性
        for (int i = 1; i <= 5; i++) {
            rows.add(sampleRow("wi_tie_a_" + i, "P1", "src-a-" + i, 1, "OPEN", null, NOW_MS + 3600_000L, 5000L));
        }
        rows.add(sampleRow("wi_tie_null_1", "P1", "src-null-1", 1, "IN_PROGRESS", "E_OP_P1", null, 5000L));
        rows.add(sampleRow("wi_tie_null_2", "P1", "src-null-2", 1, "OPEN", null, null, 5000L));
        rows.add(sampleRow("wi_crit_1", "P1", "src-crit-1", 0, "OPEN", "E_OP_P1", NOW_MS + 1800_000L, 9000L));
        rows.add(sampleRow("wi_tie_b_1", "P1", "src-b-1", 1, "OPEN", null, NOW_MS + 3600_000L, 4000L));
        mapper.upsertBatch(rows);

        List<String> seenIds = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            WorkItemPage page = service.list(OP_P1, "all", null, null, "ACTIVE", cursor, 2);
            pages++;
            for (WorkItemSummary item : page.items()) {
                assertFalse(seenIds.contains(item.workItemId()), "游标翻页不应出现重复项: " + item.workItemId());
                seenIds.add(item.workItemId());
            }
            if (!page.hasMore()) {
                assertNull(page.nextCursor());
            } else {
                assertNotNull(page.nextCursor());
            }
            cursor = page.nextCursor();
        } while (cursor != null);

        assertEquals(9, seenIds.size());
        assertEquals(5, pages);
        assertEquals("wi_crit_1", seenIds.get(0));
        assertEquals("wi_tie_b_1", seenIds.get(1));
        assertEquals("wi_tie_a_1", seenIds.get(2));
        assertEquals("wi_tie_null_1", seenIds.get(7));
        assertEquals("wi_tie_null_2", seenIds.get(8));

        // 篡改游标、跨伙伴复用游标、跨筛选复用游标、非法分页/枚举均须拒绝
        WorkItemPage firstPage = service.list(OP_P1, "all", null, null, "ACTIVE", null, 2);
        String validCursor = firstPage.nextCursor();
        assertNotNull(validCursor);

        String tampered = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString("0|0|0|wi_crit_1|deadbeefdeadbeef".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class,
                () -> service.list(OP_P1, "all", null, null, "ACTIVE", tampered, 2));
        assertThrows(IllegalArgumentException.class,
                () -> service.list(OP_P1, "all", null, null, "ACTIVE", "not-base64!!!", 2));
        assertThrows(IllegalArgumentException.class,
                () -> service.list(OP_P2, "all", null, null, "ACTIVE", validCursor, 2));
        assertThrows(IllegalArgumentException.class,
                () -> service.list(OP_P1, "unclaimed", null, null, "ACTIVE", validCursor, 2));
        assertThrows(IllegalArgumentException.class,
                () -> service.list(OP_P1, "all", null, null, "ACTIVE", null, 0));
        assertThrows(IllegalArgumentException.class,
                () -> service.list(OP_P1, "all", null, null, "ACTIVE", null, 101));
        assertThrows(IllegalArgumentException.class,
                () -> service.list(OP_P1, "bad_view", null, null, "ACTIVE", null, 20));
        assertThrows(IllegalArgumentException.class,
                () -> service.list(OP_P1, "all", null, null, "BAD_STATUS", null, 20));
        assertThrows(IllegalArgumentException.class,
                () -> service.list(OP_P1, "all", null, "BAD_SRC", "ACTIVE", null, 20));
    }

    @Test
    void strictPartnerScopeIsolationHidesCrossPartnerExistence() {
        mapper.upsertBatch(List.of(
                sampleRow("wi_p1_mine", "P1", "p1-1", 0, "OPEN", "E_OP_P1", NOW_MS + 3600_000L, 1000L),
                sampleRow("wi_p1_free", "P1", "p1-2", 1, "IN_PROGRESS", null, NOW_MS + 100_000_000L, 1001L),
                sampleRow("wi_p1_done", "P1", "p1-3", 3, "RESOLVED", null, null, 1002L),
                sampleRow("wi_p2_secret", "P2", "p2-1", 0, "OPEN", "E_OP_P2", NOW_MS + 3600_000L, 1003L)));

        WorkItemPage p1Page = service.list(OP_P1, "all", null, null, "ACTIVE", null, 50);
        assertEquals(2, p1Page.items().size());
        assertTrue(p1Page.items().stream().allMatch(i -> "P1".equals(i.partnerCode())));
        assertEquals(1L, p1Page.counts().open());
        assertEquals(1L, p1Page.counts().inProgress());
        assertEquals(1L, p1Page.counts().mine());
        assertEquals(1L, p1Page.counts().unclaimed());
        assertEquals(1L, p1Page.counts().expiring());

        assertThrows(OpsForbiddenException.class,
                () -> service.list(OP_P1, "all", "P2", null, "ACTIVE", null, 50));

        NoSuchElementException missing = assertThrows(NoSuchElementException.class,
                () -> service.detail(OP_P1, "wi_does_not_exist", null));
        NoSuchElementException crossPartner = assertThrows(NoSuchElementException.class,
                () -> service.detail(OP_P1, "wi_p2_secret", null));
        assertEquals(missing.getMessage(), crossPartner.getMessage(), "跨伙伴与不存在须返回完全一致的 404 消息");

        WorkItemPage emptyPage = service.list(EMPTY_SCOPE, "all", null, null, "ACTIVE", null, 50);
        assertTrue(emptyPage.items().isEmpty());
        assertFalse(emptyPage.hasMore());
        assertEquals(0L, emptyPage.counts().open());
        assertThrows(NoSuchElementException.class,
                () -> service.detail(EMPTY_SCOPE, "wi_p1_mine", null));

        // mine 视图在空账号下不得匹配未认领待办
        AdminPrincipal blankAccount = new AdminPrincipal(
                RbacModels.DEFAULT_ORG_ID, "", "", RbacRole.ADMIN, Set.of("*"), "SESSION");
        assertTrue(service.list(blankAccount, "mine", null, null, "ACTIVE", null, 50).items().isEmpty());
        assertEquals(0L, service.list(blankAccount, "all", null, null, "ACTIVE", null, 50).counts().mine());
    }

    @Test
    void sevenLayerEvidenceSeparatesOmsDeliveryFromPersistenceAndNeverConflatesMdnOr997() {
        String jobIdSynced = As2FileStore.hash("job-synced-http200".getBytes(StandardCharsets.UTF_8));
        String jobIdUnconfirmed = As2FileStore.hash("job-unconfirmed".getBytes(StandardCharsets.UTF_8));
        String jobIdConfirmed = As2FileStore.hash("job-confirmed-manual".getBytes(StandardCharsets.UTF_8));
        String jobIdFalseFlag = As2FileStore.hash("job-false-flag".getBytes(StandardCharsets.UTF_8));
        String srcId = As2FileStore.hash("src-p1-850".getBytes(StandardCharsets.UTF_8));

        ExceptionCase excSynced = new ExceptionCase(
                "exc-synced", RbacModels.DEFAULT_ORG_ID, "P1", "850", "ORDER_850", jobIdSynced, "PO-1001",
                "HTTP_5XX_UPSTREAM", "ERROR", "OMS 曾返回 503 后恢复 SYNCED", ExceptionStatus.OPEN, "", "",
                NOW_MS - 10_000L, NOW_MS);
        ExceptionCase excUnconfirmed = new ExceptionCase(
                "exc-unc", RbacModels.DEFAULT_ORG_ID, "P1", "850", "ORDER_850", jobIdUnconfirmed, "PO-1002",
                "OMS_UNCONFIRMED", "CRITICAL", "OMS 请求超时结果未确认", ExceptionStatus.OPEN, "", "",
                NOW_MS - 10_000L, NOW_MS);
        ExceptionCase excConfirmed = new ExceptionCase(
                "exc-conf", RbacModels.DEFAULT_ORG_ID, "P1", "850", "ORDER_850", jobIdConfirmed, "PO-1003",
                "OMS_UNCONFIRMED", "ERROR", "已人工核对 OMS 落单", ExceptionStatus.OPEN, "", "",
                NOW_MS - 10_000L, NOW_MS);
        ExceptionCase excFalseFlag = new ExceptionCase(
                "exc-false", RbacModels.DEFAULT_ORG_ID, "P1", "850", "ORDER_850", jobIdFalseFlag, "PO-1004",
                "HTTP_5XX_UPSTREAM", "ERROR", "模拟伪造字段", ExceptionStatus.OPEN, "", "",
                NOW_MS - 10_000L, NOW_MS);
        excRepo.upsertOpen(excSynced);
        excRepo.upsertOpen(excUnconfirmed);
        excRepo.upsertOpen(excConfirmed);
        excRepo.upsertOpen(excFalseFlag);

        WorkItemRow wiSynced = service.projectException(excSynced);
        WorkItemRow wiUnconfirmed = service.projectException(excUnconfirmed);
        WorkItemRow wiConfirmed = service.projectException(excConfirmed);
        WorkItemRow wiFalseFlag = service.projectException(excFalseFlag);

        IOrder850Repository orderRepo = mock(IOrder850Repository.class);
        when(orderRepo.source(srcId)).thenReturn(new Order850Models.Source(
                srcId, "P1", "<msg-850>", "PARSED", "X12 解析成功", null, FIXED_NOW.toString()));
        when(orderRepo.job(jobIdSynced)).thenReturn(new Order850Models.Job(
                jobIdSynced, srcId, "P1", "PO-1001", "P", "hash", null, "SYNCED", "HTTP 200 OK", FIXED_NOW.toString()));
        when(orderRepo.attempts("P1", jobIdSynced)).thenReturn(List.of(
                new Attempt("att-1", "SYNCED", "HTTP 200", FIXED_NOW.toString(), FIXED_NOW.toString(), "h1", "k1")));

        when(orderRepo.job(jobIdUnconfirmed)).thenReturn(new Order850Models.Job(
                jobIdUnconfirmed, srcId, "P1", "PO-1002", "P", "hash", null, "UNCONFIRMED", "读取超时", FIXED_NOW.toString()));
        when(orderRepo.attempts("P1", jobIdUnconfirmed)).thenReturn(List.of(
                new Attempt("att-2", "UNCONFIRMED", "read timeout", FIXED_NOW.toString(), null, "h2", "k2")));

        when(orderRepo.job(jobIdConfirmed)).thenReturn(new Order850Models.Job(
                jobIdConfirmed, srcId, "P1", "PO-1003", "P", "hash", null, "SYNCED", "人工核对：OMS单号SO-9988已落单", FIXED_NOW.toString()));
        when(orderRepo.attempts("P1", jobIdConfirmed)).thenReturn(List.of(
                new Attempt("att-3", "RECONCILED_DELIVERED", "OMS单号SO-9988", FIXED_NOW.toString(), FIXED_NOW.toString(), "h3", "k3")));

        when(orderRepo.job(jobIdFalseFlag)).thenReturn(new Order850Models.Job(
                jobIdFalseFlag, srcId, "P1", "PO-1004", "P", "hash", null, "SYNCED", "confirmed_receipt=false", FIXED_NOW.toString()));
        when(orderRepo.attempts("P1", jobIdFalseFlag)).thenReturn(List.of());

        IEventIndexRepository eventRepo = mock(IEventIndexRepository.class);
        when(eventRepo.current(srcId)).thenReturn(
                "{\"partnerCode\":\"P1\",\"status\":\"SENT\",\"eventTime\":" + NOW_MS + "}");

        IAs2AsyncMdnRepository mdnRepo = mock(IAs2AsyncMdnRepository.class);
        when(mdnRepo.findByEventId(srcId)).thenReturn(Optional.of(new PendingAsyncMdn(
                "mdn-1", RbacModels.DEFAULT_ORG_ID, "P1", srcId, "850", jobIdSynced, "<msg-850>",
                "mic-1", true, NOW_MS + 60_000L, AsyncMdnStatus.MDN_VERIFIED, "rcpt-1", "processed", "MDN 验签通过",
                NOW_MS - 5000L, NOW_MS)));

        IX12ProtocolRepository x12Repo = mock(IX12ProtocolRepository.class);
        when(x12Repo.forEvents(List.of(srcId))).thenReturn(List.of(new Expected(
                "ack-1", "P1", srcId, "PO", "0001", "P", "WAITING_997", "等待伙伴 997", NOW_MS + 60_000L, NOW_MS, null)));

        IDocumentReconcileRepository recRepo = mock(IDocumentReconcileRepository.class);
        when(recRepo.openIssuesForOrders(anyString(), any())).thenReturn(List.of());

        service.attachOrder850Repository(orderRepo);
        service.attachEventIndexRepository(eventRepo);
        service.attachAs2AsyncMdnRepository(mdnRepo);
        service.attachX12ProtocolRepository(x12Repo);
        service.attachDocumentReconcileRepository(recRepo);

        // 场景 A：HTTP 200 / SYNCED + MDN_VERIFIED + WAITING_997 -> OMS_DELIVERY=VERIFIED 且 OMS_PERSISTENCE=MISSING
        WorkItemDetail detailSynced = service.detail(OP_P1, wiSynced.workItemId(), "att-1");
        assertEquals(
                OpsWorkItemService.EVIDENCE_LAYER_ORDER,
                detailSynced.evidenceLayers().stream().map(EvidenceLayer::layer).toList());
        Map<String, EvidenceLayer> byLayer = detailSynced.evidenceLayers().stream()
                .collect(Collectors.toMap(EvidenceLayer::layer, Function.identity()));
        assertEquals(EvidenceLayerState.VERIFIED, byLayer.get("AS2_TRANSPORT").state());
        assertEquals(EvidenceLayerState.VERIFIED, byLayer.get("MDN").state());
        assertEquals(EvidenceLayerState.VERIFIED, byLayer.get("X12_PARSE").state());
        assertEquals(EvidenceLayerState.PENDING, byLayer.get("ACK_997").state(), "MDN 已验证绝不能冒充 997");
        assertEquals(EvidenceLayerState.VERIFIED, byLayer.get("OMS_DELIVERY").state());
        assertEquals(EvidenceLayerState.MISSING, byLayer.get("OMS_PERSISTENCE").state(), "HTTP 200 / SYNCED 绝不能冒充 OMS 已落单");
        assertEquals("att-1", detailSynced.attemptId());
        assertTrue(detailSynced.allowedActions().stream()
                .anyMatch(a -> "#/order-sync?partner=P1&query=PO-1001".equals(a.href())));
        assertTrue(detailSynced.allowedActions().stream()
                .anyMatch(a -> "#/exceptions?id=exc-synced".equals(a.href())));

        // 场景 B：UNCONFIRMED -> OMS_DELIVERY=PENDING 且 OMS_PERSISTENCE=MISSING
        WorkItemDetail detailUnc = service.detail(OP_P1, wiUnconfirmed.workItemId(), null);
        Map<String, EvidenceLayer> uncLayers = detailUnc.evidenceLayers().stream()
                .collect(Collectors.toMap(EvidenceLayer::layer, Function.identity()));
        assertEquals(EvidenceLayerState.PENDING, uncLayers.get("OMS_DELIVERY").state());
        assertEquals(EvidenceLayerState.MISSING, uncLayers.get("OMS_PERSISTENCE").state());

        // 场景 C：存在 RECONCILED_DELIVERED 人工核对证据 -> OMS_PERSISTENCE=VERIFIED
        WorkItemDetail detailConf = service.detail(OP_P1, wiConfirmed.workItemId(), null);
        Map<String, EvidenceLayer> confLayers = detailConf.evidenceLayers().stream()
                .collect(Collectors.toMap(EvidenceLayer::layer, Function.identity()));
        assertEquals(EvidenceLayerState.VERIFIED, confLayers.get("OMS_DELIVERY").state());
        assertEquals(EvidenceLayerState.VERIFIED, confLayers.get("OMS_PERSISTENCE").state());

        // 场景 D：自由文本关键字（含否定/伪造/裸 confirmed_receipt=true）均不得冒充权威落单回执
        for (String untrustedDetail : List.of(
                "confirmed_receipt=false",
                "confirmed_receipt=0",
                "confirmed_receipt: false",
                "missing confirmed_receipt",
                "no OMS_PERSISTENCE_CONFIRMED",
                "oms_order_id=null",
                "confirmed_receipt=true")) {
            when(orderRepo.job(jobIdFalseFlag)).thenReturn(new Order850Models.Job(
                    jobIdFalseFlag, srcId, "P1", "PO-1004", "P", "hash", null, "SYNCED", untrustedDetail, FIXED_NOW.toString()));
            when(orderRepo.attempts("P1", jobIdFalseFlag)).thenReturn(List.of());
            WorkItemDetail detailUntrusted = service.detail(OP_P1, wiFalseFlag.workItemId(), null);
            Map<String, EvidenceLayer> untrustedLayers = detailUntrusted.evidenceLayers().stream()
                    .collect(Collectors.toMap(EvidenceLayer::layer, Function.identity()));
            assertEquals(
                    EvidenceLayerState.MISSING,
                    untrustedLayers.get("OMS_PERSISTENCE").state(),
                    "自由文本不得误标 VERIFIED: " + untrustedDetail);
        }

        // 场景 E：RECONCILE_DIFF 深链必须指向已挂载的 #/exceptions?tab=reconcile&partner=... 路由
        WorkItemRow wiRec = mapper.upsert(new WorkItemRow(
                "wi_rec_1", RbacModels.DEFAULT_ORG_ID, "P1", "PROD", SourceType.RECONCILE_DIFF.name(),
                "rec-deeplink-1", "PO-9001", "850", 1, WorkItemStatus.OPEN.name(), null, null,
                NOW_MS, NOW_MS, 0L, "对账差异待核销", NOW_MS));
        WorkItemDetail recDetail = service.detail(OP_P1, wiRec.workItemId(), null);
        assertTrue(recDetail.allowedActions().stream()
                .anyMatch(a -> "OPEN_RECONCILE".equals(a.action())
                        && "#/exceptions?tab=reconcile&partner=P1".equals(a.href())));
    }

    @Test
    void rebuildIdempotencyAndExceptionHubProjectionSync() {
        assertThrows(OpsForbiddenException.class, () -> service.rebuildFromSources(OP_P1));

        ExceptionHubService hub = new ExceptionHubService(excRepo, mock(AlertDispatchService.class), FIXED_CLOCK);
        hub.attachWorkItems(service);

        var created = hub.recordFailure("P1", "850", "ORDER_850", "job-sync-1", "PO-2001", "503", "downstream busy");
        WorkItemPage active = service.list(OP_P1, "all", null, null, "ACTIVE", null, 50);
        assertEquals(1, active.items().size());
        String projectedId = active.items().get(0).workItemId();
        long originalFirstSeen = active.items().get(0).firstSeenAt();
        assertEquals("OPEN", active.items().get(0).status());

        hub.updateCase(OP_P1, created.item().id(), ExceptionStatus.IN_PROGRESS, "E_OP_P1", "正在核对");
        WorkItemPage inProgress = service.list(OP_P1, "mine", null, null, "ACTIVE", null, 50);
        assertEquals(1, inProgress.items().size());
        assertEquals("IN_PROGRESS", inProgress.items().get(0).status());
        assertEquals("E_OP_P1", inProgress.items().get(0).assignee());

        hub.updateCase(OP_P1, created.item().id(), ExceptionStatus.RESOLVED, "E_OP_P1", "已确认恢复");
        assertTrue(service.list(OP_P1, "all", null, null, "ACTIVE", null, 50).items().isEmpty());
        WorkItemPage resolved = service.list(OP_P1, "all", null, null, "RESOLVED", null, 50);
        assertEquals(1, resolved.items().size());
        assertNull(resolved.items().get(0).dueAt());

        // 挂载风控闸门与对账差异源后重复执行两次 rebuild，验证幂等且不破坏 workItemId / firstSeenAt
        IP2AiRepository p2Repo = mock(IP2AiRepository.class);
        when(p2Repo.listRiskGates(RbacModels.DEFAULT_ORG_ID, null, null, Set.of("*"), 500)).thenReturn(List.of(
                new RiskGateRecord("rg-1", RbacModels.DEFAULT_ORG_ID, "job-risk-1", "P1", "PO-3001",
                        RiskStatus.BLOCKED, List.of(new RiskViolation("PRICE_SPIKE", "HIGH", "单价偏离基线", "PO1-1")),
                        "", "", "", NOW_MS - 20_000L, null)));
        IDocumentReconcileRepository recRepo = mock(IDocumentReconcileRepository.class);
        when(recRepo.pageIssues(any())).thenReturn(new ReconcileIssuePage(
                List.of(new ReconcileIssue("rec-1", RbacModels.DEFAULT_ORG_ID, "P2", "PO-4001", "P",
                        ReconcileRuleCode.X12_997_OVERDUE_OR_REJECTED, "CRITICAL", IssueStatus.OPEN,
                        "850", "src-r1", "", "预期997", "超时未回", "detail", "", NOW_MS - 30_000L, NOW_MS, null)),
                1L, 1, 100, Map.of()));
        service.attachP2AiRepository(p2Repo);
        service.attachDocumentReconcileRepository(recRepo);

        RebuildResult first = service.rebuildFromSources(ADMIN);
        RebuildResult second = service.rebuildFromSources(ADMIN);
        assertEquals(3, first.scanned());
        assertEquals(3, second.scanned());

        WorkItemPage allAdmin = service.list(ADMIN, "all", null, null, "ALL", null, 50);
        assertEquals(3, allAdmin.items().size());
        WorkItemRow excRow = mapper.findById(RbacModels.DEFAULT_ORG_ID, projectedId).orElseThrow();
        assertEquals(originalFirstSeen, excRow.firstSeenAt());
        assertEquals(WorkItemStatus.RESOLVED.name(), excRow.status());
    }

    @Test
    void missingSourceAndReadFailureDegradeGracefullyToUnavailable() {
        String excId = "exc-degrade";
        ExceptionCase exc = new ExceptionCase(
                excId, RbacModels.DEFAULT_ORG_ID, "P1", "850", "ORDER_850",
                As2FileStore.hash("job-fail".getBytes(StandardCharsets.UTF_8)), "PO-5001",
                "HTTP_5XX_UPSTREAM", "ERROR", "读取故障降级测试", ExceptionStatus.OPEN, "", "", NOW_MS, NOW_MS);
        excRepo.upsertOpen(exc);
        WorkItemRow wi = service.projectException(exc);

        IOrder850Repository brokenOrder = mock(IOrder850Repository.class);
        when(brokenOrder.job(anyString())).thenThrow(new RuntimeException("db timeout"));
        IDocumentReconcileRepository brokenRec = mock(IDocumentReconcileRepository.class);
        when(brokenRec.openIssuesForOrders(anyString(), any())).thenThrow(new RuntimeException("reconcile down"));
        IAs2AsyncMdnRepository brokenMdn = mock(IAs2AsyncMdnRepository.class);
        when(brokenMdn.findByEventId(anyString())).thenThrow(new RuntimeException("mdn down"));

        service.attachOrder850Repository(brokenOrder);
        service.attachDocumentReconcileRepository(brokenRec);
        service.attachAs2AsyncMdnRepository(brokenMdn);

        WorkItemDetail detail = service.detail(OP_P1, wi.workItemId(), null);
        assertEquals(7, detail.evidenceLayers().size());
        Map<String, EvidenceLayer> byLayer = detail.evidenceLayers().stream()
                .collect(Collectors.toMap(EvidenceLayer::layer, Function.identity()));
        assertEquals(EvidenceLayerState.UNAVAILABLE, byLayer.get("OMS_DELIVERY").state());
        assertEquals(EvidenceLayerState.UNAVAILABLE, byLayer.get("OMS_PERSISTENCE").state());
        assertEquals(EvidenceLayerState.UNAVAILABLE, byLayer.get("RECONCILIATION").state());
        assertTrue(detail.missingSources().contains("order850"));
        assertTrue(detail.missingSources().contains("reconcile"));
    }

    @Test
    void controllerEnvelopeAndRbacInterceptorEnforcePermissions() throws Exception {
        mapper.upsert(sampleRow("wi_p2_only", "P2", "p2-ctl-1", 0, "OPEN", null, NOW_MS + 3600_000L, 1000L));
        RbacService rbac = mock(RbacService.class);
        when(rbac.localDevPrincipal()).thenReturn(OP_P1);
        AuditLogService audit = mock(AuditLogService.class);
        RbacInterceptor interceptor = new RbacInterceptor(audit);

        MockMvc mvc = MockMvcBuilders.standaloneSetup(new OpsWorkItemController(service, rbac))
                .setControllerAdvice(new OpsControllerAdvice())
                .addInterceptors(interceptor)
                .build();

        AdminPrincipalContext.set(OP_P1);
        try {
            mvc.perform(get("/api/admin/ops/work-items").param("limit", "20"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value("0000"))
                    .andExpect(jsonPath("$.data.items").isArray())
                    .andExpect(jsonPath("$.data.items.length()").value(0));

            mvc.perform(get("/api/admin/ops/work-items/wi_p2_only"))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.info").value("待办不存在"));

            mvc.perform(get("/api/admin/ops/work-items").param("cursor", "bad!!!"))
                    .andExpect(status().isBadRequest());

            mvc.perform(post("/api/admin/ops/work-items/rebuild"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("8005"));
        } finally {
            AdminPrincipalContext.clear();
        }

        AdminPrincipalContext.set(ADMIN);
        try {
            mvc.perform(post("/api/admin/ops/work-items/rebuild"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value("0000"))
                    .andExpect(jsonPath("$.data.sources[0]").value("edi_exception_case"));
        } finally {
            AdminPrincipalContext.clear();
        }
    }

    private static WorkItemRow sampleRow(
            String workItemId,
            String partner,
            String sourceId,
            int riskRank,
            String status,
            String assignee,
            Long dueAt,
            long firstSeenAt) {
        return new WorkItemRow(
                workItemId,
                RbacModels.DEFAULT_ORG_ID,
                partner,
                "P",
                SourceType.EXCEPTION.name(),
                sourceId,
                "PO-" + sourceId,
                "850",
                riskRank,
                status,
                assignee,
                dueAt,
                firstSeenAt,
                NOW_MS,
                NOW_MS,
                "测试待办 " + workItemId,
                NOW_MS);
    }
}
