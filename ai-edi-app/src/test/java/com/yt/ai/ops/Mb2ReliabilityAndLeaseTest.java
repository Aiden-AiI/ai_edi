package com.yt.ai.ops;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.As2Runtime;
import com.yt.ai.as2.Order850Database;
import com.yt.ai.as2.Order850Runtime;
import com.yt.ai.domain.as2.adapter.repository.IAs2ExchangeRepository;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.MdnOutboxLease;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.MdnOutboxStatus;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.MdnOutboxTask;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.ops.adapter.repository.IExceptionHubRepository;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionCase;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.ops.model.OpsModels.ReplayAudit;
import com.yt.ai.domain.ops.model.OpsModels.ReplayInsertResult;
import com.yt.ai.domain.ops.model.OpsModels.ReplayStatus;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository.AckLease;
import com.yt.ai.infrastructure.adapter.repository.As2AsyncMdnRepository;
import com.yt.ai.infrastructure.adapter.repository.Order850Repository;
import com.yt.ai.infrastructure.adapter.repository.X12ProtocolRepository;
import com.yt.ai.infrastructure.dao.As2AsyncMdnMapper;
import com.yt.ai.infrastructure.dao.Order850Mapper;
import com.yt.ai.infrastructure.dao.SchemaGuard;
import com.yt.ai.infrastructure.dao.X12ProtocolMapper;
import com.yt.ai.inventory846.Inventory846Service;
import com.yt.ai.order855.Order855Service;
import com.yt.ai.order856.Order856Service;
import com.yt.ai.types.enums.RbacRole;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class Mb2ReliabilityAndLeaseTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static DriverManagerDataSource newH2() {
        return new DriverManagerDataSource(
                "jdbc:h2:mem:mb2_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
    }

    private static Order850Models.Job orderJob(String id, String partner, String status) {
        return new Order850Models.Job(
                id, "src-" + id.substring(0, 8), partner, "PO-" + id.substring(0, 8),
                "T", "hash-" + id.substring(0, 8), JSON.createObjectNode(), status, status, Instant.now().toString());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"ERROR", "UNCONFIRMED", "READY", "PAUSED", "DISPATCHING", "PENDING", "UNKNOWN", "synced_partial"})
    void safeReplayOnlyTreatsSyncedAsSucceededFor850(String returnedStatus) throws Exception {
        ExceptionHubService hub = mock(ExceptionHubService.class);
        IExceptionHubRepository repo = mock(IExceptionHubRepository.class);
        Order850Runtime order850 = mock(Order850Runtime.class);
        SafeReplayService service = new SafeReplayService(
                hub,
                repo,
                order850,
                mock(Inventory846Service.class),
                mock(Order855Service.class),
                mock(Order856Service.class),
                mock(As2Runtime.class),
                mock(IAs2ExchangeRepository.class));

        AdminPrincipal operator = new AdminPrincipal(
                RbacModels.DEFAULT_ORG_ID, "op-mb2", "Operator MB2", RbacRole.OPERATOR, Set.of("P1"), "SESSION");
        ExceptionCase exc = new ExceptionCase(
                "exc-1", RbacModels.DEFAULT_ORG_ID, "P1", "850", "REST_PUSH",
                "a".repeat(64), "PO-1", "HTTP_5XX_UPSTREAM", "HIGH",
                "err", ExceptionStatus.OPEN, "op-mb2", "", 100L, 100L);
        when(hub.requireAccessibleCase(operator, "exc-1")).thenReturn(exc);
        when(repo.tryInsertAcceptedReplay(any())).thenAnswer(inv -> {
            ReplayAudit req = inv.getArgument(0);
            ReplayAudit saved = new ReplayAudit(
                    1L, req.orgId(), req.idempotencyKey(), req.exceptionId(),
                    req.partnerCode(), req.sourceStage(), req.sourceRefId(),
                    req.operatorAccount(), req.confirmReason(), req.status(),
                    req.resultDetail(), req.createdAt(), req.completedAt());
            return new ReplayInsertResult(saved, true);
        });
        when(repo.updateCase(anyString(), anyString(), any(), anyString(), anyString(), anyLong()))
                .thenReturn(Optional.of(exc));
        when(order850.push("P1", "a".repeat(64), true))
                .thenReturn(orderJob("a".repeat(64), "P1", returnedStatus));

        var res = service.replay(operator, "exc-1", "idem-key-" + UUID.randomUUID().toString().substring(0, 8), "manual check", true);
        assertEquals(ReplayStatus.FAILED, res.audit().status(), "non-SYNCED status must fail closed: " + returnedStatus);
        verify(repo).completeReplay(eq(1L), eq(ReplayStatus.FAILED), anyString(), anyLong());
    }

    @Test
    void safeReplayAcceptsSyncedAsSucceededFor850() throws Exception {
        ExceptionHubService hub = mock(ExceptionHubService.class);
        IExceptionHubRepository repo = mock(IExceptionHubRepository.class);
        Order850Runtime order850 = mock(Order850Runtime.class);
        SafeReplayService service = new SafeReplayService(
                hub, repo, order850,
                mock(Inventory846Service.class),
                mock(Order855Service.class),
                mock(Order856Service.class),
                mock(As2Runtime.class),
                mock(IAs2ExchangeRepository.class));

        AdminPrincipal operator = new AdminPrincipal(
                RbacModels.DEFAULT_ORG_ID, "op-mb2", "Operator MB2", RbacRole.OPERATOR, Set.of("P1"), "SESSION");
        String jobId = "b".repeat(64);
        ExceptionCase exc = new ExceptionCase(
                "exc-2", RbacModels.DEFAULT_ORG_ID, "P1", "850", "REST_PUSH",
                jobId, "PO-2", "HTTP_5XX_UPSTREAM", "HIGH",
                "err", ExceptionStatus.OPEN, "op-mb2", "", 100L, 100L);
        when(hub.requireAccessibleCase(operator, "exc-2")).thenReturn(exc);
        when(repo.tryInsertAcceptedReplay(any())).thenAnswer(inv -> {
            ReplayAudit req = inv.getArgument(0);
            ReplayAudit saved = new ReplayAudit(
                    2L, req.orgId(), req.idempotencyKey(), req.exceptionId(),
                    req.partnerCode(), req.sourceStage(), req.sourceRefId(),
                    req.operatorAccount(), req.confirmReason(), req.status(),
                    req.resultDetail(), req.createdAt(), req.completedAt());
            return new ReplayInsertResult(saved, true);
        });
        when(repo.updateCase(anyString(), anyString(), any(), anyString(), anyString(), anyLong()))
                .thenReturn(Optional.of(exc));
        when(order850.push("P1", jobId, true)).thenReturn(orderJob(jobId, "P1", "synced"));

        var res = service.replay(operator, "exc-2", "idem-key-synced-01", "manual check", true);
        assertEquals(ReplayStatus.SUCCEEDED, res.audit().status());
        verify(repo).completeReplay(eq(2L), eq(ReplayStatus.SUCCEEDED), anyString(), anyLong());
    }

    @Test
    void order850BatchLookupPreservesOrderAndFinishBatchLogsOwnershipMismatch() {
        var ds = newH2();
        var mapper = new Order850Mapper(ds, JSON, true);
        var repo = new Order850Repository(mapper);
        var db = new Order850Database(repo);

        String id1 = "1".repeat(64);
        String id2 = "2".repeat(64);
        String id3 = "3".repeat(64);
        Order850Models.Job j1 = orderJob(id1, "P1", "READY");
        Order850Models.Job j2 = orderJob(id2, "P1", "READY");
        Order850Models.Job j3 = orderJob(id3, "P1", "READY");
        db.insertJob(j1);
        db.insertJob(j2);
        db.insertJob(j3);

        // 验证批量 IN 查询（含重复键）且保持传入顺序
        List<Order850Models.Job> loaded = db.jobsByIds(List.of(id3, id1, id3, id2));
        Map<String, Order850Models.Job> byId = new java.util.HashMap<>();
        for (Order850Models.Job j : loaded) {
            byId.put(j.id(), j);
        }
        assertEquals(List.of(id3, id1, id2), List.of(byId.get(id3).id(), byId.get(id1).id(), byId.get(id2).id()));

        // j1/j2 归属 owner-a，j3 被接管归属 owner-b
        db.transaction(() -> {
            db.claimJobs(List.of(j1, j2), "owner-a", 60_000L);
            db.claimJobs(List.of(j3), "owner-b", 60_000L);
            db.createAttempt("owner-a", "P1", List.of(j1, j2, j3), "k-batch", "h-batch");
            return null;
        });

        Logger logger = (Logger) LoggerFactory.getLogger(Order850Repository.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            db.finishBatch(List.of(j1, j2, j3), "owner-a", "SYNCED", "ok", "ok");
        } finally {
            logger.detachAppender(appender);
        }

        assertEquals("SYNCED", db.job(id1).status());
        assertEquals("SYNCED", db.job(id2).status());
        assertEquals("DISPATCHING", db.job(id3).status(), "other owner's job must not be overwritten");
        assertEquals("SYNCED", db.attempts("P1", id1).get(0).status());
        assertTrue(appender.list.stream().anyMatch(e ->
                e.getFormattedMessage().contains("EDI_LEASE_FENCE_MISMATCH")
                        && e.getFormattedMessage().contains("mismatchedCount=1")
                        && e.getFormattedMessage().contains(id3)),
                "Expected ownership mismatch warning log");
    }

    @Test
    void x12AckTaskDoubleClaimRaceAndStaleOwnerGenerationFencing() throws Exception {
        var ds = newH2();
        new Order850Mapper(ds, JSON, true);
        var repo = new X12ProtocolRepository(new X12ProtocolMapper(ds));
        var jdbc = new JdbcTemplate(ds);

        long t0 = 1_000_000L;
        repo.registerInbound("ack-1", "P1", true, t0);

        // 并发抢占：仅 1 个线程成功，generation 递增至 1
        var pool = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        var wins = new AtomicInteger();
        List<AckLease> wonLeases = java.util.Collections.synchronizedList(new ArrayList<>());
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                String owner = "node-" + i;
                futures.add(pool.submit(() -> {
                    start.await();
                    var opt = repo.claimWithLease("ack-1", owner, t0 + 10_000L, t0);
                    if (opt.isPresent()) {
                        wins.incrementAndGet();
                        wonLeases.add(opt.get());
                    }
                    return null;
                }));
            }
            start.countDown();
            for (var f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, wins.get());
        AckLease lease1 = wonLeases.get(0);
        assertEquals(1L, lease1.generation());

        // 续约成功 vs 旧代次续约失败
        assertTrue(repo.renewLease(lease1, t0 + 20_000L, t0 + 5_000L));
        assertFalse(repo.renewLease(new AckLease("ack-1", lease1.owner(), lease1.generation() - 1, t0 + 20_000L), t0 + 30_000L, t0 + 5_000L));
        assertFalse(repo.finishOwned(new AckLease("ack-1", "wrong-owner", lease1.generation(), t0 + 20_000L), "ACK_SENT", "evil", t0 + 5_000L));
        // 租约过期后原 owner 不能再完成
        assertFalse(repo.finishOwned(lease1, "ACK_SENT", "too-late", t0 + 25_000L));

        // 越过发送边界后 expire() 将旧代次转 UNCONFIRMED（禁止自动重回 READY）
        repo.expire(t0 + 25_000L);
        assertEquals("UNCONFIRMED", jdbc.queryForObject("SELECT status FROM edi_x12_ack_task WHERE id='ack-1'", String.class));
        assertEquals(1L, jdbc.queryForObject("SELECT generation FROM edi_x12_ack_task WHERE id='ack-1'", Long.class));
        assertTrue(repo.candidates(10).isEmpty());
        // 旧代次迟到结果严禁覆盖 UNCONFIRMED
        assertFalse(repo.finishOwned(lease1, "ACK_SENT", "stale-finish", t0 + 26_000L));
        assertEquals("UNCONFIRMED", jdbc.queryForObject("SELECT status FROM edi_x12_ack_task WHERE id='ack-1'", String.class));

        // 测试 lease1 释放回 READY 后再次领取时 generation 单调递增为 2，且旧代次无法完成新任务
        repo.registerInbound("ack-2", "P1", true, t0);
        AckLease g1 = repo.claimWithLease("ack-2", "owner-1", t0 + 10_000L, t0).orElseThrow();
        assertEquals(1L, g1.generation());
        assertTrue(repo.releaseToReadyOwned(g1, t0 + 100L));
        AckLease g2 = repo.claimWithLease("ack-2", "owner-2", t0 + 15_000L, t0 + 200L).orElseThrow();
        assertEquals(2L, g2.generation());
        assertFalse(repo.finishOwned(g1, "ACK_SENT", "stale-g1", t0 + 300L));
        assertTrue(repo.finishOwned(g2, "ACK_SENT", "ok-g2", t0 + 300L));
        assertEquals("ACK_SENT", jdbc.queryForObject("SELECT status FROM edi_x12_ack_task WHERE id='ack-2'", String.class));
    }

    @Test
    void mdnOutboxGenerationFencingRetryAndHttp4xxTerminal() {
        var ds = newH2();
        var mapper = new As2AsyncMdnMapper(ds, JSON, true);
        var repo = new As2AsyncMdnRepository(mapper);
        var jdbc = new JdbcTemplate(ds);

        long t0 = 2_000_000L;
        MdnOutboxTask t1 = new MdnOutboxTask(
                "mdn-1", RbacModels.DEFAULT_ORG_ID, "P1", "ev-1", "<m1@p1>",
                "http://127.0.0.1:9/mdn", Map.of(), "signed-mdn-bytes".getBytes(StandardCharsets.UTF_8),
                MdnOutboxStatus.PENDING, 0, 5, t0, null, "", t0, t0);
        repo.enqueueOutbox(t1);

        MdnOutboxLease g1 = repo.claimOutboxWithLease("mdn-1", "node-a", t0, t0 + 10_000L).orElseThrow();
        assertEquals(1L, g1.generation());
        assertTrue(repo.claimOutboxWithLease("mdn-1", "node-b", t0 + 1_000L, t0 + 11_000L).isEmpty());

        // 模拟 node-a 租约过期后，node-b 合法接管并递增 generation 至 2
        MdnOutboxLease g2 = repo.claimOutboxWithLease("mdn-1", "node-b", t0 + 12_000L, t0 + 22_000L).orElseThrow();
        assertEquals(2L, g2.generation());
        assertFalse(repo.completeOutboxSentOwned(g1, 200, t0 + 13_000L));
        assertFalse(repo.failOutboxAttemptOwned(g1, 1, 5, 503, "stale-err", t0 + 20_000L, t0 + 13_000L));

        // 5xx 临时故障允许退避回到 PENDING 并在 generation=3 继续投递
        assertTrue(repo.failOutboxAttemptOwned(g2, 1, 5, 503, "upstream-503", t0 + 15_000L, t0 + 13_000L));
        assertEquals(MdnOutboxStatus.PENDING, repo.findOutboxByEventId("ev-1").orElseThrow().status());

        MdnOutboxLease g3 = repo.claimOutboxWithLease("mdn-1", "node-c", t0 + 16_000L, t0 + 26_000L).orElseThrow();
        assertEquals(3L, g3.generation());
        // 4xx 明确拒收立即转 FAILED 终止重试
        assertTrue(repo.failOutboxAttemptOwned(g3, 2, 5, 400, "bad-request", t0 + 50_000L, t0 + 17_000L));
        assertEquals(MdnOutboxStatus.FAILED, repo.findOutboxByEventId("ev-1").orElseThrow().status());
        assertEquals(3L, jdbc.queryForObject("SELECT generation FROM edi_as2_mdn_outbox WHERE id='mdn-1'", Long.class));
        assertTrue(repo.findDueOutbox(t0 + 1_000_000L, 10).isEmpty());
    }

    @Test
    void schemaGuardRequiresMb2LeaseColumns() {
        assertEquals(List.of("owner", "generation", "lease_until"), SchemaGuard.REQUIRED_COLUMNS.get("edi_x12_ack_task"));
        assertEquals(List.of("owner", "generation", "lease_until"), SchemaGuard.REQUIRED_COLUMNS.get("edi_as2_mdn_outbox"));
    }
}
