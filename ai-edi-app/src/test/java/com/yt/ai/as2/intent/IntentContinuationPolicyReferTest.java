package com.yt.ai.as2.intent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.AgentRuntimeService;
import com.yt.ai.domain.ai.model.ConversationTaskState;
import com.yt.ai.domain.ai.model.IntentDecision;
import com.yt.ai.domain.ai.model.IntentType;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** D15 regression: deterministic anaphora inherits only verified order ids, never guesses. */
class IntentContinuationPolicyReferTest {
    final ObjectMapper json=new ObjectMapper();

    static AgentRuntimeService.Tool tool(String name){
        var schema=json2().createObjectNode().put("type","object");
        schema.set("properties",json2().createObjectNode());
        return new AgentRuntimeService.Tool(name,"测试工具",schema,"EDI");
    }
    static ObjectMapper json2(){ return new ObjectMapper(); }

    ConversationTaskState stateWithOrderId(String orderId) {
        var slots=json.createObjectNode();
        slots.set("partnerScope",json.createObjectNode().put("mode","EXPLICIT").put("partnerCode","A"));
        slots.put("orderId",orderId);
        var goal=new IntentDecision.Goal("g1",IntentType.ORDER_QUERY,List.of(),slots,List.of(),List.of(),List.of(),"READY");
        return new ConversationTaskState("m0",System.currentTimeMillis()+600000,goal,null,"",null);
    }

    @Test void inheritsVerifiedOrderId() {
        var policy=new IntentContinuationPolicy(json,new IntentRouteService(json));
        var tools=List.of(tool("get_order_status"),tool("search_orders"),tool("prepare_partner"));
        var contract=policy.refer("它到哪了",stateWithOrderId("000123"),tools);
        assertNotNull(contract);
        assertEquals(IntentDecision.Route.EXECUTE,contract.decision().route());
        assertEquals("get_order_status",contract.calls().get(0).tool());
        assertEquals("000123",contract.calls().get(0).arguments().path("orderId").asText());
        assertEquals(0,contract.decision().modelCalls());
    }

    @Test void refusesNegationAmbiguityAndLongText() {
        var policy=new IntentContinuationPolicy(json,null);
        var tools=List.of(tool("get_order_status"));
        var state=stateWithOrderId("000123");
        assertNull(policy.refer("不要这个了，帮我取消",state,tools));
        assertNull(policy.refer("取消它",state,tools));
        assertNull(policy.refer("帮我写一段很长的文字来描述昨天开会讨论的关于EDI伙伴接入的整体计划安排如何推进",state,tools));
        assertNull(policy.refer("今天天气怎么样",state,tools));
    }

    @Test void refusesWithoutVerifiedOrderIdOrTool() {
        var policy=new IntentContinuationPolicy(json,null);
        var tools=List.of(tool("search_orders"));
        var slots=json.createObjectNode().set("partnerScope",json.createObjectNode().put("mode","UNSPECIFIED"));
        var goal=new IntentDecision.Goal("g1",IntentType.ORDER_QUERY,List.of(),slots,List.of(),List.of(),List.of(),"READY");
        var state=new ConversationTaskState("m0",System.currentTimeMillis()+600000,goal,null,"",null);
        assertNull(policy.refer("它到哪了",state,tools));
        assertNull(policy.refer("它到哪了",state,List.of(tool("get_order_status"))));
    }
}
