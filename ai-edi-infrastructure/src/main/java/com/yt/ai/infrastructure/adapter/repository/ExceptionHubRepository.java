package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.ops.adapter.repository.IExceptionHubRepository;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionCase;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionPage;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionQuery;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.ops.model.OpsModels.ReplayAudit;
import com.yt.ai.domain.ops.model.OpsModels.ReplayInsertResult;
import com.yt.ai.domain.ops.model.OpsModels.ReplayStatus;
import com.yt.ai.domain.ops.model.OpsModels.UpsertOutcome;
import com.yt.ai.infrastructure.dao.ExceptionHubMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class ExceptionHubRepository implements IExceptionHubRepository {

    private final ExceptionHubMapper mapper;

    public ExceptionHubRepository(ExceptionHubMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public UpsertOutcome upsertOpen(ExceptionCase candidate) {
        return mapper.upsertOpen(candidate);
    }

    @Override
    public Optional<ExceptionCase> find(String orgId, String id) {
        return mapper.find(orgId, id);
    }

    @Override
    public ExceptionPage page(ExceptionQuery query) {
        return mapper.page(query);
    }

    @Override
    public Optional<ExceptionCase> updateCase(
            String orgId, String id, ExceptionStatus status, String assignee, String resolutionNote, long updatedAt) {
        return mapper.updateCase(orgId, id, status, assignee, resolutionNote, updatedAt);
    }

    @Override
    public ReplayInsertResult tryInsertAcceptedReplay(ReplayAudit audit) {
        return mapper.tryInsertAcceptedReplay(audit);
    }

    @Override
    public Optional<ReplayAudit> findReplayByIdempotency(String orgId, String idempotencyKey) {
        return mapper.findReplayByIdempotency(orgId, idempotencyKey);
    }

    @Override
    public boolean markReplayDispatched(
            long replayId,
            String orgId,
            String exceptionId,
            String operatorAccount,
            String resolutionNote,
            String resultDetail,
            long now) {
        return mapper.markReplayDispatched(
                replayId, orgId, exceptionId, operatorAccount, resolutionNote, resultDetail, now);
    }

    @Override
    public void completeReplay(long replayId, ReplayStatus status, String resultDetail, long completedAt) {
        mapper.completeReplay(replayId, status, resultDetail, completedAt);
    }

    @Override
    public List<String> finalizeDispatchedReplays(
            String orgId,
            String partnerCode,
            List<String> sourceStages,
            String sourceRefId,
            ReplayStatus terminalStatus,
            String resultDetail,
            long completedAt) {
        return mapper.finalizeDispatchedReplays(
                orgId, partnerCode, sourceStages, sourceRefId, terminalStatus, resultDetail, completedAt);
    }

    @Override
    public List<ReplayAudit> listReplays(String orgId, String exceptionId) {
        return mapper.listReplays(orgId, exceptionId);
    }
}
