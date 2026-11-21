package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.runtime.AgentConversationLease;
import com.yt.ai.as2.runtime.AgentConversationLease.Lease;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentConversationLeaseTest {
    @TempDir Path directory;
    final ObjectMapper json = new ObjectMapper();
    AiEvidenceRepository store;
    AgentConversationLease leases;
    @BeforeEach void setup() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var db = PersistenceTestSupport.orderDatabase(source, json);
        store = PersistenceTestSupport.evidence(source, json, db, directory.toString());
        leases = new AgentConversationLease(store);
    }
    @AfterEach void close() { store.close(); }
    EdiAgentService.Message message(String id) {
        return new EdiAgentService.Message(id,"conversation","assistant","queued","QUEUED","",List.of(),Instant.now().toString());
    }
    void admit(EdiAgentService.Message task) {
        store.transaction(() -> { leases.acquire(task.conversationId(), task.id()); store.put("MESSAGE", task.id(), task.conversationId(), task); return null; });
    }
    Lease lease() { return store.get(AgentConversationLease.KIND, AgentConversationLease.key("conversation"), Lease.class); }

    @Test void twoIndependentOwnersHaveOneAdmissionAndNoOrphanMessages() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var barrier = new CyclicBarrier(2);
        try {
            Callable<Boolean> attempt = () -> {
                barrier.await(5, TimeUnit.SECONDS);
                var task = message(UUID.randomUUID().toString());
                try {
                    store.transaction(() -> { new AgentConversationLease(store).acquire(task.conversationId(),task.id()); store.put("MESSAGE",task.id(),task.conversationId(),task); return null; });
                    return true;
                } catch (IllegalStateException busy) { return false; }
            };
            var results = pool.invokeAll(List.of(attempt,attempt));
            assertEquals(1,results.stream().filter(f -> { try { return f.get(); } catch(Exception e) { throw new AssertionError(e); } }).count());
            assertEquals(1,store.list("MESSAGE","conversation",EdiAgentService.Message.class).size());
            assertEquals(1,lease().generation());
        } finally { pool.shutdownNow(); }
    }

    @Test void admissionFailureRollsBackLeaseAndMessage() {
        var task = message("first");
        assertThrows(IllegalStateException.class, () -> store.transaction(() -> {
            leases.acquire(task.conversationId(),task.id()); store.put("MESSAGE",task.id(),task.conversationId(),task);
            throw new IllegalStateException("injected write failure");
        }));
        assertNull(lease()); assertNull(store.get("MESSAGE",task.id(),EdiAgentService.Message.class));
        admit(message("second")); assertEquals("second",lease().taskId());
    }
    @Test void terminalCompletionReleasesAdmissionWithoutRacingNextGenerationCas() {
        var first=message("first");admit(first);var previous=lease();
        var done=new EdiAgentService.Message(first.id(),first.conversationId(),first.role(),"done","COMPLETED","",List.of(),first.timestamp());
        assertTrue(leases.replace(first,done));leases.release(first);
        assertEquals(previous,lease());admit(message("second"));
        assertEquals(2,lease().generation());assertEquals("second",lease().taskId());
    }

    @Test void expiredGenerationCannotPublishWriteOrReleaseNewGeneration() {
        var first = message("first"); admit(first);
        var previous = lease();
        store.put(AgentConversationLease.KIND,AgentConversationLease.key("conversation"),"conversation",new Lease("conversation","first",previous.generation(),1));
        assertFalse(leases.owns(first));
        assertThrows(AgentConversationLease.LostLease.class, () -> leases.guarded(first, () -> "late"));
        admit(message("second"));
        assertEquals("ERROR",store.get("MESSAGE","first",EdiAgentService.Message.class).status());
        assertEquals(2,lease().generation());
        assertFalse(leases.replace(first,new EdiAgentService.Message("first","conversation","assistant","late","COMPLETED","",List.of(),first.timestamp())));
        assertThrows(AgentConversationLease.LostLease.class,() -> leases.guarded(first, () -> { store.put("PLAN","stale","conversation",List.of()); return null; }));
        assertNull(store.get("PLAN","stale",Object.class));
        leases.release(first); assertEquals("second",lease().taskId()); assertTrue(leases.owns(message("second")));
    }

    @Test void fencedWriteFailureRollsBackBusinessRecordsAndKeepsOwner() {
        var first = message("first"); admit(first);
        assertThrows(IllegalStateException.class, () -> leases.guarded(first, () -> {
            store.put("PLAN","draft","conversation",List.of("temporary"));
            throw new IllegalStateException("injected business failure");
        }));
        assertNull(store.get("PLAN","draft",Object.class));
        assertTrue(leases.owns(first));
        assertEquals("QUEUED",store.get("MESSAGE","first",EdiAgentService.Message.class).status());
    }

    @Test void startupPreservesLiveLeaseAndExpiryClosesRecentlyUpdatedMessage() {
        var first = message("first"); admit(first);
        store.interruptAgentMessages(); assertEquals("QUEUED",store.get("MESSAGE","first",EdiAgentService.Message.class).status());
        var previous = lease();
        store.put(AgentConversationLease.KIND,AgentConversationLease.key("conversation"),"conversation",new Lease("conversation","first",previous.generation(),1));
        // A recent progress write must not postpone the lease's absolute deadline.
        store.put("MESSAGE","first","conversation",first);
        store.expireTasks(1);
        assertEquals("ERROR",store.get("MESSAGE","first",EdiAgentService.Message.class).status());
    }

    @Test void remoteCancelFencesLateModelResultAndNewInstanceCanContinue() throws Exception {
        var model = mock(AiModelService.class); var partners = mock(PartnerConfigurationService.class);
        when(partners.list()).thenReturn(List.of());
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var calls = new AtomicInteger();
        when(model.completeForHost(anyString(),anyString(),anyString())).thenAnswer(invocation -> {
            if(calls.incrementAndGet()==1) { entered.countDown(); assertTrue(release.await(5,TimeUnit.SECONDS)); return "{\"action\":\"prepare_partner\",\"fields\":{\"partnerCode\":\"OLD\"}}"; }
            return "{\"action\":\"list_partners\"}";
        });
        var a = new EdiAgentService(store,model,mock(Order850Database.class),mock(Order850Runtime.class),partners,mock(OpenObserveLogService.class),mock(As2Runtime.class),json);
        var b = new EdiAgentService(store,model,mock(Order850Database.class),mock(Order850Runtime.class),partners,mock(OpenObserveLogService.class),mock(As2Runtime.class),json);
        try {
            var c = a.create(""); var first = a.send(c.id(),"创建伙伴"); assertTrue(entered.await(5,TimeUnit.SECONDS));
            var second = b.send(c.id(),"列出伙伴");
            assertEquals("QUEUED",store.get("MESSAGE",second.id(),EdiAgentService.Message.class).status());
            b.recoverInterrupted(); assertEquals("RUNNING",store.get("MESSAGE",first.id(),EdiAgentService.Message.class).status());
            b.cancel(c.id(),first.id());
            for(int i=0;i<500 && !store.get("MESSAGE",second.id(),EdiAgentService.Message.class).status().equals("COMPLETED");i++) Thread.sleep(10);
            assertEquals("COMPLETED",store.get("MESSAGE",second.id(),EdiAgentService.Message.class).status(),
                    store.get("MESSAGE",second.id(),EdiAgentService.Message.class).text());
            release.countDown();
            for(int i=0;i<500 && store.list("TOOL",c.id(),Map.class).stream().noneMatch(t -> first.id().equals(t.get("messageId")));i++) Thread.sleep(10);
            assertTrue(store.list("TOOL",c.id(),Map.class).stream().anyMatch(t -> first.id().equals(t.get("messageId"))));
            assertEquals("CANCELLED",store.get("MESSAGE",first.id(),EdiAgentService.Message.class).status());
            assertTrue(store.list("PLAN",c.id(),EdiAgentService.Plan.class).isEmpty());
            assertEquals(4,b.messages(c.id()).size());
        } finally { release.countDown(); a.stop(); b.stop(); }
    }
}
