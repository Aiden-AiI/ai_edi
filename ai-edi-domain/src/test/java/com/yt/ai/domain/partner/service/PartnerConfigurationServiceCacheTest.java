package com.yt.ai.domain.partner.service;

import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.types.enums.EdiEnum;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PartnerConfigurationServiceCacheTest {

    @Test
    void cachesPartnerListAndInvalidatesImmediatelyOnCreateAndUpdate() {
        IPartnerRepository repo = mock(IPartnerRepository.class);
        PartnerEntity p1 = validPartner("ACME", "ACME_AS2");
        when(repo.listAll()).thenReturn(List.of(p1));
        when(repo.findByCode("ACME")).thenReturn(Optional.of(p1));
        when(repo.update(any())).thenReturn(true);

        var service = new PartnerConfigurationService(repo);
        assertEquals(1, service.list().size());
        assertEquals(1, service.list().size());
        assertEquals(1, service.list().size());
        verify(repo, times(1)).listAll();

        service.update("ACME", p1);
        assertEquals(1, service.list().size());
        verify(repo, times(2)).listAll();

        service.create(p1);
        assertEquals(1, service.list().size());
        verify(repo, times(3)).listAll();
    }

    @Test
    void concurrentUpdateDuringCacheMissDoesNotPoisonCacheWithStalePartner() throws Exception {
        IPartnerRepository repo = mock(IPartnerRepository.class);
        PartnerEntity enabled = validPartner("ACME", "ACME_AS2");
        PartnerEntity disabled = validPartner("ACME", "ACME_AS2");
        disabled.setStatus(EdiEnum.PartnerStatus.DISABLED);

        var enteredListAll = new java.util.concurrent.CountDownLatch(1);
        var allowListAllReturn = new java.util.concurrent.CountDownLatch(1);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        when(repo.listAll()).thenAnswer(inv -> {
            if (calls.incrementAndGet() == 1) {
                enteredListAll.countDown();
                allowListAllReturn.await(5, java.util.concurrent.TimeUnit.SECONDS);
                return List.of(enabled);
            }
            return List.of(disabled);
        });
        when(repo.findByCode("ACME")).thenReturn(Optional.of(disabled));
        when(repo.update(any())).thenReturn(true);

        var service = new PartnerConfigurationService(repo);
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var t1 = pool.submit(service::list);
            assertTrue(enteredListAll.await(5, java.util.concurrent.TimeUnit.SECONDS));
            // 在 Thread 1 尚未回写 listCache 前，Thread 2 更新伙伴为 DISABLED 并推进 epoch
            service.update("ACME", disabled);
            allowListAllReturn.countDown();
            t1.get(5, java.util.concurrent.TimeUnit.SECONDS);

            // Thread 1 返回的旧列表绝不能覆盖缓存，后续 list() 必须读到最新 DISABLED 状态
            assertEquals(EdiEnum.PartnerStatus.DISABLED, service.list().get(0).getStatus());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void refreshListOnMissReloadsNewlyAddedPartnerOnceAndRateLimitsFlood() {
        IPartnerRepository repo = mock(IPartnerRepository.class);
        PartnerEntity p1 = validPartner("ACME", "ACME_AS2");
        PartnerEntity p2 = validPartner("BETA", "BETA_AS2");
        when(repo.listAll()).thenReturn(List.of(p1), List.of(p1, p2), List.of(p1, p2));

        var service = new PartnerConfigurationService(repo);
        assertEquals(1, service.list().size());
        // 未命中冷却已满足时立即回源加载新伙伴
        assertEquals(2, service.refreshListOnMiss().size());
        verify(repo, times(2)).listAll();

        // 冷却期内连续调用不再穿透数据库
        assertEquals(2, service.refreshListOnMiss().size());
        assertEquals(2, service.refreshListOnMiss().size());
        verify(repo, times(2)).listAll();
    }

    @Test
    void concurrentRefreshListOnMissRespectsCooldownAndPreservesWarmCache() throws Exception {
        IPartnerRepository repo = mock(IPartnerRepository.class);
        PartnerEntity p1 = validPartner("ACME", "ACME_AS2");
        PartnerEntity p2 = validPartner("BETA", "BETA_AS2");
        AtomicInteger callCount = new AtomicInteger();
        CountDownLatch refreshStarted = new CountDownLatch(1);
        CountDownLatch allowRefreshFinish = new CountDownLatch(1);
        when(repo.listAll()).thenAnswer(inv -> {
            int n = callCount.incrementAndGet();
            if (n == 1) {
                return List.of(p1);
            }
            refreshStarted.countDown();
            assertTrue(allowRefreshFinish.await(5, TimeUnit.SECONDS));
            return List.of(p1, p2);
        });

        var service = new PartnerConfigurationService(repo);
        assertEquals(1, service.list().size());

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            Future<List<PartnerEntity>> leader = pool.submit(service::refreshListOnMiss);
            assertTrue(refreshStarted.await(5, TimeUnit.SECONDS));

            // 回源进行期间并发轰炸 refreshListOnMiss：不得阻塞等待 DB、不得再次回源、不得破坏 leader 回填
            List<Future<List<PartnerEntity>>> waiters = new ArrayList<>();
            for (int i = 0; i < 7; i++) {
                waiters.add(pool.submit(service::refreshListOnMiss));
            }
            for (Future<List<PartnerEntity>> waiter : waiters) {
                assertEquals(1, waiter.get(2, TimeUnit.SECONDS).size());
            }
            assertEquals(2, callCount.get());

            allowRefreshFinish.countDown();
            assertEquals(2, leader.get(5, TimeUnit.SECONDS).size());
            // 后续读取直接命中 leader 回填后的缓存，不得发生缓存失活
            assertEquals(2, service.list().size());
            assertEquals(2, service.refreshListOnMiss().size());
            assertEquals(2, callCount.get());
        } finally {
            pool.shutdownNow();
        }

        // 冷启动/失效后缓存为空时并发调用 refreshListOnMiss，仅回源一次且全部返回完整快照
        IPartnerRepository coldRepo = mock(IPartnerRepository.class);
        AtomicInteger coldCalls = new AtomicInteger();
        CountDownLatch coldStarted = new CountDownLatch(1);
        CountDownLatch allowColdFinish = new CountDownLatch(1);
        when(coldRepo.listAll()).thenAnswer(inv -> {
            coldCalls.incrementAndGet();
            coldStarted.countDown();
            assertTrue(allowColdFinish.await(5, TimeUnit.SECONDS));
            return List.of(p1);
        });
        var coldService = new PartnerConfigurationService(coldRepo);
        ExecutorService coldPool = Executors.newFixedThreadPool(8);
        try {
            Future<List<PartnerEntity>> first = coldPool.submit(coldService::refreshListOnMiss);
            assertTrue(coldStarted.await(5, TimeUnit.SECONDS));
            List<Future<List<PartnerEntity>>> followers = new ArrayList<>();
            for (int i = 0; i < 7; i++) {
                followers.add(coldPool.submit(coldService::refreshListOnMiss));
            }
            allowColdFinish.countDown();
            assertEquals(1, first.get(5, TimeUnit.SECONDS).size());
            for (Future<List<PartnerEntity>> follower : followers) {
                assertEquals(1, follower.get(5, TimeUnit.SECONDS).size());
            }
            assertEquals(1, coldService.list().size());
            assertEquals(1, coldCalls.get());
        } finally {
            coldPool.shutdownNow();
        }
    }

    private static PartnerEntity validPartner(String code, String as2Id) {
        return PartnerEntity.builder()
                .partnerCode(code)
                .partnerName(code + " Corp")
                .status(EdiEnum.PartnerStatus.ENABLED)
                .mode(EdiEnum.PartnerMode.LIVE)
                .as2Id(as2Id)
                .selfAs2Id("YT_SELF")
                .as2Url("https://edi.example.test/as2")
                .signAlgorithm("SHA-256")
                .encryptAlgorithm("AES256_CBC")
                .compress(true)
                .mdnMode(EdiEnum.MdnMode.SYNC)
                .mdnSigned(true)
                .connectTimeoutMs(5000)
                .readTimeoutMs(5000)
                .x12Version("00401")
                .gsVersion("004010")
                .usageIndicator("T")
                .elementSeparator('*')
                .segmentTerminator('~')
                .componentSeparator('>')
                .build();
    }
}
