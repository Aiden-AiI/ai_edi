package com.yt.ai.as2;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.auth.AdminAuthSettings;
import com.yt.ai.auth.AdminSessionStore;
import com.yt.ai.config.As2Settings;
import com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.As2DedupRecord;
import com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.IncidentPlaybookRecord;
import com.yt.ai.infrastructure.adapter.repository.P1PlatformRepository;
import com.yt.ai.infrastructure.dao.P1PlatformMapper;
import java.nio.file.Path;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class P1HaPlatformTest {

    private static P1PlatformRepository h2PlatformRepo() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:p1_ha_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        return new P1PlatformRepository(new P1PlatformMapper(ds, true));
    }

    @Test
    void incidentAiServiceReloadsStateAcrossInstances(@TempDir Path dir) throws Exception {
        var repo = h2PlatformRepo();
        var mapper = new ObjectMapper();
        var instanceA = new IncidentAiService(null, null, null, null, mapper, dir.toString());
        instanceA.attachPlatformRepository(repo);
        var instanceB = new IncidentAiService(null, null, null, null, mapper, dir.toString());
        instanceB.attachPlatformRepository(repo);

        instanceA.configure(false);
        assertFalse(instanceB.view(null).automatic());

        repo.saveIncidentState(new IncidentPlaybookRecord(
                "default",
                "default",
                true,
                mapper.writeValueAsString(java.util.List.of(new IncidentAiService.Playbook(
                        "fp-1", "NETWORK", "rule", 1, "ok", "2026-11-28T00:00:00Z"))),
                System.currentTimeMillis()));
        assertTrue(instanceB.view(null).automatic());
    }

    @Test
    void adminSessionStoreSharesSessionsAcrossInstancesViaJdbc() {
        var repo = h2PlatformRepo();
        var settings = new AdminAuthSettings();
        settings.setSessionTtlMinutes(30);
        settings.setMaxSessions(50);

        var instanceA = new AdminSessionStore(settings);
        instanceA.attachPlatformRepository(repo);
        var instanceB = new AdminSessionStore(settings);
        instanceB.attachPlatformRepository(repo);

        String token = instanceA.create("alice", "Alice", "LOCAL");
        var foundOnB = instanceB.find(token);
        assertTrue(foundOnB.isPresent());
        assertEquals("alice", foundOnB.get().account());

        instanceB.revokeAccount("alice");
        assertTrue(instanceA.find(token).isEmpty());

        // R-06: eviction must order by created_at across JVMs rather than JVM-local sequence_no
        long now = System.currentTimeMillis();
        repo.createSession(new com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.SessionRecord(
                "hash-old", "default", "old-user", "LOCAL", "Old", now - 5000, now + 600_000, 999L), 2);
        repo.createSession(new com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.SessionRecord(
                "hash-new-jvm", "default", "new-user", "LOCAL", "New", now - 1000, now + 600_000, 1L), 2);
        repo.createSession(new com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.SessionRecord(
                "hash-newest", "default", "newest-user", "LOCAL", "Newest", now, now + 600_000, 2L), 2);
        assertTrue(repo.findSession("hash-old", now).isEmpty());
        assertTrue(repo.findSession("hash-new-jvm", now).isPresent());
        assertTrue(repo.findSession("hash-newest", now).isPresent());
    }

    @Test
    void as2InboundDedupAndPlaybookPersistenceAreAtomic() {
        var repo = h2PlatformRepo();
        long now = System.currentTimeMillis();
        var rec = new As2DedupRecord("PARTNER-A", "<m1@test>", "evt-1", "sha256-abc", "PROCESSING", "", now, now);
        assertTrue(repo.tryAcquireAs2Inbound(rec));
        assertFalse(repo.tryAcquireAs2Inbound(rec));
        repo.completeAs2Inbound("PARTNER-A", "<m1@test>", "COMPLETED", "inbox/evt-1.json", now + 10);
        var loaded = repo.findAs2Inbound("PARTNER-A", "<m1@test>");
        assertTrue(loaded.isPresent());
        assertEquals("COMPLETED", loaded.get().status());
        assertEquals("inbox/evt-1.json", loaded.get().replyBlobKey());

        repo.saveIncidentState(new IncidentPlaybookRecord("default", "default", false, "[{\"fingerprint\":\"f1\"}]", now));
        var pb = repo.loadIncidentState("default");
        assertTrue(pb.isPresent());
        assertFalse(pb.get().automatic());
    }

    @Test
    void configurationWriterLeaseSkipsFileLockInClusterMode(@TempDir Path dir) throws Exception {
        var settings = new As2Settings();
        settings.setDataDir(dir.toString());
        settings.setClusterMode(true);
        var mapper = new ObjectMapper();
        try (var lease1 = new ConfigurationWriterLease(settings, mapper);
                var lease2 = new ConfigurationWriterLease(settings, mapper)) {
            assertNotNull(lease1);
            assertNotNull(lease2);
        }
    }
}
