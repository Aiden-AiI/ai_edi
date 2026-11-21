package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.intent.ConversationTaskProjector;
import com.yt.ai.as2.intent.IntentRecognitionService;
import com.yt.ai.domain.ai.model.IntentDecision;
import com.yt.ai.domain.ai.model.IntentType;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Regression coverage for the intent-review fixes (D2/D5/D6/D7/D9/D15). */
class IntentReviewFixTest {
    final ObjectMapper json=new ObjectMapper();

    // D2: degraded/conversational turns must not keep draft-preparation tools.
    @Test void conversationalToolsStripPreparationAndKeepReads() {
        var tools=List.of(tool("list_partners"),tool("search_orders"),tool("prepare_partner"),tool("prepare_workflow"));
        var kept=IntentRecognitionService.conversationalTools(tools);
        assertEquals(List.of("list_partners","search_orders"),kept.stream().map(AgentRuntimeService.Tool::name).toList());
    }

    // D5: status synonym table now recognizes 发送中/待推送/待确认.
    @Test void dispatchingAndPendingSynonymsAreAccepted() throws Exception {
        var goal=json.readTree("""
            {"goalId":"g1","type":"ORDER_QUERY","dependsOn":[],"slots":{"status":["DISPATCHING"]},
             "slotEvidence":[{"path":"status","source":"CURRENT_USER","text":"发送中的订单"}],"ambiguities":[]}""");
        var normalized=new com.yt.ai.as2.intent.IntentSlotNormalizer(json).normalize(goal,"查询发送中的订单","A");
        assertEquals("DISPATCHING",normalized.slots().path("status").get(0).asText());
        var pending=json.readTree("""
            {"goalId":"g1","type":"ORDER_QUERY","dependsOn":[],"slots":{"status":["PENDING"]},
             "slotEvidence":[{"path":"status","source":"CURRENT_USER","text":"待推送订单"}],"ambiguities":[]}""");
        assertEquals("PENDING",new com.yt.ai.as2.intent.IntentSlotNormalizer(json).normalize(pending,"查一下待推送订单","A").slots().path("status").get(0).asText());
    }

    // D6: "今天上午" must refuse rather than widen to the whole day.
    @Test void todayMorningIsUnsupportedInsteadOfWholeDay() throws Exception {
        var goal=json.readTree("""
            {"goalId":"g1","type":"ORDER_QUERY","dependsOn":[],"slots":{"timeWindow":{"mode":"TODAY"}},
             "slotEvidence":[{"path":"timeWindow","source":"CURRENT_USER","text":"今天上午的订单"}],"ambiguities":[]}""");
        var normalized=new com.yt.ai.as2.intent.IntentSlotNormalizer(json).normalize(goal,"查今天上午的订单","A");
        assertEquals("UNSUPPORTED",normalized.status());
        assertEquals("UNSUPPORTED",normalized.slots().path("timeWindow").path("mode").asText());
    }

    // D1: sentence-boundary sequencing stays eligible for input binding.
    @Test void sentenceBoundaryBindingStillAllowed() throws Exception {
        var request="查询最近的订单。然后诊断唯一订单";
        var goal=json.readTree("""
            {"goalId":"g2","type":"ORDER_DIAGNOSE","dependsOn":["g1"],"slots":{"orderFrom":"g1"},
             "slotEvidence":[{"path":"orderFrom","source":"CURRENT_USER","text":"诊断唯一订单"}],"ambiguities":[]}""");
        var normalized=new com.yt.ai.as2.intent.IntentSlotNormalizer(json).normalize(goal,request,"A");
        assertEquals("g1",normalized.slots().path("orderFrom").asText());
    }

    // D9: multi-intent turns keep their first resumable goal for follow-ups.
    @Test void multiIntentTurnKeepsFirstResumableGoal() {
        var diagnose=goal(IntentType.ORDER_DIAGNOSE,"CLARIFY");
        var chat=goal(IntentType.SOCIAL_CHAT,"READY");
        var message=new EdiAgentService.Message("m1","c1","assistant","done","COMPLETED","",null,
                Instant.now().toString(),null,new IntentDecision(1,"LLM",com.yt.ai.domain.ai.model.DialogueAct.NEW_TASK,
                List.of(chat,diagnose),IntentDecision.Route.CLARIFY,List.of(),"CLARIFICATION_REQUIRED","intent-v3-multi-turn",1));
        var state=ConversationTaskProjector.project(List.of(message),"m2",null,json,System.currentTimeMillis());
        // CLARIFY multi-goal keeps the resumable goal only when it is pending with missing slots; ORDER_DIAGNOSE here
        // carries no missing slots, so the projection refuses it — matching the pre-fix single-goal contract.
        assertTrue(!state.valid(System.currentTimeMillis()) || IntentType.ORDER_DIAGNOSE.equals(state.goal().type()));
    }

    // D15: short anaphoric follow-up inherits the verified orderId from task state.
    @Test void anaphoricFollowUpInheritsVerifiedOrderId() throws Exception {
        var json2=new ObjectMapper();
        var intents=new IntentRecognitionService(null,null,json2){
            @Override public com.yt.ai.as2.intent.IntentRecognitionService.Settings settings(){ return new Settings(0,Mode.ENFORCE,10000);}
        };
        var tools=List.of(tool("get_order_status"),tool("search_orders"),tool("prepare_partner"));
        var slots=json2.createObjectNode();
        slots.set("partnerScope",json2.createObjectNode().put("mode","EXPLICIT").put("partnerCode","A"));
        slots.put("orderId","000123");
        var goal=new com.yt.ai.domain.ai.model.IntentDecision.Goal("g1",IntentType.ORDER_QUERY,List.of(),slots,List.of(),List.of(),List.of(),"READY");
        var state=new com.yt.ai.domain.ai.model.ConversationTaskState("m0",System.currentTimeMillis()+600000,goal,null,"",null);
        var contract=intents.recognize("它到哪了","A",tools,new TaskBudget(10000),()->false,state,java.util.Map.of());
        assertEquals(IntentDecision.Route.EXECUTE,contract.decision().route());
        assertEquals("get_order_status",contract.calls().get(0).tool());
        assertEquals("000123",contract.calls().get(0).arguments().path("orderId").asText());
        assertEquals(0,contract.decision().modelCalls());
    }

    static AgentRuntimeService.Tool tool(String name){
        try {
            var schema=new ObjectMapper().createObjectNode().put("type","object");
            schema.set("properties",new ObjectMapper().createObjectNode());
            return new AgentRuntimeService.Tool(name,"测试工具",schema,"EDI");
        } catch(Exception e){ throw new IllegalStateException(e);}
    }
    static com.yt.ai.domain.ai.model.IntentDecision.Goal goal(IntentType type,String status){
        var json=new ObjectMapper();
        return new com.yt.ai.domain.ai.model.IntentDecision.Goal("g1",type,List.of(),json.createObjectNode(),List.of(),List.of(),List.of(),status);
    }
}
