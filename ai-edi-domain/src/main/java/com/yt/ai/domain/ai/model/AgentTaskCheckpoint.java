package com.yt.ai.domain.ai.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** Immutable execution authority saved before the first tool; contains no provider credentials. */
public record AgentTaskCheckpoint(int schemaVersion, String taskId, String conversationId,
                                  String rootTaskId, String parentTaskId, String request,
                                  IntentDecision decision, List<Call> calls, String response,
                                  int resumeDepth, long expiresAt, List<CompletedStep> completedSteps) {
    public AgentTaskCheckpoint {
        calls = List.copyOf(calls);
        completedSteps = completedSteps == null ? List.of() : List.copyOf(completedSteps);
    }
    public record CompletedStep(String goalId,String sourceTaskId,String observationId,ToolOutcome outcome) {}
    public record Call(String goalId, String tool, JsonNode arguments,@JsonInclude(JsonInclude.Include.NON_EMPTY) List<AgentInputBinding> bindings) {
        public Call(String goalId,String tool,JsonNode arguments) { this(goalId,tool,arguments,List.of()); }
        public Call { arguments = arguments.deepCopy(); bindings=bindings==null?List.of():List.copyOf(bindings); }
        @Override public JsonNode arguments() { return arguments.deepCopy(); }
    }
}
