package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.intent.IntentExecutionContract;
import com.yt.ai.as2.runtime.AgentReplanPolicy;
import com.yt.ai.as2.runtime.AgentTrace;
import com.yt.ai.as2.runtime.ToolFailurePolicy;
import com.yt.ai.domain.ai.model.*;
import java.sql.SQLTransientConnectionException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentReplanTest {
    final ObjectMapper json=new ObjectMapper();AiModelService model;AgentRuntimeService runtime;
    List<AgentRuntimeService.Tool> tools;
    @BeforeEach void setup() throws Exception {
        model=mock(AiModelService.class);runtime=new AgentRuntimeService(mock(AiEvidenceRepository.class),model,json);
        when(model.view()).thenReturn(new AiModelService.View(0,true,"test","https://model.example","","test",32768,2048,0,1,10000,true,"TEST"));
        tools=List.of(new AgentRuntimeService.Tool("search_order","订单诊断",json.createObjectNode().put("type","object"),"EDI"));
    }
    @AfterEach void stop() {runtime.stop();Thread.interrupted();}
    IntentExecutionContract contract(List<List<String>> dependencies) {
        var goals=new ArrayList<IntentDecision.Goal>();var calls=new ArrayList<IntentExecutionContract.Call>();
        for(int i=0;i<dependencies.size();i++) {
            String goal="g"+(i+1);var args=json.createObjectNode().put("orderId","PO-"+(i+1)).put("partner","A");
            goals.add(new IntentDecision.Goal(goal,IntentType.ORDER_DIAGNOSE,dependencies.get(i),json.createObjectNode(),List.of(),List.of(),List.of(),"READY"));
            calls.add(new IntentExecutionContract.Call(goal,"search_order",args));
        }
        return new IntentExecutionContract(new IntentDecision(1,"LLM",DialogueAct.NEW_TASK,goals,IntentDecision.Route.EXECUTE,List.of("search_order"),"ACCEPTED_GOALS","intent-v3-multi-turn",1),calls,"");
    }
    String call(int id) {return "{\"action\":\"tool\",\"tool\":\"search_order\",\"arguments\":{\"orderId\":\"PO-"+id+"\"}}";}
    void replies(String... values) throws Exception {when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn(values[0],Arrays.copyOfRange(values,1,values.length));}
    AgentRuntimeService.Outcome run(IntentExecutionContract contract,AgentRuntimeService.Executor executor,TaskBudget budget) {
        try(var trace=AgentTrace.open()) {return runtime.run("诊断指定订单","原合同",tools,executor,e->{},()->false,budget,contract);}
    }

    @Test void failedGoalBlocksTransitiveDependentsButIndependentGoalCanFinish() throws Exception {
        var contract=contract(List.of(List.of(),List.of("g1"),List.of("g2"),List.of()));
        replies(call(1),call(4));var executed=new ArrayList<String>();
        var outcome=run(contract,(name,args,deadline)-> {
            executed.add(args.path("orderId").asText());if(executed.size()==1) throw new IllegalStateException("backend unavailable");return new AgentRuntimeService.Result("独立目标查询证据");
        },new TaskBudget(10000));
        assertEquals(List.of("PO-1","PO-4"),executed);assertEquals("PARTIAL_PLAN",outcome.execution().stopReason());assertEquals("LIMIT_REACHED",outcome.status());
        var revision=outcome.execution().telemetry().replans().get(0);
        assertEquals(List.of("g1","g2","g3"),revision.disabledGoals());assertEquals(List.of("g4"),revision.eligibleGoals());
        assertEquals(List.of("FAILED","BLOCKED","BLOCKED","SUCCEEDED"),outcome.execution().telemetry().plan().stream().map(AgentTelemetry.PlanStep::status).toList());
    }

    @Test void modelCannotReplayDisabledGoalAfterARevision() throws Exception {
        replies(call(1),call(1));var executed=new AtomicInteger();
        var result=run(contract(List.of(List.of(),List.of())),(name,args,deadline)->{executed.incrementAndGet();throw new IllegalStateException("unavailable");},new TaskBudget(10000));
        assertEquals(1,executed.get());assertEquals("PLAN_BLOCKED",result.execution().stopReason());assertEquals(1,result.execution().telemetry().replans().size());
    }

    @Test void successfulEvidenceIsRetainedAndNeverAutomaticallyReplayed() throws Exception {
        replies(call(1),call(2),call(3));var executed=new ArrayList<String>();
        var result=run(contract(List.of(List.of(),List.of(),List.of())),(name,args,deadline)-> {
            String id=args.path("orderId").asText();executed.add(id);if(id.equals("PO-2")) throw new IllegalStateException("failure");return new AgentRuntimeService.Result("saved proof "+id);
        },new TaskBudget(10000));
        assertEquals(List.of("PO-1","PO-2","PO-3"),executed);assertEquals("PARTIAL_PLAN",result.execution().stopReason());
        assertEquals(List.of("g1"),result.execution().telemetry().replans().get(0).retainedGoals());assertEquals(3,result.execution().toolCalls());
    }

    @Test void thirdFailureCannotProduceAnUnboundedReplan() throws Exception {
        replies(call(1),call(2),call(3),call(4));var executed=new AtomicInteger();
        var result=run(contract(List.of(List.of(),List.of(),List.of(),List.of())),(name,args,deadline)->{executed.incrementAndGet();throw new IllegalStateException("unavailable");},new TaskBudget(10000));
        assertEquals(3,executed.get());assertEquals("REPLAN_LIMIT",result.execution().stopReason());assertEquals(2,result.execution().telemetry().replans().size());
    }

    @Test void repairNeverResetsToolOrIterationBudget() throws Exception {
        replies(call(1),call(2));var executed=new AtomicInteger();var budget=new TaskBudget(new AgentRuntimeService.Config(0,8,1,10000));
        var result=run(contract(List.of(List.of(),List.of())),(name,args,deadline)->{executed.incrementAndGet();throw new IllegalStateException("failure");},budget);
        assertEquals(1,executed.get());assertEquals("TOOL_LIMIT",result.execution().stopReason());assertEquals(budget.startedAt(),result.execution().startedAt());assertTrue(result.execution().telemetry().replans().isEmpty());
    }

    @Test void transientReadRetryIsNotAPlanRevision() throws Exception {
        replies(call(1),call(1),"{\"action\":\"final\",\"text\":\"有成功查询证据\"}");var attempts=new AtomicInteger();
        var result=run(contract(List.of(List.of())),(name,args,deadline)->{if(attempts.incrementAndGet()==1) throw new SQLTransientConnectionException("temporary");return new AgentRuntimeService.Result("success");},new TaskBudget(10000));
        assertEquals("COMPLETED",result.status());assertEquals(2,attempts.get());assertTrue(result.execution().telemetry().replans().isEmpty());
    }

    @Test void accessDenialAndUnknownEffectsRequireReviewWithoutContinuingOtherGoals() throws Exception {
        for(boolean denied:List.of(true,false)) {
            replies(call(1),call(2));var executed=new AtomicInteger();
            var result=run(contract(List.of(List.of(),List.of())),(name,args,deadline)-> {
                executed.incrementAndGet();if(denied) throw new SecurityException("private authorization detail");
                return new AgentRuntimeService.Result("uncertain effect","",List.of(),false,new ToolOutcome(ToolOutcome.Status.UNKNOWN_EFFECT,"UNKNOWN","",true,null));
            },new TaskBudget(10000));
            assertEquals(1,executed.get());assertEquals("TOOL_REVIEW_REQUIRED",result.execution().stopReason());assertTrue(result.execution().telemetry().replans().isEmpty());
        }
    }

    @Test void invalidToolInputsRequireUserCorrectionAndDraftsCannotReplan() throws Exception {
        replies(call(1));var result=run(contract(List.of(List.of())),(name,args,deadline)->{throw new IllegalArgumentException("unknown partner");},new TaskBudget(10000));
        assertEquals("TASK_INPUT_REQUIRED",result.execution().stopReason());
        var decision=AgentReplanPolicy.decide(contract(List.of(List.of(),List.of())),"g1","prepare_partner",new ToolOutcome(ToolOutcome.Status.ERROR,"UNKNOWN","",true,null),Set.of(),Set.of(),0);
        assertEquals(AgentReplanPolicy.Action.REVIEW_REQUIRED,decision.action());
        var accepted=contract(List.of(List.of(),List.of()));
        var mixed=new IntentExecutionContract(accepted.decision(),List.of(accepted.calls().get(0),new IntentExecutionContract.Call("g2","prepare_partner",json.createObjectNode())),"");
        var repair=AgentReplanPolicy.decide(mixed,"g1","search_order",new ToolOutcome(ToolOutcome.Status.ERROR,"UNKNOWN","",false,null),Set.of(),Set.of(),0);
        assertEquals(AgentReplanPolicy.Action.STOP,repair.action());assertTrue(repair.eligibleGoals().isEmpty());assertTrue(repair.disabledGoals().contains("g2"));
        assertEquals("ACCESS_DENIED",ToolFailurePolicy.failureCode("search_order",new SecurityException("denied")));
    }
}
