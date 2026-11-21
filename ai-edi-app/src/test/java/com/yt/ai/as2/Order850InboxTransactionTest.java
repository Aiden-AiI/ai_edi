package com.yt.ai.as2;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;


import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.translation.service.Order850Translator;
import com.yt.ai.domain.translation.service.X12TestMessageGenerator;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class Order850InboxTransactionTest {
    @TempDir Path directory;
    final Order850RuntimeTest helper = new Order850RuntimeTest();
    ObjectMapper json;
    Order850Runtime runtime;
    Order850Database database;
    JdbcTemplate jdbc;
    String source;

    @BeforeEach void setup() throws Exception {
        json = spy(new ObjectMapper());
        runtime = helper.runtime(helper.partners(helper.partner()), json, directory.toString(),
                "long-test-keystore-password", (configuration, body, key) -> { fail("inbox preparation must not send HTTP"); return null; });
        database = spy(helper.database);
        runtime = new Order850Runtime(helper.partners(helper.partner()), json, directory.toString(),
                "long-test-keystore-password", (configuration, body, key) -> { fail("must not send"); return null; }, database, helper.workers, PersistenceTestSupport.mappings(PersistenceTestSupport.jdbc(database).getDataSource(), json));
        jdbc = PersistenceTestSupport.jdbc(database);
        runtime.configure("TEST", helper.config());
        byte[] payload = X12TestMessageGenerator.generate(helper.partner(), X12TestMessageGenerator.Direction.INBOUND)
                .content().getBytes(StandardCharsets.UTF_8);
        helper.database = database;
        source = helper.inbox(new As2FileStore(directory, json), "tx-inbox", payload);
    }
    @AfterEach void close() { helper.close(); }

    @Test void fileReadsParsingAndSnapshotSerializationDoNotHoldDatabaseTransaction() throws Exception {
        AtomicInteger reads = new AtomicInteger(), parses = new AtomicInteger(), snapshots = new AtomicInteger();
        doAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            reads.incrementAndGet(); return invocation.callRealMethod();
        }).when(json).readValue(any(byte[].class), any(Class.class));
        doAnswer(invocation -> {
            if (invocation.getArgument(0) instanceof Order850Runtime.MappingSnapshot) {
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive()); snapshots.incrementAndGet();
            }
            return invocation.callRealMethod();
        }).when(json).writeValueAsBytes(any());
        var translator = spy(new Order850Translator());
        doAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            parses.incrementAndGet(); return invocation.callRealMethod();
        }).when(translator).parse(anyString(), any());
        ReflectionTestUtils.setField(runtime, "translator", translator);
        runtime.poll(); runtime.awaitIdle();
        assertTrue(reads.get() > 0); assertEquals(1, parses.get()); assertEquals(1, snapshots.get());
        assertEquals(1, runtime.jobs("TEST").size()); assertEquals("DONE", inboxStatus());
        assertEquals("PARSED", database.source(source).status());
    }

    @Test void failedTerminalWriteRollsBackJobsSourceAndRunAndRetryRecovers() throws Exception {
        AtomicBoolean failOnce = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (failOnce.getAndSet(false)) throw new IllegalStateException("injected terminal write failure");
            return invocation.callRealMethod();
        }).when(database).finishInbox(eq(source), anyString(), anyBoolean(), anyString());
        runtime.poll(); runtime.awaitIdle();
        assertTrue(runtime.jobs("TEST").isEmpty());
        assertEquals("WAITING", inboxStatus()); assertEquals("PROCESSING_ERROR", database.source(source).status());
        assertEquals(List.of("SYSTEM"), database.run(source).steps().stream().map(Order850Runtime.Step::node).toList());
        database.wake("TEST"); runtime.poll(); runtime.awaitIdle();
        assertEquals(1, runtime.jobs("TEST").size()); assertEquals("DONE", inboxStatus());
        assertEquals("PARSED", database.source(source).status());
    }

    @Test void expiredPublisherCannotOverwriteTheNextOwnersCommittedMapping() throws Exception {
        CountDownLatch writing = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean blockOnce = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (invocation.getArgument(0) instanceof Order850Runtime.MappingSnapshot && blockOnce.getAndSet(false)) {
                writing.countDown(); if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("test publication timeout");
            }
            return invocation.callRealMethod();
        }).when(json).writeValueAsBytes(any());
        runtime.poll();
        try {
            assertTrue(writing.await(5, TimeUnit.SECONDS));
            jdbc.update("UPDATE edi_850_inbox SET lease_until=0 WHERE id=?", source); database.recover();
            var next = new Order850Runtime(helper.partners(helper.partner()), json, directory.toString(),
                    "long-test-keystore-password", (configuration, body, key) -> { fail("must not send"); return null; }, database, helper.workers, PersistenceTestSupport.mappings(PersistenceTestSupport.jdbc(database).getDataSource(), json));
            next.configureMap("TEST", new OrderMappingEngine.Config(0, List.of(
                    new OrderMappingEngine.Rule("DETAIL", "", "aces_part_name", "CONSTANT", "NEW-OWNER", true))));
            var inbox = new IOrder850Repository.Inbox(source, "TEST", "tx-inbox");
            ReflectionTestUtils.invokeMethod(next, "processInbox", inbox);
            assertEquals("READY", inboxStatus()); assertTrue(runtime.jobs("TEST").isEmpty());
            release.countDown(); runtime.awaitIdle();
            assertTrue(runtime.jobs("TEST").isEmpty()); // Expired worker did not commit database results.
            ReflectionTestUtils.invokeMethod(next, "processInbox", inbox);
            assertEquals("DONE", inboxStatus()); assertEquals(1, runtime.jobs("TEST").size());
            assertEquals("NEW-OWNER", runtime.jobs("TEST").get(0).body().path("yt_order").path("yt_order_detail").path("aces_part_name").asText());
            assertEquals(1, new As2FileStore(directory, json).read("order850/maps/" + source + ".json", Order850Runtime.MappingSnapshot.class).revision());
        } finally { release.countDown(); runtime.awaitIdle(); }
    }
    String inboxStatus() { return jdbc.queryForObject("SELECT status FROM edi_850_inbox WHERE id=?", String.class, source); }
}
