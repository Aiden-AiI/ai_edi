package com.yt.ai.domain.evidence.adapter.repository;

/** Integration port for constrained read-only log searches. */
public interface IReadOnlyLogQuery {
    String byOrder(String stream, String field, String order);
    String byTrace(String stream, String field, String trace);
}
