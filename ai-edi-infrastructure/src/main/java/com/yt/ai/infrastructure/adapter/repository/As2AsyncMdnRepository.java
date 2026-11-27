package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.as2.adapter.repository.IAs2AsyncMdnRepository;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.AsyncMdnStatus;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.MdnOutboxTask;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.PendingAsyncMdn;
import com.yt.ai.infrastructure.dao.As2AsyncMdnMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class As2AsyncMdnRepository implements IAs2AsyncMdnRepository {

    private final As2AsyncMdnMapper mapper;

    public As2AsyncMdnRepository(As2AsyncMdnMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public PendingAsyncMdn upsertWaiting(PendingAsyncMdn item) {
        return mapper.upsertWaiting(item);
    }

    @Override
    public Optional<PendingAsyncMdn> findByPartnerAndMessageId(String partnerCode, String messageId) {
        return mapper.findByPartnerAndMessageId(partnerCode, messageId);
    }

    @Override
    public Optional<PendingAsyncMdn> findByEventId(String eventId) {
        return mapper.findByEventId(eventId);
    }

    @Override
    public boolean transitionStatus(
            String id,
            AsyncMdnStatus expected,
            AsyncMdnStatus next,
            String receiptEventId,
            String disposition,
            String detail,
            long updatedAt) {
        return mapper.transitionStatus(id, expected, next, receiptEventId, disposition, detail, updatedAt);
    }

    @Override
    public List<PendingAsyncMdn> findExpiredWaiting(long now, int limit) {
        return mapper.findExpiredWaiting(now, limit);
    }

    @Override
    public MdnOutboxTask enqueueOutbox(MdnOutboxTask task) {
        return mapper.enqueueOutbox(task);
    }

    @Override
    public Optional<MdnOutboxTask> findOutboxByEventId(String eventId) {
        return mapper.findOutboxByEventId(eventId);
    }

    @Override
    public List<MdnOutboxTask> findDueOutbox(long now, int limit) {
        return mapper.findDueOutbox(now, limit);
    }

    @Override
    public boolean claimOutbox(String id, long now, long leaseUntil) {
        return mapper.claimOutbox(id, now, leaseUntil);
    }

    @Override
    public void completeOutboxSent(String id, int httpStatus, long now) {
        mapper.completeOutboxSent(id, httpStatus, now);
    }

    @Override
    public void failOutboxAttempt(
            String id,
            int attempts,
            int maxAttempts,
            Integer httpStatus,
            String lastError,
            long nextAttemptAt,
            long now) {
        mapper.failOutboxAttempt(id, attempts, maxAttempts, httpStatus, lastError, nextAttemptAt, now);
    }
}
