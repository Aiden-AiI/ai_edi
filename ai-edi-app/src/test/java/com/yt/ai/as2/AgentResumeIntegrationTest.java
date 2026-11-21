package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.as2.intent.IntentRecognitionService;
import com.yt.ai.as2.runtime.AgentResumeService;
import com.yt.ai.as2.runtime.AgentConversationLease;
import com.yt.ai.as2.runtime.AgentDispatchService;
import com.yt.ai.domain.ai.model.*;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository.Page;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentResumeIntegrationTest {
    @Test void fullQueueRollsBackResumeClaimAndCanRetryAfterCapacityReturns() throws Exception {
        var c=agent.create("A");var source=failedDag(c.id());
        ReflectionTestUtils.setField(store,"maxPendingTasks",1);
        store.put(AgentDispatchService.KIND,"dispatch:capacity-blocker","other",new AgentDispatchService.Dispatch(1,"capacity-blocker","other","request","REQUEST","READY"));
        var before=agent.messages(c.id()).size();
        assertThrows(AgentQueueFullException.class,()->new AgentResumeService(store,json).prepare(c.id(),source.id(),agent.builtInTools()));
        assertEquals(before,agent.messages(c.id()).size());
        assertNull(store.get("AGENT_RESUME","resume:"+source.id(),AgentResumeService.Claim.class));
        assertTrue(agent.resumeStatus(c.id(),source.id()).canResume());
        var blocker=new AgentDispatchService(store).get("capacity-blocker");
        assertTrue(store.delete(AgentDispatchService.KIND,"dispatch:capacity-blocker",blocker));
        assertNotNull(new AgentResumeService(store,json).prepare(c.id(),source.id(),agent.builtInTools()).message());
    }
    @TempDir Path dir;
    final ObjectMapper json=new ObjectMapper();
    AiEvidenceRepository store; AiModelService model; EdiAgentService agent; AgentRuntimeService runtime;
    Order850Database db; PartnerConfigurationService partners; IntentRecognitionService intents;
    @BeforeEach void setup() throws Exception {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        var initialized=PersistenceTestSupport.orderDatabase(source,json);
        store=PersistenceTestSupport.evidence(source,json,initialized,dir.toString());
        db=mock(Order850Database.class); partners=mock(PartnerConfigurationService.class); model=mock(AiModelService.class);
        var job=new Order850Runtime.Job("j1","source","A","PO-001","T","hash",json.createObjectNode(),"ERROR","真实测试证据",Instant.now().toString());
        when(db.receivedJobs(anyString(),anyLong(),anyLong(),anyString(),anyInt(),eq(50))).thenReturn(new Page<>(List.of(job),1,1,50,Map.of("ERROR",1L)));
        when(model.view()).thenReturn(new AiModelService.View(0,true,"test","https://model.example","","test",32768,2048,0,1,10000,true,"TEST"));
        runtime=new AgentRuntimeService(store,model,json); intents=new IntentRecognitionService(store,model,json);
        intents.save(new IntentRecognitionService.Settings(0,IntentRecognitionService.Mode.ENFORCE,10000));
        rebuild();
    }
    void rebuild() {
        agent=new EdiAgentService(store,model,db,mock(Order850Runtime.class),partners,mock(OpenObserveLogService.class),mock(As2Runtime.class),json);
        agent.attachRuntime(runtime,null); agent.attachIntentRecognition(intents);
    }
    @AfterEach void close() { agent.stop(); runtime.stop(); store.close(); }
    final String finalReply="{\"action\":\"final\",\"text\":\"根据已保存及本次查询证据整理结果。\"}";
    String call(String name) { return "{\"action\":\"tool\",\"tool\":\""+name+"\",\"arguments\":{}}"; }
    void replies(String... values) throws Exception { when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn(values[0],Arrays.copyOfRange(values,1,values.length)); }
    EdiAgentService.Message await(String conversation,String id) throws Exception {
        for(int i=0;i<500;i++) {
            var message=agent.messages(conversation).stream().filter(m->m.id().equals(id)).findFirst().orElseThrow();
            if(!Set.of("QUEUED","RUNNING").contains(message.status())) return message;
            Thread.sleep(10);
        }
        throw new AssertionError("Task did not complete");
    }
    EdiAgentService.Message failedDag(String conversation) throws Exception {
        String hypothesis=json.writeValueAsString(Map.of("dialogueAct","NEW_TASK","goals",List.of(
                Map.of("goalId","g1","type","ORDER_QUERY","dependsOn",List.of(),"slots",Map.of(),"slotEvidence",List.of(),"ambiguities",List.of()),
                Map.of("goalId","g2","type","PARTNER_LIST","dependsOn",List.of("g1"),"slots",Map.of(),"slotEvidence",List.of(),"ambiguities",List.of()))));
        when(partners.list()).thenThrow(new IllegalStateException("temporary service outage"));
        replies(hypothesis,call("search_orders"),call("list_partners"),finalReply);
        var result=await(conversation,agent.send(conversation,"查询订单，再列出伙伴").id());
        assertEquals("LIMIT_REACHED",result.status(),result.text());
        assertEquals("g1",result.execution().steps().stream().filter(s->s.tool().equals("search_orders")).findFirst().orElseThrow().goalId());
        return result;
    }
    EdiAgentService.Message interrupted(EdiAgentService.Message previous) {
        var execution=previous.execution();
        var stopped=new AgentRuntimeService.Execution("ERROR",execution.iteration(),execution.maxIterations(),
                execution.toolCalls(),execution.maxToolCalls(),"RESTARTED",execution.startedAt(),execution.elapsedMs(),
                execution.steps(),execution.telemetry());
        var source=new EdiAgentService.Message(previous.id(),previous.conversationId(),previous.role(),previous.text(),
                "ERROR",previous.planId(),previous.references(),previous.timestamp(),stopped,previous.intent());
        store.put("MESSAGE",source.id(),source.conversationId(),source);
        return source;
    }
    @Test void configuredAutomaticRecoveryContinuesOnlyPendingReadOnlyGoals() throws Exception {
        var c=agent.create("A");var source=interrupted(failedDag(c.id()));
        agent.stop();rebuild();ReflectionTestUtils.setField(agent,"autoResumeReadOnly",true);
        doReturn(List.of()).when(partners).list();clearInvocations(db,model,partners);
        replies(call("list_partners"),finalReply);
        agent.recoverReadOnly();
        var claim=store.get("AGENT_RESUME","resume:"+source.id(),AgentResumeService.Claim.class);
        assertNotNull(claim);
        agent.dispatchPending();
        var result=await(c.id(),claim.childTaskId());
        assertEquals("COMPLETED",result.status(),result.text());
        assertEquals(1,result.execution().toolCalls());verifyNoInteractions(db);
        agent.recoverReadOnly();
        assertEquals(claim.childTaskId(),store.get("AGENT_RESUME","resume:"+source.id(),AgentResumeService.Claim.class).childTaskId());
    }
    @Test void automaticRecoveryDoesNotReviveOldTaskAfterNewConversationTurn() throws Exception {
        var c=agent.create("A");var source=interrupted(failedDag(c.id()));
        var newer=new EdiAgentService.Message(UUID.randomUUID().toString(),c.id(),"user","新的请求","COMPLETED","",List.of(),Instant.parse(source.timestamp()).plusSeconds(1).toString());
        store.put("MESSAGE",newer.id(),c.id(),newer);
        ReflectionTestUtils.setField(agent,"autoResumeReadOnly",true);
        agent.recoverReadOnly();
        assertNull(store.get("AGENT_RESUME","resume:"+source.id(),AgentResumeService.Claim.class));
    }
    @Test void restartThenResumeSkipsSuccessfulToolAndRetainsReferencesAndEvidence() throws Exception {
        var c=agent.create("A"); var first=failedDag(c.id()); var status=agent.resumeStatus(c.id(),first.id());
        assertTrue(status.canResume()); assertEquals(1,status.completedGoals()); assertEquals(1,status.pendingGoals());
        agent.stop(); rebuild(); agent.recoverInterrupted();
        doReturn(List.of()).when(partners).list(); clearInvocations(db,model,partners); replies(call("list_partners"),finalReply);
        var resumed=await(c.id(),agent.resume(c.id(),first.id()).id());
        assertEquals("COMPLETED",resumed.status(),resumed.text()); assertEquals(1,resumed.execution().toolCalls());
        verifyNoInteractions(db); verify(partners,times(1)).list();
        assertEquals(1,resumed.execution().telemetry().resume().retainedGoals());
        var events=agent.taskEvents(c.id(),resumed.id(),0,100).events();
        assertTrue(events.stream().anyMatch(e->e.type().equals("TASK_RESUME_BOUND") && e.sourceTaskId().equals(first.id())));
        assertTrue(events.stream().anyMatch(e->e.type().equals("TOOL_EVIDENCE_REUSED") && e.goalId().equals("g1") && e.attempt()==0));
        assertTrue(events.stream().noneMatch(e->e.type().equals("TOOL_ATTEMPT_STARTED") && e.tool().equals("search_orders")));
        assertEquals(first.id(),resumed.execution().telemetry().resume().sourceTaskId());
        var reused=resumed.execution().steps().stream().filter(s->s.status().equals("REUSED")).findFirst().orElseThrow();
        assertEquals("g1",reused.goalId()); assertEquals("search_orders",reused.tool());
        assertEquals(first.references(),resumed.references());
        assertTrue(agent.evidence(c.id(),resumed.id(),reused.observationId(),0,3500).text().contains("PO-001"));
        var repeated=agent.resumeStatus(c.id(),first.id()); assertFalse(repeated.canResume()); assertEquals(resumed.id(),repeated.resumedMessageId());
        assertThrows(IllegalStateException.class,()->agent.resume(c.id(),first.id()));
    }
    @Test void failedQueuedChildStillCarriesAcknowledgedParentProofs() throws Exception {
        var c=agent.create("A"); var first=failedDag(c.id());
        var service=new AgentResumeService(store,json); var child=service.prepare(c.id(),first.id(),agent.builtInTools());
        var pending=child.message();
        var queueFailed=new EdiAgentService.Message(pending.id(),pending.conversationId(),pending.role(),"queue full","ERROR","",List.of(),pending.timestamp(),null,pending.intent());
        assertTrue(store.replace("MESSAGE",pending.id(),pending,queueFailed));
        assertEquals(1,agent.resumeStatus(c.id(),pending.id()).completedGoals());
        doReturn(List.of()).when(partners).list(); clearInvocations(db); replies(call("list_partners"),finalReply);
        var result=await(c.id(),agent.resume(c.id(),pending.id()).id());
        assertEquals("COMPLETED",result.status(),result.text()); verifyNoInteractions(db);
        assertEquals(2,result.execution().telemetry().resume().resumeDepth()); assertEquals(first.id(),result.execution().telemetry().resume().rootTaskId());
    }
    @Test void undispatchedResumeIsRecoveredFromItsOwnCheckpoint() throws Exception {
        var c=agent.create("A"); var first=failedDag(c.id());
        var child=new AgentResumeService(store,json).prepare(c.id(),first.id(),agent.builtInTools());
        agent.stop(); rebuild();
        doReturn(List.of()).when(partners).list(); clearInvocations(db,model,partners); replies(call("list_partners"),finalReply);
        agent.recoverInterrupted();
        var result=await(c.id(),child.message().id());
        assertEquals("COMPLETED",result.status(),result.text()); verifyNoInteractions(db);
        assertEquals(1,result.execution().toolCalls()); assertEquals(first.id(),result.execution().telemetry().resume().sourceTaskId());
    }
    String boundHypothesis() throws Exception {
        return json.writeValueAsString(Map.of("dialogueAct","NEW_TASK","goals",List.of(
                Map.of("goalId","g1","type","ORDER_QUERY","dependsOn",List.of(),"slots",Map.of(),"slotEvidence",List.of(),"ambiguities",List.of()),
                Map.of("goalId","g2","type","ORDER_DIAGNOSE","dependsOn",List.of("g1"),"slots",Map.of("orderFrom","g1"),"slotEvidence",List.of(Map.of("path","orderFrom","source","CURRENT_USER","text","诊断唯一订单")),"ambiguities",List.of()))));
    }
    @Test void queryResultBindingSurvivesCheckpointAndResumeWithoutRepeatingQuery() throws Exception {
        var c=agent.create("A");
        when(db.jobs(eq("A"),isNull(),eq("PO-001"),eq(1),eq(100))).thenThrow(new IllegalStateException("diagnosis unavailable"));
        replies(boundHypothesis(),call("search_orders"),call("search_order"),finalReply);
        var first=await(c.id(),agent.send(c.id(),"查询最近订单，然后诊断唯一订单").id());
        assertEquals("LIMIT_REACHED",first.status(),first.text());assertEquals("intent-v4-input-binding",first.intent().policyVersion());
        assertTrue(agent.resumeStatus(c.id(),first.id()).canResume());
        var checkpoint=new AgentResumeService(store,json).checkpoint(first.id());assertEquals(2,checkpoint.calls().get(1).bindings().size());
        agent.stop();rebuild();
        doReturn(new Page<>(List.of(),0,1,100,Map.of())).when(db).jobs(eq("A"),isNull(),eq("PO-001"),eq(1),eq(100));
        clearInvocations(db,model);replies(call("search_order"),finalReply);
        var resumed=await(c.id(),agent.resume(c.id(),first.id()).id());
        assertEquals("COMPLETED",resumed.status(),resumed.text());assertEquals(1,resumed.execution().toolCalls());
        verify(db,never()).receivedJobs(anyString(),anyLong(),anyLong(),anyString(),anyInt(),anyInt());
        verify(db).jobs("A",null,"PO-001",1,100);
        var step=resumed.execution().steps().stream().filter(s->s.tool().equals("search_order")).findFirst().orElseThrow();
        assertEquals("PO-001",json.readTree(step.arguments()).path("orderId").asText());
    }
    @Test void ambiguousBoundQueryCannotOfferUselessResumeOrRunDiagnosis() throws Exception {
        var c=agent.create("A");when(db.receivedJobs(anyString(),anyLong(),anyLong(),anyString(),anyInt(),eq(50)))
                .thenReturn(new Page<>(List.of(),2,1,50,Map.of()));
        replies(boundHypothesis(),call("search_orders"),call("search_order"));
        var result=await(c.id(),agent.send(c.id(),"查询最近订单，然后诊断唯一订单").id());
        assertEquals("INPUT_BINDING_UNAVAILABLE",result.execution().stopReason());assertEquals(1,result.execution().toolCalls());
        verify(db,never()).jobs(anyString(),any(),anyString(),anyInt(),anyInt());
        assertFalse(agent.resumeStatus(c.id(),result.id()).canResume());assertEquals("INPUT_BINDING_UNAVAILABLE",agent.resumeStatus(c.id(),result.id()).reason());
    }
    @Test void completedBoundStepsCanBothBeReusedAfterAnswerFailure() throws Exception {
        var c=agent.create("A");when(db.jobs(eq("A"),isNull(),eq("PO-001"),eq(1),eq(100))).thenReturn(new Page<>(List.of(),0,1,100,Map.of()));
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt()))
                .thenReturn(boundHypothesis(),call("search_orders"),call("search_order")).thenThrow(new IllegalStateException("answer unavailable"));
        var first=await(c.id(),agent.send(c.id(),"查询最近订单，然后诊断唯一订单").id());
        assertEquals("ERROR",first.status());assertTrue(agent.resumeStatus(c.id(),first.id()).canResume());assertEquals(2,agent.resumeStatus(c.id(),first.id()).completedGoals());
        doReturn(finalReply).when(model).completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt());clearInvocations(db);
        var result=await(c.id(),agent.resume(c.id(),first.id()).id());
        assertEquals("COMPLETED",result.status(),result.text());assertEquals(0,result.execution().toolCalls());verifyNoInteractions(db);
        assertEquals(2,result.execution().steps().stream().filter(s->s.status().equals("REUSED")).count());
    }
    @Test void explicitResumeRestoresOriginalContractAfterPartialPlanAndKeepsIndependentProofs() throws Exception {
        var c=agent.create("A");
        String hypothesis=json.writeValueAsString(Map.of("dialogueAct","NEW_TASK","goals",List.of(
                Map.of("goalId","g1","type","ORDER_QUERY","dependsOn",List.of(),"slots",Map.of(),"slotEvidence",List.of(),"ambiguities",List.of()),
                Map.of("goalId","g2","type","ORDER_DIAGNOSE","dependsOn",List.of(),"slots",Map.of("orderId","PO-001"),"slotEvidence",List.of(Map.of("path","orderId","source","CURRENT_USER","text","PO-001")),"ambiguities",List.of()),
                Map.of("goalId","g3","type","PARTNER_LIST","dependsOn",List.of(),"slots",Map.of(),"slotEvidence",List.of(),"ambiguities",List.of()))));
        when(db.jobs(eq("A"),isNull(),eq("PO-001"),eq(1),eq(100))).thenThrow(new IllegalStateException("unavailable"));
        replies(hypothesis,call("search_orders"),call("search_order"),call("list_partners"),finalReply);
        var first=await(c.id(),agent.send(c.id(),"查询订单，诊断PO-001，再列出伙伴").id());
        assertEquals("PARTIAL_PLAN",first.execution().stopReason());assertEquals(1,first.execution().telemetry().replans().size());
        assertTrue(agent.taskEvents(c.id(),first.id(),0,100).events().stream().anyMatch(e->e.type().equals("PLAN_REVISED") && e.status().equals("REPLANNED")));
        assertEquals(2,agent.resumeStatus(c.id(),first.id()).completedGoals());
        doReturn(new Page<>(List.of(),0,1,100,Map.of())).when(db).jobs(eq("A"),isNull(),eq("PO-001"),eq(1),eq(100));
        clearInvocations(db,partners);replies(call("search_order"),finalReply);
        var result=await(c.id(),agent.resume(c.id(),first.id()).id());
        assertEquals("COMPLETED",result.status(),result.text());assertEquals(1,result.execution().toolCalls());assertTrue(result.execution().telemetry().replans().isEmpty());
        verify(db,never()).receivedJobs(anyString(),anyLong(),anyLong(),anyString(),anyInt(),anyInt());verify(partners,never()).list();verify(db).jobs("A",null,"PO-001",1,100);
    }
    @Test void transactionFailureRollsBackClaimAndAllChildRecords() throws Exception {
        var c=agent.create("A"); var first=failedDag(c.id()); int count=agent.messages(c.id()).size();
        var faulty=spy(store);
        doAnswer(invocation->{
            Object value=invocation.getArgument(3);
            if(value instanceof EdiAgentService.Message m && m.role().equals("assistant")) throw new IllegalStateException("injected crash after claim and user record");
            return invocation.callRealMethod();
        }).when(faulty).put(eq("MESSAGE"),anyString(),eq(c.id()),any());
        var service=new AgentResumeService(faulty,json);
        assertThrows(IllegalStateException.class,()->service.prepare(c.id(),first.id(),agent.builtInTools()));
        assertEquals(count,agent.messages(c.id()).size()); assertNull(store.get("AGENT_RESUME","resume:"+first.id(),AgentResumeService.Claim.class));
        assertTrue(agent.resumeStatus(c.id(),first.id()).canResume());
    }
    @Test void concurrentServicesCanClaimOnlyOneChild() throws Exception {
        var c=agent.create("A"); var first=failedDag(c.id()); var barrier=new CyclicBarrier(2); var concurrent=spy(store);
        doAnswer(invocation->{ barrier.await(5,TimeUnit.SECONDS); return invocation.callRealMethod(); })
                .when(concurrent).get(eq(AgentConversationLease.KIND),eq(AgentConversationLease.key(c.id())),eq(AgentConversationLease.Lease.class));
        var pool=Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> action=()-> {
                try { new AgentResumeService(concurrent,json).prepare(c.id(),first.id(),agent.builtInTools()); return true; }
                catch(IllegalStateException rejected) { return false; }
            };
            var results=pool.invokeAll(List.of(action,action)); int winners=0;
            for(var result:results) if(result.get(10,TimeUnit.SECONDS)) winners++;
            assertEquals(1,winners); assertEquals(1,agent.messages(c.id()).stream().filter(m->m.status().equals("QUEUED")).count());
            assertNotNull(store.get("AGENT_RESUME","resume:"+first.id(),AgentResumeService.Claim.class));
        } finally { pool.shutdownNow(); }
    }
    @Test void staleModifiedOrIncompleteCheckpointsCannotResume() throws Exception {
        var c=agent.create("A"); var first=failedDag(c.id()); var service=new AgentResumeService(store,json); var saved=service.checkpoint(first.id());
        ObjectNode expired=json.valueToTree(saved); expired.put("expiresAt",0); store.put("AGENT_CHECKPOINT","checkpoint:"+first.id(),c.id(),expired);
        assertEquals("CHECKPOINT_EXPIRED",agent.resumeStatus(c.id(),first.id()).reason());
        ObjectNode altered=json.valueToTree(saved); ((ObjectNode)altered.path("calls").get(0).path("arguments")).put("partner","B");
        store.put("AGENT_CHECKPOINT","checkpoint:"+first.id(),c.id(),altered);
        assertEquals("LOCKED_ARGUMENTS_CHANGED",agent.resumeStatus(c.id(),first.id()).reason());
        store.put("AGENT_CHECKPOINT","checkpoint:"+first.id(),c.id(),saved);
        var step=first.execution().steps().stream().filter(s->s.tool().equals("search_orders")).findFirst().orElseThrow();
        var proof=store.get("AGENT_EVIDENCE","evidence:"+first.id()+":"+step.observationId(),AgentTelemetry.Evidence.class);
        assertTrue(store.delete("AGENT_EVIDENCE","evidence:"+first.id()+":"+step.observationId(),proof));
        assertEquals("EVIDENCE_MISMATCH",agent.resumeStatus(c.id(),first.id()).reason());
        assertThrows(IllegalStateException.class,()->agent.resume(c.id(),first.id()));
        assertNull(store.get("AGENT_RESUME","resume:"+first.id(),AgentResumeService.Claim.class));
    }
    @Test void legacyCrossConversationAndDisabledModeNeverResume() throws Exception {
        var c=agent.create("A"); var first=failedDag(c.id()); var other=agent.create("B");
        assertThrows(IllegalArgumentException.class,()->agent.resume(other.id(),first.id()));
        var legacy=new EdiAgentService.Message("legacy",c.id(),"assistant","old","ERROR","",List.of(),Instant.now().toString());
        store.put("MESSAGE",legacy.id(),c.id(),legacy);
        assertEquals("NO_TRUSTED_CHECKPOINT",agent.resumeStatus(c.id(),legacy.id()).reason());
        intents.save(new IntentRecognitionService.Settings(1,IntentRecognitionService.Mode.OFF,10000));
        assertEquals("ENFORCE_REQUIRED",agent.resumeStatus(c.id(),first.id()).reason()); assertThrows(IllegalStateException.class,()->agent.resume(c.id(),first.id()));
        verify(partners,never()).create(any());
    }
    @Test void exhaustedResumeDepthCannotCreateAnotherBudget() throws Exception {
        var c=agent.create("A"); var first=failedDag(c.id()); var service=new AgentResumeService(store,json);
        String source=first.id();
        for(int depth=1;depth<=3;depth++) {
            var prepared=service.prepare(c.id(),source,agent.builtInTools()); var message=prepared.message();
            var stopped=new EdiAgentService.Message(message.id(),c.id(),"assistant","stopped","CANCELLED","",List.of(),message.timestamp(),null,message.intent());
            assertTrue(store.replace("MESSAGE",message.id(),message,stopped)); source=message.id();
        }
        assertEquals("RESUME_LIMIT",agent.resumeStatus(c.id(),source).reason()); String last=source;
        assertThrows(IllegalStateException.class,()->agent.resume(c.id(),last));
    }
    @Test void cancelledResumePreservesInheritedProofsAndRejectsLateAnswer() throws Exception {
        var c=agent.create("A"); var first=failedDag(c.id()); var entered=new CountDownLatch(1); var release=new CountDownLatch(1);
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenAnswer(i->{
            entered.countDown(); try { release.await(2,TimeUnit.SECONDS); } catch(InterruptedException ignored) {}
            return finalReply;
        });
        var child=agent.resume(c.id(),first.id()); assertTrue(entered.await(2,TimeUnit.SECONDS));
        agent.cancel(c.id(),child.id()); release.countDown(); Thread.sleep(30);
        var stopped=await(c.id(),child.id()); assertEquals("CANCELLED",stopped.status());
        assertEquals(first.id(),stopped.execution().telemetry().resume().sourceTaskId());
        assertEquals(1,agent.resumeStatus(c.id(),child.id()).completedGoals());
    }
    @Test void crashAfterContractCommitBeforeIntentPublishCanResumeWithoutGuessing() throws Exception {
        var c=agent.create("A"); var first=failedDag(c.id());
        var interrupted=new EdiAgentService.Message(first.id(),c.id(),"assistant","restarted","ERROR","",List.of(),first.timestamp());
        assertTrue(store.replace("MESSAGE",first.id(),first,interrupted));
        var ready=agent.resumeStatus(c.id(),first.id()); assertTrue(ready.canResume()); assertEquals(0,ready.completedGoals()); assertEquals(2,ready.pendingGoals());
    }
    @Test void oldSerializedStepsAndEvidenceStillAllowMessageCasCancellation() throws Exception {
        var c=agent.create("A"); var first=failedDag(c.id());
        ObjectNode legacy=json.valueToTree(first); legacy.put("status","RUNNING");
        legacy.path("execution").path("steps").forEach(step->((ObjectNode)step).remove(List.of("goalId","observationId")));
        legacy.path("execution").path("telemetry").path("evidence").forEach(proof->((ObjectNode)proof).remove("references"));
        store.put("MESSAGE",first.id(),c.id(),legacy);
        var decoded=store.get("MESSAGE",first.id(),EdiAgentService.Message.class);
        assertEquals(legacy.toString(),store.encode(decoded));
        assertEquals("CANCELLED",agent.cancel(c.id(),first.id()).status());
    }
    @Test void draftTasksCannotUseReadOnlyResumeEvenWhenTheyHaveACheckpoint() throws Exception {
        var c=agent.create("A");
        String goal=json.writeValueAsString(Map.of("dialogueAct","NEW_TASK","goals",List.of(Map.of("goalId","g1","type","WORKFLOW_DRAFT_CREATE","dependsOn",List.of(),"slots",Map.of(),"slotEvidence",List.of(),"ambiguities",List.of()))));
        replies(goal,call("prepare_workflow"),finalReply);
        var failed=await(c.id(),agent.send(c.id(),"生成850工作流草稿").id());
        assertEquals("READ_ONLY_RESUME_REQUIRED",agent.resumeStatus(c.id(),failed.id()).reason());
        assertThrows(IllegalStateException.class,()->agent.resume(c.id(),failed.id()));
        verify(partners,never()).create(any());
    }
    @Test void modelSelectingCompletedGoalIsCorrectedWithoutRepeatingTool() throws Exception {
        var c=agent.create("A"); var first=failedDag(c.id()); doReturn(List.of()).when(partners).list(); clearInvocations(db,partners);
        replies(call("search_orders"),call("list_partners"),finalReply);
        var child=await(c.id(),agent.resume(c.id(),first.id()).id()); assertEquals("COMPLETED",child.status(),child.text());
        verifyNoInteractions(db); verify(partners,times(1)).list(); assertEquals(1,child.execution().toolCalls());
    }
}
