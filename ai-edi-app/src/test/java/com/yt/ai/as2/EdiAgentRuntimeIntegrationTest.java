package com.yt.ai.as2;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.ai.model.AgentTelemetry;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class EdiAgentRuntimeIntegrationTest {
    @TempDir Path dir;
    final ObjectMapper json=new ObjectMapper();AiEvidenceRepository store;AiModelService model;EdiAgentService agent;AgentRuntimeService runtime;
    @BeforeEach void setup() throws Exception {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");var db=PersistenceTestSupport.orderDatabase(ds,json);store=PersistenceTestSupport.evidence(ds,json,db,dir.toString());
        model=mock(AiModelService.class);var partners=mock(PartnerConfigurationService.class);when(partners.list()).thenReturn(List.of());
        when(model.view()).thenReturn(new AiModelService.View(0,true,"test","https://apihub.agnes-ai.com","","test",32768,2048,0,1,10000,true,"TEST"));
        agent=new EdiAgentService(store,model,db,mock(Order850Runtime.class),partners,mock(OpenObserveLogService.class),mock(As2Runtime.class),json);
        runtime=new AgentRuntimeService(store,model,json);
        agent.attachRuntime(runtime,new ExternalMcpService(store,new AiSecretVault("long-test-keystore-password"),json));
    }
    @AfterEach void close() { agent.stop();runtime.stop();store.close(); }
    EdiAgentService.Message await(String conversation,String id) throws Exception {
        for(int i=0;i<300;i++) { var m=agent.messages(conversation).stream().filter(x->x.id().equals(id)).findFirst().orElseThrow();if(!Set.of("QUEUED","RUNNING").contains(m.status()))return m;Thread.sleep(10); }throw new AssertionError("task did not finish");
    }
    @Test void persistsRealLoopTraceWithBackwardCompatibleMessageJson() throws Exception {
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn("{\"action\":\"tool\",\"tool\":\"list_partners\",\"arguments\":{},\"summary\":\"查看已配置伙伴\"}","{\"action\":\"final\",\"text\":\"暂无伙伴。\"}");
        var c=agent.create("");var pending=agent.send(c.id(),"列出伙伴");var result=await(c.id(),pending.id());
        assertEquals("COMPLETED",result.status(),result.text());assertEquals(2,result.execution().iteration());assertEquals(1,result.execution().toolCalls());assertTrue(result.execution().steps().stream().anyMatch(s->s.tool().equals("list_partners")&&s.result().contains("暂无交易伙伴")));
        var old=json.readValue("{\"id\":\"old\",\"conversationId\":\"c\",\"role\":\"assistant\",\"text\":\"old\",\"status\":\"COMPLETED\",\"planId\":\"\",\"references\":[],\"timestamp\":\"2026-01-01T00:00:00Z\"}",EdiAgentService.Message.class);
        assertNull(old.execution());assertFalse(json.writeValueAsString(old).contains("execution"));
    }
    @Test void capabilityQuestionAfterPartnerQueryDoesNotReadBusinessDataOrCallModel() throws Exception {
        var c=agent.create("");
        store.put("MESSAGE","previous-user",c.id(),new EdiAgentService.Message("previous-user",c.id(),"user","列出交易伙伴","COMPLETED","",List.of(),"2026-01-01T00:00:00Z"));
        store.put("MESSAGE","previous-answer",c.id(),new EdiAgentService.Message("previous-answer",c.id(),"assistant","UI_TEST 是已配置伙伴","COMPLETED","",List.of(),"2026-01-01T00:00:01Z"));
        var result=await(c.id(),agent.send(c.id(),"你能做什么？").id());
        assertEquals("COMPLETED",result.status());assertEquals(0,result.execution().toolCalls());assertEquals(1,result.execution().iteration());
        assertTrue(result.text().contains("查询订单"));assertTrue(result.text().contains("草稿"));assertFalse(result.text().contains("UI_TEST"));
        assertTrue(result.execution().steps().stream().noneMatch(s->s.kind().equals("TOOL")||s.status().equals("RUNNING")));
        verifyNoInteractions(model);
    }
    @Test void explicitlySeparatesCurrentQuestionFromOldConversation() throws Exception {
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn("{\"action\":\"final\",\"text\":\"AS2 是传输协议。\"}");
        var c=agent.create("");
        store.put("MESSAGE","old",c.id(),new EdiAgentService.Message("old",c.id(),"user","列出交易伙伴","COMPLETED","",List.of(),"2026-01-01T00:00:00Z"));
        assertEquals("COMPLETED",await(c.id(),agent.send(c.id(),"解释 AS2").id()).status());
        var prompt=ArgumentCaptor.forClass(String.class);
        verify(model).completeForHost(anyString(),prompt.capture(),anyString(),eq(2048),anyInt());
        assertTrue(prompt.getValue().contains("当前用户请求（本轮目标）：\"解释 AS2\""));assertTrue(prompt.getValue().contains("列出交易伙伴"));
    }
    @Test void startupMarksQueuedTasksInterruptedWithoutReplayingTools() {
        var c=agent.create("");var m=new EdiAgentService.Message("abandoned",c.id(),"assistant","待处理","QUEUED","",List.of(),"2026-10-06T00:00:00Z");store.put("MESSAGE",m.id(),c.id(),m);
        agent.recoverInterrupted();assertEquals("ERROR",agent.messages(c.id()).get(0).status());verifyNoInteractions(model);
    }
    @Test void cancellationIsTerminalAndCannotBeOverwrittenByWorker() throws Exception {
        var started=new CountDownLatch(1);var release=new CountDownLatch(1);
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenAnswer(x->{started.countDown();release.await();return "{\"action\":\"final\",\"text\":\"late\"}";});
        var c=agent.create("");var pending=agent.send(c.id(),"测试停止");assertTrue(started.await(2,TimeUnit.SECONDS));
        var current=store.get("MESSAGE",pending.id(),EdiAgentService.Message.class);
        var trace=new AgentTelemetry(List.of(),null,List.of(new AgentTelemetry.PlanStep("g1","ORDER_QUERY","search_order",List.of(),"RUNNING",1)),List.of());
        var progress=new AgentRuntimeService.Execution("RUNNING",1,8,1,8,"","2026-10-12T00:00:00Z",0,List.of(),trace);
        store.put("MESSAGE",current.id(),c.id(),new EdiAgentService.Message(current.id(),c.id(),current.role(),current.text(),current.status(),current.planId(),current.references(),current.timestamp(),progress));
        var stopped=agent.cancel(c.id(),pending.id());assertEquals("CANCELLED",stopped.status());release.countDown();Thread.sleep(50);
        assertEquals("INTERRUPTED",stopped.execution().telemetry().plan().get(0).status());
        assertEquals("CANCELLED",await(c.id(),pending.id()).status());assertThrows(IllegalArgumentException.class,()->agent.cancel("missing",pending.id()));
    }
}
