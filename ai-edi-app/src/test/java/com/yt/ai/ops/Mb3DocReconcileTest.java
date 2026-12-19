package com.yt.ai.ops;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.domain.reconcile.model.ReconcileModels.IssueStatus;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssue;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileRuleCode;
import com.yt.ai.infrastructure.adapter.repository.DocumentReconcileRepository;
import com.yt.ai.infrastructure.adapter.repository.Order850Repository;
import com.yt.ai.infrastructure.dao.DocumentReconcileMapper;
import com.yt.ai.infrastructure.dao.Ma1FoundationMapper;
import com.yt.ai.infrastructure.dao.OpsCommandMapper;
import com.yt.ai.infrastructure.dao.Order850Mapper;
import com.yt.ai.infrastructure.dao.SchemaGuard;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class Mb3DocReconcileTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static DriverManagerDataSource newH2() {
        return new DriverManagerDataSource(
                "jdbc:h2:mem:mb3_" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
    }

    private static void insertOrder(JdbcTemplate jdbc, String id, String partner, String po, String usage, Long receivedAt, long updatedAt) {
        jdbc.update(
                "INSERT INTO edi_850_job(id, source_id, partner_code, order_id, usage_indicator, payload_hash, body_json, status, detail, received_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, '{}', 'SYNCED', 'ok', ?, ?)",
                id, "src-" + id, partner, po, usage, "h-" + id, receivedAt, updatedAt);
    }

    @Test
    void scansAndReportsAll650OrdersWithout500CapAndIncrementsRevision() throws Exception {
        var ds = newH2();
        var jdbc = new JdbcTemplate(ds);
        var orderMapper = new Order850Mapper(ds, JSON, true);
        var orderRepo = new Order850Repository(orderMapper);
        var recMapper = new DocumentReconcileMapper(ds, JSON, true);
        var recRepo = new DocumentReconcileRepository(recMapper);

        Instant now = Instant.parse("2026-12-20T02:00:00Z");
        long nowMs = now.toEpochMilli();
        long baseRecv = nowMs - 6L * 3_600_000L;
        for (int i = 0; i < 650; i++) {
            insertOrder(jdbc, String.format("job-%04d", i), "P1", String.format("PO-%04d", i), "P", baseRecv + i * 1000L, nowMs);
        }

        IOrder855Repository order855 = mock(IOrder855Repository.class);
        IOrder856Repository order856 = mock(IOrder856Repository.class);
        IInvoice810Repository invoice810 = mock(IInvoice810Repository.class);
        when(order855.forOrders(anyList())).thenReturn(List.of());
        when(order856.forOrders(anyList())).thenReturn(List.of());
        when(invoice810.forOrders(anyList())).thenReturn(List.of());

        var service = new DocumentReconcileService(
                recRepo, orderRepo, order855, order856, invoice810, null, null, null, JSON, Clock.fixed(now, ZoneOffset.UTC));

        var scan = service.runScan();
        assertEquals(650, scan.scannedOrders());
        assertEquals("COMPLETE", scan.coverageStatus());
        assertEquals(0L, scan.legacyNullReceivedAtCount());
        assertFalse(scan.pausedAtBudget());

        var report1 = service.generateDailyReport();
        assertEquals(650, report1.totalOrders());
        JsonNode m1 = JSON.readTree(report1.metricsJson());
        assertEquals(1, m1.path("revision").asInt());
        assertEquals("COMPLETE", m1.path("coverageStatus").asText());
        assertFalse(m1.path("truncated").asBoolean());

        var report2 = service.generateDailyReport();
        assertEquals(650, report2.totalOrders());
        JsonNode m2 = JSON.readTree(report2.metricsJson());
        assertEquals(2, m2.path("revision").asInt());
        assertTrue(report2.summaryText().contains("修订 #2"));
    }

    @Test
    void checkpointPauseDoesNotAutoResolveUnevaluatedIssuesAndResumesCleanly() {
        var ds = newH2();
        var jdbc = new JdbcTemplate(ds);
        var orderRepo = new Order850Repository(new Order850Mapper(ds, JSON, true));
        var recRepo = new DocumentReconcileRepository(new DocumentReconcileMapper(ds, JSON, true));

        Instant now = Instant.parse("2026-12-20T02:00:00Z");
        long nowMs = now.toEpochMilli();
        long baseRecv = nowMs - 48L * 3_600_000L;
        for (int i = 0; i < 650; i++) {
            insertOrder(jdbc, String.format("ck-%04d", i), "P1", String.format("PO-CK-%04d", i), "P", baseRecv + i * 1000L, nowMs);
        }

        // 在第 600 单预先写入一条 OPEN 差异，暂停在 250 时不得被误自动核销
        String lateOrderId = "ck-0600";
        recRepo.upsertOpenIssue(new ReconcileIssue(
                "issue-late", RbacModels.DEFAULT_ORG_ID, "P1", "PO-CK-0600", "P",
                ReconcileRuleCode.ACK855_OVERDUE, "WARN", IssueStatus.OPEN,
                "850", lateOrderId, "", "24h", "none", "overdue", "", nowMs - 1000L, nowMs - 1000L, null));

        // 预先写入一条 997 异常，暂停时也不得被误自动核销
        jdbc.update(
                "INSERT INTO edi_x12_ack_expected(id, partner_code, event_id, functional_id, group_control, usage_indicator, status, detail, due_at, updated_at) "
                        + "VALUES ('ack-already-ok', 'P1', 'ev-ok', 'PO', '1', 'P', 'ACK_RECEIVED', 'ok', ?, ?)",
                nowMs - 5000L, nowMs - 1000L);
        recRepo.upsertOpenIssue(new ReconcileIssue(
                "issue-997-open", RbacModels.DEFAULT_ORG_ID, "P1", "", "P",
                ReconcileRuleCode.X12_997_OVERDUE_OR_REJECTED, "CRITICAL", IssueStatus.OPEN,
                "997", "ack-already-ok", "ev-ok", "ACK_RECEIVED", "ACK_TIMEOUT", "timeout", "", nowMs - 2000L, nowMs - 2000L, null));

        IOrder855Repository order855 = mock(IOrder855Repository.class);
        IOrder856Repository order856 = mock(IOrder856Repository.class);
        IInvoice810Repository invoice810 = mock(IInvoice810Repository.class);
        when(order855.forOrders(anyList())).thenReturn(List.of());
        when(order856.forOrders(anyList())).thenReturn(List.of());
        when(invoice810.forOrders(anyList())).thenReturn(List.of());

        var service = new DocumentReconcileService(
                recRepo, orderRepo, order855, order856, invoice810, null, null, null, JSON, Clock.fixed(now, ZoneOffset.UTC));

        // 第一轮预算 250：暂停并保留 checkpoint
        var run1 = service.runScan(250);
        assertEquals(250, run1.scannedOrders());
        assertTrue(run1.pausedAtBudget());
        assertEquals("PARTIAL_CHECKPOINT", run1.coverageStatus());
        var ckpt1 = recRepo.findCheckpoint("doc-reconcile-scan:default").orElseThrow();
        assertEquals("PAUSED", ckpt1.status());
        assertEquals(250L, ckpt1.processedOrders());
        assertEquals("ck-0249", ckpt1.cursorId());
        assertEquals(IssueStatus.OPEN, recRepo.findIssue(RbacModels.DEFAULT_ORG_ID, "issue-late").orElseThrow().status());
        assertEquals(IssueStatus.OPEN, recRepo.findIssue(RbacModels.DEFAULT_ORG_ID, "issue-997-open").orElseThrow().status());

        // 第二轮恢复：扫描剩余 400 单（无漏无重），完成并收口 997 差异
        var run2 = service.runScan(500);
        assertEquals(400, run2.scannedOrders());
        assertFalse(run2.pausedAtBudget());
        assertEquals("COMPLETE", run2.coverageStatus());
        var ckpt2 = recRepo.findCheckpoint("doc-reconcile-scan:default").orElseThrow();
        assertEquals("COMPLETE", ckpt2.status());
        assertNull(ckpt2.cursorReceivedAt());
        assertEquals(IssueStatus.RESOLVED, recRepo.findIssue(RbacModels.DEFAULT_ORG_ID, "issue-997-open").orElseThrow().status());
    }

    @Test
    void legacyNullReceivedAtReportedHonestlyWithoutSubstitutingUpdatedAt() throws Exception {
        var ds = newH2();
        var jdbc = new JdbcTemplate(ds);
        var orderRepo = new Order850Repository(new Order850Mapper(ds, JSON, true));
        var recRepo = new DocumentReconcileRepository(new DocumentReconcileMapper(ds, JSON, true));

        Instant now = Instant.parse("2026-12-20T02:00:00Z");
        long nowMs = now.toEpochMilli();
        insertOrder(jdbc, "modern-1", "P1", "PO-MOD", "P", nowMs - 3600_000L, nowMs);
        // 存量 received_at = NULL，即使 updated_at 在窗口内也绝不能被冒充入窗
        insertOrder(jdbc, "legacy-1", "P1", "PO-LEG", "P", null, nowMs);

        IOrder855Repository order855 = mock(IOrder855Repository.class);
        IOrder856Repository order856 = mock(IOrder856Repository.class);
        IInvoice810Repository invoice810 = mock(IInvoice810Repository.class);
        when(order855.forOrders(anyList())).thenReturn(List.of());
        when(order856.forOrders(anyList())).thenReturn(List.of());
        when(invoice810.forOrders(anyList())).thenReturn(List.of());

        var service = new DocumentReconcileService(
                recRepo, orderRepo, order855, order856, invoice810, null, null, null, JSON, Clock.fixed(now, ZoneOffset.UTC));

        var scan = service.runScan();
        assertEquals(1, scan.scannedOrders());
        assertEquals(1L, scan.legacyNullReceivedAtCount());
        assertEquals("INCOMPLETE_LEGACY_TIME_GAP", scan.coverageStatus());

        var report = service.generateDailyReport();
        assertEquals(1, report.totalOrders());
        assertTrue(report.summaryText().contains("存在历史时间缺口"));
        JsonNode m = JSON.readTree(report.metricsJson());
        assertEquals("INCOMPLETE_LEGACY_TIME_GAP", m.path("coverageStatus").asText());
        assertEquals(1L, m.path("legacyNullReceivedAtCount").asLong());
    }

    @Test
    void scansAll250997AnomaliesAndBatchAutoResolvesStale() {
        var ds = newH2();
        var jdbc = new JdbcTemplate(ds);
        var orderRepo = new Order850Repository(new Order850Mapper(ds, JSON, true));
        var recRepo = new DocumentReconcileRepository(new DocumentReconcileMapper(ds, JSON, true));

        Instant now = Instant.parse("2026-12-20T02:00:00Z");
        long nowMs = now.toEpochMilli();
        for (int i = 0; i < 250; i++) {
            jdbc.update(
                    "INSERT INTO edi_x12_ack_expected(id, partner_code, event_id, functional_id, group_control, usage_indicator, status, detail, due_at, updated_at) "
                            + "VALUES (?, 'P1', ?, 'PO', ?, 'P', 'ACK_TIMEOUT', 'timeout', ?, ?)",
                    String.format("ack-%03d", i),
                    String.format("ev-%03d", i),
                    String.valueOf(i),
                    nowMs - 10_000L,
                    nowMs - 5_000L + i);
        }

        IOrder855Repository order855 = mock(IOrder855Repository.class);
        IOrder856Repository order856 = mock(IOrder856Repository.class);
        IInvoice810Repository invoice810 = mock(IInvoice810Repository.class);
        when(order855.forOrders(anyList())).thenReturn(List.of());
        when(order856.forOrders(anyList())).thenReturn(List.of());
        when(invoice810.forOrders(anyList())).thenReturn(List.of());

        var service = new DocumentReconcileService(
                recRepo, orderRepo, order855, order856, invoice810, null, null, null, JSON, Clock.fixed(now, ZoneOffset.UTC));

        var scan1 = service.runScan();
        assertEquals(250, scan1.scanned997());
        assertEquals(250, scan1.openedIssues());

        // 将前 20 条更新为 ACK_RECEIVED，验证批量 IN autoResolveStale 全部核销
        jdbc.update("UPDATE edi_x12_ack_expected SET status='ACK_RECEIVED' WHERE id < 'ack-020'");
        var scan2 = service.runScan();
        assertEquals(230, scan2.scanned997());
        assertEquals(20, scan2.autoResolvedIssues());
    }

    @Test
    void receivedJobsIsolatesTestAndProductionUsageIndicator() {
        var ds = newH2();
        var jdbc = new JdbcTemplate(ds);
        var orderRepo = new Order850Repository(new Order850Mapper(ds, JSON, true));

        long t = 1_000_000L;
        insertOrder(jdbc, "job-t", "P1", "PO-SHARED", "T", t, t);
        insertOrder(jdbc, "job-p", "P1", "PO-SHARED", "P", t, t);
        jdbc.update(
                "INSERT INTO edi_as2_event_index(id, partner_code, direction, message_id, payload_hash, status, event_time, doc_types, event_json) "
                        + "VALUES ('ev-t', 'P1', 'IN', 'm-t', 'h-t', 'RECEIVED', ?, '850', '{\"usageIndicator\":\"T\"}')",
                t);
        jdbc.update("INSERT INTO edi_event_order_link(event_id, partner_code, order_id) VALUES ('ev-t', 'P1', 'PO-SHARED')");

        var page = orderRepo.receivedJobs("P1", t - 1000L, t + 1000L, null, 1, 20);
        assertEquals(1, page.total());
        assertEquals("job-t", page.items().get(0).id());
    }

    @Test
    void crMb2001CasUpdateWorkItemRejectsAlreadyResolvedWorkItem() {
        var ds = newH2();
        new Ma1FoundationMapper(ds, true);
        var jdbc = new JdbcTemplate(ds);
        var cmdMapper = new OpsCommandMapper(ds);

        jdbc.update(
                "INSERT INTO edi_ops_work_item (work_item_id, org_id, partner_code, environment, source_type, source_id, "
                        + "business_ref, doc_type, risk_rank, status, assignee, due_at, first_seen_at, last_evidence_at, "
                        + "source_version, summary, updated_at) "
                        + "VALUES ('wi-1', 'default', 'P1', 'P', 'EXCEPTION', 'src-1', 'PO-1', '850', 1, 'RESOLVED', 'op', NULL, 100, 100, 3, 'done', 100)");

        int updated = cmdMapper.casUpdateWorkItem("default", "wi-1", 3L, "IGNORED", "op2", null, 200L);
        assertEquals(0, updated, "CR-MB2-001: 已关闭待办即使 source_version 匹配也不得再次被 casUpdateWorkItem 改写");
        assertEquals("RESOLVED", jdbc.queryForObject("SELECT status FROM edi_ops_work_item WHERE work_item_id='wi-1'", String.class));
        assertEquals(3L, jdbc.queryForObject("SELECT source_version FROM edi_ops_work_item WHERE work_item_id='wi-1'", Long.class));

        assertTrue(SchemaGuard.REQUIRED_TABLES.contains("edi_doc_reconcile_checkpoint"));
    }

    @Test
    void crMb3001InsertJobPopulatesImmutableReceivedAtForScanAndDailyReport() {
        var ds = newH2();
        var jdbc = new JdbcTemplate(ds);
        var orderMapper = new Order850Mapper(ds, JSON, true);
        var orderRepo = new Order850Repository(orderMapper);
        var recRepo = new DocumentReconcileRepository(new DocumentReconcileMapper(ds, JSON, true));

        Instant received = Instant.parse("2026-12-20T01:00:00Z");
        Instant now = Instant.parse("2026-12-20T02:00:00Z");
        com.yt.ai.domain.order.model.Order850Models.Job job = new com.yt.ai.domain.order.model.Order850Models.Job(
                "prod-job-1", "src-prod-1", "P1", "PO-PROD-1", "P", "hash-prod-1",
                JSON.createObjectNode(), "READY", "ready", received.toString());
        assertTrue(orderRepo.insertJob(job));
        assertEquals(received.toEpochMilli(),
                jdbc.queryForObject("SELECT received_at FROM edi_850_job WHERE id='prod-job-1'", Long.class));

        // 模拟后续推进状态与 updated_at，验证 received_at 保持不可变
        long laterMs = now.toEpochMilli() + 60_000L;
        orderRepo.claimJobs(List.of(job), "owner-1", 60_000L);
        orderMapper.finishOwnedJob("prod-job-1", "owner-1", "SYNCED", "done", laterMs);
        assertEquals(received.toEpochMilli(),
                jdbc.queryForObject("SELECT received_at FROM edi_850_job WHERE id='prod-job-1'", Long.class),
                "received_at 必须保持首次插入值，不得被后续 UPDATE 改写");
        assertEquals(laterMs,
                jdbc.queryForObject("SELECT updated_at FROM edi_850_job WHERE id='prod-job-1'", Long.class));

        IOrder855Repository order855 = mock(IOrder855Repository.class);
        IOrder856Repository order856 = mock(IOrder856Repository.class);
        IInvoice810Repository invoice810 = mock(IInvoice810Repository.class);
        when(order855.forOrders(anyList())).thenReturn(List.of());
        when(order856.forOrders(anyList())).thenReturn(List.of());
        when(invoice810.forOrders(anyList())).thenReturn(List.of());

        var service = new DocumentReconcileService(
                recRepo, orderRepo, order855, order856, invoice810, null, null, null, JSON, Clock.fixed(now, ZoneOffset.UTC));
        var scan = service.runScan();
        assertEquals(1, scan.scannedOrders());
        assertEquals(0L, scan.legacyNullReceivedAtCount());
        assertEquals("COMPLETE", scan.coverageStatus());

        var report = service.generateDailyReport();
        assertEquals(1, report.totalOrders());
    }
}
