package com.yt.ai.inventory846;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.As2Runtime;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.types.enums.RbacRole;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository.Job;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.ops.model.OpsModels.ReplayStatus;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import com.yt.ai.infrastructure.adapter.repository.ExceptionHubRepository;
import com.yt.ai.infrastructure.adapter.repository.Inventory846Repository;
import com.yt.ai.infrastructure.dao.ExceptionHubMapper;
import com.yt.ai.infrastructure.dao.Inventory846Mapper;
import com.yt.ai.infrastructure.storage.Inventory846Files;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import com.yt.ai.ops.AlertDispatchService;
import com.yt.ai.ops.ExceptionHubService;
import com.yt.ai.ops.SafeReplayService;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.workflow.WorkflowPortArchive;
import java.nio.file.Path;
import java.time.Clock;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * PR #3 OPT-007 专项回归测试：
 * 1) 多实例启动/定时 recover(now) 严禁误杀存活兄弟节点（lease_until > now）的 PROCESSING / SENDING 任务；
 * 2) renewLease 仅允许有效 (owner, fencingToken) 续期，过期后 recover(futureNow) 精确推进 PROCESSING->ERROR / SENDING->UNCONFIRMED；
 * 3) 失联旧节点持旧 fencingToken 调用 finishOwned 必被拒绝（返回 false，不覆盖新状态）；
 * 4) Inventory846Service 注册的异步 MDN 监听器幂等推进 WAITING_MDN -> SENT/UNCONFIRMED 并闭环 OPT-011 重放审计。
 */
class Pr3Inventory846LeaseTest {

    @TempDir Path dir;
    private DriverManagerDataSource ds;
    private ObjectMapper json;
    private Inventory846Repository repository;

    @BeforeEach
    void setup() {
        ds = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        json = new ObjectMapper();
        repository = new Inventory846Repository(new Inventory846Mapper(ds, json, true));
    }

    @Test
    void leaseAwareRecoveryProtectsLiveSiblingNodesAndFencesStaleWriters() {
        long t0 = 1_700_000_000_000L;
        String procId = UUID.randomUUID().toString();
        String sendId = UUID.randomUUID().toString();
        repository.createOrGet(new Job(procId, "P1", "a.csv", "k-proc", "h1", 100L, "RECEIVED", 0L, "received", null, t0, t0, "{}"));
        repository.createOrGet(new Job(sendId, "P1", "b.csv", "k-send", "h2", 100L, "QUEUED", 5L, "queued", null, t0, t0, "{}"));

        // 节点 A 抢占 PROCESSING 与 SENDING 租约（有效期 90s）
        OptionalLong procTokenOpt = repository.claimWithLease(
                procId, "RECEIVED", "PROCESSING", "node-A-1", t0, t0 + 90_000L, 0L, "converting", null);
        OptionalLong sendTokenOpt = repository.claimWithLease(
                sendId, "QUEUED", "SENDING", "node-A-2", t0, t0 + 90_000L, 5L, "sending", "ev-1");
        assertTrue(procTokenOpt.isPresent());
        assertTrue(sendTokenOpt.isPresent());
        long procToken = procTokenOpt.getAsLong();
        long sendToken = sendTokenOpt.getAsLong();

        // 节点 B 并发尝试抢占同一任务 -> 必失败
        assertTrue(repository.claimWithLease(
                procId, "RECEIVED", "PROCESSING", "node-B-1", t0 + 1_000L, t0 + 91_000L, 0L, "dup", null).isEmpty());

        // 节点 B 重启调用 recover(t0 + 10s)：节点 A 租约有效，绝不误杀！
        repository.recover(t0 + 10_000L);
        assertEquals("PROCESSING", repository.get("P1", procId).status());
        assertEquals("SENDING", repository.get("P1", sendId).status());

        // 节点 A 在 t0 + 30s 心跳续期至 t0 + 120s；错误 owner/token 续期必被拒
        assertFalse(repository.renewLease(procId, "node-B", procToken, t0 + 30_000L, t0 + 120_000L));
        assertFalse(repository.renewLease(procId, "node-A-1", procToken + 99, t0 + 30_000L, t0 + 120_000L));
        assertTrue(repository.renewLease(procId, "node-A-1", procToken, t0 + 30_000L, t0 + 120_000L));
        assertTrue(repository.renewLease(sendId, "node-A-2", sendToken, t0 + 30_000L, t0 + 120_000L));

        // 到了 t0 + 100s（超过原始 90s 但仍在续期后 120s 内），recover 依然不误杀节点 A
        repository.recover(t0 + 100_000L);
        assertEquals("PROCESSING", repository.get("P1", procId).status());
        assertEquals("SENDING", repository.get("P1", sendId).status());

        // 到了 t0 + 125s 节点 A 失联租约过期：recover 准确回收 PROCESSING->ERROR、SENDING->UNCONFIRMED
        repository.recover(t0 + 125_000L);
        assertEquals("ERROR", repository.get("P1", procId).status());
        assertEquals("UNCONFIRMED", repository.get("P1", sendId).status());

        // 失联旧节点 A 恢复后持旧 fencingToken 试图 finishOwned -> 必被 Fencing 拦截返回 false
        assertFalse(repository.finishOwned(procId, "node-A-1", procToken, "PROCESSING", "READY", 10L, "stale", null));
        assertFalse(repository.finishOwned(sendId, "node-A-2", sendToken, "SENDING", "SENT", 5L, "stale", "ev-1"));
        assertEquals("ERROR", repository.get("P1", procId).status());
        assertEquals("UNCONFIRMED", repository.get("P1", sendId).status());
    }

    @Test
    void asyncMdnListenerCompletes846AndClosesDispatchedReplayAudit() throws Exception {
        var excRepo = new ExceptionHubRepository(new ExceptionHubMapper(ds, true));
        var hub = new ExceptionHubService(excRepo, mock(AlertDispatchService.class), Clock.systemUTC());
        var as2Mock = mock(As2Runtime.class);
        AtomicReference<As2Runtime.AsyncMdnUpstreamListener> registeredListener = new AtomicReference<>();
        doAnswer(inv -> {
            registeredListener.set(inv.getArgument(0));
            return null;
        }).when(as2Mock).registerUpstreamListener(any());

        var partners = mock(PartnerConfigurationService.class);
        var partner = PartnerEntity.builder().partnerCode("P1").status(EdiEnum.PartnerStatus.ENABLED).build();
        when(partners.get("P1")).thenReturn(partner);
        var svc = new Inventory846Service(
                repository,
                new Inventory846Files(dir, repository),
                partners,
                new StaediTranslationService((p, d, t) -> 1L),
                mock(IWorkflowRepository.class),
                mock(WorkflowPortArchive.class),
                as2Mock,
                json,
                mock(Inventory846ReceivePersistence.class),
                1024 * 1024);
        svc.attachExceptionHub(hub);
        try {
            svc.recover();
            assertNotNull(registeredListener.get(), "Inventory846Service @PostConstruct must register async MDN listener");

            long now = System.currentTimeMillis();
            String jobId = UUID.randomUUID().toString();
            repository.createOrGet(new Job(jobId, "P1", "inv.csv", "k-async", "h3", 100L, "WAITING_MDN", 8L, "waiting", "ev-async-846", now, now, "{}"));
            var exc = hub.recordFailure("P1", "846", "INVENTORY_846", jobId, "", "SEND_FAILED", "前置检查失败").item();

            // 模拟安全重放已置为 DISPATCHED
            var svcSpy = mock(Inventory846Service.class);
            when(svcSpy.queue("P1", jobId, true))
                    .thenReturn(new Job(jobId, "P1", "inv.csv", "k-async", "h3", 100L, "QUEUED", 8L, "queued", null, now, now, "{}"));
            var replaySvc = new SafeReplayService(hub, excRepo, null, svcSpy, null, null, as2Mock, null, Clock.systemUTC());
            var admin = new AdminPrincipal(RbacModels.DEFAULT_ORG_ID, "ops", "Ops", RbacRole.ADMIN, Set.of("*"), "SESSION");
            var res = replaySvc.replay(admin, exc.id(), "replay-846-async-mdn", "重放等待异步MDN", true);
            assertEquals(ReplayStatus.DISPATCHED, res.audit().status());
            assertEquals(ExceptionStatus.IN_PROGRESS, res.exceptionCase().status());

            // 触发异步 MDN 验签成功回调
            registeredListener.get().onAsyncMdnFinalized("P1", "ev-async-846", true, "SENT", "Async MDN verified");
            assertEquals("SENT", repository.get("P1", jobId).status());
            var detail = hub.detail(admin, exc.id());
            assertEquals(ReplayStatus.SUCCEEDED, detail.replays().get(0).status());
            assertEquals(ExceptionStatus.RESOLVED, detail.item().status());

            // 重复回调幂等无副作用
            assertFalse(repository.completeAsyncMdn("P1", "ev-async-846", "UNCONFIRMED", "duplicate"));
            assertEquals("SENT", repository.get("P1", jobId).status());

            // 验证崩溃租约过期回收 SENDING -> UNCONFIRMED 时，同步将 DISPATCHED 重放审计闭环为 FAILED 且异常单回退 OPEN（PR3-CR-06）
            String crashJobId = UUID.randomUUID().toString();
            repository.createOrGet(new Job(crashJobId, "P1", "crash.csv", "k-crash", "h4", 100L, "QUEUED", 2L, "queued", null, now, now, "{}"));
            var crashExc = hub.recordFailure("P1", "846", "INVENTORY_846", crashJobId, "", "SEND_FAILED", "发送失败待重放").item();
            when(svcSpy.queue("P1", crashJobId, true))
                    .thenReturn(new Job(crashJobId, "P1", "crash.csv", "k-crash", "h4", 100L, "QUEUED", 2L, "queued", null, now, now, "{}"));
            var crashReplay = replaySvc.replay(admin, crashExc.id(), "replay-846-crash-01", "重放测试崩溃回收", true);
            assertEquals(ReplayStatus.DISPATCHED, crashReplay.audit().status());
            assertTrue(repository.claimWithLease(
                    crashJobId, "QUEUED", "SENDING", "crashed-node", now - 200_000L, now - 10_000L, 2L, "sending", "ev-crash").isPresent());

            svc.recoverExpiredLeases();
            assertEquals("UNCONFIRMED", repository.get("P1", crashJobId).status());
            var crashDetail = hub.detail(admin, crashExc.id());
            assertEquals(ReplayStatus.FAILED, crashDetail.replays().get(0).status());
            assertEquals(ExceptionStatus.OPEN, crashDetail.item().status());
        } finally {
            svc.close();
        }
    }
}
