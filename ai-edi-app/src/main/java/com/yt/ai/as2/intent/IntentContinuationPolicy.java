package com.yt.ai.as2.intent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.as2.AgentRuntimeService;
import com.yt.ai.domain.ai.model.*;
import java.util.*;
import java.util.Locale;

/** Only explicit dialogue acts can inherit verified slots; current-user evidence always wins. */
final class IntentContinuationPolicy {
    private final ObjectMapper json;
    private final IntentRouteService router;
    IntentContinuationPolicy(ObjectMapper json, IntentRouteService router) { this.json=json; this.router=router; }

    /**
     * Deterministic reference resolution: a short follow-up ("它到哪了"/"它的明细") that inherits an orderId already
     * verified on the previous turn. Only server-verified state is used; the model never guesses the entity.
     */
    IntentExecutionContract refer(String request, ConversationTaskState state, List<AgentRuntimeService.Tool> tools) {
        String plain=request.trim().replaceAll("[\\p{P}\\s]","").toLowerCase(Locale.ROOT);
        if(plain.length()>24 || plain.isBlank()) return null;
        if(!plain.matches("(?s).*(它|他|她|这个|那个|该|此|上面|刚才|之前|它吗|到了吗|发货了吗|怎么样了).*")) return null;
        if(plain.matches("(?s).*(不|别|取消|换成|改成|另一个|其他|别的|工作流|草稿|伙伴|证书).*")) return null;
        var previous=state.goal();
        if(previous==null || !state.valid(System.currentTimeMillis())) return null;
        String orderId=null;
        if(Set.of(IntentType.ORDER_QUERY,IntentType.ORDER_DIAGNOSE).contains(previous.type())) {
            orderId=previous.slots().path("orderId").asText("");
        }
        if(orderId==null || orderId.isBlank()) return null;
        boolean names=new HashSet<>(tools.stream().map(AgentRuntimeService.Tool::name).toList()).contains("get_order_status");
        if(!names) return null;
        var slots=json.createObjectNode();
        slots.set("partnerScope",previous.slots().path("partnerScope").deepCopy());
        slots.put("orderId",orderId);
        var goal=new IntentDecision.Goal("g1",IntentType.ORDER_QUERY,List.of(),slots,
                List.of(new IntentDecision.SlotEvidence("orderId","TASK_STATE",state.sourceMessageId())),List.of(),List.of(),"READY");
        return router.route("RULE",DialogueAct.CONTINUE_QUERY,List.of(goal),tools,0,true);
    }

    IntentExecutionContract nextPage(ConversationTaskState state, List<AgentRuntimeService.Tool> tools) {        if(!state.valid(System.currentTimeMillis()) || state.query()==null || state.goal()==null)
            return missing(DialogueAct.CONTINUE_QUERY,tools,0,"previousQuery");
        var query=state.query();
        if(!query.path("hasMore").asBoolean()) {
            var decision=new IntentDecision(1,"RULE",DialogueAct.CONTINUE_QUERY,List.of(state.goal()),IntentDecision.Route.DIRECT,
                    List.of(),"NO_MORE_PAGES","intent-v3-multi-turn",0);
            return new IntentExecutionContract(decision,List.of(),"当前查询已经是最后一页，请提供新的查询条件。");
        }
        var slots=(ObjectNode)state.goal().slots();
        slots.put("page",query.path("window").path("page").asInt()+1);
        var goal=new IntentDecision.Goal("g1",IntentType.ORDER_QUERY,List.of(),slots,inherited(state),List.of(),List.of(),"READY");
        var routed=router.route("RULE",DialogueAct.CONTINUE_QUERY,List.of(goal),tools,0,true);
        if(routed.calls().size()!=1) return routed;
        var call=routed.calls().get(0);
        var args=(ObjectNode)call.arguments();
        args.put("queryStart",query.path("window").path("start").asLong());
        args.put("queryEnd",query.path("window").path("end").asLong());
        return new IntentExecutionContract(routed.decision(),List.of(new IntentExecutionContract.Call(call.goalId(),call.tool(),args)),routed.response());
    }

    IntentExecutionContract apply(DialogueAct act,List<IntentDecision.Goal> goals,List<AgentRuntimeService.Tool> tools,
                                  int calls,ConversationTaskState state) {
        if(act==DialogueAct.NEW_TASK) return router.route("LLM",act,goals,tools,calls);
        if(!state.valid(System.currentTimeMillis()) || goals.size()!=1 || state.goal()==null
                || !Set.of(DialogueAct.SUPPLY_SLOT,DialogueAct.CORRECT_SLOT,DialogueAct.CHANGE_FILTER).contains(act))
            return missing(act,tools,calls,"previousTask");
        var patch=goals.get(0);
        var previous=state.goal();
        boolean draft=Set.of(IntentType.DRAFT_UPDATE,IntentType.PARTNER_DRAFT_CREATE).contains(patch.type()) && !state.activeDraftId().isBlank();
        if(!draft && patch.type()!=previous.type()) return missing(act,tools,calls,"matchingTask");
        if(!patch.dependsOn().isEmpty()) return missing(act,tools,calls,"singleTask");
        if(act==DialogueAct.CHANGE_FILTER && (state.query()==null || patch.type()!=IntentType.ORDER_QUERY))
            return missing(act,tools,calls,"previousQuery");
        if(!draft && state.query()==null && !previous.status().equals("CLARIFY"))
            return missing(act,tools,calls,"pendingTask");
        var explicit=patch.slotEvidence().stream().filter(e->e.source().equals("CURRENT_USER")).toList();
        if(explicit.isEmpty()) return missing(act,tools,calls,"currentUserSlot");
        if(patch.status().equals("UNSUPPORTED")) return router.route("LLM",act,List.of(patch),tools,calls,true);
        ObjectNode slots=draft ? json.createObjectNode() : (ObjectNode)previous.slots();
        if(draft) slots.set("fields",state.draftFields());
        for(var evidence:explicit) {
            String path=evidence.path();
            if(path.startsWith("fields.")) {
                String key=path.substring(7);
                slots.withObject("fields").set(key,patch.slots().path("fields").get(key));
            } else if(patch.slots().has(path)) slots.set(path,patch.slots().get(path));
        }
        if(draft && state.draftFields().has("partnerCode") && !state.draftFields().path("partnerCode").equals(slots.path("fields").path("partnerCode")))
            return missing(act,tools,calls,"newDraftIdentity");
        if(state.query()!=null) {
            if(slots.has("orderId")) return missing(act,tools,calls,"newOrderQuery");
            slots.put("page",1);
        }
        var missing=new ArrayList<String>();
        if(previous.type()==IntentType.ORDER_DIAGNOSE && !slots.has("orderId")) missing.add("orderId");
        if(previous.type()==IntentType.WORKFLOW_DRAFT_CREATE && slots.path("partnerScope").path("partnerCode").asText().isBlank()) missing.add("partnerCode");
        var ambiguities=patch.ambiguities();
        var evidence=new ArrayList<>(inherited(state)); evidence.addAll(explicit);
        var merged=new IntentDecision.Goal("g1",draft ? IntentType.PARTNER_DRAFT_CREATE : previous.type(),List.of(),slots,evidence,missing,ambiguities,
                missing.isEmpty() && ambiguities.isEmpty() ? "READY" : "CLARIFY");
        var routed=router.route("LLM",act,List.of(merged),tools,calls,true);
        if(!draft || routed.calls().isEmpty()) return routed;
        var call=routed.calls().get(0); var args=(ObjectNode)call.arguments(); args.put("parentDraftId",state.activeDraftId());
        return new IntentExecutionContract(routed.decision(),List.of(new IntentExecutionContract.Call(call.goalId(),call.tool(),args)),routed.response());
    }
    private List<IntentDecision.SlotEvidence> inherited(ConversationTaskState state) {
        return state.goal().slots().properties().stream().map(e->new IntentDecision.SlotEvidence(e.getKey(),"TASK_STATE",state.sourceMessageId())).toList();
    }
    private IntentExecutionContract missing(DialogueAct act,List<AgentRuntimeService.Tool> tools,int calls,String slot) {
        var goal=new IntentDecision.Goal("g1",IntentType.UNKNOWN,List.of(),json.createObjectNode(),List.of(),List.of(slot),List.of(),"CLARIFY");
        return router.route(calls==0 ? "RULE" : "LLM",act,List.of(goal),tools,calls,true);
    }
}
