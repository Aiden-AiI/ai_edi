package com.yt.ai.ops;

import com.yt.ai.as2.As2Runtime;
import com.yt.ai.as2.Order850Runtime;
import com.yt.ai.domain.as2.adapter.repository.IAs2ExchangeRepository;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.types.enums.RbacRole;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.ops.model.OpsModels.ReplayStatus;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.infrastructure.adapter.repository.ExceptionHubRepository;
import com.yt.ai.infrastructure.dao.ExceptionHubMapper;
import com.yt.ai.inventory846.Inventory846Service;
import com.yt.ai.invoice810.Invoice810Service;
import com.yt.ai.order855.Order855Service;
import com.yt.ai.order856.Order856Service;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * PR #3 OPT-011 专项回归测试：
 * 1) 生产伙伴（usageIndicator='P'）AS2_TX 安全重放走 As2Runtime.replayOutbound；同步 MDN 立即 SUCCEEDED/RESOLVED，
 *    异步 WAITING_MDN 保持 DISPATCHED/IN_PROGRESS 直至真实异步 MDN 回调闭环；
 * 2) 异步单据（846 / 855 / 856 / 810）queue() 后返回 DISPATCHED 且异常单保持 IN_PROGRESS；
 *    后台发送失败回退为 FAILED/OPEN（绝不假关闭），真实发送成功才推进为 SUCCEEDED/RESOLVED；
 * 3) 竞态防护：后台发送先于 markReplayDispatched 完成时，不被覆盖回退至 DISPATCHED。
 */
class Pr3SafeReplayLifecycleTest {

    private ExceptionHubRepository repository;
    private ExceptionHubService hub;
    private Order850Runtime order850;
    private Inventory846Service inventory846;
    private Order855Service order855;
    private Order856Service order856;
    private Invoice810Service invoice810;
    private As2Runtime as2;
    private IAs2ExchangeRepository exchanges;
    private SafeReplayService replayService;
    private AdminPrincipal admin;

    @BeforeEach
    void setup() {
        var ds = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        repository = new ExceptionHubRepository(new ExceptionHubMapper(ds, true));
        hub = new ExceptionHubService(repository, mock(AlertDispatchService.class), Clock.systemUTC());
        order850 = mock(Order850Runtime.class);
        inventory846 = mock(Inventory846Service.class);
        order855 = mock(Order855Service.class);
        order856 = mock(Order856Service.class);
        invoice810 = mock(Invoice810Service.class);
        as2 = mock(As2Runtime.class);
        exchanges = mock(IAs2ExchangeRepository.class);
        replayService = new SafeReplayService(
                hub, repository, order850, inventory846, order855, order856, as2, exchanges, Clock.systemUTC());
        replayService.attachInvoice810(invoice810);
        admin = new AdminPrincipal(RbacModels.DEFAULT_ORG_ID, "ops-admin", "Ops", RbacRole.ADMIN, Set.of("*"), "SESSION");
    }

    @Test
    void productionAs2ReplayUsesReplayOutboundAndDistinguishesSyncVsAsyncMdn() throws Exception {
        byte[] payload = "ISA*00*test-payload~".getBytes(StandardCharsets.US_ASCII);
        when(exchanges.outbound("orig-sync-1"))
                .thenReturn(new IAs2ExchangeRepository.Outbound("orig-sync-1", "PROD_P1", null, "<m1>", "2026-12-12T00:00:00Z", payload));
        when(as2.replayOutbound("PROD_P1", payload, "orig-sync-1", true))
                .thenReturn(new As2Runtime.Event("new-sync-1", "PROD_P1", "OUT", "<m1-r>", "MDN_VERIFIED", "", "ok", "", payload.length));

        var syncExc = hub.recordFailure("PROD_P1", "855", "AS2_TX", "orig-sync-1", "PO-1", "SEND_FAILED", "AS2 前置校验失败").item();
        var syncRes = replayService.replay(admin, syncExc.id(), "as2-sync-001", "生产伙伴配置修复后重放", true);
        assertEquals(ReplayStatus.SUCCEEDED, syncRes.audit().status());
        assertEquals(ExceptionStatus.RESOLVED, syncRes.exceptionCase().status());
        verify(as2, times(1)).replayOutbound("PROD_P1", payload, "orig-sync-1", true);
        verify(as2, never()).send(anyString(), any(), anyBoolean());

        // 异步 WAITING_MDN -> DISPATCHED / IN_PROGRESS，待异步 MDN 负回执到达后 -> FAILED / OPEN
        when(exchanges.outbound("orig-async-2"))
                .thenReturn(new IAs2ExchangeRepository.Outbound("orig-async-2", "PROD_P1", null, "<m2>", "2026-12-12T00:00:00Z", payload));
        when(as2.replayOutbound("PROD_P1", payload, "orig-async-2", true))
                .thenReturn(new As2Runtime.Event("new-async-2", "PROD_P1", "OUT", "<m2-r>", "WAITING_MDN", "", "waiting async mdn", "", payload.length));

        var asyncExc = hub.recordFailure("PROD_P1", "855", "AS2_TX", "orig-async-2", "PO-2", "SEND_FAILED", "AS2 证书已更新待重放").item();
        var asyncRes = replayService.replay(admin, asyncExc.id(), "as2-async-002", "生产异步MDN重放", true);
        assertEquals(ReplayStatus.DISPATCHED, asyncRes.audit().status());
        assertEquals(ExceptionStatus.IN_PROGRESS, asyncRes.exceptionCase().status());
        verify(as2, times(1)).reconcileAsyncMdnIfFinalized("PROD_P1", "new-async-2");

        // 验证在途 DISPATCHED 时换用新 idempotencyKey 二次重放必被拦截（防重复外发生产 AS2）
        assertThrows(
                IllegalStateException.class,
                () -> replayService.replay(admin, asyncExc.id(), "as2-async-dup-key", "换键重复重放", true));
        verify(as2, times(1)).replayOutbound("PROD_P1", payload, "orig-async-2", true);

        // 验证跨伙伴回调无法关闭 PROD_P1 的异常单（PR3-SEC-04）
        hub.recordReplayDeliveryOutcome("EVIL_PARTNER", "AS2_TX", "orig-async-2", true, "spoofed");
        assertEquals(ExceptionStatus.IN_PROGRESS, hub.detail(admin, asyncExc.id()).item().status());

        // 模拟异步 MDN 验签失败回调
        hub.recordReplayDeliveryOutcome("PROD_P1", "AS2_TX", "orig-async-2", false, "UNCONFIRMED · MDN_NEGATIVE: MIC mismatch");
        var afterFail = hub.detail(admin, asyncExc.id());
        assertEquals(ExceptionStatus.OPEN, afterFail.item().status(), "Failed async MDN must reopen exception, never fake-close");
        assertEquals(ReplayStatus.FAILED, afterFail.replays().get(0).status());

        // 验证异步 MDN 超时/负回执后，不得再次通过 SafeReplayService 重复外发生产 AS2（PR3-CR-07 / PR3-SEC-03）
        assertThrows(
                IllegalStateException.class,
                () -> replayService.replay(admin, asyncExc.id(), "as2-after-mdn-neg", "异步MDN失败后尝试重发", true));
        verify(as2, times(1)).replayOutbound("PROD_P1", payload, "orig-async-2", true);

        // 验证已 RESOLVED 异常单换用新 idempotencyKey 禁止重放（PR3-CR-01）
        assertThrows(
                IllegalStateException.class,
                () -> replayService.replay(admin, syncExc.id(), "as2-after-resolved", "闭环后尝试重放", true));

        // 验证跨伙伴历史出站载荷归属不匹配时拒绝重放（PR3-SEC-04）
        when(exchanges.outbound("foreign-ev-9"))
                .thenReturn(new IAs2ExchangeRepository.Outbound("foreign-ev-9", "OTHER_PARTNER", null, "<m9>", "2026-12-12T00:00:00Z", payload));
        var foreignExc = hub.recordFailure("PROD_P1", "855", "AS2_TX", "foreign-ev-9", "PO-9", "SEND_FAILED", "mismatch").item();
        var foreignRes = replayService.replay(admin, foreignExc.id(), "as2-foreign-009", "尝试跨伙伴载荷重放", true);
        assertEquals(ReplayStatus.FAILED, foreignRes.audit().status());
        assertTrue(foreignRes.audit().resultDetail().contains("归属伙伴与异常单不匹配"));
        verify(as2, never()).replayOutbound(eq("PROD_P1"), any(), eq("foreign-ev-9"), anyBoolean());
    }

    @Test
    void asyncDocumentReplaysStayDispatchedUntilRealDeliveryOutcomeArrives() {
        // 1. ORDER_855: queue -> DISPATCHED/IN_PROGRESS -> 后台失败 -> FAILED/OPEN
        when(order855.queue("P1", "job-855-1", true, "重新发送855"))
                .thenReturn(new IOrder855Repository.Job("job-855-1", "P1", "O1", "PO1", "h", "{}", "x12", "QUEUED", null, "已入队", 1L, 1L));
        var exc855 = hub.recordFailure("P1", "855", "ORDER_855", "job-855-1", "PO1", "SEND_FAILED", "855 发送前置失败").item();
        var r855 = replayService.replay(admin, exc855.id(), "replay-855-001", "重新发送855", true);
        assertEquals(ReplayStatus.DISPATCHED, r855.audit().status());
        assertEquals(ExceptionStatus.IN_PROGRESS, r855.exceptionCase().status());

        hub.recordReplayDeliveryOutcome("P1", "ORDER_855", "job-855-1", false, "HTTP 503 downstream timeout · " + "X".repeat(600));
        var detail855 = hub.detail(admin, exc855.id());
        assertEquals(ReplayStatus.FAILED, detail855.replays().get(0).status());
        assertEquals(ExceptionStatus.OPEN, detail855.item().status());
        assertTrue(detail855.item().resolutionNote().length() <= 512, "resolution_note must clamp to VARCHAR(512)");

        // 验证当底层 855 单据已处于 UNCONFIRMED 时，即使异常单仍 OPEN 且带非空原因，SafeReplayService 仍拦截禁止绕过（PR3-SEC-03）
        when(order855.get("P1", "job-855-1"))
                .thenReturn(new IOrder855Repository.Job("job-855-1", "P1", "O1", "PO1", "h", "{}", "x12", "UNCONFIRMED", "ev-u", "unconfirmed", 1L, 1L));
        var blocked855 = replayService.replay(admin, exc855.id(), "replay-855-unconf-02", "尝试重放UNCONFIRMED单据", true);
        assertEquals(ReplayStatus.FAILED, blocked855.audit().status());
        assertTrue(blocked855.audit().resultDetail().contains("UNCONFIRMED"));
        verify(order855, times(1)).queue(eq("P1"), eq("job-855-1"), anyBoolean(), anyString());

        // 2. ORDER_856: queue -> DISPATCHED/IN_PROGRESS -> 后台成功 -> SUCCEEDED/RESOLVED
        when(order856.queue("P1", "job-856-1", true, "重新发送856"))
                .thenReturn(new IOrder856Repository.Job("job-856-1", "P1", "ASN1", "PO1", "h", "{}", "x12", "QUEUED", null, "已入队", 1L, 1L));
        var exc856 = hub.recordFailure("P1", "856", "ORDER_856", "job-856-1", "ASN1", "SEND_FAILED", "856 发送失败").item();
        var r856 = replayService.replay(admin, exc856.id(), "replay-856-001", "重新发送856", true);
        assertEquals(ReplayStatus.DISPATCHED, r856.audit().status());
        assertEquals(ExceptionStatus.IN_PROGRESS, r856.exceptionCase().status());

        hub.recordReplayDeliveryOutcome("P1", "ORDER_856", "job-856-1", true, "MDN_VERIFIED");
        var detail856 = hub.detail(admin, exc856.id());
        assertEquals(ReplayStatus.SUCCEEDED, detail856.replays().get(0).status());
        assertEquals(ExceptionStatus.RESOLVED, detail856.item().status());

        // 3. INVOICE_810: queue -> DISPATCHED/IN_PROGRESS -> 后台成功 -> SUCCEEDED/RESOLVED
        when(invoice810.queue("P1", "job-810-1", true, "重新发送810"))
                .thenReturn(new IInvoice810Repository.Job("job-810-1", "P1", "INV1", "PO1", "ASN1", "k1", "LIVE", "h", "{}", "x12", "QUEUED", null, BigDecimal.TEN, "USD", 1, "DEFAULT", "已入队", 1L, 1L));
        var exc810 = hub.recordFailure("P1", "810", "INVOICE_810", "job-810-1", "PO1", "SEND_FAILED", "810 发送失败").item();
        var r810 = replayService.replay(admin, exc810.id(), "replay-810-001", "重新发送810", true);
        assertEquals(ReplayStatus.DISPATCHED, r810.audit().status());
        assertEquals(ExceptionStatus.IN_PROGRESS, r810.exceptionCase().status());

        hub.recordReplayDeliveryOutcome("P1", "INVOICE_810", "job-810-1", true, "SENT_NO_MDN");
        var detail810 = hub.detail(admin, exc810.id());
        assertEquals(ReplayStatus.SUCCEEDED, detail810.replays().get(0).status());
        assertEquals(ExceptionStatus.RESOLVED, detail810.item().status());

        // 4. INVENTORY_846: 验证竞态（后台线程在 queue() 返回前已回调成功，SafeReplayService 不会把 SUCCEEDED 覆盖回 DISPATCHED）
        var exc846 = hub.recordFailure("P1", "846", "INVENTORY_846", "job-846-race", "", "SEND_FAILED", "846 前置失败").item();
        when(inventory846.queue("P1", "job-846-race", true)).thenAnswer(inv -> {
            hub.recordReplayDeliveryOutcome("P1", "INVENTORY_846", "job-846-race", true, "fast-worker-verified");
            return new IInventory846Repository.Job("job-846-race", "P1", "inv.csv", "k-race", "h", 10L, "QUEUED", 1L, "ok", null, 1L, 1L, "{}");
        });
        var r846 = replayService.replay(admin, exc846.id(), "replay-846-race-01", "846竞态重放测试", true);
        assertEquals(ReplayStatus.SUCCEEDED, r846.audit().status(), "Fast-completing worker must not be downgraded to DISPATCHED");
        assertEquals(ExceptionStatus.RESOLVED, r846.exceptionCase().status());
    }
}
