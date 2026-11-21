package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.task.adapter.repository.ITaskRepository;
import com.yt.ai.domain.task.model.entity.TaskEntity;
import com.yt.ai.infrastructure.dao.IEdiTaskDao;
import com.yt.ai.infrastructure.dao.po.EdiTaskPO;
import com.yt.ai.types.enums.EdiEnum;
import java.time.LocalDateTime;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Repository
@RequiredArgsConstructor
public class TaskRepository implements ITaskRepository {

    private static final int DEFAULT_MAX_RETRY = 5;

    private final IEdiTaskDao taskDao;

    @Override
    public TaskEntity enqueue(EdiEnum.TaskType taskType, String bizKey, String payload) {
        EdiTaskPO existing = taskDao.selectByTypeAndBizKey(taskType.name(), bizKey);
        if (existing != null) {
            return toEntity(existing);
        }
        EdiTaskPO po = new EdiTaskPO();
        po.setTaskType(taskType.name());
        po.setBizKey(bizKey);
        po.setPayload(payload);
        po.setStatus(EdiEnum.TaskStatus.PENDING.name());
        po.setRetryCount(0);
        po.setMaxRetry(DEFAULT_MAX_RETRY);
        try {
            taskDao.insert(po);
            return toEntity(taskDao.selectById(po.getId()));
        } catch (DuplicateKeyException e) {
            return toEntity(taskDao.selectByTypeAndBizKey(taskType.name(), bizKey));
        }
    }

    @Override
    public Optional<TaskEntity> findById(Long id) {
        return Optional.ofNullable(toEntity(taskDao.selectById(id)));
    }

    @Override
    @Transactional
    public Optional<TaskEntity> claimNext(String owner, LocalDateTime leaseUntil) {
        if (!validOwner(owner)) {
            throw new IllegalArgumentException("任务抢占 owner 必须为1至64个非空白字符");
        }
        for (int i = 0; i < 3; i++) {
            EdiTaskPO candidate = taskDao.selectClaimCandidate();
            if (candidate == null) {
                return Optional.empty();
            }
            int claimed = taskDao.claim(candidate.getId(), owner, leaseUntil);
            if (claimed > 0) {
                return Optional.of(toEntity(taskDao.selectById(candidate.getId())));
            }
        }
        return Optional.empty();
    }

    @Override
    public boolean lockOwnedTask(Long id, String owner) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Task ownership lock requires a transaction");
        }
        return validOwner(owner) && id != null && id.equals(taskDao.lockOwnedTask(id, owner));
    }

    @Override
    public boolean markSuccess(Long id, String owner) {
        return validOwner(owner) && taskDao.markSuccess(id, owner) == 1;
    }

    @Override
    public boolean markFailed(Long id, String owner, String error, LocalDateTime nextRunAt, boolean dead) {
        if (!validOwner(owner)) {
            return false;
        }
        String status = dead ? EdiEnum.TaskStatus.DEAD.name() : EdiEnum.TaskStatus.FAILED.name();
        return taskDao.markFailed(id, owner, status, error, nextRunAt) == 1;
    }

    private static boolean validOwner(String owner) {
        return owner != null && !owner.isBlank() && owner.length() <= 64;
    }

    private TaskEntity toEntity(EdiTaskPO po) {
        if (po == null) {
            return null;
        }
        return TaskEntity.builder()
                .id(po.getId())
                .taskType(enumValue(EdiEnum.TaskType.class, po.getTaskType()))
                .bizKey(po.getBizKey())
                .payload(po.getPayload())
                .status(enumValue(EdiEnum.TaskStatus.class, po.getStatus()))
                .retryCount(po.getRetryCount() == null ? 0 : po.getRetryCount())
                .maxRetry(po.getMaxRetry() == null ? DEFAULT_MAX_RETRY : po.getMaxRetry())
                .nextRunAt(po.getNextRunAt())
                .owner(po.getOwner())
                .leaseUntil(po.getLeaseUntil())
                .lastError(po.getLastError())
                .createTime(po.getCreateTime())
                .updateTime(po.getUpdateTime())
                .build();
    }

    private static <T extends Enum<T>> T enumValue(Class<T> type, String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        return Enum.valueOf(type, name);
    }
}
