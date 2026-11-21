package com.yt.ai.domain.ai.model;

/** Server-created mapping. Models cannot supply arbitrary paths, expressions or tools. */
public record AgentInputBinding(String sourceGoalId,String sourceTool,String sourcePointer,String targetField,String valueType) {}
