package com.yt.ai.domain.task.adapter.repository;

import com.yt.ai.domain.task.model.entity.TaskEntity;
import com.yt.ai.types.enums.EdiEnum;

import java.time.LocalDateTime;
import java.util.Optional;

public interface ITaskRepository {

    /** 按 taskType + bizKey 幂等插入；已存在则返回已有记录。 */
    TaskEntity enqueue(EdiEnum.TaskType taskType, String bizKey, String payload);

    Optional<TaskEntity> findById(Long id);

    /**
     * 抢占一条到期任务：PENDING/FAILED 且 next_run_at &lt;= now，或 RUNNING 但租约已过期。
     * owner 必须是本次抢占独有的标识，不能复用进程标识。
     * @return 抢到的任务；没有则 empty
     */
    Optional<TaskEntity> claimNext(String owner, LocalDateTime leaseUntil);

    /** Lock the current RUNNING, unexpired owner inside a terminal persistence transaction. */
    boolean lockOwnedTask(Long id, String owner);

    /** 仅当前 RUNNING owner 可完成；归属已变更或任务已结束时返回 false。 */
    boolean markSuccess(Long id, String owner);

    /** 仅当前 RUNNING owner 可记录失败；拒绝更新时不增加重试次数。 */
    boolean markFailed(Long id, String owner, String error, LocalDateTime nextRunAt, boolean dead);
}
