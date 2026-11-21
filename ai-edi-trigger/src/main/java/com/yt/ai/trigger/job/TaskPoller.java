package com.yt.ai.trigger.job;

import com.yt.ai.cases.task.TaskDispatcher;
import com.yt.ai.domain.task.adapter.repository.ITaskRepository;
import com.yt.ai.domain.task.model.entity.TaskEntity;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.exception.AppException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;

@Slf4j
@Component
@ConditionalOnProperty(prefix = "edi.legacy-task-poller", name = "enabled", havingValue = "true")
public class TaskPoller {

    private static final int[] BACKOFF_MINUTES = { 1, 5, 15, 60 };

    private final ITaskRepository taskRepository;

    private final TaskDispatcher dispatcher;

    private final int batchSize;

    private final int leaseMinutes;

    @Autowired
    public TaskPoller(ITaskRepository taskRepository, TaskDispatcher dispatcher, TaskSettings settings) {
        this(taskRepository, dispatcher, settings.getBatchSize(), settings.getLeaseMinutes());
    }

    public TaskPoller(ITaskRepository taskRepository, TaskDispatcher dispatcher, int batchSize, int leaseMinutes) {
        this.taskRepository = taskRepository;
        this.dispatcher = dispatcher;
        this.batchSize = batchSize;
        this.leaseMinutes = leaseMinutes;
    }

    @Scheduled(fixedDelayString = "${edi.task.poll-ms:2000}")
    public void poll() {
        for (int i = 0; i < batchSize; i++) {
            String owner = UUID.randomUUID().toString();
            Optional<TaskEntity> claimed = taskRepository.claimNext(owner, LocalDateTime.now().plusMinutes(leaseMinutes));
            if (claimed.isEmpty()) {
                return;
            }
            run(claimed.get());
        }
    }

    void run(TaskEntity task) {
        String owner = task.getOwner();
        try {
            dispatcher.dispatch(task);
            if (!taskRepository.markSuccess(task.getId(), owner)) {
                log.warn("task completion ignored id={} type={} owner={} reason=ownership_changed", task.getId(), task.getTaskType(), owner);
            }
        } catch (Exception ex) {
            boolean unknown = ex instanceof AppException app && ResponseCode.TASK_ERROR.getCode().equals(app.getCode());
            int nextAttempt = task.getRetryCount() + 1;
            boolean dead = unknown || nextAttempt >= task.getMaxRetry();
            LocalDateTime nextRun = LocalDateTime.now().plusMinutes(backoffMinutes(task.getRetryCount()));
            if (taskRepository.markFailed(task.getId(), owner, trimError(ex), nextRun, dead)) {
                log.warn("task failed id={} type={} owner={} retry={} dead={}", task.getId(), task.getTaskType(), owner, nextAttempt, dead, ex);
            } else {
                log.warn("task failure ignored id={} type={} owner={} reason=ownership_changed", task.getId(), task.getTaskType(), owner, ex);
            }
        }
    }

    static int backoffMinutes(int retryCount) {
        int idx = Math.min(Math.max(retryCount, 0), BACKOFF_MINUTES.length - 1);
        return BACKOFF_MINUTES[idx];
    }

    private static String trimError(Exception ex) {
        String message = ex.getMessage();
        if (ex instanceof AppException app && app.getInfo() != null && !app.getInfo().isBlank()) {
            message = app.getInfo();
        }
        if (message == null || message.isBlank()) {
            message = ex.getClass().getSimpleName();
        }
        return message.length() > 1000 ? message.substring(0, 1000) : message;
    }
}
