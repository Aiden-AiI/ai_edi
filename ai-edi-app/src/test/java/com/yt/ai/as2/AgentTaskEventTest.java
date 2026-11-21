package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.runtime.AgentConversationLease;
import com.yt.ai.as2.runtime.AgentTaskEventJournal;
import com.yt.ai.domain.ai.model.AgentTaskEvent;
import com.yt.ai.domain.ai.model.AgentTelemetry;
import com.yt.ai.domain.ai.model.ToolOutcome;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentTaskEventTest {
    @TempDir Path directory;
    final ObjectMapper json=new ObjectMapper();
    AiEvidenceRepository store; EdiAgentService agent; AgentConversationLease leases;
    @BeforeEach void setup() {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        store=PersistenceTestSupport.evidence(source,json,PersistenceTestSupport.orderDatabase(source,json),directory.toString());
        agent=new EdiAgentService(store,mock(AiModelService.class),mock(Order850Database.class),mock(Order850Runtime.class),mock(PartnerConfigurationService.class),mock(OpenObserveLogService.class),mock(As2Runtime.class),json);
        agent.stop(); leases=new AgentConversationLease(store);
    }
    @AfterEach void close() { agent.stop();store.close(); }
    EdiAgentService.Message submitted() { return agent.send(agent.create("").id(),"PRIVATE_REQUEST_MUST_NOT_BE_IN_EVENT"); }
    EdiAgentService.Message update(EdiAgentService.Message previous,String status,List<AgentRuntimeService.Step> steps) {
        var execution=new AgentRuntimeService.Execution(status,1,6,steps.size(),8,"",Instant.now().toString(),0,steps,null);
        var next=new EdiAgentService.Message(previous.id(),previous.conversationId(),"assistant","PRIVATE_RESULT_MUST_NOT_BE_IN_EVENT",status,"",List.of(),previous.timestamp(),execution,null);
        assertTrue(leases.replace(previous,next));return next;
    }
    AgentRuntimeService.Step step(int sequence,String state) {
        var outcome=state.equals("ERROR")?new ToolOutcome(ToolOutcome.Status.TIMEOUT,"UNKNOWN","TOOL_TIMEOUT",true,null):null;
        return new AgentRuntimeService.Step(sequence,1,"TOOL",state,"PRIVATE_TITLE","search_orders","PRIVATE_SUMMARY","{\"secret\":\"PRIVATE_ARGUMENT\"}","PRIVATE_TOOL_BODY",Instant.now().toString(),1,outcome,"g1",state.equals("COMPLETED")?"obs-"+sequence:null);
    }
    List<AgentTaskEvent> events(EdiAgentService.Message task) { return agent.taskEvents(task.conversationId(),task.id(),0,100).events(); }

    @Test void transitionsHaveOrderedAttemptsAndNoSensitiveBodiesOrDuplicateSnapshots() throws Exception {
        var task=submitted(); task=update(task,"RUNNING",List.of(step(1,"RUNNING")));
        task=update(task,"RUNNING",List.of(step(1,"ERROR")));
        task=update(task,"RUNNING",List.of(step(1,"ERROR"),step(2,"RUNNING")));
        task=update(task,"RUNNING",List.of(step(1,"ERROR"),step(2,"COMPLETED")));
        int count=events(task).size(); assertTrue(leases.replace(task,task)); assertEquals(count,events(task).size());
        task=update(task,"COMPLETED",task.execution().steps());
        var events=events(task);
        assertEquals("TASK_SUBMITTED",events.get(0).type());assertEquals("TASK_FINISHED",events.get(events.size()-1).type());
        var starts=events.stream().filter(e->e.type().equals("TOOL_ATTEMPT_STARTED")).toList();
        assertEquals(List.of(1,2),starts.stream().map(AgentTaskEvent::attempt).toList());
        assertEquals(List.of("ERROR","COMPLETED"),events.stream().filter(e->e.type().equals("TOOL_ATTEMPT_FINISHED")).map(AgentTaskEvent::status).toList());
        assertTrue(events.stream().anyMatch(e->e.observationId().equals("obs-2")));
        assertTrue(events.stream().anyMatch(e->e.type().equals("TOOL_ATTEMPT_FINISHED") && e.outcomeStatus().equals("TIMEOUT") && e.retryable()));
        assertFalse(json.writeValueAsString(events).contains("PRIVATE_"));
        var states=agent.taskStates(task.conversationId(),task.id(),AgentTaskEventJournal.STEP_KIND,0,10);
        assertEquals(List.of(1,2),states.steps().stream().map(s->s.sequence()).toList());
        assertEquals(List.of("ERROR","COMPLETED"),states.steps().stream().map(s->s.status()).toList());
        var attempts=agent.taskStates(task.conversationId(),task.id(),AgentTaskEventJournal.ATTEMPT_KIND,0,10);
        assertEquals(List.of(1,2),attempts.attempts().stream().map(a->a.attempt()).toList());
        assertEquals("obs-2",attempts.attempts().get(1).observationId());
        assertFalse(json.writeValueAsString(states).contains("PRIVATE_"));
        assertFalse(json.writeValueAsString(attempts).contains("PRIVATE_"));
        for(int i=0;i<events.size();i++) assertEquals(i+1,events.get(i).sequence());
    }

    @Test void eventWriteFailureRollsBackMessageAndSequence() {
        var task=submitted();var failing=spy(store);
        doAnswer(invocation->{ invocation.callRealMethod(); throw new IllegalStateException("injected journal failure"); }).when(failing).recordTaskTransition(any(),any());
        var execution=new AgentRuntimeService.Execution("RUNNING",1,6,1,8,"",Instant.now().toString(),0,List.of(step(1,"RUNNING")),null);
        var next=new EdiAgentService.Message(task.id(),task.conversationId(),task.role(),"running","RUNNING","",List.of(),task.timestamp(),execution);
        assertThrows(IllegalStateException.class,()->new AgentConversationLease(failing).replace(task,next));
        assertEquals("QUEUED",store.get("MESSAGE",task.id(),EdiAgentService.Message.class).status());
        assertTrue(agent.taskStates(task.conversationId(),task.id(),AgentTaskEventJournal.STEP_KIND,0,10).steps().isEmpty());
        assertEquals(1,events(task).size());assertTrue(leases.replace(task,next));
        assertEquals(1,agent.taskStates(task.conversationId(),task.id(),AgentTaskEventJournal.STEP_KIND,0,10).steps().size());
        assertEquals(List.of(1L,2L,3L),events(next).stream().map(AgentTaskEvent::sequence).toList());
    }

    @Test void concurrentCancellationAndCompletionHaveOnlyOneTerminalEvent() throws Exception {
        var queued=submitted();var running=update(queued,"RUNNING",List.of(step(1,"RUNNING")));
        var complete=new EdiAgentService.Message(running.id(),running.conversationId(),"assistant","done","COMPLETED","",List.of(),running.timestamp(),running.execution());
        var barrier=new CyclicBarrier(2);var pool=Executors.newFixedThreadPool(2);
        try {
            Callable<Void> cancel=()->{barrier.await(5,TimeUnit.SECONDS);agent.cancel(running.conversationId(),running.id());return null;};
            Callable<Void> finish=()->{barrier.await(5,TimeUnit.SECONDS);leases.replace(running,complete);return null;};
            for(var result:pool.invokeAll(List.of(cancel,finish))) result.get(5,TimeUnit.SECONDS);
            var events=events(running);
            assertEquals(1,events.stream().filter(e->Set.of("TASK_CANCELLED","TASK_FINISHED").contains(e.type())).count());
            for(int i=0;i<events.size();i++) assertEquals(i+1,events.get(i).sequence());
        } finally { pool.shutdownNow(); }
    }

    @Test void recoveryPersistsInterruptedStepsAndTaskInSameJournal() {
        var task=submitted();task=update(task,"RUNNING",List.of(step(1,"RUNNING")));
        var lease=store.get(AgentConversationLease.KIND,AgentConversationLease.key(task.conversationId()),AgentConversationLease.Lease.class);
        store.put(AgentConversationLease.KIND,AgentConversationLease.key(task.conversationId()),task.conversationId(),new AgentConversationLease.Lease(task.conversationId(),task.id(),lease.generation(),1));
        store.expireTasks(1); var events=events(task);
        assertEquals("TASK_INTERRUPTED",events.get(events.size()-1).type());
        assertTrue(events.stream().anyMatch(e->e.type().equals("TOOL_ATTEMPT_FINISHED") && e.goalId().equals("g1") && e.status().equals("ERROR")));
        var attempt=agent.taskStates(task.conversationId(),task.id(),AgentTaskEventJournal.ATTEMPT_KIND,0,10).attempts().get(0);
        assertEquals("ERROR",attempt.status());
        int count=events.size();store.expireTasks(1);assertEquals(count,events(task).size());
    }

    @Test void goalStateAndAttemptsComeFromCommittedPlanMetadata() {
        var task=submitted();
        var telemetry=new AgentTelemetry(List.of(),null,List.of(new AgentTelemetry.PlanStep("g1","ORDER_QUERY","search_orders",List.of(),"SUCCEEDED",2)),List.of());
        var execution=new AgentRuntimeService.Execution("RUNNING",1,6,2,8,"",Instant.now().toString(),0,List.of(),telemetry);
        var running=new EdiAgentService.Message(task.id(),task.conversationId(),"assistant","running","RUNNING","",List.of(),task.timestamp(),execution);
        assertTrue(leases.replace(task,running));
        var goal=events(running).stream().filter(e->e.type().equals("GOAL_STATUS_CHANGED")).findFirst().orElseThrow();
        assertEquals("g1",goal.goalId());assertEquals("SUCCEEDED",goal.status());assertEquals(2,goal.attempt());
        assertTrue(leases.replace(running,running));assertEquals(3,events(running).size());
    }

    @Test void expiredQueuedTaskIsRecordedAsInterruptedWithoutExecutionSnapshot() {
        var task=submitted();var lease=store.get(AgentConversationLease.KIND,AgentConversationLease.key(task.conversationId()),AgentConversationLease.Lease.class);
        store.put(AgentConversationLease.KIND,AgentConversationLease.key(task.conversationId()),task.conversationId(),new AgentConversationLease.Lease(task.conversationId(),task.id(),lease.generation(),1));
        store.expireTasks(1);
        assertEquals(List.of("TASK_SUBMITTED","TASK_INTERRUPTED"),events(task).stream().map(AgentTaskEvent::type).toList());
    }
    @Test void planRevisionIsJournaledOnceAndSurvivesCancellation() {
        var queued=submitted();
        var revision=new AgentTelemetry.Replan(1,2,"g1","ERROR",List.of(),List.of("g1","g2"),List.of("g3"));
        var telemetry=new AgentTelemetry(List.of(),null,List.of(),List.of(),null,List.of(revision));
        var execution=new AgentRuntimeService.Execution("RUNNING",2,6,1,8,"",Instant.now().toString(),0,List.of(),telemetry);
        var running=new EdiAgentService.Message(queued.id(),queued.conversationId(),"assistant","running","RUNNING","",List.of(),queued.timestamp(),execution);
        assertTrue(leases.replace(queued,running));assertTrue(leases.replace(running,running));
        var cancelled=agent.cancel(running.conversationId(),running.id());assertEquals(List.of(revision),cancelled.execution().telemetry().replans());
        var events=events(cancelled);assertEquals(1,events.stream().filter(e->e.type().equals("PLAN_REVISED") && e.status().equals("REPLANNED")).count());
    }

    @Test void keysetPagingCrossesFiftyAndEnforcesOwnershipAndBounds() {
        var task=submitted();var steps=new ArrayList<AgentRuntimeService.Step>();
        for(int i=1;i<=60;i++) { steps.add(step(i,"COMPLETED")); task=update(task,"RUNNING",List.copyOf(steps)); }
        var first=agent.taskEvents(task.conversationId(),task.id(),0,50);
        assertEquals(50,first.events().size());assertTrue(first.hasMore());assertEquals(50,first.nextSequence());
        var second=agent.taskEvents(task.conversationId(),task.id(),first.nextSequence(),50);
        assertEquals(12,second.events().size());assertFalse(second.hasMore());assertEquals(62,second.nextSequence());
        var empty=agent.taskEvents(task.conversationId(),task.id(),62,50);assertEquals(62,empty.nextSequence());assertTrue(empty.events().isEmpty());
        var states=agent.taskStates(task.conversationId(),task.id(),AgentTaskEventJournal.STEP_KIND,0,50);
        assertEquals(50,states.steps().size());assertTrue(states.hasMore());assertEquals(50,states.nextSequence());
        var remaining=agent.taskStates(task.conversationId(),task.id(),AgentTaskEventJournal.STEP_KIND,50,50);
        assertEquals(10,remaining.steps().size());assertFalse(remaining.hasMore());assertEquals(60,remaining.nextSequence());
        var current=task;String other=agent.create("").id();
        assertThrows(IllegalArgumentException.class,()->agent.taskEvents(other,current.id(),0,50));
        assertThrows(IllegalArgumentException.class,()->agent.taskStates(other,current.id(),AgentTaskEventJournal.STEP_KIND,0,50));
        assertThrows(IllegalArgumentException.class,()->agent.taskStates(current.conversationId(),current.id(),"MESSAGE",0,50));
        assertThrows(IllegalArgumentException.class,()->agent.taskEvents(current.conversationId(),current.id(),-1,50));
        assertThrows(IllegalArgumentException.class,()->agent.taskEvents(current.conversationId(),current.id(),0,101));
    }
}
