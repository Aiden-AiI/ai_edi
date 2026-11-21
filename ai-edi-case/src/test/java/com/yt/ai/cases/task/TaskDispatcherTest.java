package com.yt.ai.cases.task;

import com.yt.ai.domain.task.model.entity.TaskEntity;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.exception.AppException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class TaskDispatcherTest {

    @Test
    void dispatchesToMatchingHandler() throws Exception {
        ITaskHandler handler = mock(ITaskHandler.class);
        Mockito.when(handler.type()).thenReturn(EdiEnum.TaskType.PUSH_ORDER);
        TaskDispatcher dispatcher = new TaskDispatcher(List.of(handler));
        TaskEntity task = TaskEntity.builder().taskType(EdiEnum.TaskType.PUSH_ORDER).build();

        dispatcher.dispatch(task);

        verify(handler).handle(task);
    }

    @Test
    void unknownTypeThrows() {
        TaskDispatcher dispatcher = new TaskDispatcher(List.of());
        TaskEntity task = TaskEntity.builder().taskType(EdiEnum.TaskType.SEND_AS2).build();

        AppException ex = assertThrows(AppException.class, () -> dispatcher.dispatch(task));
        assertEquals(ResponseCode.TASK_ERROR.getCode(), ex.getCode());
    }
}
