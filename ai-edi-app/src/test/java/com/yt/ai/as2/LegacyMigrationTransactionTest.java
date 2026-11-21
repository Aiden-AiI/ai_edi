package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.nio.file.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LegacyMigrationTransactionTest {
    @TempDir Path directory;
    ObjectMapper json;
    Order850Database database;
    Order850Workers workers;
    Order850Runtime runtime;

    @BeforeEach void setup() throws Exception {
        json=spy(new ObjectMapper());
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1","sa","");
        database=PersistenceTestSupport.orderDatabase(ds,json);workers=new Order850Workers(2,1,8,120000);
        var helper=new Order850RuntimeTest();
        runtime=new Order850Runtime(helper.partners(helper.partner()),json,directory.toString(),"long-test-keystore-password",
                (configuration,body,key)->{fail("migration must not send");return null;},database,workers,PersistenceTestSupport.mappings(ds,json));
        Path folder=Files.createDirectories(directory.resolve("order850/jobs"));
        for(int i=0;i<151;i++) {
            String id=String.format("%064x",i);
            var job=new Order850Runtime.Job(id,"source","TEST","ORDER-"+i,"T","hash",json.createObjectNode(),
                    i==0?"DISPATCHING":"READY","legacy",Instant.now().toString());
            Files.writeString(folder.resolve(id+".json"),json.writeValueAsString(job));
        }
    }
    @AfterEach void close(){workers.close();}
    @Test void fileDecodingIsOutsideTransactionAndAllBatchesCompleteWithoutSending() throws Exception {
        AtomicInteger decoded=new AtomicInteger();
        doAnswer(invocation->{assertFalse(TransactionSynchronizationManager.isActualTransactionActive());decoded.incrementAndGet();return invocation.callRealMethod();})
                .when(json).readValue(any(byte[].class),any(Class.class));
        runtime.migrate();
        assertEquals(151,decoded.get());assertTrue(database.migrated());
        assertEquals(151,database.jobs(null,null,null,1,100).total());
        assertEquals("UNCONFIRMED",database.job(String.format("%064x",0)).status());
    }
    @Test void interruptionAfterOneBatchLeavesMarkerIncompleteAndRerunDeduplicates() throws Exception {
        AtomicInteger decoded=new AtomicInteger();AtomicBoolean failOnce=new AtomicBoolean(true);
        doAnswer(invocation->{
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            if(decoded.incrementAndGet()==101&&failOnce.getAndSet(false))throw new IllegalStateException("injected migration preparation failure");
            return invocation.callRealMethod();
        }).when(json).readValue(any(byte[].class),any(Class.class));
        assertThrows(IllegalStateException.class,()->runtime.migrate());
        assertFalse(database.migrated());assertEquals(100,database.jobs(null,null,null,1,100).total());
        runtime.migrate();assertTrue(database.migrated());assertEquals(151,database.jobs(null,null,null,1,100).total());
        runtime.migrate();assertEquals(151,database.jobs(null,null,null,1,100).total());
    }
    @Test void disabledFileImportKeepsHistoryButStillRepairsPersistentInboxOnEveryRestart() throws Exception {
        ReflectionTestUtils.setField(runtime, "legacyFileImportEnabled", false);
        var store = new As2FileStore(directory, json);
        String id = "accepted";
        store.write("inbox/" + id + ".json", json.createObjectNode());
        store.write("events/" + id + ".json", new As2Runtime.Event(id, "TEST", "IN", "message", "RECEIVED", Instant.now().toString(), "accepted", "hash", 0));
        store.write("receipts/" + id + ".json", new As2Runtime.StoredReceipt(200, Map.of(), new byte[0]));
        store.write("inbox/no-receipt.json", json.createObjectNode());
        store.write("events/no-receipt.json", new As2Runtime.Event("no-receipt", "TEST", "IN", "other", "RECEIVED", Instant.now().toString(), "pending", "hash", 0));
        runtime.migrate();
        assertFalse(database.migrated());
        assertEquals(0, database.jobs(null, null, null, 1, 100).total());
        try (var files = Files.list(directory.resolve("order850/jobs"))) {
            assertEquals(151, files.count());
        }
        assertEquals(List.of(id), database.inboxCandidates(10).stream().map(i -> i.id()).toList());
        runtime.migrate();
        assertEquals(1, database.inboxCandidates(10).size());
        // Explicit compatibility import later remains possible; no completion marker was forged while disabled.
        ReflectionTestUtils.setField(runtime, "legacyFileImportEnabled", true);
        runtime.migrate();
        assertTrue(database.migrated());
        assertEquals(151, database.jobs(null, null, null, 1, 100).total());
        assertEquals("UNCONFIRMED", database.job(String.format("%064x", 0)).status());
    }

    @Test void completedHistoricalImportDoesNotDisableStartupQueueRepair() throws Exception {
        runtime.migrate();
        assertTrue(database.migrated());
        var store = new As2FileStore(directory, json);
        store.write("inbox/repaired.json", json.createObjectNode());
        store.write("events/repaired.json", new As2Runtime.Event("repaired", "TEST", "IN", "message", "RECEIVED", Instant.now().toString(), "accepted", "hash", 0));
        store.write("receipts/repaired.json", new As2Runtime.StoredReceipt(200, Map.of(), new byte[0]));
        ReflectionTestUtils.setField(runtime, "legacyFileImportEnabled", false);
        runtime.migrate();
        assertEquals(List.of("repaired"), database.inboxCandidates(10).stream().map(i -> i.id()).toList());
    }

    @Test void queueRepairRestartReplaysOnlyPendingReceipts() throws Exception {
        var store=new As2FileStore(directory,json);
        store.write("inbox/old.json",json.createObjectNode());
        store.write("events/old.json",new As2Runtime.Event("old","TEST","IN","old-message","RECEIVED",Instant.now().toString(),"accepted","hash",0));
        store.write("receipts/old.json",new As2Runtime.StoredReceipt(200,Map.of(),new byte[0]));
        try(var initial=new OrderLegacyMigration(store,json,database)){initial.migrate(false);}
        Files.writeString(store.pathForRead("events/old.json"),"do not enumerate this completed archive on restart");
        store.write("inbox/new.json",json.createObjectNode());
        store.write("events/new.json",new As2Runtime.Event("new","TEST","IN","new-message","RECEIVED",Instant.now().toString(),"accepted","hash",0));
        store.write("receipts/new.json",new As2Runtime.StoredReceipt(200,Map.of(),new byte[0]));
        var observed=spy(new As2FileStore(directory,json));
        try(var restarted=new OrderLegacyMigration(observed,json,database)){restarted.migrate(false);}
        verify(observed,never()).files("inbox");verify(observed,never()).read(eq("events/old.json"),any());
        assertTrue(database.inboxCandidates(10).stream().anyMatch(i->i.id().equals("new")));
        try(var pending=store.files("queue-pending")){assertEquals(0,pending.count());}
    }

    @Test void firstQueueRepairUsesBoundedBatchesBeforeMarkingComplete() throws Exception {
        var store=mock(As2FileStore.class);var db=mock(Order850Database.class);
        when(store.files("inbox")).thenAnswer(invocation->IntStream.range(0,2001).mapToObj(i->Path.of("event-"+i+".json")));
        when(store.read(startsWith("events/"),eq(As2Runtime.Event.class))).thenReturn(new As2Runtime.Event("event","TEST","IN","message","RECEIVED",Instant.now().toString(),"","hash",0));
        when(store.read(startsWith("receipts/"),eq(As2Runtime.StoredReceipt.class))).thenReturn(new As2Runtime.StoredReceipt(200,Map.of(),new byte[0]));
        try(var migration=new OrderLegacyMigration(store,json,db)) {
            migration.migrate(false);verify(db,times(2000)).enqueue(anyString(),anyString(),anyString());
            verify(store,never()).write(eq("queue-bootstrap.json"),any());
            migration.repairQueue();verify(db,times(2001)).enqueue(anyString(),anyString(),anyString());
            verify(store).write(eq("queue-bootstrap.json"),any());
        }
    }
}
