package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Exercises receive admission and cleanup with database faults, without network or crypto setup. */
class As2ReceiveConcurrencyTest {
    private static final byte[] WIRE = new byte[0];
    private final Order850Database queue = mock(Order850Database.class);
    private final DataAccessResourceFailureException cleanupFailure =
        new DataAccessResourceFailureException("simulated receive slot cleanup failure");

    @TempDir
    Path directory;

    private As2Runtime runtime;

    @BeforeEach
    void runtime() {
        var partners = mock(PartnerConfigurationService.class);
        when(partners.list()).thenReturn(List.of());
        runtime = new As2Runtime(partners, new ObjectMapper(), directory.toString(), "");
        runtime.configureReceiveLimit(2);
        runtime.attachQueue(queue);
        when(queue.acquireReceive(anyString(), anyString(), eq(120000L))).thenReturn(true);
    }

    @Test
    void cleanupFailureDoesNotExhaustLocalReceiveSlots() throws Exception {
        doThrow(cleanupFailure).when(queue).releaseSlots(anyString());
        for (int i = 0; i < 5; i++) {
            assertSame(cleanupFailure, assertThrows(DataAccessResourceFailureException.class,
                () -> runtime.receive(headers(), WIRE, "127.0.0.1")));
        }

        var acquiredOwners = ArgumentCaptor.forClass(String.class);
        var releasedOwners = ArgumentCaptor.forClass(String.class);
        verify(queue, times(5)).acquireReceive(anyString(), acquiredOwners.capture(), eq(120000L));
        verify(queue, times(5)).releaseSlots(releasedOwners.capture());
        assertEquals(acquiredOwners.getAllValues(), releasedOwners.getAllValues());
        assertEquals(5, new HashSet<>(acquiredOwners.getAllValues()).size());
        assertEquals(5L, runtime.metrics().get("as2.receiveCount"));
        assertEquals(0L, runtime.metrics().get("as2.receiveRejected"));
    }

    @Test
    void protocolFailureWithSuccessfulCleanupReturnsLocalSlots() {
        for (int i = 0; i < 5; i++) {
            assertEquals("未知 AS2 身份组合", assertThrows(IllegalArgumentException.class,
                () -> runtime.receive(headers(), WIRE, "127.0.0.1")).getMessage());
        }
        verify(queue, times(5)).releaseSlots(anyString());
        assertEquals(0L, runtime.metrics().get("as2.receiveRejected"));
    }

    @Test
    void failedDatabaseClaimDoesNotReleaseAnUnownedSlotOrLeakLocalSlots() {
        var claimFailure = new DataAccessResourceFailureException("simulated receive claim failure");
        when(queue.acquireReceive(anyString(), anyString(), eq(120000L))).thenThrow(claimFailure);
        for (int i = 0; i < 5; i++) {
            assertSame(claimFailure, assertThrows(DataAccessResourceFailureException.class,
                () -> runtime.receive(headers(), WIRE, "127.0.0.1")));
        }
        verify(queue, never()).releaseSlots(anyString());
        assertEquals(0L, runtime.metrics().get("as2.receiveRejected"));
    }

    @Test
    void rejectedDatabaseClaimReturns503AndAllowsLaterAdmission() throws Exception {
        when(queue.acquireReceive(anyString(), anyString(), eq(120000L))).thenReturn(false);
        for (int i = 0; i < 5; i++) {
            var reply = runtime.receive(headers(), WIRE, "127.0.0.1");
            assertEquals(503, reply.status());
            assertEquals(List.of("2"), reply.headers().get("Retry-After"));
        }
        verify(queue, never()).releaseSlots(anyString());

        when(queue.acquireReceive(anyString(), anyString(), eq(120000L))).thenReturn(true);
        assertThrows(IllegalArgumentException.class, () -> runtime.receive(headers(), WIRE, "127.0.0.1"));
        verify(queue).releaseSlots(anyString());
        assertEquals(5L, runtime.metrics().get("as2.receiveRejected"));
    }

    @Test
    void missingHeadersReleaseLocalSlotsBeforeAnyDatabaseClaim() {
        for (int i = 0; i < 5; i++) {
            assertEquals("AS2 身份请求头缺失或重复", assertThrows(IllegalArgumentException.class,
                () -> runtime.receive(Map.of(), WIRE, "127.0.0.1")).getMessage());
        }
        verifyNoInteractions(queue);
        assertEquals(0L, runtime.metrics().get("as2.receiveRejected"));
    }

    @Test
    void cleanupFailuresRestoreExactlyConfiguredConcurrencyWithoutExtraPermits() throws Exception {
        doThrow(cleanupFailure).when(queue).releaseSlots(anyString());
        for (int i = 0; i < 5; i++) {
            assertSame(cleanupFailure, assertThrows(DataAccessResourceFailureException.class,
                () -> runtime.receive(headers(), WIRE, "127.0.0.1")));
        }
        clearInvocations(queue);

        var bothInCleanup = new CountDownLatch(2);
        var finishCleanup = new CountDownLatch(1);
        doAnswer(call -> {
            bothInCleanup.countDown();
            if (!finishCleanup.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Test timed out waiting to finish cleanup");
            }
            throw cleanupFailure;
        }).when(queue).releaseSlots(anyString());

        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> assertSame(cleanupFailure,
                assertThrows(DataAccessResourceFailureException.class,
                    () -> runtime.receive(headers(), WIRE, "127.0.0.1"))));
            var second = executor.submit(() -> assertSame(cleanupFailure,
                assertThrows(DataAccessResourceFailureException.class,
                    () -> runtime.receive(headers(), WIRE, "127.0.0.1"))));
            assertTrue(bothInCleanup.await(5, TimeUnit.SECONDS), "Both configured receive slots must be usable");

            var rejected = runtime.receive(headers(), WIRE, "127.0.0.1");
            assertEquals(503, rejected.status(), "Cleanup failure must not create extra permits");
            assertEquals(List.of("2"), rejected.headers().get("Retry-After"));
            verify(queue, times(2)).acquireReceive(anyString(), anyString(), eq(120000L));

            finishCleanup.countDown();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);

            doNothing().when(queue).releaseSlots(anyString());
            assertThrows(IllegalArgumentException.class, () -> runtime.receive(headers(), WIRE, "127.0.0.1"));
            assertEquals(1L, runtime.metrics().get("as2.receiveRejected"));
        } finally {
            finishCleanup.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static Map<String, List<String>> headers() {
        return Map.of("AS2-From", List.of("UNKNOWN_PEER"), "AS2-To", List.of("SELF"),
            "Message-ID", List.of("<receive-concurrency-test@example.invalid>"));
    }
}
