package com.yt.ai.domain.ai.model;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/** Immutable snapshots. No authority or tool names are accepted from a model. */
public record IntentDecision(int schemaVersion, String source, DialogueAct dialogueAct,
                             List<Goal> goals, Route route, List<String> allowedTools,
                             String reasonCode, String policyVersion, int modelCalls) {
    public enum Route { DIRECT, EXECUTE, CLARIFY, UNSUPPORTED }
    public record SlotEvidence(String path, String source, String text) {}
    public record Goal(String goalId, IntentType type, List<String> dependsOn,
                       JsonNode slots, List<SlotEvidence> slotEvidence,
                       List<String> missingSlots, List<String> ambiguities, String status) {
        public Goal {
            dependsOn = List.copyOf(dependsOn);
            slots = slots.deepCopy();
            slotEvidence = List.copyOf(slotEvidence);
            missingSlots = List.copyOf(missingSlots);
            ambiguities = List.copyOf(ambiguities);
        }
        @Override public JsonNode slots() { return slots.deepCopy(); }
    }
    public IntentDecision {
        goals = List.copyOf(goals);
        allowedTools = List.copyOf(allowedTools);
    }
}
