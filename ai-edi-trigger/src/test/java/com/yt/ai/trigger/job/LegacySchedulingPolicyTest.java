package com.yt.ai.trigger.job;

import com.yt.ai.cases.inbound.ShadowInboxService;
import com.yt.ai.cases.task.ITaskHandler;
import com.yt.ai.cases.task.TaskDispatcher;
import com.yt.ai.domain.task.adapter.repository.ITaskRepository;
import com.yt.ai.domain.task.model.entity.TaskEntity;
import com.yt.ai.types.enums.EdiEnum;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class LegacySchedulingPolicyTest {
    @Configuration(proxyBeanMethods = false)
    @Import({ShadowInboxJob.class, TaskPoller.class})
    static class Jobs { }

    private ApplicationContextRunner runner(ShadowInboxService shadow, ITaskRepository tasks, TaskDispatcher dispatcher) {
        return new ApplicationContextRunner().withUserConfiguration(Jobs.class)
                .withBean(ShadowInboxService.class, () -> shadow)
                .withBean(ITaskRepository.class, () -> tasks)
                .withBean(TaskDispatcher.class, () -> dispatcher)
                .withBean(TaskSettings.class, TaskSettings::new);
    }

    @Test void defaultsHaveNoLegacyAutomaticSideEffects() {
        var shadow = mock(ShadowInboxService.class);
        var tasks = mock(ITaskRepository.class);
        var dispatcher = mock(TaskDispatcher.class);
        runner(shadow, tasks, dispatcher).run(context -> {
            assertThat(context).doesNotHaveBean(ShadowInboxJob.class).doesNotHaveBean(TaskPoller.class);
        });
        verifyNoInteractions(shadow, tasks, dispatcher);
    }

    @Test void explicitDisableDoesNotTouchPendingTaskOrScanFiles() {
        var shadow = mock(ShadowInboxService.class);
        var tasks = mock(ITaskRepository.class);
        var dispatcher = mock(TaskDispatcher.class);
        runner(shadow, tasks, dispatcher).withPropertyValues("edi.shadow.enabled=false", "edi.legacy-task-poller.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(ShadowInboxJob.class).doesNotHaveBean(TaskPoller.class));
        verifyNoInteractions(shadow, tasks, dispatcher);
    }

    @Test void shadowEnableDoesNotEnableOldConsumer() {
        var shadow = mock(ShadowInboxService.class);
        var tasks = mock(ITaskRepository.class);
        var dispatcher = mock(TaskDispatcher.class);
        runner(shadow, tasks, dispatcher).withPropertyValues("edi.shadow.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(ShadowInboxJob.class).doesNotHaveBean(TaskPoller.class);
            context.getBean(ShadowInboxJob.class).scan();
        });
        verify(shadow, times(1)).scan();
        verifyNoInteractions(tasks, dispatcher);
    }

    @Test void consumerEnableDoesNotEnableShadowAndInvokesHandlerExactlyOnce() throws Exception {
        var shadow = mock(ShadowInboxService.class);
        var tasks = mock(ITaskRepository.class);
        var handler = mock(ITaskHandler.class);
        when(handler.type()).thenReturn(EdiEnum.TaskType.PUSH_ORDER);
        var dispatcher = new TaskDispatcher(List.of(handler));
        var task = TaskEntity.builder().id(7L).taskType(EdiEnum.TaskType.PUSH_ORDER).retryCount(0).maxRetry(5).owner("owner").build();
        when(tasks.claimNext(anyString(), any())).thenReturn(Optional.of(task), Optional.empty());
        when(tasks.markSuccess(anyLong(), anyString())).thenReturn(true);
        runner(shadow, tasks, dispatcher).withPropertyValues("edi.legacy-task-poller.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(TaskPoller.class).doesNotHaveBean(ShadowInboxJob.class);
            context.getBean(TaskPoller.class).poll();
        });
        verify(handler, times(1)).handle(task);
        verify(tasks, times(1)).markSuccess(7L, "owner");
        verifyNoInteractions(shadow);
    }

    @Test void disableRestartEnablePreservesPendingTaskUntilAuthorizedConsumerRuns() {
        var shadow = mock(ShadowInboxService.class);
        var tasks = mock(ITaskRepository.class);
        var pending = TaskEntity.builder().id(9L).taskType(EdiEnum.TaskType.PUSH_ORDER).retryCount(0).maxRetry(5).owner("owner").build();
        var pendingCount = new AtomicInteger(1);
        var calls = new AtomicInteger();
        ITaskHandler handler = new ITaskHandler() {
            public EdiEnum.TaskType type() { return EdiEnum.TaskType.PUSH_ORDER; }
            public void handle(TaskEntity task) { calls.incrementAndGet(); }
        };
        var dispatcher = new TaskDispatcher(List.of(handler));
        when(tasks.claimNext(anyString(), any())).thenAnswer(call -> pendingCount.get() == 1 ? Optional.of(pending) : Optional.empty());
        when(tasks.markSuccess(9L, "owner")).thenAnswer(call -> { pendingCount.set(0); return true; });
        for (int i = 0; i < 2; i++) {
            runner(shadow, tasks, dispatcher).run(context -> assertThat(context).doesNotHaveBean(TaskPoller.class));
            assertThat(pendingCount.get()).isEqualTo(1);
            assertThat(calls.get()).isZero();
        }
        verifyNoInteractions(tasks);
        runner(shadow, tasks, dispatcher).withPropertyValues("edi.legacy-task-poller.enabled=true").run(context -> context.getBean(TaskPoller.class).poll());
        assertThat(calls.get()).isEqualTo(1);
        assertThat(pendingCount.get()).isZero();
        runner(shadow, tasks, dispatcher).run(context -> assertThat(context).doesNotHaveBean(TaskPoller.class));
        assertThat(calls.get()).isEqualTo(1);
        verifyNoInteractions(shadow);
    }
    @Test void startupReportsDisabledConsumersAndPendingTaskPolicy(CapturedOutput output) {
        runner(mock(ShadowInboxService.class), mock(ITaskRepository.class), mock(TaskDispatcher.class))
                .withUserConfiguration(LegacySchedulingStatus.class).run(context -> {
                    assertThat(context).hasSingleBean(LegacySchedulingStatus.class);
                });
        assertThat(output).contains("shadow-scan=false, task-consumer=false", "historical tasks remain unchanged");
    }
}
