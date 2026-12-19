package com.yt.ai.domain.ops.adapter.repository;

import com.yt.ai.domain.ops.model.OpsModels.ExceptionCase;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionPage;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionQuery;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.ops.model.OpsModels.ReplayAudit;
import com.yt.ai.domain.ops.model.OpsModels.ReplayInsertResult;
import com.yt.ai.domain.ops.model.OpsModels.ReplayStatus;
import com.yt.ai.domain.ops.model.OpsModels.UpsertOutcome;
import java.util.List;
import java.util.Optional;

public interface IExceptionHubRepository {

    UpsertOutcome upsertOpen(ExceptionCase candidate);

    Optional<ExceptionCase> find(String orgId, String id);

    ExceptionPage page(ExceptionQuery query);

    Optional<ExceptionCase> updateCase(
            String orgId, String id, ExceptionStatus status, String assignee, String resolutionNote, long updatedAt);

    ReplayInsertResult tryInsertAcceptedReplay(ReplayAudit audit);

    Optional<ReplayAudit> findReplayByIdempotency(String orgId, String idempotencyKey);

    /** 原子推进 ACCEPTED -> DISPATCHED 并将仍处于 OPEN 的异常单置为 IN_PROGRESS，消除并发回调 TOCTOU 竞态。 */
    boolean markReplayDispatched(
            long replayId,
            String orgId,
            String exceptionId,
            String operatorAccount,
            String resolutionNote,
            String resultDetail,
            long now);

    void completeReplay(long replayId, ReplayStatus status, String resultDetail, long completedAt);

    /**
     * 按 orgId + partnerCode 严格隔离，幂等推进处于 ACCEPTED/DISPATCHED 的关联重放审计至终态（SUCCEEDED/FAILED），
     * 返回受影响的 exceptionId 列表供异常中心同步终态。
     */
    List<String> finalizeDispatchedReplays(
            String orgId,
            String partnerCode,
            List<String> sourceStages,
            String sourceRefId,
            ReplayStatus terminalStatus,
            String resultDetail,
            long completedAt);

    List<ReplayAudit> listReplays(String orgId, String exceptionId);
}
