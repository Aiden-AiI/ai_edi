package com.yt.ai.ops;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository.ConfirmationState;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository.ShipmentReceiptState;
import com.yt.ai.domain.reconcile.model.ReconcileModels.IssueStatus;
import com.yt.ai.domain.reconcile.model.ReconcileModels.OrderBadge;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileRuleCode;
import com.yt.ai.infrastructure.adapter.repository.DocumentReconcileRepository;
import com.yt.ai.infrastructure.dao.DocumentReconcileMapper;
import com.yt.ai.types.enums.RbacRole;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class DocumentReconcileServiceTest {

    private static final String SOURCE_XML_PO1 = """
            <X12>
              <ST><ST01>850</ST01></ST>
              <BEG><BEG03>PO-9001</BEG03></BEG>
              <PO1Loop>
                <PO1>
                  <PO101>1</PO101>
                  <PO102>10</PO102>
                  <PO103>EA</PO103>
                  <PO104>25.00</PO104>
                  <PO106>BP</PO106>
                  <PO107>SKU-1</PO107>
                </PO1>
              </PO1Loop>
            </X12>
            """;

    private static final String X12_856_OVERSHIP =
            "ISA*00*          *00*          *ZZ*SELF           *ZZ*PARTNER        *260101*1200*U*00401*000000001*0*P*>~"
                    + "GS*SH*SELF*PARTNER*20260101*1200*1*X*004010~"
                    + "ST*856*0001~"
                    + "BSN*00*ASN-9001*20260101*1200~"
                    + "HL*1**S~"
                    + "HL*2*1*O~"
                    + "PRF*PO-9001~"
                    + "HL*3*2*P~"
                    + "HL*4*3*I~"
                    + "LIN**BP*SKU-1~"
                    + "SN1**12*EA~"
                    + "SE*10*0001~GE*1*1~IEA*1*000000001~";

    @Test
    void detectsAllFiveRulesAutoResolvesAndGeneratesDailyReport() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:reconcile_" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.execute("""
                CREATE TABLE edi_x12_ack_expected (
                    id VARCHAR(64) PRIMARY KEY,
                    partner_code VARCHAR(64) NOT NULL,
                    event_id VARCHAR(64) NOT NULL,
                    functional_id VARCHAR(8) NOT NULL,
                    group_control VARCHAR(32) NOT NULL,
                    usage_indicator VARCHAR(1) NOT NULL,
                    status VARCHAR(32) NOT NULL,
                    detail LONGTEXT,
                    due_at BIGINT NOT NULL,
                    updated_at BIGINT NOT NULL
                )
                """);

        ObjectMapper json = new ObjectMapper();
        DocumentReconcileMapper mapper = new DocumentReconcileMapper(ds, json, true);
        DocumentReconcileRepository repo = new DocumentReconcileRepository(mapper);

        Instant now = Instant.parse("2026-06-10T12:00:00Z");
        Instant fourDaysAgo = now.minusSeconds(96 * 3600L);
        Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);

        // Insert an ACK_REJECTED 997 anomaly (real edi_x12_ack_expected status)
        jdbc.update(
                "INSERT INTO edi_x12_ack_expected (id, partner_code, event_id, functional_id, group_control, usage_indicator, status, detail, due_at, updated_at) "
                        + "VALUES ('ack-1', 'ACME', 'evt-1', 'IN', '1001', 'P', 'ACK_REJECTED', 'AK9=R', ?, ?)",
                now.toEpochMilli() - 3600_000L,
                now.toEpochMilli() - 1000L);

        Order850Models.Job overdueOrder = new Order850Models.Job(
                "job-overdue", "src-1", "ACME", "PO-OVERDUE", "P", "h1", null, "DELIVERED", "", fourDaysAgo.toString());
        Order850Models.Job mismatchOrder = new Order850Models.Job(
                "job-mismatch", "src-2", "ACME", "PO-9001", "P", "h2", null, "DELIVERED", "", fourDaysAgo.toString());

        IOrder850Repository order850 = mock(IOrder850Repository.class);
        IOrder855Repository order855 = mock(IOrder855Repository.class);
        IOrder856Repository order856 = mock(IOrder856Repository.class);
        IInvoice810Repository invoice810 = mock(IInvoice810Repository.class);

        when(order850.scanReceivedByCursor(anyLong(), anyLong(), isNull(), eq(""), anyInt()))
                .thenReturn(List.of(
                        new IOrder850Repository.ReceivedCursorItem(overdueOrder, fourDaysAgo.toEpochMilli()),
                        new IOrder850Repository.ReceivedCursorItem(mismatchOrder, fourDaysAgo.toEpochMilli() + 1000L)));
        when(order850.countLegacyMissingReceivedAt()).thenReturn(0L);
        when(order850.shipmentOrders(anyList()))
                .thenReturn(List.of(new IOrder850Repository.ShipmentOrder(mismatchOrder, SOURCE_XML_PO1)));

        // PO-9001 has sent 855, overshipped 856 (12 vs 10), and wrong-amount 810 (500.00 vs 12*25=300.00)
        when(order855.forOrders(anyList())).thenReturn(List.of(
                new ConfirmationState("c-1", "ACME", "PO-9001", "P", "SENT", "", now.toEpochMilli())));
        when(order856.forOrders(anyList())).thenReturn(List.of(
                new ShipmentReceiptState("s-1", "ACME", "PO-9001", "P", "SENT", "", now.toEpochMilli(), "ASN-9001", X12_856_OVERSHIP)));
        when(invoice810.forOrders(anyList())).thenReturn(List.of(
                new IInvoice810Repository.Job(
                        "inv-1", "ACME", "INV-9001", "PO-9001", "ASN-9001", "k1", "P", "h", "{}", "", "SENT", "evt-810",
                        new BigDecimal("500.00"), "USD", 1, "", "", now.toEpochMilli(), now.toEpochMilli())));

        DocumentReconcileService service = new DocumentReconcileService(
                repo, order850, order855, order856, invoice810, null, null, null, json, fixedClock);

        var scan1 = service.runScan();
        assertEquals(2, scan1.scannedOrders());
        assertEquals(1, scan1.scanned997());
        assertEquals(5, scan1.openedIssues());
        assertEquals(0, scan1.autoResolvedIssues());

        var admin = new RbacModels.AdminPrincipal("u1", "admin", RbacModels.DEFAULT_ORG_ID, RbacRole.ADMIN, Set.of("*"), "sess-1");
        var summary = service.summary(admin);
        assertEquals(5L, summary.openTotal());
        assertEquals(2L, summary.overdueCount());
        assertEquals(3L, summary.mismatchCount());
        assertEquals(1L, summary.byRule().get(ReconcileRuleCode.ACK855_OVERDUE.name()));
        assertEquals(1L, summary.byRule().get(ReconcileRuleCode.ASN856_OVERDUE.name()));
        assertEquals(1L, summary.byRule().get(ReconcileRuleCode.ASN856_QTY_MISMATCH.name()));
        assertEquals(1L, summary.byRule().get(ReconcileRuleCode.INV810_AMOUNT_MISMATCH.name()));
        assertEquals(1L, summary.byRule().get(ReconcileRuleCode.X12_997_OVERDUE_OR_REJECTED.name()));

        Map<String, OrderBadge> badges = service.badgesForOrders(List.of(overdueOrder, mismatchOrder));
        assertEquals("OVERDUE", badges.get("job-overdue").status());
        assertEquals("MISMATCH", badges.get("job-mismatch").status());

        // Daily report generation & idempotent update
        var report = service.generateDailyReport();
        assertEquals("2026-06-10", report.reportDate());
        assertEquals(2, report.totalOrders());
        assertEquals(0, report.alignedOrders());
        assertEquals(5, report.openIssueCount());
        assertEquals(1, service.listReports(10).size());

        // Now send 855 for PO-OVERDUE -> ACK855_OVERDUE should auto-resolve on next scan
        when(order855.forOrders(anyList())).thenReturn(List.of(
                new ConfirmationState("c-1", "ACME", "PO-9001", "P", "SENT", "", now.toEpochMilli()),
                new ConfirmationState("c-2", "ACME", "PO-OVERDUE", "P", "SENT", "", now.toEpochMilli())));

        var scan2 = service.runScan();
        assertEquals(0, scan2.openedIssues());
        assertEquals(1, scan2.autoResolvedIssues());

        // Manual resolve an open issue & verify next scan does NOT reopen it
        var page = service.pageIssues(admin, "ACME", "PO-9001", ReconcileRuleCode.INV810_AMOUNT_MISMATCH, IssueStatus.OPEN, 1, 10);
        assertEquals(1, page.items().size());
        var resolved = service.resolveIssue(admin, page.items().get(0).id(), "财务已核对冲红");
        assertEquals(IssueStatus.RESOLVED, resolved.status());
        assertNotNull(resolved.resolvedAt());

        var scan3 = service.runScan();
        assertEquals(0, scan3.openedIssues());
        var afterManual = service.pageIssues(admin, "ACME", "PO-9001", ReconcileRuleCode.INV810_AMOUNT_MISMATCH, IssueStatus.OPEN, 1, 10);
        assertEquals(0, afterManual.items().size());
    }

    @Test
    void scheduledScanAndDailyReportUseDistinctLockOwners() {
        var mapper = new ObjectMapper();
        var ds = new DriverManagerDataSource(
                "jdbc:h2:mem:reconcile_lock_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        var queue = new com.yt.ai.as2.Order850Database(
                new com.yt.ai.infrastructure.adapter.repository.Order850Repository(
                        new com.yt.ai.infrastructure.dao.Order850Mapper(ds, mapper, true)));
        var repo = new DocumentReconcileRepository(new DocumentReconcileMapper(ds, mapper, true));
        IOrder850Repository order850 = mock(IOrder850Repository.class);
        when(order850.scanReceivedByCursor(anyLong(), anyLong(), isNull(), eq(""), anyInt()))
                .thenReturn(List.of());
        when(order850.countLegacyMissingReceivedAt()).thenReturn(0L);
        var service = new DocumentReconcileService(
                repo, order850, mock(IOrder855Repository.class), mock(IOrder856Repository.class),
                mock(IInvoice810Repository.class), null, null, null, mapper, Clock.systemUTC());
        service.attachOrderQueue(queue);

        // 先外部持有一把 ops:reconcile-daily 锁，再执行 scheduledScan()，释放 scan 锁绝不能误删 daily 锁
        assertTrue(queue.acquireReceive("ops:reconcile-daily", "daily-holder", 120_000L));
        service.scheduledScan();
        assertFalse(queue.acquireReceive("ops:reconcile-daily", "intruder", 120_000L),
                "scheduledScan 释放自身锁不得误删并行的 daily 分布式锁");
        queue.releaseSlots("daily-holder");
    }
}
