package com.yt.ai.as2.runtime;

import com.yt.ai.as2.intent.IntentExecutionContract;
import com.yt.ai.domain.ai.model.ToolOutcome;
import java.util.*;

/** Repairs execution order inside the accepted read-only contract, never its authority. */
public final class AgentReplanPolicy {
    public static final int MAX_REPLANS=2;
    public enum Action { RETRY_SAME_CALL, CONTINUE_INDEPENDENT, REQUEST_INPUT, REVIEW_REQUIRED, STOP, LIMIT }
    public record Decision(Action action,List<String> disabledGoals,List<String> eligibleGoals) {
        public Decision { disabledGoals=List.copyOf(disabledGoals);eligibleGoals=List.copyOf(eligibleGoals); }
    }
    private AgentReplanPolicy() {}
    public static Decision decide(IntentExecutionContract contract,String goalId,String tool,ToolOutcome outcome,
                                  Set<String> completed,Set<String> previousFailures,int revisions) {
        var disabled=new LinkedHashSet<>(previousFailures);disabled.add(goalId);
        for(var call:contract.calls()) if(!completed.contains(call.goalId()) && !ToolFailurePolicy.readOnly(call.tool())) disabled.add(call.goalId());
        boolean changed;
        do {
            changed=false;
            for(var goal:contract.decision().goals()) if(!completed.contains(goal.goalId()) && goal.dependsOn().stream().anyMatch(disabled::contains)) changed|=disabled.add(goal.goalId());
        } while(changed);
        var eligible=contract.calls().stream().map(IntentExecutionContract.Call::goalId).filter(id->!completed.contains(id) && !disabled.contains(id)).toList();
        var ordered=contract.calls().stream().map(IntentExecutionContract.Call::goalId).filter(disabled::contains).toList();
        if(outcome.status()==ToolOutcome.Status.UNKNOWN_EFFECT || !ToolFailurePolicy.readOnly(tool) || outcome.errorCode().equals("ACCESS_DENIED"))
            return new Decision(Action.REVIEW_REQUIRED,ordered,List.of());
        if(outcome.retryable()) return new Decision(Action.RETRY_SAME_CALL,List.of(),List.of(goalId));
        if(outcome.errorCode().equals("INVALID_TOOL_ARGUMENTS")) return new Decision(Action.REQUEST_INPUT,ordered,List.of());
        Action action=eligible.isEmpty() ? outcome.status()==ToolOutcome.Status.PARTIAL ? Action.REQUEST_INPUT : Action.STOP
                : revisions>=MAX_REPLANS ? Action.LIMIT : Action.CONTINUE_INDEPENDENT;
        return new Decision(action,ordered,eligible);
    }
}
