package com.yt.ai.domain.task.model.entity;

import com.yt.ai.types.enums.EdiEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaskEntity {

    private Long id;
    private EdiEnum.TaskType taskType;
    private String bizKey;
    private String payload;
    private EdiEnum.TaskStatus status;
    private int retryCount;
    private int maxRetry;
    private LocalDateTime nextRunAt;
    private String owner;
    private LocalDateTime leaseUntil;
    private String lastError;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
