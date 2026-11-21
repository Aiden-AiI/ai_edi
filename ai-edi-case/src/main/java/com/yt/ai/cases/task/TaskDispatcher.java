package com.yt.ai.cases.task;

import com.yt.ai.domain.task.model.entity.TaskEntity;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.exception.AppException;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class TaskDispatcher {

    private final Map<EdiEnum.TaskType, ITaskHandler> handlers = new EnumMap<>(
            EdiEnum.TaskType.class);

    public TaskDispatcher(List<ITaskHandler> handlerList) {
        for (ITaskHandler handler : handlerList) {
            handlers.put(handler.type(), handler);
        }
    }

    public void dispatch(TaskEntity task) throws Exception {
        ITaskHandler handler = handlers.get(task.getTaskType());
        if (handler == null) {
            throw new AppException(ResponseCode.TASK_ERROR.getCode(),
                    "未注册的任务类型: " + task.getTaskType());
        }
        handler.handle(task);
    }
}
