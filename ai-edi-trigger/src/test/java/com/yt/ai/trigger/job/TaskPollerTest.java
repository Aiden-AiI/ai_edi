package com.yt.ai.trigger.job;

import com.yt.ai.cases.task.TaskDispatcher;
import com.yt.ai.domain.task.adapter.repository.ITaskRepository;
import com.yt.ai.domain.task.model.entity.TaskEntity;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.enums.ResponseCode;
import com.yt.ai.types.exception.AppException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TaskPollerTest {

    @Mock
    private ITaskRepository taskRepository;
    @Mock
    private TaskDispatcher dispatcher;

    private TaskPoller poller;

    @BeforeEach
    void setUp() {
        poller = new TaskPoller(taskRepository, dispatcher, 10, 5);
    }

    @Test
    void pollMarksSuccess() throws Exception {
        TaskEntity task = sample(0);
        when(taskRepository.claimNext(any(), any())).thenReturn(Optional.of(task), Optional.empty());
        when(taskRepository.markSuccess(1L, task.getOwner())).thenReturn(true);

        poller.poll();

        verify(dispatcher).dispatch(task);
        verify(taskRepository).markSuccess(1L, task.getOwner());
    }

    @Test
    void pollMarksFailedWithBackoff() throws Exception {
        TaskEntity task = sample(0);
        when(taskRepository.claimNext(any(), any())).thenReturn(Optional.of(task), Optional.empty());
        doThrow(new RuntimeException("platform down")).when(dispatcher).dispatch(task);
        when(taskRepository.markFailed(eq(1L), eq(task.getOwner()), eq("platform down"), any(), eq(false)))
            .thenReturn(true);

        poller.poll();

        ArgumentCaptor<LocalDateTime> next = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(taskRepository).markFailed(eq(1L), eq(task.getOwner()), eq("platform down"), next.capture(), eq(false));
        assertTrue(next.getValue().isAfter(LocalDateTime.now().plusSeconds(30)));
    }

    @Test
    void unknownTypeGoesDead() throws Exception {
        TaskEntity task = sample(0);
        task.setTaskType(EdiEnum.TaskType.SEND_AS2);
        when(taskRepository.claimNext(any(), any())).thenReturn(Optional.of(task), Optional.empty());
        doThrow(new AppException(ResponseCode.TASK_ERROR.getCode(), "未注册的任务类型: SEND_AS2"))
                .when(dispatcher).dispatch(task);
        when(taskRepository.markFailed(eq(1L), eq(task.getOwner()), eq("未注册的任务类型: SEND_AS2"), any(), eq(true)))
            .thenReturn(true);

        poller.poll();

        verify(taskRepository).markFailed(eq(1L), eq(task.getOwner()), eq("未注册的任务类型: SEND_AS2"), any(), eq(true));
    }

    @Test
    void backoffSchedule() {
        assertEquals(1, TaskPoller.backoffMinutes(0));
        assertEquals(5, TaskPoller.backoffMinutes(1));
        assertEquals(15, TaskPoller.backoffMinutes(2));
        assertEquals(60, TaskPoller.backoffMinutes(3));
        assertEquals(60, TaskPoller.backoffMinutes(9));
    }

    @Test
    void eachClaimUsesADistinctOwnerWithinTheSameWorker() {
        TaskEntity first = sample(0);
        TaskEntity second = sample(0);
        second.setId(2L);
        List<TaskEntity> tasks = List.of(first, second);
        var index = new AtomicInteger();
        when(taskRepository.claimNext(any(), any())).thenAnswer(call -> {
            TaskEntity task = tasks.get(index.getAndIncrement());
            task.setOwner(call.getArgument(0));
            return Optional.of(task);
        });
        when(taskRepository.markSuccess(anyLong(), anyString())).thenReturn(true);
        TaskPoller twoTasks = new TaskPoller(taskRepository, dispatcher, 2, 5);

        twoTasks.poll();

        ArgumentCaptor<String> owners = ArgumentCaptor.forClass(String.class);
        verify(taskRepository, times(2)).claimNext(owners.capture(), any());
        assertEquals(2, new HashSet<>(owners.getAllValues()).size());
        for (String owner : owners.getAllValues()) {
            assertEquals(owner, UUID.fromString(owner).toString());
            assertTrue(owner.length() <= 64);
        }
        verify(taskRepository).markSuccess(1L, owners.getAllValues().get(0));
        verify(taskRepository).markSuccess(2L, owners.getAllValues().get(1));
    }

    @Test
    void lostSuccessOwnershipDoesNotTriggerAnotherFailureUpdate() throws Exception {
        TaskEntity task = sample(0);
        when(taskRepository.claimNext(any(), any())).thenReturn(Optional.of(task), Optional.empty());

        poller.poll();

        verify(dispatcher).dispatch(task);
        verify(taskRepository).markSuccess(1L, task.getOwner());
        verify(taskRepository, never()).markFailed(any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void lostFailureOwnershipDoesNotResubmitOrOverwriteAgain() throws Exception {
        TaskEntity task = sample(0);
        when(taskRepository.claimNext(any(), any())).thenReturn(Optional.of(task), Optional.empty());
        doThrow(new RuntimeException("late failure")).when(dispatcher).dispatch(task);

        poller.poll();

        verify(dispatcher).dispatch(task);
        verify(taskRepository).markFailed(eq(1L), eq(task.getOwner()), eq("late failure"), any(), eq(false));
        verify(taskRepository, never()).markSuccess(any(), any());
    }

    @Test
    void retryLimitStillMarksDead() throws Exception {
        TaskEntity task = sample(4);
        when(taskRepository.claimNext(any(), any())).thenReturn(Optional.of(task), Optional.empty());
        doThrow(new RuntimeException("last failure")).when(dispatcher).dispatch(task);
        when(taskRepository.markFailed(eq(1L), eq(task.getOwner()), eq("last failure"), any(), eq(true)))
            .thenReturn(true);

        poller.poll();

        verify(taskRepository).markFailed(eq(1L), eq(task.getOwner()), eq("last failure"), any(), eq(true));
    }

    private static TaskEntity sample(int retry) {
        return TaskEntity.builder()
                .id(1L)
                .taskType(EdiEnum.TaskType.PUSH_ORDER)
                .retryCount(retry)
                .maxRetry(5)
                .owner("claim-owner")
                .build();
    }
}
