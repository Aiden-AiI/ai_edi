package com.yt.ai.domain.x12.adapter.repository;

import java.util.List;

/** Durable X12 configuration and ACK lease/correlation persistence port. */
public interface IX12ProtocolRepository {
    record Configuration(boolean autoReply997, boolean require997, int ackTimeoutMinutes) {}
    record Receipt(String id, String sourceId, String status, String detail, long updatedAt) {}
    record Candidate(String id, String partner, String source, boolean autoReply) {}
    record Expected(String id,String partner,String event,String functionalId,String groupControl,String usage,String status,String detail,long dueAt,long updatedAt,String transactionsJson) {}
    List<Expected> expected(String partner,String functionalId,String usage,String groupControl);
    List<Expected> forEvents(List<String> events);
    Configuration configuration(String partner);
    void configure(String partner, Configuration configuration);
    void registerInbound(String id, String partner, boolean autoReply, long now);
    void registerExpected(String id, String partner, String event, String functionalId, String groupControl, String usage, String detail, long dueAt, long now, String transactionsJson, boolean required);
    List<Receipt> records(String partner);
    Receipt inboundReceipt(String partner, String source);
    void expire(long now);
    List<Candidate> candidates(int limit);
    boolean claim(String id, long leaseUntil, long now);
    void finish(String id, String status, String detail, long now);
    int acknowledge(String id, String status, String detail, long now);
    boolean owns(String id, long now);
    void releaseToReady(String id, long now);
}
