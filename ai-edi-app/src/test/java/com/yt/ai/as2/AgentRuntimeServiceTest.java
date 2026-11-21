package com.yt.ai.as2;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.runtime.AgentTrace;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentRuntimeServiceTest {
    final ObjectMapper json=new ObjectMapper();
    AiEvidenceRepository store; AiModelService model; AgentRuntimeService runtime;
    List<AgentRuntimeService.Tool> tools;
    @BeforeEach void setup() throws Exception {
        store=mock(AiEvidenceRepository.class);model=mock(AiModelService.class);runtime=new AgentRuntimeService(store,model,json);
        when(model.view()).thenReturn(new AiModelService.View(1,true,"test","https://apihub.agnes-ai.com","","model",32768,2048,0,1,10000,true,"TEST"));
        tools=List.of(new AgentRuntimeService.Tool("search","搜索",json.readTree("{\"type\":\"object\"}"),"TEST"));
    }
    @AfterEach void close() { runtime.stop(); Thread.interrupted(); }
    void replies(String... text) throws Exception { when(model.completeForHost(anyString(),anyString(),eq("apihub.agnes-ai.com"),eq(2048),anyInt())).thenReturn(text[0],Arrays.copyOfRange(text,1,text.length)); }
    String call(String query) { return "{\"action\":\"tool\",\"tool\":\"search\",\"arguments\":{\"query\":\""+query+"\"},\"summary\":\"查询相关资料\"}"; }
    @Test void capabilityAnswerReflectsOnlyEnabledToolsAndDoesNotExecuteThem() throws Exception {
        var available=List.of(new AgentRuntimeService.Tool("mcp__web__search","网页搜索",json.readTree("{\"type\":\"object\"}"),"MCP"));
        var result=runtime.run("你能做什么？",available,(n,a,d)->{fail("capability question must not execute tools");return null;},e->{},()->false);
        assertEquals("COMPLETED",result.status());assertEquals(0,result.execution().toolCalls());assertTrue(result.text().contains("mcp__web__search"));
        assertFalse(result.text().contains("查看已配置的交易伙伴"));verifyNoInteractions(model);
        assertTrue(AgentRuntimeService.isCapabilityRequest("What can you do?"));
        assertFalse(AgentRuntimeService.isCapabilityRequest("你能做什么？列出交易伙伴"));
        assertFalse(AgentRuntimeService.isCapabilityRequest("你能帮我查最近一小时的订单吗？"));
    }
    @Test void feedsRealObservationsBackToModelAndPublishesRunningSteps() throws Exception {
        replies(call("850"),"{\"action\":\"final\",\"text\":\"**已核实**\"}");
        var events=new ArrayList<AgentRuntimeService.Execution>();var count=new AtomicInteger();
        var result=runtime.run("请求",tools,(n,a,d)->{count.incrementAndGet();return new AgentRuntimeService.Result("真实工具结果");},events::add,()->false);
        assertEquals("COMPLETED",result.status());assertEquals(1,count.get());assertEquals(2,result.execution().iteration());assertEquals("FINAL",result.execution().stopReason());
        assertTrue(events.stream().anyMatch(e->e.steps().stream().anyMatch(s->s.kind().equals("TOOL")&&s.status().equals("RUNNING"))));
        var prompt=ArgumentCaptor.forClass(String.class);verify(model,times(2)).completeForHost(anyString(),prompt.capture(),anyString(),anyInt(),anyInt());assertTrue(prompt.getAllValues().get(1).contains("真实工具结果"));
    }
    @Test void explicitWebSearchRequiresAnActualSearchCallBeforeFinalAnswer() throws Exception {
        replies("{\"action\":\"final\",\"text\":\"未搜索的回答\"}",
                "{\"action\":\"tool\",\"tool\":\"mcp__tavily__tavily-search\",\"arguments\":{\"query\":\"X12 832\"}}",
                "{\"action\":\"final\",\"text\":\"引用搜索结果\"}");
        var webTool = new AgentRuntimeService.Tool("mcp__tavily__tavily-search", "网页搜索",
                json.readTree("{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}}}"), "MCP:tavily");
        var calls = new AtomicInteger();
        var result = runtime.run("X12 832 是什么", "本轮启用网页搜索", List.of(webTool),
                (name,args,deadline) -> { calls.incrementAndGet(); return new AgentRuntimeService.Result("真实来源"); },
                ignored -> {}, () -> false, new TaskBudget(runtime.config()), true);
        assertEquals("COMPLETED", result.status());
        assertEquals("引用搜索结果", result.text());
        assertEquals(1, calls.get());
    }
    @Test void usesConfiguredOutputBudgetFromFirstDecision() throws Exception {
        when(model.view()).thenReturn(new AiModelService.View(1,true,"test","https://apihub.agnes-ai.com","","model",32768,8192,0,1,10000,true,"TEST"));
        when(model.completeForHost(anyString(),anyString(),eq("apihub.agnes-ai.com"),eq(8192),anyInt()))
                .thenReturn("{\"action\":\"final\",\"text\":\"已核对\"}");
        try(var trace=AgentTrace.open()) {
            var result=runtime.run("请求",tools,(n,a,d)->{fail("纯答复不能调用工具");return null;},e->{},()->false);
            assertEquals("COMPLETED",result.status());assertEquals("已核对",result.text());
            assertEquals(1,result.execution().iteration());assertEquals(0,result.execution().toolCalls());
            assertEquals(32768,result.execution().telemetry().context().configuredWindow());
            assertEquals(8192,result.execution().telemetry().context().outputReserve());
        }
        verify(model,times(1)).completeForHost(anyString(),anyString(),eq("apihub.agnes-ai.com"),eq(8192),anyInt());
        verify(model,never()).completeForHost(anyString(),anyString(),eq("apihub.agnes-ai.com"),eq(2048),anyInt());
    }
    @Test void reportsTruncationAtConfiguredOutputBudgetWithoutRetry() throws Exception {
        when(model.completeForHost(anyString(),anyString(),eq("apihub.agnes-ai.com"),eq(2048),anyInt()))
                .thenThrow(new AiModelService.OutputLimitReached(2048));
        var result=runtime.run("请求",tools,(n,a,d)->{fail("截断后不能调用工具");return null;},e->{},()->false);
        assertEquals("ERROR",result.status());assertTrue(result.text().contains("2048 tokens"));
        verify(model,times(1)).completeForHost(anyString(),anyString(),anyString(),anyInt(),anyInt());
    }
    @Test void stopsRepeatedArgumentsWithoutExecutingTwice() throws Exception {
        replies(call("850"),call("850"));var count=new AtomicInteger();
        var result=runtime.run("请求",tools,(n,a,d)->{count.incrementAndGet();return new AgentRuntimeService.Result("结果");},e->{},()->false);
        assertEquals("REPEATED_CALL",result.execution().stopReason());assertEquals(1,count.get());assertEquals("LIMIT_REACHED",result.status());
    }
    @Test void respectsIterationAndToolBudgets() throws Exception {
        when(store.get("AGENT_SETTINGS","react",AgentRuntimeService.Config.class)).thenReturn(new AgentRuntimeService.Config(0,1,1,10000));replies(call("850"));
        var result=runtime.run("请求",tools,(n,a,d)->new AgentRuntimeService.Result("已查询结果"),e->{},()->false);
        assertEquals("ITERATION_LIMIT",result.execution().stopReason());assertTrue(result.text().contains("已查询结果"));
        when(store.get("AGENT_SETTINGS","react",AgentRuntimeService.Config.class)).thenReturn(new AgentRuntimeService.Config(0,3,1,10000));replies(call("a"),call("b"));
        result=runtime.run("请求",tools,(n,a,d)->new AgentRuntimeService.Result("已查询结果"),e->{},()->false);assertEquals("TOOL_LIMIT",result.execution().stopReason());assertEquals(1,result.execution().toolCalls());
    }
    @Test void rejectsUnknownToolsAndRawReasoningIsNeverPublished() throws Exception {
        replies("{\"action\":\"tool\",\"tool\":\"delete_orders\",\"arguments\":{},\"thought\":\"PRIVATE_CHAIN\"}");
        var result=runtime.run("请求",tools,(n,a,d)->{fail("must not execute");return null;},e->{},()->false);
        assertEquals("ERROR",result.status());assertFalse(json.writeValueAsString(result).contains("PRIVATE_CHAIN"));
    }
    @Test void toolFailureCanBeCorrectedInNextIteration() throws Exception {
        replies(call("bad"),call("fixed"),"{\"action\":\"final\",\"text\":\"完成\"}");
        var result=runtime.run("请求",tools,(n,a,d)->{if(a.path("query").asText().equals("bad"))throw new IllegalArgumentException("参数错误");return new AgentRuntimeService.Result("正确结果");},e->{},()->false);
        assertEquals("COMPLETED",result.status());assertEquals(2,result.execution().toolCalls());assertTrue(result.execution().steps().stream().anyMatch(s->s.kind().equals("TOOL")&&s.status().equals("ERROR")));
    }
    @Test void cancellationStopsBeforeCallingModel() {
        var result=runtime.run("请求",tools,(n,a,d)->null,e->{},()->true);
        assertEquals("CANCELLED",result.status());verifyNoInteractions(model);Thread.interrupted();
    }
    @Test void totalDeadlineStopsAndClosesRunningStep() throws Exception {
        when(store.get("AGENT_SETTINGS","react",AgentRuntimeService.Config.class)).thenReturn(new AgentRuntimeService.Config(0,3,3,20));
        when(model.completeForHost(anyString(),anyString(),anyString(),anyInt(),anyInt())).thenAnswer(x->{Thread.sleep(40);return "{\"action\":\"final\",\"text\":\"too late\"}";});
        var result=runtime.run("请求",tools,(n,a,d)->null,e->{},()->false);
        assertEquals("TIMEOUT",result.status());assertTrue(result.execution().steps().stream().noneMatch(s->s.status().equals("RUNNING")));
    }
    @Test void slowToolCannotExceedTotalDeadline() throws Exception {
        when(store.get("AGENT_SETTINGS","react",AgentRuntimeService.Config.class)).thenReturn(new AgentRuntimeService.Config(0,3,3,80));replies(call("slow"));
        long start=System.nanoTime();var result=runtime.run("请求",tools,(n,a,d)->{Thread.sleep(5000);return new AgentRuntimeService.Result("too late");},e->{},()->false);
        assertEquals("TIMEOUT",result.status());assertTrue((System.nanoTime()-start)/1000000<1000);
    }
    @Test void terminalDraftDoesNotAskModelToApplyIt() throws Exception {
        replies(call("draft"));
        var result=runtime.run("请求",tools,(n,a,d)->new AgentRuntimeService.Result("草稿已生成","plan",List.of(),true),e->{},()->false);
        assertEquals("DRAFT_READY",result.execution().stopReason());assertEquals("plan",result.planId());verify(model,times(1)).completeForHost(anyString(),anyString(),anyString(),anyInt(),anyInt());
    }
    @Test void redactsSecretsBeforePublishingAndNextModelRequest() throws Exception {
        replies(call("a"),"{\"action\":\"final\",\"text\":\"完成\"}");
        var result=runtime.run("请求",tools,(n,a,d)->new AgentRuntimeService.Result("password=SECRET_VALUE api_key=ANOTHER_SECRET"),e->{},()->false);
        assertFalse(json.writeValueAsString(result).contains("SECRET_VALUE"));var prompt=ArgumentCaptor.forClass(String.class);verify(model,times(2)).completeForHost(anyString(),prompt.capture(),anyString(),anyInt(),anyInt());assertFalse(prompt.getValue().contains("ANOTHER_SECRET"));
    }
}
