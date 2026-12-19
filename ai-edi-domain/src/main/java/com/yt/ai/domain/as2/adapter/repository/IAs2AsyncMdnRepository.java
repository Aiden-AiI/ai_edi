package com.yt.ai.domain.as2.adapter.repository;

import com.yt.ai.domain.as2.model.As2AsyncMdnModels.AsyncMdnStatus;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.MdnOutboxLease;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.MdnOutboxTask;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.PendingAsyncMdn;
import java.util.List;
import java.util.Optional;

/** 异步 MDN 状态持久化与入站异步 MDN 回推队列仓储端口。 */
public interface IAs2AsyncMdnRepository {

    PendingAsyncMdn upsertWaiting(PendingAsyncMdn item);

    Optional<PendingAsyncMdn> findByPartnerAndMessageId(String partnerCode, String messageId);

    Optional<PendingAsyncMdn> findByEventId(String eventId);

    boolean transitionStatus(
            String id,
            AsyncMdnStatus expected,
            AsyncMdnStatus next,
            String receiptEventId,
            String disposition,
            String detail,
            long updatedAt);

    List<PendingAsyncMdn> findExpiredWaiting(long now, int limit);

    MdnOutboxTask enqueueOutbox(MdnOutboxTask task);

    Optional<MdnOutboxTask> findOutboxByEventId(String eventId);

    List<MdnOutboxTask> findDueOutbox(long now, int limit);

    boolean claimOutbox(String id, long now, long leaseUntil);

    default Optional<MdnOutboxLease> claimOutboxWithLease(String id, String owner, long now, long leaseUntil) {
        return claimOutbox(id, now, leaseUntil) ? Optional.of(new MdnOutboxLease(id, owner, 0L, leaseUntil)) : Optional.empty();
    }

    default boolean renewOutboxLease(MdnOutboxLease lease, long now, long newLeaseUntil) {
        return false;
    }

    void completeOutboxSent(String id, int httpStatus, long now);

    default boolean completeOutboxSentOwned(MdnOutboxLease lease, int httpStatus, long now) {
        completeOutboxSent(lease.id(), httpStatus, now);
        return true;
    }

    void failOutboxAttempt(
            String id,
            int attempts,
            int maxAttempts,
            Integer httpStatus,
            String lastError,
            long nextAttemptAt,
            long now);

    default boolean failOutboxAttemptOwned(
            MdnOutboxLease lease,
            int attempts,
            int maxAttempts,
            Integer httpStatus,
            String lastError,
            long nextAttemptAt,
            long now) {
        failOutboxAttempt(lease.id(), attempts, maxAttempts, httpStatus, lastError, nextAttemptAt, now);
        return true;
    }
}
