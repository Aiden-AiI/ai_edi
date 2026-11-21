package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.runtime.AgentConversationLease;
import com.yt.ai.as2.runtime.AgentDispatchService;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentDispatchIntegrationTest {
    @Test void fullDurableQueueRollsBackNewRequestTitleAndLease() {
        ReflectionTestUtils.setField(store,"maxPendingTasks",1);
        var stopped=agent(store);stopped.stop();
        var first=stopped.create("");stopped.send(first.id(),"first");
        var second=stopped.create("");
        assertThrows(IllegalStateException.class,()->stopped.send(second.id(),"rejected"));
        assertTrue(stopped.messages(second.id()).isEmpty());
        assertNull(store.get(AgentConversationLease.KIND,AgentConversationLease.key(second.id()),AgentConversationLease.Lease.class));
        assertEquals("新对话",stopped.conversations("").stream().filter(c->c.id().equals(second.id())).findFirst().orElseThrow().title());
        verifyNoInteractions(model);
    }
    @TempDir Path directory;
    final ObjectMapper json=new ObjectMapper();
    AiEvidenceRepository store; AiModelService model; AgentDispatchService dispatch; JdbcTemplate jdbc;
    final List<EdiAgentService> agents=new ArrayList<>();
    @BeforeEach void setup() throws Exception {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        store=PersistenceTestSupport.evidence(source,json,PersistenceTestSupport.orderDatabase(source,json),directory.toString());
        jdbc=new JdbcTemplate(source);
        dispatch=new AgentDispatchService(store); model=mock(AiModelService.class);
        when(model.completeForHost(anyString(),anyString(),anyString())).thenReturn("{\"action\":\"reply\",\"text\":\"completed\"}");
    }
    EdiAgentService agent(AiEvidenceRepository repository) {
        var agent=new EdiAgentService(repository,model,mock(Order850Database.class),mock(Order850Runtime.class),mock(PartnerConfigurationService.class),mock(OpenObserveLogService.class),mock(As2Runtime.class),json);
        agents.add(agent); return agent;
    }
    @AfterEach void close() { agents.forEach(EdiAgentService::stop); store.close(); }
    EdiAgentService.Message queued(String conversation,String requestId) {
        var task=new EdiAgentService.Message(UUID.randomUUID().toString(),conversation,"assistant","queued","QUEUED","",List.of(),Instant.now().toString());
        store.transaction(()-> {
            new AgentConversationLease(store).acquire(conversation,task.id());
            store.put("MESSAGE",requestId,conversation,new EdiAgentService.Message(requestId,conversation,"user","ORIGINAL_BOUND_REQUEST","COMPLETED","",List.of(),Instant.now().toString()));
            store.put("MESSAGE",task.id(),conversation,task); dispatch.save(task,requestId,"REQUEST"); return null;
        });
        return task;
    }
    EdiAgentService.Message await(String id) throws Exception {
        for(int i=0;i<500;i++) {
            var task=store.get("MESSAGE",id,EdiAgentService.Message.class);
            if(!Set.of("QUEUED","RUNNING").contains(task.status())) return task;
            Thread.sleep(10);
        }
        throw new AssertionError("Task did not complete");
    }
    void awaitDone(String id) throws Exception {
        for(int i=0;i<500 && !dispatch.get(id).status().equals("DONE");i++) Thread.sleep(10);
        assertEquals("DONE",dispatch.get(id).status());
    }

    @Test void sameConversationRunsQueuedTurnsInOrderWithoutFutureContext() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        var prompts = new CopyOnWriteArrayList<String>();
        when(model.completeForHost(anyString(), anyString(), anyString())).thenAnswer(invocation -> {
            var prompt = invocation.getArgument(1, String.class);
            prompts.add(prompt);
            if (prompts.size() == 1) {
                entered.countDown();
                assertTrue(release.await(10, TimeUnit.SECONDS));
            }
            return "{\"action\":\"reply\",\"text\":\"done\"}";
        });
        var firstWorker = agent(store); var secondWorker = agent(store);
        var conversation = firstWorker.create("");
        try {
            var first = firstWorker.send(conversation.id(), "FIRST_UNIQUE_REQUEST");
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var second = secondWorker.send(conversation.id(), "SECOND_UNIQUE_REQUEST");
            var third = firstWorker.send(conversation.id(), "THIRD_UNIQUE_REQUEST");
            assertEquals("QUEUED", store.get("MESSAGE", second.id(), EdiAgentService.Message.class).status());
            assertEquals("QUEUED", store.get("MESSAGE", third.id(), EdiAgentService.Message.class).status());
            secondWorker.dispatchPending();
            assertEquals(1, prompts.size());
            release.countDown();
            assertEquals("COMPLETED", await(first.id()).status());
            assertEquals("COMPLETED", await(second.id()).status());
            assertEquals("COMPLETED", await(third.id()).status());
            assertEquals(3, prompts.size());
            assertTrue(prompts.get(0).contains("FIRST_UNIQUE_REQUEST"));
            assertFalse(prompts.get(0).contains("SECOND_UNIQUE_REQUEST"));
            assertTrue(prompts.get(1).contains("SECOND_UNIQUE_REQUEST"));
            assertFalse(prompts.get(1).contains("THIRD_UNIQUE_REQUEST"));
            assertTrue(prompts.get(2).contains("THIRD_UNIQUE_REQUEST"));
        } finally { release.countDown(); }
    }

    @Test void perConversationBacklogIsBoundedAndRejectedTurnLeavesNoMessages() {
        var stopped = agent(store); stopped.stop();
        var conversation = stopped.create("");
        for (int i = 0; i < 8; i++) stopped.send(conversation.id(), "question " + i);
        assertEquals(16, stopped.messages(conversation.id()).size());
        var rejected = assertThrows(IllegalStateException.class,
                () -> stopped.send(conversation.id(), "overflow"));
        assertTrue(rejected.getMessage().contains("8条"));
        assertEquals(16, stopped.messages(conversation.id()).size());
    }

    @Test void committedUndispatchedTaskIsRecoveredByAnotherInstanceWithOriginalRequest() throws Exception {
        var a=agent(store); var c=a.create(""); var task=queued(c.id(),UUID.randomUUID().toString());
        // The bound request need not be in the most recent 50 message records.
        for(int i=0;i<60;i++) {
            String id=UUID.randomUUID().toString();
            store.put("MESSAGE",id,c.id(),new EdiAgentService.Message(id,c.id(),"user","NEWER_UNRELATED_REQUEST","COMPLETED","",List.of(),Instant.now().toString()));
        }
        var b=agent(store); b.recoverInterrupted();
        assertEquals("COMPLETED",await(task.id()).status()); awaitDone(task.id());
        verify(model).completeForHost(anyString(),contains("ORIGINAL_BOUND_REQUEST"),anyString());
        b.dispatchPending(); verifyNoMoreInteractions(model);
    }

    @Test void rejectedLocalQueueRetainsDurableWorkForAnotherInstance() throws Exception {
        var stopped=agent(store); stopped.stop(); var c=stopped.create(""); var task=stopped.send(c.id(),"continue");
        assertEquals("QUEUED",store.get("MESSAGE",task.id(),EdiAgentService.Message.class).status());
        assertEquals("READY",dispatch.get(task.id()).status()); verifyNoInteractions(model);
        var other=agent(store); other.dispatchPending();
        assertEquals("COMPLETED",await(task.id()).status()); awaitDone(task.id());
    }

    @Test void twoDispatchersStartOnceAndLosingWorkerCannotReleaseLiveLease() throws Exception {
        var entered=new CountDownLatch(1); var release=new CountDownLatch(1);
        when(model.completeForHost(anyString(),anyString(),anyString())).thenAnswer(invocation->{ entered.countDown(); assertTrue(release.await(5,TimeUnit.SECONDS)); return "{\"action\":\"reply\",\"text\":\"done\"}"; });
        var a=agent(store); var b=agent(store); var c=a.create(""); var task=queued(c.id(),UUID.randomUUID().toString());
        var pool=Executors.newFixedThreadPool(2);
        try {
            var barrier=new CyclicBarrier(2);
            Callable<Void> first=()->{barrier.await();a.dispatchPending();return null;};
            Callable<Void> second=()->{barrier.await();b.dispatchPending();return null;};
            for(var result:pool.invokeAll(List.of(first,second))) result.get(5,TimeUnit.SECONDS);
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            assertEquals("STARTED",dispatch.get(task.id()).status());
            assertTrue(new AgentConversationLease(store).owns(task));
            var next=b.send(c.id(),"new task");
            assertEquals("QUEUED",store.get("MESSAGE",next.id(),EdiAgentService.Message.class).status());
            release.countDown(); assertEquals("COMPLETED",await(task.id()).status()); awaitDone(task.id());
            assertEquals("COMPLETED",await(next.id()).status());
            verify(model,times(2)).completeForHost(anyString(),anyString(),anyString());
        } finally { release.countDown();pool.shutdownNow(); }
    }

    @Test void startedTaskIsNotAutomaticallyReplayedAfterDispatchCrash() {
        var a=agent(store); var c=a.create(""); var task=queued(c.id(),UUID.randomUUID().toString());
        var running=new EdiAgentService.Message(task.id(),c.id(),"assistant","running","RUNNING","",List.of(),task.timestamp());
        assertTrue(dispatch.start(task,running));
        var b=agent(store); b.recoverInterrupted(); b.dispatchPending();
        assertEquals("RUNNING",store.get("MESSAGE",task.id(),EdiAgentService.Message.class).status());
        assertEquals("STARTED",dispatch.get(task.id()).status()); verifyNoInteractions(model);
    }

    @Test void cancelledQueuedTaskIsClosedWithoutCallingModel() {
        var a=agent(store); var c=a.create(""); var task=queued(c.id(),UUID.randomUUID().toString());
        a.cancel(c.id(),task.id()); var b=agent(store); b.dispatchPending();
        assertEquals("DONE",dispatch.get(task.id()).status()); verifyNoInteractions(model);
    }

    @Test void outboxFailureRollsBackAdmissionAndUserRecords() {
        var failing=spy(store);
        doReturn(false).when(failing).createIfAbsent(eq(AgentDispatchService.KIND),anyString(),anyString(),any());
        var a=agent(failing); var c=a.create("");
        assertThrows(IllegalStateException.class,()->a.send(c.id(),"test"));
        assertTrue(a.messages(c.id()).isEmpty());
        assertNull(store.get(AgentConversationLease.KIND,AgentConversationLease.key(c.id()),AgentConversationLease.Lease.class));
        assertEquals("新对话",a.conversations("").get(0).title()); verifyNoInteractions(model);
    }

    @Test void keysetScanningReachesPendingWorkBeyondFirstFifty() throws Exception {
        var a=agent(store);
        for(int i=0;i<55;i++) {
            String id=String.format("a-%03d",i);
            store.put(AgentDispatchService.KIND,AgentDispatchService.key(id),"missing",new AgentDispatchService.Dispatch(1,id,"missing","","REQUEST","READY"));
        }
        var c=a.create(""); var task=queued(c.id(),UUID.randomUUID().toString());
        // Ensure the target sorts after all synthetic a-* entries.
        var pending=new EdiAgentService.Message("zz-target",c.id(),"assistant","queued","QUEUED","",List.of(),Instant.now().toString());
        a.cancel(c.id(),task.id());
        store.transaction(()->{new AgentConversationLease(store).acquire(c.id(),pending.id());store.put("MESSAGE",pending.id(),c.id(),pending);dispatch.save(pending,dispatch.get(task.id()).requestId(),"REQUEST");return null;});
        a.dispatchPending(); a.dispatchPending();
        assertEquals("COMPLETED",await(pending.id()).status()); awaitDone(pending.id());
        verify(model,times(1)).completeForHost(anyString(),anyString(),anyString());
    }

    @Test void startWriteFailureRollsBackRunningTransition() {
        var a=agent(store); var c=a.create(""); var task=queued(c.id(),UUID.randomUUID().toString());
        var failing=spy(store);
        doReturn(false).when(failing).replace(eq(AgentDispatchService.KIND),anyString(),any(),any());
        var running=new EdiAgentService.Message(task.id(),c.id(),"assistant","running","RUNNING","",List.of(),task.timestamp());
        assertFalse(new AgentDispatchService(failing).start(task,running));
        assertEquals("QUEUED",store.get("MESSAGE",task.id(),EdiAgentService.Message.class).status());
        assertEquals("READY",dispatch.get(task.id()).status()); assertTrue(new AgentConversationLease(store).owns(task));
        assertEquals(0,store.activeAgentExecutions());
        verifyNoInteractions(model);
    }

    @Test void globalExecutionLimitDefersSecondInstanceUntilFirstFinishes() throws Exception {
        ReflectionTestUtils.setField(store,"maxRunningTasks",1);
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        when(model.completeForHost(anyString(),anyString(),anyString())).thenAnswer(invocation->{
            if(invocation.getArgument(1,String.class).contains("FIRST_REQUEST")) {
                entered.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));
            }
            return "{\"action\":\"reply\",\"text\":\"done\"}";
        });
        var firstWorker=agent(store);var secondWorker=agent(store);
        var firstConversation=firstWorker.create("");var first=queued(firstConversation.id(),"first-request");
        store.put("MESSAGE","first-request",firstConversation.id(),new EdiAgentService.Message("first-request",firstConversation.id(),"user","FIRST_REQUEST","COMPLETED","",List.of(),Instant.now().toString()));
        try {
            firstWorker.dispatchPending();assertTrue(entered.await(5,TimeUnit.SECONDS));
            var secondConversation=secondWorker.create("");var second=queued(secondConversation.id(),"second-request");
            secondWorker.dispatchPending();
            assertEquals("QUEUED",store.get("MESSAGE",second.id(),EdiAgentService.Message.class).status());
            assertEquals("READY",dispatch.get(second.id()).status());
            assertEquals(1,store.activeAgentExecutions());
            verify(model,times(1)).completeForHost(anyString(),anyString(),anyString());
            release.countDown();await(first.id());awaitDone(first.id());
            secondWorker.dispatchPending();secondWorker.dispatchPending();
            assertEquals("COMPLETED",await(second.id()).status());awaitDone(second.id());
            assertEquals(0,store.activeAgentExecutions());
            verify(model,times(2)).completeForHost(anyString(),anyString(),anyString());
        } finally { release.countDown(); }
    }

    @Test void expiredExecutionSlotIsReclaimedBeforeStartingReadyTask() throws Exception {
        ReflectionTestUtils.setField(store,"maxRunningTasks",1);
        jdbc.update("INSERT INTO edi_ai_agent_execution_slot(task_id,conversation_id,expires_at) VALUES(?,?,?)",
                "crashed","old",System.currentTimeMillis()-1000);
        var worker=agent(store);var conversation=worker.create("");var task=queued(conversation.id(),UUID.randomUUID().toString());
        worker.dispatchPending();assertEquals("COMPLETED",await(task.id()).status());awaitDone(task.id());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM edi_ai_agent_execution_slot WHERE task_id=?",Integer.class,"crashed"));
        assertEquals(0,store.activeAgentExecutions());
    }

    @Test void concurrentStartsCannotBothTakeTheLastExecutionSlot() throws Exception {
        ReflectionTestUtils.setField(store,"maxRunningTasks",1);
        var one=queued("conversation-one",UUID.randomUUID().toString());
        var two=queued("conversation-two",UUID.randomUUID().toString());
        var barrier=new CyclicBarrier(2);var pool=Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> first=()->{barrier.await(5,TimeUnit.SECONDS);return dispatch.start(one,running(one));};
            Callable<Boolean> second=()->{barrier.await(5,TimeUnit.SECONDS);return dispatch.start(two,running(two));};
            int started=0;
            for(var result:pool.invokeAll(List.of(first,second))) if(result.get(5,TimeUnit.SECONDS)) started++;
            assertEquals(1,started);assertEquals(1,store.activeAgentExecutions());
            assertEquals(1,List.of(one,two).stream().filter(task->store.get("MESSAGE",task.id(),EdiAgentService.Message.class).status().equals("RUNNING")).count());
        } finally { pool.shutdownNow(); }
    }
    EdiAgentService.Message running(EdiAgentService.Message queued) {
        return new EdiAgentService.Message(queued.id(),queued.conversationId(),queued.role(),queued.text(),"RUNNING",queued.planId(),queued.references(),queued.timestamp());
    }

    @Test void fullQueueDefersThenDispatchesWithoutFailingAcceptedTask() throws Exception {
        var entered=new CountDownLatch(2); var release=new CountDownLatch(1);
        when(model.completeForHost(anyString(),anyString(),anyString())).thenAnswer(invocation->{ entered.countDown(); assertTrue(release.await(5,TimeUnit.SECONDS)); return "{\"action\":\"reply\",\"text\":\"done\"}"; });
        var a=agent(store); var tasks=new ArrayList<EdiAgentService.Message>();
        try {
            for(int i=0;i<2;i++) tasks.add(a.send(a.create("").id(),"test"));
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            for(int i=0;i<17;i++) tasks.add(a.send(a.create("").id(),"test"));
            var deferred=tasks.get(18);
            assertEquals("QUEUED",store.get("MESSAGE",deferred.id(),EdiAgentService.Message.class).status());
            assertEquals("READY",dispatch.get(deferred.id()).status());
            var cancelled=tasks.get(2); a.cancel(cancelled.conversationId(),cancelled.id());
            a.dispatchPending(); release.countDown();
            for(var task:tasks) await(task.id());
            assertEquals("COMPLETED",store.get("MESSAGE",deferred.id(),EdiAgentService.Message.class).status()); awaitDone(deferred.id());
            verify(model,times(18)).completeForHost(anyString(),anyString(),anyString());
        } finally { release.countDown(); }
    }
}
