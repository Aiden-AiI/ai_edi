package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.as2.intent.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IntentExecutionContractTest {
    final ObjectMapper json=new ObjectMapper();
    AiEvidenceRepository store; AiModelService model; AgentRuntimeService runtime;
    IntentExecutionContract contract; List<AgentRuntimeService.Tool> tools;
    @BeforeEach void setup() throws Exception {
        store=mock(AiEvidenceRepository.class); model=mock(AiModelService.class); runtime=new AgentRuntimeService(store,model,json);
        when(model.view()).thenReturn(new AiModelService.View(0,true,"test","https://model.example","","test",32768,2048,0,1,10000,true,"TEST"));
        tools=List.of(new AgentRuntimeService.Tool("search_orders","订单",json.readTree("{\"type\":\"object\",\"properties\":{\"partner\":{\"type\":\"string\"},\"lastMinutes\":{\"type\":\"integer\"},\"page\":{\"type\":\"integer\"},\"status\":{\"type\":\"string\"}},\"additionalProperties\":false}"),"EDI"));
        var recognizer=new IntentRecognitionService(store,model,json);
        contract=recognizer.parse("{\"dialogueAct\":\"NEW_TASK\",\"goals\":[{\"goalId\":\"g1\",\"type\":\"ORDER_QUERY\",\"dependsOn\":[],\"slots\":{},\"slotEvidence\":[],\"ambiguities\":[]}]}","查订单","A",tools,1);
    }
    @AfterEach void close() { runtime.stop(); Thread.interrupted(); }
    void replies(String... values) throws Exception {
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn(values[0],Arrays.copyOfRange(values,1,values.length));
    }
    AgentRuntimeService.Outcome run(AgentRuntimeService.Executor executor) {
        return runtime.run("查订单","contract",tools,executor,e->{},()->false,new TaskBudget(10000),contract);
    }
    @Test void omittedArgumentsReceiveAcceptedScopeAndWindow() throws Exception {
        replies("{\"action\":\"tool\",\"tool\":\"search_orders\",\"arguments\":{}}","{\"action\":\"final\",\"text\":\"共0条\"}");
        var outcome=run((name,args,deadline)->{
            assertEquals("A",args.path("partner").asText()); assertEquals(60,args.path("lastMinutes").asInt());
            return new AgentRuntimeService.Result("共0条");
        });
        assertEquals("COMPLETED",outcome.status()); assertEquals(1,outcome.execution().toolCalls());
        assertEquals("INTENT",outcome.execution().steps().get(0).kind());
    }
    @Test void lockedReadRunsContractArgumentsWithoutModelSelection() throws Exception {
        replies("{\"action\":\"final\",\"text\":\"共0条\"}");
        var executed=new ArrayList<String>();
        var outcome=run((name,args,deadline)->{executed.add(args.path("partner").asText()+":"+args.path("lastMinutes").asInt());return new AgentRuntimeService.Result("共0条");});
        assertEquals("COMPLETED",outcome.status()); assertEquals(List.of("A:60"),executed);
        assertEquals("按识别结果直接读取",outcome.execution().steps().get(1).title());
        verify(model,times(1)).completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt());
    }
    @Test void cannotClaimCompletionWithoutSuccessfulEvidence() throws Exception {
        replies("{\"action\":\"final\",\"text\":\"已查到订单\"}");
        var outcome=run((name,args,deadline)->{throw new IllegalStateException("database unavailable");});
        assertEquals("LIMIT_REACHED",outcome.status()); assertEquals("INSUFFICIENT_EVIDENCE",outcome.execution().stopReason());
        assertFalse(outcome.text().contains("已查到订单"));
    }
    @Test void failedToolIsNotZeroResultsOrSuccessfulEvidence() throws Exception {
        replies("{\"action\":\"tool\",\"tool\":\"search_orders\",\"arguments\":{}}","{\"action\":\"final\",\"text\":\"共0条\"}");
        var outcome=run((name,args,deadline)->{throw new IllegalStateException("database unavailable");});
        assertEquals("LIMIT_REACHED",outcome.status()); assertEquals("INSUFFICIENT_EVIDENCE",outcome.execution().stopReason());
        assertTrue(outcome.text().contains("database unavailable")); assertFalse(outcome.text().contains("共0条"));
    }
    @Test void runtimeUsesRemainingTaskDeadlineInsteadOfResettingIt() throws Exception {
        var budget=new TaskBudget(200); Thread.sleep(30);
        replies("{\"action\":\"final\",\"text\":\"解释\"}");
        var observed=new AtomicInteger();
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenAnswer(invocation->{observed.set(invocation.getArgument(4));return "{\"action\":\"final\",\"text\":\"解释\"}";});
        var result=runtime.run("解释","",List.of(),(name,args,deadline)->null,e->{},()->false,budget,null);
        assertEquals("COMPLETED",result.status()); assertTrue(observed.get()<=170); assertTrue(observed.get()>0);
        assertEquals(budget.startedAt(),result.execution().startedAt());
    }
    @Test void expiredBudgetDoesNotStartModelWork() throws Exception {
        var budget=new TaskBudget(1); Thread.sleep(5);
        var result=runtime.run("查订单","",tools,(name,args,deadline)->null,e->{},()->false,budget,contract);
        assertEquals("TIMEOUT",result.status()); verifyNoInteractions(model);
    }
    @Test void contractRejectsExtraFieldsAndKeepsImmutableArguments() throws Exception {
        assertThrows(IllegalArgumentException.class,()->contract.validate("search_orders",json.readTree("{\"sql\":\"arbitrary\"}")));
        var args=(ObjectNode)contract.calls().get(0).arguments(); args.put("partner","B");
        assertEquals("A",contract.calls().get(0).arguments().path("partner").asText());
    }
    @Test void runningTaskKeepsItsSettingsSnapshot() throws Exception {
        var snapshot=new AgentRuntimeService.Config(1,1,1,10000);
        when(store.get("AGENT_SETTINGS","react",AgentRuntimeService.Config.class)).thenReturn(new AgentRuntimeService.Config(2,8,8,10000));
        replies("{\"action\":\"final\",\"text\":\"已查到\"}");
        var result=runtime.run("查订单","",tools,(name,args,deadline)->new AgentRuntimeService.Result("证据"),e->{},()->false,new TaskBudget(snapshot),contract);
        assertEquals(1,result.execution().maxIterations()); assertEquals(1,result.execution().maxToolCalls());
        assertEquals("ITERATION_LIMIT",result.execution().stopReason());
    }

}
