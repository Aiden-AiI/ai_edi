package com.yt.ai.domain.ai.model;

import com.fasterxml.jackson.databind.JsonNode;

/** A bounded projection of the last durably completed turn, never of assistant prose. */
public record ConversationTaskState(String sourceMessageId, long expiresAt, IntentDecision.Goal goal,
                                    JsonNode query, String activeDraftId, JsonNode draftFields) {
    public ConversationTaskState {
        query = query == null ? null : query.deepCopy();
        draftFields = draftFields == null ? null : draftFields.deepCopy();
    }
    @Override public JsonNode query() { return query == null ? null : query.deepCopy(); }
    @Override public JsonNode draftFields() { return draftFields == null ? null : draftFields.deepCopy(); }
    public boolean valid(long now) { return !sourceMessageId.isBlank() && now < expiresAt; }
    public static ConversationTaskState empty() { return new ConversationTaskState("", 0, null, null, "", null); }
}
