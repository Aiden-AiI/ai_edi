package com.yt.ai.domain.ai.model;

/** Durable step metadata; request, arguments, prompt and result bodies are excluded. */
public record AgentStepState(int version,String taskId,String conversationId,int sequence,int iteration,
                             String kind,String goalId,String tool,String status,int attempt,
                             String observationId,String startedAt,String updatedAt) {}
