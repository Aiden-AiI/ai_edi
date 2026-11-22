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

    void completeReplay(long replayId, ReplayStatus status, String resultDetail, long completedAt);

    List<ReplayAudit> listReplays(String orgId, String exceptionId);
}
