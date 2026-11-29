package com.yt.ai.ops;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository.Entry;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository.UnifiedQuery;
import com.yt.ai.infrastructure.adapter.repository.EventIndexRepository;
import com.yt.ai.infrastructure.adapter.repository.MetricsRollupRepository;
import com.yt.ai.infrastructure.dao.As2EventIndexMapper;
import com.yt.ai.infrastructure.dao.MetricsRollupMapper;
import com.yt.ai.infrastructure.dao.Order850Mapper;
import com.yt.ai.trigger.http.ManagementErrorResponses;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

class P2ObservabilityAndErrorTest {

    @Test
    void managementErrorResponsesMapsNoSuchElementCleanly() {
        var partnerErr = ManagementErrorResponses.legacy(new NoSuchElementException("伙伴不存在"));
        assertEquals("1001", partnerErr.getCode());
        assertEquals("伙伴不存在", partnerErr.getInfo());

        var otherErr = ManagementErrorResponses.legacy(new NoSuchElementException("通信记录不存在"));
        assertEquals("404", otherErr.getCode());
        assertEquals("通信记录不存在", otherErr.getInfo());

        var as2PartnerErr = ManagementErrorResponses.as2(new NoSuchElementException("伙伴不存在"));
        assertEquals(404, as2PartnerErr.getStatusCode().value());
        assertEquals("1001", as2PartnerErr.getBody().getCode());
    }

    @Test
    void unifiedMessageSearchAndSlaRollupEnforcePartnerScopes() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:p2_obs_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        var json = new ObjectMapper();
        new Order850Mapper(ds, json, true);
        var eventMapper = new As2EventIndexMapper(ds);
        var eventRepo = new EventIndexRepository(eventMapper);
        var rollupMapper = new MetricsRollupMapper(ds, true);
        var rollupRepo = new MetricsRollupRepository(rollupMapper);

        long now = 1_760_000_000_000L;
        eventRepo.save(
                new Entry("ev-a1", "PARTNER_A", "IN", "<m-a1@test>", "h1", "RECEIVED", now - 60_000, ",850,",
                        "{\"event\":{\"id\":\"ev-a1\",\"partnerCode\":\"PARTNER_A\",\"direction\":\"IN\",\"messageId\":\"<m-a1@test>\",\"status\":\"RECEIVED\",\"timestamp\":\"2026-11-29T00:00:00Z\",\"detail\":\"ok\",\"bytes\":100},\"metadata\":{\"docTypes\":[\"850\"],\"orderNumbers\":[\"PO-1001\"]}}"),
                List.of("PO-1001"), null, false);
        eventRepo.save(
                new Entry("ev-b1", "PARTNER_B", "OUT", "<m-b1@test>", "h2", "SEND_FAILED", now - 30_000, ",856,",
                        "{\"event\":{\"id\":\"ev-b1\",\"partnerCode\":\"PARTNER_B\",\"direction\":\"OUT\",\"messageId\":\"<m-b1@test>\",\"status\":\"SEND_FAILED\",\"timestamp\":\"2026-11-29T00:00:30Z\",\"detail\":\"err\",\"bytes\":200},\"metadata\":{\"docTypes\":[\"856\"],\"orderNumbers\":[\"PO-2002\"]}}"),
                List.of("PO-2002"), null, false);

        // Cross-partner search finds both when wildcard
        var all = eventRepo.unifiedPage(new UnifiedQuery(null, Set.of("*"), null, null, null, null, 1, 20));
        assertEquals(2L, all.total());

        // Search by PO finds exact order across partners
        var byPo = eventRepo.unifiedPage(new UnifiedQuery(null, Set.of("*"), null, null, null, "PO-2002", 1, 20));
        assertEquals(1L, byPo.total());

        // Scoped query only returns PARTNER_A
        var scopedA = eventRepo.unifiedPage(new UnifiedQuery(null, Set.of("PARTNER_A"), null, null, null, null, 1, 20));
        assertEquals(1L, scopedA.total());

        // Empty scope fails closed
        var empty = eventRepo.unifiedPage(new UnifiedQuery(null, Set.of(), null, null, null, null, 1, 20));
        assertEquals(0L, empty.total());

        // SLA Rollup computes on-demand and enforces partnerScopes
        var rollupService = new MetricsRollupService(rollupRepo, Clock.fixed(Instant.ofEpochMilli(now), ZoneOffset.UTC));
        var trendAll = rollupService.trends("24h", null, Set.of("*"));
        assertEquals(2L, trendAll.totalCount());
        assertEquals(1L, trendAll.successCount());
        assertEquals(1L, trendAll.failedCount());
        assertEquals(50.0, trendAll.successRatePct());

        var trendA = rollupService.trends("24h", null, Set.of("PARTNER_A"));
        assertEquals(1L, trendA.totalCount());
        assertEquals(100.0, trendA.successRatePct());
    }
}
