package com.yt.ai.as2.intent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.as2.EdiAgentService;
import com.yt.ai.domain.ai.model.*;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/** Completed MESSAGE CAS is the checkpoint: restart needs no mutable, competing state row. */
public final class ConversationTaskProjector {
    private ConversationTaskProjector() {}
    public static ConversationTaskState project(List<EdiAgentService.Message> messages, String currentTaskId,
                                                EdiAgentService.Plan draft, ObjectMapper json, long now) {
        var last=messages.stream().filter(m->m.role().equals("assistant") && !m.id().equals(currentTaskId))
                .reduce((a,b)->b).orElse(null);
        if(last==null || !last.status().equals("COMPLETED") || last.intent()==null
                || last.intent().goals().isEmpty()) return ConversationTaskState.empty();
        // Multi-intent turns keep their first resumable goal so follow-ups like paging or slot supply survive;
        // single-goal behavior is unchanged.
        var candidates=last.intent().goals().size()==1 ? last.intent().goals()
                : last.intent().goals().stream().filter(g->Set.of(IntentType.ORDER_QUERY,IntentType.ORDER_DIAGNOSE,
                        IntentType.WORKFLOW_DRAFT_CREATE).contains(g.type())).limit(1).toList();
        if(candidates.isEmpty()) return ConversationTaskState.empty();
        var goal=candidates.get(0);
        boolean pending=last.intent().route()==IntentDecision.Route.CLARIFY && goal.status().equals("CLARIFY")
                && goal.ambiguities().isEmpty() && !goal.missingSlots().isEmpty()
                && (goal.type()==IntentType.ORDER_DIAGNOSE || goal.type()==IntentType.WORKFLOW_DRAFT_CREATE);
        var query=last.execution()==null || goal.type()!=IntentType.ORDER_QUERY ? null : last.execution().steps().stream()
                .filter(s->s.tool().equals("search_orders") && s.outcome()!=null && s.outcome().satisfiesGoal())
                .map(s->s.outcome().data()).filter(d->d!=null && d.has("window"))
                .reduce((a,b)->b).orElse(null);
        boolean activeDraft=draft!=null && draft.id().equals(last.planId()) && draft.conversationId().equals(last.conversationId())
                && draft.status().equals("DRAFT") && draft.kind().equals("PARTNER")
                && last.intent().route()==IntentDecision.Route.EXECUTE;
        if(!pending && query==null && !activeDraft) return ConversationTaskState.empty();
        long expires=Instant.parse(last.timestamp()).toEpochMilli()+(query!=null ? 15 : 30)*60000L;
        if(now>=expires) return ConversationTaskState.empty();
        // selfAs2Id is server configuration, never sent back as a user patch.
        ObjectNode fields=activeDraft ? json.createObjectNode() : null;
        if(activeDraft) draft.fields().forEach((key,value)-> { if(IntentSlotNormalizer.PARTNER_FIELDS.contains(key)) fields.set(key,json.valueToTree(value)); });
        return new ConversationTaskState(last.id(),expires,goal,query,activeDraft ? draft.id() : "",fields);
    }
}
