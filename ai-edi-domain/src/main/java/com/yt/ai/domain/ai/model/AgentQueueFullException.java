package com.yt.ai.domain.ai.model;

/** Admission failed before committing any user, task, claim or lease changes. */
public final class AgentQueueFullException extends IllegalStateException {
    public AgentQueueFullException() { super("AGENT_QUEUE_FULL：待执行任务已达上限，请稍后重试"); }
}
