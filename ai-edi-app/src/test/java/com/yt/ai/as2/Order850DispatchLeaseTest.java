package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.translation.service.X12TestMessageGenerator;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;

class Order850DispatchLeaseTest {
    @TempDir Path dir;

    @Test void maximumHttpTimeoutKeepsJobsAndBothSlotsOwnedDuringResponseWindow() throws Exception {
        var h = new Order850RuntimeTest();
        var calls = new AtomicInteger();
        try {
            var json = new ObjectMapper();
            var rt = h.runtime(h.partners(h.partner()), json, dir.toString(),
                    "test-long-keystore-password", (config, body, key) -> {
                calls.incrementAndGet();
                var jdbc = PersistenceTestSupport.jdbc(h.database);
                long now = System.currentTimeMillis();
                long jobDeadline = jdbc.queryForObject(
                        "SELECT MIN(lease_until) FROM edi_850_job WHERE status='DISPATCHING'", Long.class);
                long slotDeadline = jdbc.queryForObject(
                        "SELECT MIN(lease_until) FROM edi_850_dispatch_slot WHERE owner IS NOT NULL", Long.class);
                // Reserve most of the 30s margin; ordinary fixture overhead must not affect this check.
                assertTrue(jobDeadline - now >= 145000, "Job lease must cover 121s HTTP wait and completion margin");
                assertTrue(slotDeadline - now >= 145000, "Both concurrency slots must cover the same window");

                // Advance lease age by 120s without sleeping or calling an external endpoint.
                jdbc.update("UPDATE edi_850_job SET lease_until=lease_until-120000 WHERE status='DISPATCHING'");
                jdbc.update("UPDATE edi_850_dispatch_slot SET lease_until=lease_until-120000 WHERE owner IS NOT NULL");
                h.database.recover();
                assertEquals("DISPATCHING", jdbc.queryForObject("SELECT status FROM edi_850_job", String.class));
                assertFalse(h.database.acquireSlots("TEST", "competitor", 1, 1, 120000));
                throw new HttpTimeoutException("simulated timeout");
            });
            rt.configure("TEST", h.config());
            rt.configureHttp("TEST", new Order850Runtime.HttpNode(true, false,
                    "https://example.com/orders", "POST", "OBJECT", "NONE", "", "", null,
                    Map.of(), 120000, "JSON_FIELDS"));
            var payload = X12TestMessageGenerator.generate(h.partner(),
                    X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8);
            h.inbox(new As2FileStore(dir, json), "long-http-window", payload);
            rt.poll();
            rt.awaitIdle();
            var job = rt.jobs("TEST").get(0);
            assertEquals("UNCONFIRMED", rt.push("TEST", job.id(), true).status());
            rt.poll();
            rt.awaitIdle();
            assertEquals(1, calls.get(), "Uncertain delivery must never automatically resend");
            var jdbc = PersistenceTestSupport.jdbc(h.database);
            assertEquals(0, jdbc.queryForObject(
                    "SELECT COUNT(*) FROM edi_850_dispatch_slot WHERE owner IS NOT NULL", Integer.class));
        } finally {
            h.close();
        }
    }
}
