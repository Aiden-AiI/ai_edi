package com.yt.ai.as2;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.as2.intent.*;
import com.yt.ai.domain.ai.model.*;
import java.util.*;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IntentRecognitionServiceTest {
    final ObjectMapper json = new ObjectMapper();
    AiEvidenceRepository store;
    AiModelService model;
    IntentRecognitionService service;
    List<AgentRuntimeService.Tool> tools;
    @BeforeEach void setup() throws Exception {
        store = mock(AiEvidenceRepository.class); model = mock(AiModelService.class);
        service = new IntentRecognitionService(store, model, json);
        when(model.view()).thenReturn(new AiModelService.View(0,true,"test","https://model.example","","test",32768,2048,0,1,10000,true,"TEST"));
        tools = new ArrayList<>();
        for (String name : List.of("list_partners", "search_orders", "search_order", "prepare_partner", "prepare_workflow"))
            tools.add(new AgentRuntimeService.Tool(name,name,json.readTree("{\"type\":\"object\"}"),"EDI"));
    }
    String hypothesis(String type, String slots, String evidence) {
        return "{\"dialogueAct\":\"NEW_TASK\",\"goals\":[{\"goalId\":\"g1\",\"type\":\""+type+"\",\"dependsOn\":[],\"slots\":"+slots+",\"slotEvidence\":"+evidence+",\"ambiguities\":[]}]}";
    }
    String evidence(String path, String text) throws Exception {
        return json.writeValueAsString(List.of(Map.of("path",path,"source","CURRENT_USER","text",text)));
    }
    IntentExecutionContract parse(String type,String request,String slots,String evidence) throws Exception {
        return service.parse(hypothesis(type,slots,evidence),request,"A",tools,1);
    }
    @Test void defaultsOffAndValidatesSettings() {
        when(store.createIfAbsent(eq("AGENT_INTENT_SETTINGS"),eq("intent"),eq(""),any())).thenReturn(true);
        assertEquals(IntentRecognitionService.Mode.OFF,service.settings().mode());
        assertThrows(IllegalArgumentException.class,()->service.save(new IntentRecognitionService.Settings(0,null,1000)));
        assertThrows(IllegalStateException.class,()->service.save(new IntentRecognitionService.Settings(1,IntentRecognitionService.Mode.ENFORCE,1000)));
        var saved=service.save(new IntentRecognitionService.Settings(0,IntentRecognitionService.Mode.ENFORCE,1000));
        assertEquals(1,saved.revision()); verify(store).createIfAbsent(eq("AGENT_INTENT_SETTINGS"),eq("intent"),eq(""),eq(saved));
    }
    @Test void capabilityAndGreetingHaveNoModelRequests() throws Exception {
        var c=service.recognize("你能做什么？","A",tools,new TaskBudget(10000),()->false);
        assertEquals(IntentDecision.Route.DIRECT,c.decision().route()); assertEquals(0,c.decision().modelCalls());
        assertTrue(c.response().contains("850")); assertTrue(c.calls().isEmpty());
        service.recognize("你好！","A",tools,new TaskBudget(10000),()->false);
        verifyNoInteractions(model);
    }
    @Test void pagingCannotGuessFromMissingState() throws Exception {
        var c=service.recognize("下一页","A",tools,new TaskBudget(10000),()->false);
        assertEquals(IntentDecision.Route.CLARIFY,c.decision().route()); verifyNoInteractions(model);
    }
    @Test void allPartnersOverridesSelectedScopeAndNormalizesToday() throws Exception {
        var ev=json.writeValueAsString(List.of(Map.of("path","partnerScope","source","CURRENT_USER","text","所有伙伴"),Map.of("path","timeWindow","source","CURRENT_USER","text","今天"),Map.of("path","status","source","CURRENT_USER","text","失败")));
        var c=parse("ORDER_QUERY","所有伙伴今天失败订单","{\"partnerScope\":{\"mode\":\"ALL\"},\"timeWindow\":{\"mode\":\"TODAY\"},\"status\":[\"ERROR\"]}",ev);
        assertEquals(IntentDecision.Route.EXECUTE,c.decision().route());
        assertEquals(json.readTree("{\"partner\":\"\",\"period\":\"today\",\"page\":1,\"status\":\"ERROR\"}"),c.calls().get(0).arguments());
    }
    @Test void defaultWindowDoesNotRequireOrderId() throws Exception {
        var c=parse("ORDER_QUERY","查订单","{}","[]");
        assertEquals("search_orders",c.calls().get(0).tool());
        assertEquals(60,c.calls().get(0).arguments().path("lastMinutes").asInt());
        assertEquals("A",c.calls().get(0).arguments().path("partner").asText());
    }
    @ParameterizedTest @ValueSource(strings={"最近一小时","过去半小时","最近30分钟","近两天"})
    void computesRelativeDurationFromUserEvidenceRatherThanModelNumbers(String request) throws Exception {
        var c=parse("ORDER_QUERY",request,"{\"timeWindow\":{\"mode\":\"RELATIVE\",\"lastMinutes\":999}}",evidence("timeWindow",request));
        int expected = request.equals("近两天")?2880:request.equals("最近一小时")?60:30;
        assertEquals(expected,c.calls().get(0).arguments().path("lastMinutes").asInt());
    }
    @Test void retainsOrderIdLeadingZerosAndLocksIt() throws Exception {
        var c=parse("ORDER_QUERY","查PO-00001","{\"orderId\":\"PO-00001\"}",evidence("orderId","PO-00001"));
        assertEquals("PO-00001",c.validate("search_order",json.readTree("{}")).path("orderId").asText());
        assertThrows(IllegalArgumentException.class,()->c.validate("search_order",json.readTree("{\"orderId\":\"PO-1\"}")));
        assertThrows(IllegalArgumentException.class,()->c.validate("search_orders",json.readTree("{}")));
    }
    @Test void fabricatedSlotCannotBecomeExecutable() throws Exception {
        assertThrows(IllegalArgumentException.class,()->parse("ORDER_QUERY","查订单","{\"orderId\":\"PO-123\"}",evidence("orderId","PO-123")));
        assertThrows(IllegalArgumentException.class,()->parse("ORDER_QUERY","查B伙伴","{\"partnerScope\":{\"mode\":\"ALL\"}}",evidence("partnerScope","B伙伴")));
    }
    @Test void multiStatusAndHistoricalIntervalAreNotSilentlyDropped() throws Exception {
        var c=parse("ORDER_QUERY","失败和未确认","{\"status\":[\"ERROR\",\"UNCONFIRMED\"]}",evidence("status","失败和未确认"));
        assertEquals(IntentDecision.Route.UNSUPPORTED,c.decision().route()); assertTrue(c.calls().isEmpty());
        c=parse("ORDER_QUERY","昨天10点到11点","{\"timeWindow\":{\"mode\":\"ABSOLUTE\"}}",evidence("timeWindow","昨天10点到11点"));
        assertEquals(IntentDecision.Route.UNSUPPORTED,c.decision().route());
    }
    @Test void singleOrderDoesNotDropExplicitWindowOrStatus() throws Exception {
        var ev=json.writeValueAsString(List.of(Map.of("path","orderId","source","CURRENT_USER","text","PO-1"),Map.of("path","timeWindow","source","CURRENT_USER","text","今天")));
        var c=parse("ORDER_QUERY","PO-1今天","{\"orderId\":\"PO-1\",\"timeWindow\":{\"mode\":\"TODAY\"}}",ev);
        assertEquals(IntentDecision.Route.CLARIFY,c.decision().route()); assertTrue(c.calls().isEmpty());
    }
    @Test void unsupported846WorkflowDoesNotUse850Tool() throws Exception {
        var c=parse("WORKFLOW_DRAFT_CREATE","创建846工作流","{\"docType\":\"846\"}",evidence("docType","846"));
        assertEquals(IntentDecision.Route.UNSUPPORTED,c.decision().route()); assertTrue(c.calls().isEmpty());
        assertTrue(c.response().contains("850"));
    }
    @Test void partialPartnerConfigurationCanStillCreateDraft() throws Exception {
        var c=parse("PARTNER_DRAFT_CREATE","新建伙伴B","{\"fields\":{\"partnerCode\":\"B\"}}",evidence("fields.partnerCode","B"));
        assertEquals(IntentDecision.Route.EXECUTE,c.decision().route());
        assertEquals("prepare_partner",c.calls().get(0).tool());
        assertEquals(1,c.calls().get(0).arguments().path("fields").size());
        assertEquals("B",c.validate("prepare_partner",json.readTree("{\"fields\":{}}")).path("fields").path("partnerCode").asText());
        assertThrows(IllegalArgumentException.class,()->c.validate("prepare_partner",json.readTree("{\"fields\":{\"as2Url\":\"https://invented.example\"}}")));
    }
    @Test void explanationAndWriteAreDifferentRoutes() throws Exception {
        var explanation=parse("GENERAL_EXPLAIN","如何重推订单","{}","[]");
        assertEquals(IntentDecision.Route.DIRECT,explanation.decision().route()); assertTrue(explanation.calls().isEmpty());
        var write=parse("BUSINESS_WRITE_REQUEST","帮我重推订单","{}","[]");
        assertEquals(IntentDecision.Route.UNSUPPORTED,write.decision().route()); assertTrue(write.calls().isEmpty());
    }
    @Test void unknownIsConversationAndMissingWorkflowPartnerClarifies() throws Exception {
        var unknown=parse("UNKNOWN","弄一下","{}","[]");
        assertEquals(IntentDecision.Route.DIRECT,unknown.decision().route()); assertTrue(unknown.conversational());
        var c=service.parse(hypothesis("WORKFLOW_DRAFT_CREATE","{}","[]"),"建850工作流","",tools,1);
        assertEquals(IntentDecision.Route.CLARIFY,c.decision().route()); assertTrue(c.response().contains("伙伴编码"));
    }
    @Test void capabilityAndPartnerListCompoundKeepsBothGoals() throws Exception {
        var root=json.readTree(hypothesis("CAPABILITY_EXPLAIN","{}","[]"));
        var second=root.path("goals").get(0).deepCopy(); ((ObjectNode)second).put("goalId","g2").put("type","PARTNER_LIST");
        ((ArrayNode)root.path("goals")).add(second);
        var c=service.parse(root.toString(),"你能做什么，并列出伙伴","A",tools,1);
        assertEquals(2,c.decision().goals().size()); assertEquals("list_partners",c.calls().get(0).tool());
        assertFalse(c.response().isBlank());
    }
    @Test void invalidOutputGetsOnlyOneRepairThenBecomesConversationWithoutTools() throws Exception {
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn("not-json");
        var c=service.recognize("查订单","A",tools,new TaskBudget(10000),()->false);
        assertTrue(c.conversational()); assertTrue(c.calls().isEmpty());
        assertEquals("INTENT_UNRECOGNIZED",c.decision().reasonCode());
        verify(model,times(2)).completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt());
    }
    @Test void orderFollowUpsRouteToLifecycleAndConnectivityNeedsPartner() throws Exception {
        for (String name : List.of("get_order_status", "prepare_connectivity_test"))
            tools.add(new AgentRuntimeService.Tool(name,name,json.readTree("{\"type\":\"object\"}"),"EDI"));
        var ev=json.readTree(evidence("orderId","PO-1001")); ((ArrayNode)ev).add(json.readTree(evidence("docType","856")).get(0));
        var order=parse("ORDER_QUERY","PO-1001的856发货了没","{\"orderId\":\"PO-1001\",\"docType\":\"856\"}",ev.toString());
        assertEquals(IntentDecision.Route.EXECUTE,order.decision().route());
        assertEquals("get_order_status",order.calls().get(0).tool()); assertEquals("PO-1001",order.calls().get(0).arguments().path("orderId").asText());
        var test=parse("PARTNER_CONNECTIVITY","测试ACME连通性","{\"partnerScope\":{\"mode\":\"EXPLICIT\",\"partnerCode\":\"ACME\"}}",evidence("partnerScope","ACME"));
        assertEquals("prepare_connectivity_test",test.calls().get(0).tool()); assertEquals("ACME",test.calls().get(0).arguments().path("partner").asText());
        var missing=service.parse(hypothesis("PARTNER_CONNECTIVITY","{}","[]"),"测试一下连通性","",tools,1);
        assertEquals(IntentDecision.Route.CLARIFY,missing.decision().route()); assertTrue(missing.response().contains("连通性"));
    }
    @Test void disabledPartnerReferenceUsesVerifiedStatusInsteadOfSelectedPartner() throws Exception {
        tools.add(new AgentRuntimeService.Tool("prepare_connectivity_test","test",json.readTree("{\"type\":\"object\"}"),"EDI"));
        var inventory=new IntentRecognitionService.PartnerInventory(Map.of("UI_TEST","yt","STOPPED","已停用伙伴"),
                Map.of("STOPPED","已停用伙伴"),true);
        var contract=service.recognize("我想测试未启用的那个","UI_TEST",tools,new TaskBudget(10000),()->false,
                ConversationTaskState.empty(),inventory,"能帮我测试新加的交易伙伴是否可以连通吗");
        assertEquals(IntentDecision.Route.EXECUTE,contract.decision().route());
        assertEquals("STOPPED",contract.calls().get(0).arguments().path("partner").asText());
        assertEquals("SERVER_FILTER",contract.decision().goals().get(0).slotEvidence().get(0).source());
        assertThrows(IllegalArgumentException.class,()->contract.validate("prepare_connectivity_test",json.readTree("{\"partner\":\"UI_TEST\"}")));
        verifyNoInteractions(model);
    }
    @Test void ambiguousOrUnavailableDisabledPartnerNeverFallsBackToSelectedPartner() throws Exception {
        String request="我想测试未启用的那个";
        for(var inventory:List.of(
                new IntentRecognitionService.PartnerInventory(Map.of("UI_TEST","yt","A","A","B","B"),Map.of("A","A","B","B"),true),
                new IntentRecognitionService.PartnerInventory(Map.of("UI_TEST","yt"),Map.of(),true),
                IntentRecognitionService.PartnerInventory.unavailable())) {
            var result=service.recognize(request,"UI_TEST",tools,new TaskBudget(10000),()->false,
                    ConversationTaskState.empty(),inventory,"能帮我测试新加的交易伙伴是否可以连通吗");
            assertEquals(IntentDecision.Route.CLARIFY,result.decision().route());
            assertTrue(result.calls().isEmpty());
            assertTrue(result.response().contains("伙伴"));
        }
        verifyNoInteractions(model);
    }
    @Test void otherDocumentWorkflowGetsGuidedSteps() throws Exception {
        var ev=json.readTree(evidence("docType","856")); ((ArrayNode)ev).add(json.readTree(evidence("partnerScope","ACME")).get(0));
        var c=parse("WORKFLOW_DRAFT_CREATE","为ACME接入856","{\"partnerScope\":{\"mode\":\"EXPLICIT\",\"partnerCode\":\"ACME\"},\"docType\":\"856\"}",ev.toString());
        assertEquals(IntentDecision.Route.UNSUPPORTED,c.decision().route());
        assertTrue(c.response().contains("#/flows?partner=ACME&workflow=856")); assertTrue(c.response().contains("MAP节点"));
    }
    @Test void fencedJsonIsAccepted() throws Exception {
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn("```json\n"+hypothesis("PARTNER_LIST","{}","[]")+"\n```");
        var c=service.recognize("列出伙伴","A",tools,new TaskBudget(10000),()->false);
        assertEquals(1,c.decision().modelCalls()); assertEquals(List.of("list_partners"),c.decision().allowedTools());
    }
    @Test void businessCueSeparatesChatFromEdiRequests() {
        var partners=Map.of("ACME","Acme Foods");
        assertFalse(BusinessCue.present("给我最新的agent资讯",partners));
        assertFalse(BusinessCue.present("今天天气怎么样",partners));
        assertTrue(BusinessCue.present("PO-1001发货了没",partners));
        assertTrue(BusinessCue.present("ACME能连通吗",partners));
        assertTrue(BusinessCue.present("Acme Foods 的997收到没",partners));
    }
    @Test void repairedOutputIsAcceptedWithinSameDeadline() throws Exception {
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenReturn("bad",hypothesis("PARTNER_LIST","{}","[]"));
        var c=service.recognize("列出伙伴","A",tools,new TaskBudget(10000),()->false);
        assertEquals(2,c.decision().modelCalls()); assertEquals(List.of("list_partners"),c.decision().allowedTools());
    }
    @Test void recognitionUsesConfiguredRoleOutputLimit() throws Exception {
        when(model.view()).thenReturn(new AiModelService.View(0,true,"test","https://model.example","","test",32768,8192,0,1,10000,true,"TEST"));
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(8192),anyInt()))
                .thenReturn(hypothesis("PARTNER_LIST","{}","[]"));
        var result=service.recognize("列出伙伴","A",tools,new TaskBudget(10000),()->false);
        assertEquals(IntentDecision.Route.EXECUTE,result.decision().route());
        verify(model,times(1)).completeForHost(anyString(),anyString(),anyString(),eq(8192),anyInt());
        verify(model,never()).completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt());
    }
    @Test void cancellationPreventsModelWork() {
        assertThrows(InterruptedException.class,()->service.recognize("查询订单","A",tools,new TaskBudget(10000),()->true));
        verifyNoInteractions(model);
    }
    @ParameterizedTest @ValueSource(strings={"{\"dialogueAct\":\"NEW_TASK\",\"goals\":[]}","{\"dialogueAct\":\"NEW_TASK\",\"goals\":[],\"allowedTools\":[\"send\"]}","{\"dialogueAct\":\"NEW_TASK\",\"dialogueAct\":\"NEW_TASK\",\"goals\":[]}"})
    void rejectsEmptyGoalsUnknownAuthorityAndDuplicateKeys(String reply) {
        assertThrows(Exception.class,()->service.parse(reply,"查订单","A",tools,1));
    }
    @Test void rejectsTrailingJsonAndCyclicDependencies() throws Exception {
        var good=hypothesis("PARTNER_LIST","{}","[]");
        assertThrows(IllegalArgumentException.class,()->service.parse(good+" {}","列出伙伴","A",tools,1));
        var root=json.readTree(good);
        ((ObjectNode)root.path("goals").get(0)).putArray("dependsOn").add("g1");
        assertThrows(IllegalArgumentException.class,()->service.parse(root.toString(),"列出伙伴","A",tools,1));
    }
    @Test void todaySpecificHoursAndCompoundDurationDoNotBecomeSimplerWindows() throws Exception {
        for (String request : List.of("今天10点到11点", "最近1小时30分钟")) {
            var c=parse("ORDER_QUERY",request,"{\"timeWindow\":{\"mode\":\"RELATIVE\"}}",evidence("timeWindow",request));
            assertEquals(IntentDecision.Route.UNSUPPORTED,c.decision().route()); assertTrue(c.calls().isEmpty());
        }
    }
    @Test void falseBooleanAndCredentialEvidenceCannotBecomeDraftArguments() throws Exception {
        assertThrows(IllegalArgumentException.class,()->parse("PARTNER_DRAFT_CREATE","不需要签名",
                "{\"fields\":{\"mdnSigned\":true}}",evidence("fields.mdnSigned","不需要签名")));
        String url="https://partner.example/as2?token=secret-value";
        assertThrows(IllegalArgumentException.class,()->parse("PARTNER_DRAFT_CREATE",url,
                json.writeValueAsString(Map.of("fields",Map.of("as2Url",url))),evidence("fields.as2Url",url)));
    }
    @Test void provenanceSummaryIsSanitizedWithoutPersistingUnrelatedSecrets() throws Exception {
        String request="查PO-1，password=secret-value";
        var c=parse("ORDER_QUERY",request,"{\"orderId\":\"PO-1\"}",evidence("orderId",request));
        assertFalse(json.writeValueAsString(c.decision()).contains("secret-value"));
        assertEquals("PO-1",c.calls().get(0).arguments().path("orderId").asText());
    }
    @Test void modelTimeoutDoesNotRepairOrInvokeTools() throws Exception {
        when(model.completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt())).thenThrow(new TimeoutException("model timeout"));
        assertThrows(TimeoutException.class,()->service.recognize("查订单","",tools,new TaskBudget(10000),()->false));
        verify(model,times(1)).completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt());
    }
    @Test void undersizedModelContextDoesNotStartRequest() throws Exception {
        when(model.view()).thenReturn(new AiModelService.View(0,true,"test","https://model.example","","test",2048,128,0,1,10000,true,"TEST"));
        assertThrows(IllegalArgumentException.class,()->service.recognize("查订单","",tools,new TaskBudget(10000),()->false));
        verify(model,never()).completeForHost(anyString(),anyString(),anyString(),eq(2048),anyInt());
    }
    @Test void newDistributorWithAs2UrlAndCertificateIsPartnerDraftWithoutModel() throws Exception {
        String certificate = "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----";
        String request = "我要对接一家新分销商，这是对方的as2 id：ai_edi_test；接收url是：http://test-us-edi.cht-group.net/pub/Receive.rsb；公钥证书是：" + certificate;
        var contract = service.recognize(request, "", tools, new TaskBudget(10000), () -> false);
        assertEquals(IntentType.PARTNER_DRAFT_CREATE, contract.decision().goals().get(0).type());
        assertEquals(0, contract.decision().modelCalls());
        assertEquals("prepare_partner", contract.calls().get(0).tool());
        var fields = contract.calls().get(0).arguments().path("fields");
        assertEquals("ai_edi_test", fields.path("as2Id").asText());
        assertEquals("http://test-us-edi.cht-group.net/pub/Receive.rsb", fields.path("as2Url").asText());
        assertEquals(certificate, fields.path("certificate").asText());
        verifyNoInteractions(model);
    }
    @Test void onboardingQuestionWithoutFactsStillUsesModel() throws Exception {
        when(model.completeForHost(anyString(), anyString(), anyString(), anyInt(), anyInt()))
                .thenReturn(hypothesis("GENERAL_EXPLAIN", "{}", "[]"));
        var contract = service.recognize("如何对接一家新分销商", "", tools, new TaskBudget(10000), () -> false);
        assertEquals(IntentType.GENERAL_EXPLAIN, contract.decision().goals().get(0).type());
        verify(model).completeForHost(anyString(), anyString(), anyString(), anyInt(), anyInt());
    }
    @Test void supplementingAnOpenPartnerDraftMergesFieldsWithoutReadingCurrentPartner() throws Exception {
        String request = """
                伙伴编码： YT_TEST_2
                伙伴名称：知行之桥测试环境
                签名算法：SHA-256
                加密算法：AES256_CBC
                是否压缩：压缩
                MDN 回执模式：SYNC 同步
                MDN 是否签名：“签名”
                """;
        var fields = json.createObjectNode().put("as2Id", "ai_edi_test").put("as2Url", "http://test-us-edi.cht-group.net/pub/Receive.rsb");
        var slots = json.createObjectNode();
        slots.set("fields", fields);
        var goal = new IntentDecision.Goal("g1", IntentType.PARTNER_DRAFT_CREATE, java.util.List.of(), slots, java.util.List.of(), java.util.List.of(), java.util.List.of(), "READY");
        var state = new ConversationTaskState("prev", System.currentTimeMillis() + 60_000, goal, null, "plan-1", fields);
        var contract = service.recognize(request, "UI_TEST", tools, new TaskBudget(10000), () -> false, state, java.util.Map.of("UI_TEST", "yt"));
        assertEquals(0, contract.decision().modelCalls());
        assertEquals("prepare_partner", contract.calls().get(0).tool());
        var merged = contract.calls().get(0).arguments().path("fields");
        assertEquals("YT_TEST_2", merged.path("partnerCode").asText());
        assertEquals("知行之桥测试环境", merged.path("partnerName").asText());
        assertEquals("SHA-256", merged.path("signAlgorithm").asText());
        assertEquals("AES256_CBC", merged.path("encryptAlgorithm").asText());
        assertTrue(merged.path("compress").asBoolean());
        assertEquals("SYNC", merged.path("mdnMode").asText());
        assertTrue(merged.path("mdnSigned").asBoolean());
        assertEquals("ai_edi_test", merged.path("as2Id").asText());
        assertEquals("plan-1", contract.calls().get(0).arguments().path("parentDraftId").asText());
        verifyNoInteractions(model);
    }

}
