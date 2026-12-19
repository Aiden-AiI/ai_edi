package com.yt.ai.domain.x12.adapter.repository;

import java.util.List;
import java.util.Optional;

/** Durable X12 configuration and ACK lease/correlation persistence port. */
public interface IX12ProtocolRepository {
    record Configuration(boolean autoReply997, boolean require997, int ackTimeoutMinutes) {}
    record Receipt(String id, String sourceId, String status, String detail, long updatedAt) {}
    record Candidate(String id, String partner, String source, boolean autoReply) {}
    /** 997 入站任务租约令牌：每次原子领取递增 generation，防止过期节点迟到覆盖已交接状态。 */
    record AckLease(String id, String owner, long generation, long leaseUntil) {}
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
    default Optional<AckLease> claimWithLease(String id, String owner, long leaseUntil, long now) {
        return claim(id, leaseUntil, now) ? Optional.of(new AckLease(id, owner, 0L, leaseUntil)) : Optional.empty();
    }
    default boolean renewLease(AckLease lease, long newLeaseUntil, long now) {
        return owns(lease.id(), now);
    }
    void finish(String id, String status, String detail, long now);
    default boolean finishOwned(AckLease lease, String status, String detail, long now) {
        finish(lease.id(), status, detail, now);
        return true;
    }
    int acknowledge(String id, String status, String detail, long now);
    boolean owns(String id, long now);
    default boolean ownsLease(AckLease lease, long now) {
        return owns(lease.id(), now);
    }
    void releaseToReady(String id, long now);
    default boolean releaseToReadyOwned(AckLease lease, long now) {
        releaseToReady(lease.id(), now);
        return true;
    }
}
