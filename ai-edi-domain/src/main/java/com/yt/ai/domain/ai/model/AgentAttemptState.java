package com.yt.ai.domain.ai.model;

/** One tool invocation identified by its task and step sequence; never a replay instruction. */
public record AgentAttemptState(int version,String taskId,String conversationId,int stepSequence,int iteration,
                                String goalId,String tool,int attempt,String status,String outcomeStatus,
                                boolean retryable,String observationId,String startedAt,String updatedAt) {}
