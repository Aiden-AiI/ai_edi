package com.yt.ai.domain.ai.model;

/** Durable state-transition metadata. No request, prompt, tool arguments or result body. */
public record AgentTaskEvent(int version,long sequence,String taskId,String conversationId,String type,
                             String timestamp,int stepSequence,int iteration,String goalId,String tool,
                             int attempt,String previousStatus,String status,String observationId,String sourceTaskId,
                             String outcomeStatus,boolean retryable) {}
