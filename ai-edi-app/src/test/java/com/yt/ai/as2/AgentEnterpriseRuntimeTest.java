package com.yt.ai.as2;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.as2.intent.*;
import com.yt.ai.as2.runtime.*;
import com.yt.ai.domain.ai.model.*;
import java.sql.SQLTransientConnectionException;
import java.util.*;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentEnterpriseRuntimeTest {
    final ObjectMapper json=new ObjectMapper();
    AiModelService model;AiEvidenceRepository store;AgentRuntimeService runtime;List<AgentRuntimeService.Tool> tools;
    @BeforeEach void setup() throws Exception {
        model=mock(AiModelService.class);store=mock(AiEvidenceRepository.class);runtime=new AgentRuntimeService(store,model,json);
        when(model.view()).thenReturn(new AiModelService.View(0,true,"test","https://model.example","","test",32768,2048,0,1,10000,true,"TEST"));
        tools=List.of(new AgentRuntimeService.Tool("search_order","查询订单",json.readTree("{\"type\":\"object\"}"),"EDI"));
    }
    @AfterEach void stop() { runtime.stop();Thread.interrupted(); }
    IntentExecutionContract dag() throws Exception {
        var root=json.createObjectNode().put("dialogueAct","NEW_TASK");var goals=root.putArray("goals");
        for(int i=1;i<=2;i++) {
            var goal=goals.addObject().put("goalId","g"+i).put("type","ORDER_QUERY");
            goal.putArray("dependsOn");if(i==2) ((ArrayNode)goal.get("dependsOn")).add("g1");
            goal.putObject("slots").put("orderId","PO-"+i);
            goal.putArray("slotEvidence").addObject().put("path","orderId").put("source","CURRENT_USER").put("text","PO-"+i);
            goal.putArray("ambiguities");
        }
        return new IntentRecognitionService(store,model,json).parse(root.toString(),"查PO-1，再查PO-2","",tools,1);
    }
    String call(String id) { return "{\"action\":\"tool\",\"tool\":\"search_order\",\"arguments\":{\"orderId\":\""+id+"\"}}"; }
    void replies(String... replies) throws Exception { when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn(replies[0],Arrays.copyOfRange(replies,1,replies.length)); }
    @Test void dependencyOrderIsEnforcedAndPlanCheckpointsAreReal() throws Exception {
        var contract=dag();assertEquals(IntentDecision.Route.EXECUTE,contract.decision().route());
        replies(call("PO-2"),call("PO-1"),call("PO-2"),"{\"action\":\"final\",\"text\":\"完成\"}");
        var executed=new ArrayList<String>();
        try(var trace=AgentTrace.open()) {
            var result=runtime.run("查PO-1，再查PO-2","",tools,(name,args,deadline)->{executed.add(args.path("orderId").asText());return new AgentRuntimeService.Result("证据");},e->{},()->false,new TaskBudget(10000),contract);
            assertEquals("COMPLETED",result.status());assertEquals(List.of("PO-1","PO-2"),executed);
            assertEquals(2,result.execution().toolCalls());
            assertTrue(result.execution().telemetry().plan().stream().allMatch(step->step.status().equals("SUCCEEDED")));
            assertEquals("EXECUTION_COMPLEX",AgentTrace.phase());
        }
        assertNull(AgentTrace.snapshot());
    }
    @Test void transientReadFailureMayRetryOnceButDraftAndAuthenticationMayNot() throws Exception {
        var count=new AtomicInteger();
        replies(call("PO-1"),call("PO-1"),"{\"action\":\"final\",\"text\":\"完成\"}");
        var result=runtime.run("查PO-1",tools,(name,args,deadline)->{
            if(count.incrementAndGet()==1) throw new SQLTransientConnectionException("temporary database interruption");
            return new AgentRuntimeService.Result("成功");
        },e->{},()->false);
        assertEquals("COMPLETED",result.status());assertEquals(2,result.execution().toolCalls());
        assertFalse(ToolFailurePolicy.mayRetry("prepare_partner",new TimeoutException()));
        assertFalse(ToolFailurePolicy.mayRetry("mcp__web__search",new TimeoutException()));
        assertFalse(ToolFailurePolicy.mayRetry("search_order",new IllegalArgumentException("unauthorized")));
    }
    @Test void cannotRetryTransientFailureForever() throws Exception {
        replies(call("PO-1"));
        var result=runtime.run("查PO-1",tools,(name,args,deadline)->{throw new SQLTransientConnectionException("temporary");},e->{},()->false);
        assertEquals("REPEATED_CALL",result.execution().stopReason());assertEquals(2,result.execution().toolCalls());
    }
    @Test void archivedEvidenceCanBeReadByCurrentTaskOnly() throws Exception {
        replies(call("PO-1"),"{\"action\":\"tool\",\"tool\":\"read_task_evidence\",\"arguments\":{\"observationId\":\"obs-1\",\"offset\":4500,\"limit\":100}}","{\"action\":\"final\",\"text\":\"完成\"}");
        try(var trace=AgentTrace.open()) {
            var result=runtime.run("查PO-1",tools,(name,args,deadline)->new AgentRuntimeService.Result("x".repeat(4500)+"IMPORTANT_OMS_FAILURE password=secret-value"),e->{},()->false);
            assertEquals("COMPLETED",result.status());assertEquals(2,result.execution().toolCalls());
            assertTrue(result.execution().steps().stream().anyMatch(s->s.tool().equals("read_task_evidence") && s.result().contains("IMPORTANT_OMS_FAILURE")));
            assertFalse(json.writeValueAsString(result).contains("secret-value"));
            assertTrue(result.execution().telemetry().evidence().get(0).text().length()<600);
        }
    }
    @Test void compactionPreservesConditionsAndNewestEvidenceInsteadOfDeletingTheObservation() throws Exception {
        var view=new AiModelService.View(0,true,"test","https://model.example","","test",10000,1000,0,1,10000,true,"TEST");
        var observations=List.of(Map.<String,Object>of("observationId","obs-1","tool","search_order","arguments","{orderId:PO-1}","status","COMPLETED","result","old".repeat(2500)),
                Map.<String,Object>of("observationId","obs-2","tool","search_order","arguments","{orderId:PO-2}","status","COMPLETED","result","latest-verified-fact"));
        var built=new AgentContextAssembler(json).build("pinned policy","locked partner=A;orderId=PO-1",observations,view,1000);
        assertEquals(1,built.report().compactedResults());assertTrue(built.prompt().contains("obs-1"));assertTrue(built.prompt().contains("PO-1"));
        assertTrue(built.prompt().contains("latest-verified-fact"));assertTrue(built.report().inputByteUpperBound()<=built.report().inputLimit());
        assertEquals("UTF8_BYTE_UPPER_BOUND_NOT_TOKEN_COUNT",built.report().countingMethod());
    }
    @Test void oversizedPinnedConditionsFailInsteadOfBeingSilentlySummarized() {
        var view=new AiModelService.View(0,true,"test","https://model.example","","test",2048,128,0,1,10000,true,"TEST");
        assertThrows(IllegalArgumentException.class,()->new AgentContextAssembler(json).build("policy","条件".repeat(1000),List.of(),view,128));
    }
    @Test void cannotCompactWhenEvidenceReaderIsUnavailable() throws Exception {
        var view=new AiModelService.View(0,true,"test","https://model.example","","test",2048,128,0,1,10000,true,"TEST");
        var old=List.of(Map.<String,Object>of("observationId","obs-1","result","x".repeat(1200)),Map.<String,Object>of("observationId","obs-2","result","latest"));
        assertThrows(IllegalArgumentException.class,()->new AgentContextAssembler(json).build("policy","conditions",old,view,128,false));
    }
    @Test void businessSkillsAreLoadedByIntentAndNeverAddTools() throws Exception {
        var contract=dag();String skill=AgentSkillCatalog.load(contract.decision());
        assertTrue(skill.contains("没有日志不能证明最终成功"));assertEquals(List.of("search_order"),contract.decision().allowedTools());
    }
    @ParameterizedTest
    @EnumSource(ToolOutcome.Status.class)
    void onlySuccessfulOrEmptyStructuredResultsCanSatisfyAGoal(ToolOutcome.Status status) throws Exception {
        var two=dag(); var first=two.decision().goals().get(0);
        var decision=new IntentDecision(1,"LLM",DialogueAct.NEW_TASK,List.of(first),IntentDecision.Route.EXECUTE,List.of("search_order"),"ACCEPTED_GOALS","test",1);
        var contract=new IntentExecutionContract(decision,List.of(two.calls().get(0)),"");
        replies(call("PO-1"),"{\"action\":\"final\",\"text\":\"完成\"}");
        var result=runtime.run("查PO-1","",tools,(name,args,deadline)->new AgentRuntimeService.Result("查询记录，不代表OMS最终成功。","",List.of(),false,new ToolOutcome(status,"UNKNOWN","",false,null)),e->{},()->false,new TaskBudget(10000),contract);
        assertEquals(status==ToolOutcome.Status.SUCCESS || status==ToolOutcome.Status.EMPTY ? "COMPLETED" : "LIMIT_REACHED",result.status());
        var step=result.execution().steps().stream().filter(s->s.kind().equals("TOOL")).findFirst().orElseThrow();
        assertEquals(status,step.outcome().status()); assertEquals("UNKNOWN",step.outcome().businessStatus());
        if(!step.outcome().satisfiesGoal()) assertEquals(status==ToolOutcome.Status.UNKNOWN_EFFECT?"TOOL_REVIEW_REQUIRED":status==ToolOutcome.Status.PARTIAL?"TASK_INPUT_REQUIRED":"INSUFFICIENT_EVIDENCE",result.execution().stopReason());
    }
    @Test void partialEvidenceDoesNotUnlockDependentGoal() throws Exception {
        replies(call("PO-1"),call("PO-2"),call("PO-2"),"{\"action\":\"final\",\"text\":\"完成\"}");
        var executed=new ArrayList<String>();
        var result=runtime.run("查询两个订单","",tools,(name,args,deadline)->{
            executed.add(args.path("orderId").asText());
            return new AgentRuntimeService.Result("部分日志不可用","",List.of(),false,new ToolOutcome(ToolOutcome.Status.PARTIAL,"UNKNOWN","LOG_QUERY_FAILED",false,null));
        },e->{},()->false,new TaskBudget(10000),dag());
        assertEquals(List.of("PO-1"),executed); assertEquals("TASK_INPUT_REQUIRED",result.execution().stopReason());
    }
    @Test void structuredPayloadIsRedactedWithoutBreakingJsonAndOversizedDataCannotProveSuccess() throws Exception {
        replies(call("PO-1"),"{\"action\":\"final\",\"text\":\"完成\"}");
        var data=json.createObjectNode().put("password","do-not-expose").put("note","Bearer secret-value");
        var result=runtime.run("查询订单",tools,(name,args,deadline)->new AgentRuntimeService.Result("结果","",List.of(),false,new ToolOutcome(ToolOutcome.Status.SUCCESS,"UNKNOWN","",false,data)),e->{},()->false);
        String saved=json.writeValueAsString(result); assertFalse(saved.contains("do-not-expose")); assertFalse(saved.contains("secret-value"));
        assertTrue(saved.contains("REDACTED")); assertEquals("COMPLETED",result.status());
        replies(call("PO-1"),"{\"action\":\"final\",\"text\":\"完成\"}");
        var oversized=json.createObjectNode().put("body","x".repeat(9000));
        result=runtime.run("查询订单",tools,(name,args,deadline)->new AgentRuntimeService.Result("结果","",List.of(),false,new ToolOutcome(ToolOutcome.Status.SUCCESS,"UNKNOWN","",false,oversized)),e->{},()->false);
        assertEquals(ToolOutcome.Status.PARTIAL,result.execution().steps().stream().filter(s->s.kind().equals("TOOL")).findFirst().orElseThrow().outcome().status());
        assertFalse(json.writeValueAsString(result).contains("x".repeat(9000)));
    }
    @Test void timeoutOfExternalToolIsUnknownEffectAndCannotBeRetriedAutomatically() throws Exception {
        var external=List.of(new AgentRuntimeService.Tool("mcp__remote__write","外部操作",json.createObjectNode().put("type","object"),"MCP"));
        replies("{\"action\":\"tool\",\"tool\":\"mcp__remote__write\",\"arguments\":{}}","{\"action\":\"tool\",\"tool\":\"mcp__remote__write\",\"arguments\":{}}");
        var executed=new AtomicInteger();
        var result=runtime.run("操作",external,(name,args,deadline)->{executed.incrementAndGet(); throw new TimeoutException("unknown remote effect");},e->{},()->false);
        assertEquals(1,executed.get()); assertEquals("REPEATED_CALL",result.execution().stopReason());
        var outcome=result.execution().steps().stream().filter(s->s.kind().equals("TOOL")).findFirst().orElseThrow().outcome();
        assertEquals(ToolOutcome.Status.UNKNOWN_EFFECT,outcome.status()); assertFalse(outcome.retryable());
    }
}
