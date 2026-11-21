package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.intent.IntentRecognitionService;
import com.yt.ai.domain.ai.model.IntentDecision;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.types.enums.EdiEnum;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EdiAgentIntentIntegrationTest {
    @TempDir Path dir;
    final ObjectMapper json=new ObjectMapper();
    AiEvidenceRepository store; AiModelService model; EdiAgentService agent; AgentRuntimeService runtime;
    PartnerConfigurationService partners; As2Runtime as2;
    @BeforeEach void setup() throws Exception {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        var db=PersistenceTestSupport.orderDatabase(source,json);
        store=PersistenceTestSupport.evidence(source,json,db,dir.toString());
        model=mock(AiModelService.class);
        when(model.view()).thenReturn(new AiModelService.View(0,true,"test","https://model.example","","test",32768,2048,0,1,10000,true,"TEST"));
        partners=mock(PartnerConfigurationService.class); when(partners.list()).thenReturn(List.of());
        as2=mock(As2Runtime.class);
        agent=new EdiAgentService(store,model,db,mock(Order850Runtime.class),partners,mock(OpenObserveLogService.class),as2,json);
        runtime=new AgentRuntimeService(store,model,json);
        agent.attachRuntime(runtime,new ExternalMcpService(store,new AiSecretVault("long-test-keystore-password"),json));
        var recognition=new IntentRecognitionService(store,model,json);
        agent.attachIntentRecognition(recognition);
        recognition.save(new IntentRecognitionService.Settings(0,IntentRecognitionService.Mode.ENFORCE,10000));
    }
    @AfterEach void close() { agent.stop(); runtime.stop(); store.close(); }
    String hypothesis(String type) {
        return "{\"dialogueAct\":\"NEW_TASK\",\"goals\":[{\"goalId\":\"g1\",\"type\":\""+type+"\",\"dependsOn\":[],\"slots\":{},\"slotEvidence\":[],\"ambiguities\":[]}]}";
    }
    EdiAgentService.Message await(String conversation,String message) throws Exception {
        for(int i=0;i<500;i++) {
            var found=agent.messages(conversation).stream().filter(m->m.id().equals(message)).findFirst().orElseThrow();
            if (!Set.of("QUEUED","RUNNING").contains(found.status())) return found;
            Thread.sleep(10);
        }
        throw new AssertionError("Agent did not finish");
    }
    @Test void persistsAcceptedIntentWithActualToolEvidence() throws Exception {
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn(hypothesis("ORDER_QUERY"),"{\"action\":\"tool\",\"tool\":\"search_orders\",\"arguments\":{}}","{\"action\":\"final\",\"text\":\"共0条订单\"}");
        var c=agent.create("A"); var pending=agent.send(c.id(),"查询订单"); var result=await(c.id(),pending.id());
        assertEquals("COMPLETED",result.status(),result.text()); assertNotNull(result.intent());
        assertEquals(IntentDecision.Route.EXECUTE,result.intent().route()); assertEquals(1,result.intent().modelCalls());
        assertEquals(1,result.execution().toolCalls());
        var window=store.get("ORDER_QUERY","order-query:"+c.id(),EdiAgentService.OrderQueryWindow.class);
        assertEquals("A",window.partner()); assertEquals(60,window.minutes());
        assertEquals(result.intent(),json.readValue(json.writeValueAsString(result),EdiAgentService.Message.class).intent());
        var evidence=agent.evidence(c.id(),result.id(),"obs-1",0,3500);
        assertEquals("search_orders",evidence.tool()); assertFalse(evidence.text().isBlank());
        var other=agent.create("B");
        assertThrows(IllegalArgumentException.class,()->agent.evidence(other.id(),result.id(),"obs-1",0,3500));
        assertThrows(IllegalArgumentException.class,()->agent.modelUsage(other.id(),result.id()));
        assertThrows(IllegalArgumentException.class,()->agent.evidence(c.id(),result.id(),"obs-1",0,3501));
    }
    @Test void ownConfigurationUsesSelfIdentityEvenWhenPartnerIsSelected() throws Exception {
        when(as2.self()).thenReturn(new As2Runtime.SelfView(true,true,"OUR_AS2","https://edi.example","https://edi.example/as2/receive","SELF_SHA256","2027-10-14"));
        var c=agent.create("UI_TEST");
        var result=await(c.id(),agent.send(c.id(),"我想查自己的配置").id());
        assertEquals("COMPLETED",result.status(),result.text());
        assertEquals("SELF_AS2_CONFIG",result.intent().goals().get(0).type().name());
        assertEquals("RULE",result.intent().source());
        assertEquals(0,result.intent().modelCalls());
        assertEquals("FINAL",result.execution().stopReason());
        assertEquals(1,result.execution().toolCalls());
        assertTrue(result.text().contains("OUR_AS2"));
        assertTrue(result.text().contains("https://edi.example/as2/receive"));
        assertTrue(result.text().contains("SELF_SHA256"));
        assertFalse(result.text().contains("UI_TEST"));
        assertEquals("get_self_as2_config",agent.evidence(c.id(),result.id(),"obs-1",0,3500).tool());
        verify(as2).self(); verify(partners,never()).certificates(anyString());
        verify(model,never()).completeForHost(anyString(),anyString(),anyString(),anyInt(),anyInt());
    }
    PartnerEntity partner(String code,String as2Id) {
        return PartnerEntity.builder().partnerCode(code).partnerName(code.toLowerCase()).status(EdiEnum.PartnerStatus.ENABLED)
                .as2Id(as2Id).as2Url("https://"+code.toLowerCase()+".example/as2").signAlgorithm("SHA-256")
                .encryptAlgorithm("AES256_CBC").mdnMode(EdiEnum.MdnMode.SYNC).build();
    }
    @Test void explicitPartnerMentionOverridesSelectedConversationPartner() throws Exception {
        when(partners.list()).thenReturn(List.of(partner("UI_TEST","UI_AS2"),partner("ACME","ACME_AS2")));
        when(partners.get("ACME")).thenReturn(partner("ACME","ACME_AS2"));
        when(partners.certificates("ACME")).thenReturn(List.of());
        var c=agent.create("UI_TEST");
        var result=await(c.id(),agent.send(c.id(),"ACME 的接收URL是什么").id());
        assertEquals("COMPLETED",result.status(),result.text());
        assertEquals("PARTNER_CONFIG",result.intent().goals().get(0).type().name());
        assertTrue(result.text().contains("ACME_AS2"),result.text());
        assertFalse(result.text().contains("UI_AS2"));
        verify(partners,never()).certificates("UI_TEST"); verify(as2,never()).self();
        verify(model,never()).completeForHost(anyString(),anyString(),anyString(),anyInt(),anyInt());
    }
    @Test void ownAndPartnerQuestionAnswersBothWithoutModel() throws Exception {
        when(as2.self()).thenReturn(new As2Runtime.SelfView(true,true,"OUR_AS2","https://edi.example","https://edi.example/as2/receive","SELF_SHA256","2027-10-14"));
        when(partners.get("UI_TEST")).thenReturn(partner("UI_TEST","UI_AS2"));
        when(partners.certificates("UI_TEST")).thenReturn(List.of());
        var c=agent.create("UI_TEST");
        var result=await(c.id(),agent.send(c.id(),"我方和对方的AS2 ID分别是什么").id());
        assertEquals("COMPLETED",result.status(),result.text());
        assertEquals(2,result.execution().toolCalls());
        assertTrue(result.text().contains("OUR_AS2") && result.text().contains("UI_AS2"),result.text());
        verify(model,never()).completeForHost(anyString(),anyString(),anyString(),anyInt(),anyInt());
    }
    @Test void otherModuleConfigurationIsNotMistakenForOwnAs2Identity() throws Exception {
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn(hypothesis("UNKNOWN"),"{\"action\":\"final\",\"text\":\"工作流配置请在工作流页面查看\"}");
        var c=agent.create("UI_TEST");
        var result=await(c.id(),agent.send(c.id(),"查看我的工作流配置").id());
        assertEquals("COMPLETED",result.status(),result.text());
        assertEquals("OPEN_CONVERSATION",result.intent().reasonCode());
        verify(as2,never()).self();
    }
    @Test void selectedPartnerConfigurationShowsDetailsInsteadOfPartnerList() throws Exception {
        when(partners.get("UI_TEST")).thenReturn(PartnerEntity.builder().partnerCode("UI_TEST")
                .partnerName("yt").status(EdiEnum.PartnerStatus.ENABLED).as2Id("PARTNER_AS2")
                .as2Url("https://partner.example/as2").signAlgorithm("SHA-256")
                .encryptAlgorithm("AES256_CBC").mdnMode(EdiEnum.MdnMode.SYNC).build());
        when(partners.certificates("UI_TEST")).thenReturn(List.of());
        var c=agent.create("UI_TEST");
        var result=await(c.id(),agent.send(c.id(),"可以查到我的交易伙伴配置吗").id());
        assertEquals("COMPLETED",result.status(),result.text());
        assertEquals("PARTNER_CONFIG",result.intent().goals().get(0).type().name());
        assertEquals(0,result.intent().modelCalls());
        assertEquals(1,result.execution().toolCalls());
        assertTrue(result.text().contains("PARTNER_AS2"));
        assertTrue(result.text().contains("https://partner.example/as2"));
        assertEquals("get_partner_config",agent.evidence(c.id(),result.id(),"obs-1",0,3500).tool());
        verify(as2,never()).self();
        verify(model,never()).completeForHost(anyString(),anyString(),anyString(),anyInt(),anyInt());
    }
    @Test void capabilityAfterHistoryDoesNotCallModelOrReadPartnerList() throws Exception {
        var c=agent.create("");
        store.put("MESSAGE","old-user",c.id(),new EdiAgentService.Message("old-user",c.id(),"user","列出伙伴","COMPLETED","",List.of(),"2026-01-01T00:00:00Z"));
        var result=await(c.id(),agent.send(c.id(),"你能做什么？").id());
        assertEquals("COMPLETED",result.status()); assertEquals("RULE",result.intent().source());
        assertEquals(0,result.execution().toolCalls()); verifyNoInteractions(model);
    }
    @Test void writeRequestFinishesWithRestrictionWithoutReAct() throws Exception {
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn(hypothesis("BUSINESS_WRITE_REQUEST"));
        var c=agent.create(""); var result=await(c.id(),agent.send(c.id(),"重推PO-1").id());
        assertEquals("COMPLETED",result.status()); assertEquals("UNSUPPORTED_CAPABILITY",result.execution().stopReason());
        assertEquals(0,result.execution().toolCalls()); assertTrue(result.text().contains("没有"));
        verify(model,times(1)).completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt());
    }
    @Test void unparseableIntentFallsBackToOpenConversation() throws Exception {
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn("invalid","invalid","{\"action\":\"final\",\"text\":\"请提供订单号\"}");
        var c=agent.create(""); var result=await(c.id(),agent.send(c.id(),"查订单").id());
        assertEquals("COMPLETED",result.status(),result.text()); assertEquals("请提供订单号",result.text());
        assertEquals("INTENT_UNRECOGNIZED",result.intent().reasonCode());
        assertEquals(0,result.execution().toolCalls());
        verify(model,times(3)).completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt());
        verify(model,never()).completeForHost(anyString(),anyString(),anyString());
    }
    @Test void chatWithoutBusinessCueSkipsIntentModel() throws Exception {
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn("{\"action\":\"final\",\"text\":\"当前没有联网搜索工具\"}","{\"action\":\"final\",\"text\":\"你好\"}");
        var c=agent.create(""); var result=await(c.id(),agent.send(c.id(),"给我最新的agent资讯").id());
        assertEquals("COMPLETED",result.status(),result.text()); assertEquals("当前没有联网搜索工具",result.text());
        assertEquals("SOCIAL_CHAT",result.intent().goals().get(0).type().name()); assertEquals(0,result.intent().modelCalls());
        var second=await(c.id(),agent.send(c.id(),"弄一下").id()); assertEquals("COMPLETED",second.status());
        verify(model,times(2)).completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt());
    }
    @Test void generalExplanationUsesNoBusinessTools() throws Exception {
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn(hypothesis("GENERAL_EXPLAIN"),"{\"action\":\"final\",\"text\":\"ERROR表示异常\"}");
        var c=agent.create(""); var result=await(c.id(),agent.send(c.id(),"别查订单，只解释ERROR").id());
        assertEquals("COMPLETED",result.status()); assertEquals(0,result.execution().toolCalls());
        assertEquals(List.of(),result.intent().allowedTools());
    }
    @Test void finalAnswerTextIsPreviewedWhileTheModelIsStillStreaming() throws Exception {
        var live=new com.yt.ai.as2.runtime.AgentLiveText(); runtime.attachLiveText(live); agent.attachLiveText(live);
        var preview=new java.util.concurrent.atomic.AtomicReference<String>();
        String answer="{\"action\":\"final\",\"text\":\"AS2 是**传输协议**\"}";
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn(hypothesis("GENERAL_EXPLAIN")).thenAnswer(invocation->{
            var sink=com.yt.ai.as2.runtime.AgentTrace.contentSink();
            assertNotNull(sink);
            sink.accept(answer.substring(0,29)); sink.accept(answer.substring(29));
            preview.set(live.snapshot(org.slf4j.MDC.get("aiTaskId")).text());
            return answer;
        });
        var c=agent.create(""); var result=await(c.id(),agent.send(c.id(),"解释一下AS2").id());
        assertEquals("COMPLETED",result.status(),result.text());
        assertEquals("AS2 是**传输协议**",preview.get());
        assertNull(live.snapshot(result.id()));
    }
    @Test void lateRecognitionCannotOverwriteCancellation() throws Exception {
        var entered=new CountDownLatch(1); var release=new CountDownLatch(1);
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenAnswer(invocation->{
            entered.countDown();
            try { release.await(2,TimeUnit.SECONDS); } catch(InterruptedException ignored) { }
            return hypothesis("ORDER_QUERY");
        });
        var c=agent.create(""); var pending=agent.send(c.id(),"查订单"); assertTrue(entered.await(2,TimeUnit.SECONDS));
        agent.cancel(c.id(),pending.id()); release.countDown();
        var result=await(c.id(),pending.id()); assertEquals("CANCELLED",result.status()); assertNull(result.intent());
        Thread.sleep(30);
        assertEquals("CANCELLED",await(c.id(),pending.id()).status());
        assertFalse(agent.taskState(c.id()).valid(System.currentTimeMillis()));
        assertNull(store.get("ORDER_QUERY","order-query:"+c.id(),EdiAgentService.OrderQueryWindow.class));
    }
    @Test void enablingWithoutRuntimeCannotBypassContractViaLegacyPlanner() throws Exception {
        agent.attachRuntime(null,null);
        var c=agent.create(""); var result=await(c.id(),agent.send(c.id(),"查订单").id());
        assertEquals("ERROR",result.status()); assertTrue(result.text().contains("不能回退")); verifyNoInteractions(model);
    }
    @Test void oldMessageJsonStillHasNoOptionalIntentField() throws Exception {
        var old=json.readValue("{\"id\":\"old\",\"conversationId\":\"c\",\"role\":\"assistant\",\"text\":\"old\",\"status\":\"COMPLETED\",\"planId\":\"\",\"references\":[],\"timestamp\":\"2026-01-01T00:00:00Z\"}",EdiAgentService.Message.class);
        assertNull(old.intent()); assertFalse(json.writeValueAsString(old).contains("intent"));
    }
}
