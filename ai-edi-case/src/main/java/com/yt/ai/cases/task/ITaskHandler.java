package com.yt.ai.cases.task;

import com.yt.ai.domain.task.model.entity.TaskEntity;
import com.yt.ai.types.enums.EdiEnum;

public interface ITaskHandler {

    EdiEnum.TaskType type();

    void handle(TaskEntity task) throws Exception;
}
