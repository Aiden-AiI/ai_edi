package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.intent.IntentRecognitionService;
import com.yt.ai.domain.ai.model.*;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository.Page;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentMultiTurnTest {
    @TempDir Path dir;
    final ObjectMapper json=new ObjectMapper();
    AiEvidenceRepository store; AiModelService model; EdiAgentService agent; AgentRuntimeService runtime;
    Order850Database db; Order850Runtime orders; PartnerConfigurationService partners; As2Runtime as2;
    IntentRecognitionService intents;
    @BeforeEach void setup() throws Exception {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        var initialized=PersistenceTestSupport.orderDatabase(source,json);
        store=PersistenceTestSupport.evidence(source,json,initialized,dir.toString());
        db=mock(Order850Database.class); orders=mock(Order850Runtime.class); partners=mock(PartnerConfigurationService.class); as2=mock(As2Runtime.class);
        when(db.receivedJobs(anyString(),anyLong(),anyLong(),anyString(),anyInt(),eq(50))).thenReturn(new Page<>(List.of(),0,1,50,Map.of()));
        when(db.jobs(anyString(),isNull(),anyString(),eq(1),eq(100))).thenReturn(new Page<>(List.of(),0,1,100,Map.of()));
        when(orders.workflow(anyString())).thenAnswer(i->new Order850Runtime.Workflow(i.getArgument(0),false,7,List.of()));
        when(as2.self()).thenReturn(new As2Runtime.SelfView(true,true,"SELF","https://self.example","","",""));
        when(partners.list()).thenReturn(List.of());
        model=mock(AiModelService.class);
        when(model.view()).thenReturn(new AiModelService.View(0,true,"test","https://model.example","","test",32768,2048,0,1,10000,true,"TEST"));
        runtime=new AgentRuntimeService(store,model,json); intents=new IntentRecognitionService(store,model,json);
        intents.save(new IntentRecognitionService.Settings(0,IntentRecognitionService.Mode.ENFORCE,10000));
        rebuildAgent();
    }
    void rebuildAgent() {
        agent=new EdiAgentService(store,model,db,orders,partners,mock(OpenObserveLogService.class),as2,json);
        agent.attachRuntime(runtime,null); agent.attachIntentRecognition(intents);
    }
    @AfterEach void close() { agent.stop(); runtime.stop(); store.close(); }
    String hypothesis(String act,String type,Map<String,Object> slots,Map<String,String> quotes) throws Exception {
        var evidence=quotes.entrySet().stream().map(e->Map.of("path",e.getKey(),"source","CURRENT_USER","text",e.getValue())).toList();
        return json.writeValueAsString(Map.of("dialogueAct",act,"goals",List.of(Map.of("goalId","g1","type",type,"dependsOn",List.of(),"slots",slots,"slotEvidence",evidence,"ambiguities",List.of()))));
    }
    void replies(String... values) throws Exception { when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn(values[0],Arrays.copyOfRange(values,1,values.length)); }
    String call(String tool) { return "{\"action\":\"tool\",\"tool\":\""+tool+"\",\"arguments\":{}}"; }
    final String answer="{\"action\":\"final\",\"text\":\"已核对工具结果，下游结果待确认。\"}";
    EdiAgentService.Message send(String conversation,String text) throws Exception {
        var pending=agent.send(conversation,text);
        for(int i=0;i<500;i++) {
            var result=agent.messages(conversation).stream().filter(m->m.id().equals(pending.id())).findFirst().orElseThrow();
            if(!Set.of("QUEUED","RUNNING").contains(result.status())) return result;
            Thread.sleep(10);
        }
        throw new AssertionError("Task did not finish");
    }
    EdiAgentService.Message query(String conversation) throws Exception {
        replies(hypothesis("NEW_TASK","ORDER_QUERY",Map.of("status",List.of("ERROR")),Map.of("status","失败")),call("search_orders"),answer);
        return send(conversation,"查询失败订单");
    }
    void pagedOrders() {
        var jobs=new ArrayList<Order850Runtime.Job>();
        for(int i=0;i<50;i++) jobs.add(new Order850Runtime.Job("j"+i,"source","A","PO-"+i,"T","hash",json.createObjectNode(),"ERROR","detail",Instant.now().toString()));
        when(db.receivedJobs(anyString(),anyLong(),anyLong(),anyString(),anyInt(),eq(50))).thenAnswer(i->{
            int page=i.getArgument(4); return new Page<>(page==1 ? jobs : jobs.subList(0,1),51,page,50,Map.of("ERROR",51L));
        });
    }
    @Test void workflowClarificationSurvivesNewServiceAndSuppliesOnlyThePartner() throws Exception {
        var c=agent.create(""); replies(hypothesis("NEW_TASK","WORKFLOW_DRAFT_CREATE",Map.of(),Map.of()));
        var first=send(c.id(),"创建850工作流草稿");
        assertEquals(IntentDecision.Route.CLARIFY,first.intent().route()); assertEquals(List.of("partnerCode"),agent.taskState(c.id()).goal().missingSlots());
        agent.stop(); rebuildAgent(); agent.recoverInterrupted();
        replies(hypothesis("SUPPLY_SLOT","WORKFLOW_DRAFT_CREATE",Map.of("partnerScope",Map.of("mode","EXPLICIT","partnerCode","B")),Map.of("partnerScope","B")),call("prepare_workflow"));
        var next=send(c.id(),"伙伴编码是 B");
        assertEquals("COMPLETED",next.status(),next.text()); assertEquals("B",agent.plan(next.planId()).fields().get("partnerCode"));
        assertEquals(7,agent.plan(next.planId()).fields().get("workflowRevision"));
        assertTrue(next.intent().goals().get(0).slotEvidence().stream().anyMatch(e->e.source().equals("TASK_STATE") && e.text().equals(first.id())));
        verify(orders,never()).configureWorkflow(anyString(),anyBoolean(),anyInt());
    }
    @Test void diagnosisSlotKeepsLeadingZerosAndCannotCrossConversations() throws Exception {
        var c=agent.create("A"); replies(hypothesis("NEW_TASK","ORDER_DIAGNOSE",Map.of(),Map.of()));
        send(c.id(),"诊断一个订单");
        String patch=hypothesis("SUPPLY_SLOT","ORDER_DIAGNOSE",Map.of("orderId","000123"),Map.of("orderId","000123"));
        var other=agent.create("B"); replies(patch);
        assertEquals(IntentDecision.Route.CLARIFY,send(other.id(),"订单号是000123").intent().route());
        replies(patch,call("search_order"),answer);
        var next=send(c.id(),"订单号是000123"); assertEquals("COMPLETED",next.status(),next.text());
        verify(db).jobs("A",null,"000123",1,100);
        assertEquals(ToolOutcome.Status.EMPTY,next.execution().steps().stream().filter(s->s.kind().equals("TOOL")).findFirst().orElseThrow().outcome().status());
    }
    @Test void pagingUsesDurableFrozenWindowEvenWhenLegacyWindowChanges() throws Exception {
        pagedOrders(); var c=agent.create("A"); var first=query(c.id());
        var original=agent.taskState(c.id()).query().path("window");
        store.put("ORDER_QUERY","order-query:"+c.id(),"A",new EdiAgentService.OrderQueryWindow("B","SYNCED",1000,2000,10,"",7));
        replies(call("search_orders"),answer);
        var next=send(c.id(),"下一页"); assertEquals("COMPLETED",next.status(),next.text()); assertEquals(0,next.intent().modelCalls());
        var current=agent.taskState(c.id()).query().path("window");
        assertEquals(original.path("start"),current.path("start")); assertEquals(original.path("end"),current.path("end"));
        assertEquals("A",current.path("partner").asText()); assertEquals("ERROR",current.path("status").asText()); assertEquals(2,current.path("page").asInt());
        clearInvocations(model,db);
        var last=send(c.id(),"下一页"); assertEquals("NO_MORE_PAGES",last.intent().reasonCode()); assertEquals(0,last.execution().toolCalls());
        verifyNoInteractions(model,db); assertNotEquals(first.id(),next.id());
    }
    @Test void changedFilterResetsPageAndExplicitAllOverridesSelectedPartner() throws Exception {
        pagedOrders(); var c=agent.create("A"); query(c.id()); replies(call("search_orders"),answer); send(c.id(),"下一页");
        replies(hypothesis("CHANGE_FILTER","ORDER_QUERY",Map.of("partnerScope",Map.of("mode","ALL"),"status",List.of("SYNCED")),Map.of("partnerScope","所有伙伴","status","已同步")),call("search_orders"),answer);
        var result=send(c.id(),"改为所有伙伴已同步订单"); assertEquals("COMPLETED",result.status(),result.text());
        var window=agent.taskState(c.id()).query().path("window");
        assertEquals(1,window.path("page").asInt()); assertEquals("",window.path("partner").asText()); assertEquals("SYNCED",window.path("status").asText());
        assertEquals(60,window.path("minutes").asInt());
    }
    @Test void newTaskDoesNotInheritFiltersAndDomainSwitchClearsPagination() throws Exception {
        pagedOrders(); var c=agent.create("A"); query(c.id());
        replies(hypothesis("NEW_TASK","ORDER_QUERY",Map.of(),Map.of()),call("search_orders"),answer);
        send(c.id(),"重新查询订单"); assertEquals("",agent.taskState(c.id()).query().path("window").path("status").asText());
        replies(hypothesis("NEW_TASK","GENERAL_EXPLAIN",Map.of(),Map.of()),answer); send(c.id(),"解释EDI");
        clearInvocations(model,db); assertEquals(IntentDecision.Route.CLARIFY,send(c.id(),"下一页").intent().route()); verifyNoInteractions(model,db);
    }
    @Test void cancelledPendingTaskAndExpiredQueryRequireFreshConditions() throws Exception {
        var c=agent.create(""); replies(hypothesis("NEW_TASK","ORDER_DIAGNOSE",Map.of(),Map.of())); send(c.id(),"诊断订单");
        clearInvocations(model); var cancelled=send(c.id(),"不做了"); assertEquals(DialogueAct.CANCEL_PENDING,cancelled.intent().dialogueAct()); verifyNoInteractions(model);
        assertFalse(agent.taskState(c.id()).valid(System.currentTimeMillis()));
        replies(hypothesis("SUPPLY_SLOT","ORDER_DIAGNOSE",Map.of("orderId","PO-1"),Map.of("orderId","PO-1")));
        assertEquals(IntentDecision.Route.CLARIFY,send(c.id(),"PO-1").intent().route());
        pagedOrders(); var first=query(c.id());
        var expired=new EdiAgentService.Message(first.id(),first.conversationId(),first.role(),first.text(),first.status(),first.planId(),first.references(),Instant.now().minusSeconds(16*60).toString(),first.execution(),first.intent());
        assertTrue(store.replace("MESSAGE",first.id(),first,expired));
        clearInvocations(model,db); assertEquals(IntentDecision.Route.CLARIFY,send(c.id(),"下一页").intent().route()); verifyNoInteractions(model,db);
    }
    @Test void failedToolDoesNotProduceAnEligibleQuery() throws Exception {
        when(db.receivedJobs(anyString(),anyLong(),anyLong(),anyString(),anyInt(),eq(50))).thenThrow(new IllegalStateException("unavailable"));
        var c=agent.create("A"); var result=query(c.id());
        assertEquals("LIMIT_REACHED",result.status()); assertEquals("INSUFFICIENT_EVIDENCE",result.execution().stopReason()); assertNull(agent.taskState(c.id()).query());
        clearInvocations(model,db); assertEquals(IntentDecision.Route.CLARIFY,send(c.id(),"下一页").intent().route()); verifyNoInteractions(model,db);
    }
    @Test void partnerDraftAmendmentCreatesLinkedVersionAndBlocksSavingOldVersion() throws Exception {
        var c=agent.create("");
        replies(hypothesis("NEW_TASK","PARTNER_DRAFT_CREATE",Map.of("fields",Map.of("partnerCode","B","partnerName","Beta")),Map.of("fields.partnerCode","B","fields.partnerName","Beta")),call("prepare_partner"));
        var first=send(c.id(),"创建伙伴 B 名称 Beta"); assertEquals("COMPLETED",first.status(),first.text());
        replies(hypothesis("SUPPLY_SLOT","DRAFT_UPDATE",Map.of("fields",Map.of("as2Url","https://beta.example/as2")),Map.of("fields.as2Url","https://beta.example/as2")),call("prepare_partner"));
        var second=send(c.id(),"地址是 https://beta.example/as2"); assertEquals("COMPLETED",second.status(),second.text());
        var draft=agent.plan(second.planId()); assertEquals(first.planId(),draft.parentPlanId()); assertEquals("Beta",draft.fields().get("partnerName"));
        assertEquals("https://beta.example/as2",draft.fields().get("as2Url")); assertEquals("SELF",draft.fields().get("selfAs2Id"));
        assertEquals("SUPERSEDED",agent.plan(first.planId()).status()); assertThrows(IllegalStateException.class,()->agent.apply(first.planId(),true));
        verify(partners,never()).create(any());
        replies(hypothesis("CORRECT_SLOT","DRAFT_UPDATE",Map.of("fields",Map.of("partnerCode","C")),Map.of("fields.partnerCode","C")));
        assertEquals(IntentDecision.Route.CLARIFY,send(c.id(),"改成伙伴 C").intent().route());
        assertEquals("DRAFT",agent.plan(second.planId()).status());
    }
    @Test void draftMaySupplyItsPreviouslyMissingIdentity() throws Exception {
        var c=agent.create(""); replies(hypothesis("NEW_TASK","PARTNER_DRAFT_CREATE",Map.of("fields",Map.of("partnerName","Beta")),Map.of("fields.partnerName","Beta")),call("prepare_partner"));
        var first=send(c.id(),"创建伙伴名称 Beta");
        replies(hypothesis("SUPPLY_SLOT","DRAFT_UPDATE",Map.of("fields",Map.of("partnerCode","B")),Map.of("fields.partnerCode","B")),call("prepare_partner"));
        var second=send(c.id(),"伙伴编码 B"); assertEquals("COMPLETED",second.status(),second.text());
        assertEquals("B",agent.plan(second.planId()).fields().get("partnerCode")); assertEquals(first.planId(),agent.plan(second.planId()).parentPlanId());
    }
    @Test void unusableSlotReplyKeepsPendingGoalAndOriginalExpiry() throws Exception {
        var c=agent.create(""); replies(hypothesis("NEW_TASK","ORDER_DIAGNOSE",Map.of(),Map.of()));
        send(c.id(),"诊断订单"); var original=agent.taskState(c.id());
        replies(hypothesis("SUPPLY_SLOT","ORDER_DIAGNOSE",Map.of(),Map.of()));
        var unclear=send(c.id(),"还没找全订单号"); assertEquals(IntentDecision.Route.CLARIFY,unclear.intent().route());
        var preserved=agent.taskState(c.id()); assertEquals(original.sourceMessageId(),preserved.sourceMessageId()); assertEquals(original.expiresAt(),preserved.expiresAt());
        replies(hypothesis("CORRECT_SLOT","ORDER_DIAGNOSE",Map.of("orderId","PO-007"),Map.of("orderId","PO-007")),call("search_order"),answer);
        assertEquals("COMPLETED",send(c.id(),"订单号PO-007").status()); verify(db).jobs("",null,"PO-007",1,100);
    }
    @Test void draftChangedAfterRecognitionCannotBeAmendedOrReapplied() throws Exception {
        var c=agent.create(""); replies(hypothesis("NEW_TASK","PARTNER_DRAFT_CREATE",Map.of("fields",Map.of("partnerCode","B")),Map.of("fields.partnerCode","B")),call("prepare_partner"));
        var first=send(c.id(),"创建伙伴B"); var parent=agent.plan(first.planId());
        var applied=new EdiAgentService.Plan(parent.id(),parent.conversationId(),parent.kind(),"APPLIED",parent.fields(),List.of(),"applied",parent.timestamp());
        var turn=new AtomicInteger();
        String patch=hypothesis("SUPPLY_SLOT","DRAFT_UPDATE",Map.of("fields",Map.of("partnerName","Beta")),Map.of("fields.partnerName","Beta"));
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenAnswer(i->{
            int step=turn.incrementAndGet(); if(step==1) return patch;
            if(step==2) { assertTrue(store.replace("PLAN",parent.id(),parent,applied)); return call("prepare_partner"); }
            return answer;
        });
        var result=send(c.id(),"名称是Beta"); assertEquals("LIMIT_REACHED",result.status()); assertEquals("",result.planId());
        assertEquals("APPLIED",agent.plan(parent.id()).status()); assertFalse(agent.taskState(c.id()).valid(System.currentTimeMillis()));
        verify(partners,never()).create(any());
    }
}
