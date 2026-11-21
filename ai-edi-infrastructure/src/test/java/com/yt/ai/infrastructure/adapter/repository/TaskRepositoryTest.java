package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.task.model.entity.TaskEntity;
import com.yt.ai.infrastructure.InfraTestApplication;
import com.yt.ai.types.enums.EdiEnum;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = InfraTestApplication.class)
@Import(TaskRepository.class)
@Transactional
class TaskRepositoryTest {

    @Autowired
    private TaskRepository taskRepository;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void enqueueIsIdempotent() {
        TaskEntity first = taskRepository.enqueue(EdiEnum.TaskType.PARSE_INBOUND, "MSG-IDEMP", "{\"n\":1}");
        TaskEntity second = taskRepository.enqueue(EdiEnum.TaskType.PARSE_INBOUND, "MSG-IDEMP", "{\"n\":2}");
        assertEquals(first.getId(), second.getId());
        assertEquals("{\"n\":1}", second.getPayload());
        assertEquals(EdiEnum.TaskStatus.PENDING, second.getStatus());
    }

    @Test
    void claimNextThenMarkSuccess() {
        TaskEntity enqueued = taskRepository.enqueue(EdiEnum.TaskType.SEND_AS2, "MSG-CLAIM-OK", "{}");
        LocalDateTime leaseUntil = LocalDateTime.now().plusMinutes(5);

        Optional<TaskEntity> claimed = taskRepository.claimNext("worker-1", leaseUntil);
        assertTrue(claimed.isPresent());
        assertEquals(enqueued.getId(), claimed.get().getId());
        assertEquals(EdiEnum.TaskStatus.RUNNING, claimed.get().getStatus());
        assertEquals("worker-1", claimed.get().getOwner());

        assertTrue(taskRepository.markSuccess(claimed.get().getId(), claimed.get().getOwner()));
        TaskEntity done = taskRepository.findById(claimed.get().getId()).orElseThrow();
        assertEquals(EdiEnum.TaskStatus.SUCCESS, done.getStatus());
        assertNull(done.getOwner());
        assertNull(done.getLeaseUntil());
        assertFalse(taskRepository.markSuccess(claimed.get().getId(), claimed.get().getOwner()));
    }

    @Test
    void markFailedSetsNextRunAtAndDead() {
        TaskEntity enqueued = taskRepository.enqueue(EdiEnum.TaskType.PUSH_ORDER, "MSG-FAIL", "{}");
        LocalDateTime nextRun = LocalDateTime.now().plusMinutes(10).truncatedTo(ChronoUnit.SECONDS);
        TaskEntity firstClaim = taskRepository.claimNext("first-attempt", LocalDateTime.now().plusMinutes(5)).orElseThrow();
        assertEquals(enqueued.getId(), firstClaim.getId());

        assertTrue(taskRepository.markFailed(enqueued.getId(), firstClaim.getOwner(), "timeout", nextRun, false));
        TaskEntity failed = taskRepository.findById(enqueued.getId()).orElseThrow();
        assertEquals(EdiEnum.TaskStatus.FAILED, failed.getStatus());
        assertEquals("timeout", failed.getLastError());
        assertEquals(1, failed.getRetryCount());
        assertEquals(nextRun, failed.getNextRunAt().truncatedTo(ChronoUnit.SECONDS));

        // Simulate the scheduled retry becoming due before claiming the second attempt.
        jdbc.update("UPDATE edi_task SET next_run_at=? WHERE id=?", LocalDateTime.now().minusMinutes(1), enqueued.getId());
        TaskEntity secondClaim = taskRepository.claimNext("second-attempt", LocalDateTime.now().plusMinutes(5)).orElseThrow();
        assertTrue(taskRepository.markFailed(enqueued.getId(), secondClaim.getOwner(), "give-up", nextRun.plusHours(1), true));
        TaskEntity dead = taskRepository.findById(enqueued.getId()).orElseThrow();
        assertEquals(EdiEnum.TaskStatus.DEAD, dead.getStatus());
        assertEquals("give-up", dead.getLastError());
        assertEquals(2, dead.getRetryCount());
    }

    @Test
    void claimNextPicksFailedAfterNextRunAt() {
        TaskEntity enqueued = taskRepository.enqueue(EdiEnum.TaskType.PUSH_ORDER, "MSG-RETRY", "{}");
        TaskEntity firstClaim = taskRepository.claimNext("first-attempt", LocalDateTime.now().plusMinutes(5)).orElseThrow();
        assertTrue(taskRepository.markFailed(enqueued.getId(), firstClaim.getOwner(),
            "timeout", LocalDateTime.now().minusSeconds(1), false));

        Optional<TaskEntity> claimed = taskRepository.claimNext("worker-retry", LocalDateTime.now().plusMinutes(5));
        assertTrue(claimed.isPresent());
        assertEquals(enqueued.getId(), claimed.get().getId());
        assertEquals(EdiEnum.TaskStatus.RUNNING, claimed.get().getStatus());
    }

    @Test
    void reclaimedTaskRejectsOldSuccess() {
        Claims claims = reclaimExpiredTask("STALE-SUCCESS");
        assertFalse(taskRepository.markSuccess(claims.old().getId(), claims.old().getOwner()));

        TaskEntity current = taskRepository.findById(claims.current().getId()).orElseThrow();
        assertEquals(claims.current(), current);
    }

    @Test
    void reclaimedTaskRejectsOldFailure() {
        Claims claims = reclaimExpiredTask("STALE-FAILURE");
        assertFalse(taskRepository.markFailed(claims.old().getId(), claims.old().getOwner(),
            "old failure", LocalDateTime.now().plusHours(1), true));

        TaskEntity current = taskRepository.findById(claims.current().getId()).orElseThrow();
        assertEquals(claims.current(), current);
    }

    @Test
    void newSuccessCannotBeOverwrittenByOldFailure() {
        Claims claims = reclaimExpiredTask("STALE-AFTER-SUCCESS");
        assertTrue(taskRepository.markSuccess(claims.current().getId(), claims.current().getOwner()));
        assertFalse(taskRepository.markFailed(claims.old().getId(), claims.old().getOwner(),
            "late failure", LocalDateTime.now().plusHours(1), true));

        TaskEntity done = taskRepository.findById(claims.current().getId()).orElseThrow();
        assertEquals(EdiEnum.TaskStatus.SUCCESS, done.getStatus());
        assertEquals(0, done.getRetryCount());
        assertNull(done.getLastError());
        assertNull(done.getOwner());
    }

    @Test
    void repeatedFailureDoesNotIncrementRetryTwice() {
        TaskEntity enqueued = taskRepository.enqueue(EdiEnum.TaskType.PUSH_ORDER, "REPEAT-FAILURE", "{}");
        TaskEntity claimed = taskRepository.claimNext("one-claim", LocalDateTime.now().plusMinutes(5)).orElseThrow();
        assertEquals(enqueued.getId(), claimed.getId());
        assertTrue(taskRepository.markFailed(claimed.getId(), claimed.getOwner(),
            "first", LocalDateTime.now().plusMinutes(1), false));
        assertFalse(taskRepository.markFailed(claimed.getId(), claimed.getOwner(),
            "second", LocalDateTime.now().plusHours(1), true));

        TaskEntity failed = taskRepository.findById(claimed.getId()).orElseThrow();
        assertEquals(EdiEnum.TaskStatus.FAILED, failed.getStatus());
        assertEquals("first", failed.getLastError());
        assertEquals(1, failed.getRetryCount());
    }

    @Test
    void unclaimedTaskAndInvalidOwnersCannotBeCompleted() {
        TaskEntity pending = taskRepository.enqueue(EdiEnum.TaskType.PUSH_ORDER, "UNCLAIMED", "{}");
        for (String owner : new String[]{null, "", " ", "x".repeat(65), "unclaimed-owner"}) {
            assertFalse(taskRepository.markSuccess(pending.getId(), owner));
            assertFalse(taskRepository.markFailed(pending.getId(), owner, "invalid",
                LocalDateTime.now().plusHours(1), true));
        }
        assertEquals(pending, taskRepository.findById(pending.getId()).orElseThrow());
    }

    @Test
    void wrongOwnerCannotCompleteAnActiveClaim() {
        TaskEntity pending = taskRepository.enqueue(EdiEnum.TaskType.PUSH_ORDER, "WRONG-OWNER", "{}");
        TaskEntity claimed = taskRepository.claimNext("current-owner", LocalDateTime.now().plusMinutes(5)).orElseThrow();
        assertEquals(pending.getId(), claimed.getId());
        assertFalse(taskRepository.markSuccess(claimed.getId(), "wrong-owner"));
        assertFalse(taskRepository.markFailed(claimed.getId(), "wrong-owner", "invalid",
            LocalDateTime.now().plusHours(1), true));
        assertEquals(claimed, taskRepository.findById(claimed.getId()).orElseThrow());
    }

    @Test
    void claimRejectsMissingOrOversizedOwner() {
        for (String owner : new String[]{null, "", " ", "x".repeat(65)}) {
            assertThrows(IllegalArgumentException.class,
                () -> taskRepository.claimNext(owner, LocalDateTime.now().plusMinutes(5)));
        }
    }

    @Test
    void expiredButUnreclaimedOwnerMayStillFinish() {
        taskRepository.enqueue(EdiEnum.TaskType.PUSH_ORDER, "LATE-BUT-OWNED", "{}");
        TaskEntity claimed = taskRepository.claimNext("still-owner", LocalDateTime.now().plusMinutes(5)).orElseThrow();
        jdbc.update("UPDATE edi_task SET lease_until=? WHERE id=?",
            LocalDateTime.now().minusMinutes(1), claimed.getId());

        assertTrue(taskRepository.markSuccess(claimed.getId(), claimed.getOwner()));
        assertEquals(EdiEnum.TaskStatus.SUCCESS, taskRepository.findById(claimed.getId()).orElseThrow().getStatus());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentCompletionAndReclaimHaveOnlyOneWinner() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        List<Long> taskIds = new ArrayList<>();
        try {
            for (int i = 0; i < 10; i++) {
                TaskEntity pending = taskRepository.enqueue(EdiEnum.TaskType.PUSH_ORDER,
                    "RACE-" + UUID.randomUUID(), "{}");
                taskIds.add(pending.getId());
                TaskEntity old = taskRepository.claimNext("old-" + i, LocalDateTime.now().plusMinutes(5)).orElseThrow();
                assertEquals(pending.getId(), old.getId());
                jdbc.update("UPDATE edi_task SET lease_until=? WHERE id=?",
                    LocalDateTime.now().minusMinutes(1), old.getId());

                var start = new CountDownLatch(1);
                String newOwner = "new-" + i;
                var completion = pool.submit(() -> {
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    return taskRepository.markSuccess(old.getId(), old.getOwner());
                });
                var reclaim = pool.submit(() -> {
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    return taskRepository.claimNext(newOwner, LocalDateTime.now().plusMinutes(5));
                });
                start.countDown();
                boolean oldCompleted = completion.get(10, TimeUnit.SECONDS);
                Optional<TaskEntity> newClaim = reclaim.get(10, TimeUnit.SECONDS);
                TaskEntity current = taskRepository.findById(old.getId()).orElseThrow();

                assertNotEquals(oldCompleted, newClaim.isPresent(), "Only completion or reclaim can win");
                if (newClaim.isPresent()) {
                    assertEquals(EdiEnum.TaskStatus.RUNNING, current.getStatus());
                    assertEquals(newOwner, current.getOwner());
                    assertTrue(taskRepository.markSuccess(current.getId(), newOwner));
                } else {
                    assertEquals(EdiEnum.TaskStatus.SUCCESS, current.getStatus());
                    assertNull(current.getOwner());
                }
                jdbc.update("DELETE FROM edi_task WHERE id=?", old.getId());
            }
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
            for (Long id : taskIds) {
                jdbc.update("DELETE FROM edi_task WHERE id=?", id);
            }
        }
    }

    private Claims reclaimExpiredTask(String bizKey) {
        TaskEntity enqueued = taskRepository.enqueue(EdiEnum.TaskType.PUSH_ORDER, bizKey, "{}");
        TaskEntity old = taskRepository.claimNext("old-claim", LocalDateTime.now().plusMinutes(5)).orElseThrow();
        assertEquals(enqueued.getId(), old.getId());
        jdbc.update("UPDATE edi_task SET lease_until=? WHERE id=?",
            LocalDateTime.now().minusMinutes(1), old.getId());
        TaskEntity current = taskRepository.claimNext("new-claim", LocalDateTime.now().plusMinutes(5)).orElseThrow();
        assertEquals(old.getId(), current.getId());
        assertEquals("new-claim", current.getOwner());
        return new Claims(old, current);
    }

    private record Claims(TaskEntity old, TaskEntity current) {
    }
    @Test void terminalPersistenceLockRejectsOtherOwnersAndExpiredLeases() {
        var task=taskRepository.enqueue(EdiEnum.TaskType.PUSH_ORDER,"lock-"+UUID.randomUUID(),"{}");
        jdbc.update("UPDATE edi_task SET status='RUNNING',owner='current',lease_until=? WHERE id=?",LocalDateTime.now().plusMinutes(1),task.getId());
        assertTrue(taskRepository.lockOwnedTask(task.getId(),"current"));
        assertFalse(taskRepository.lockOwnedTask(task.getId(),"old"));
        jdbc.update("UPDATE edi_task SET lease_until=? WHERE id=?",LocalDateTime.now().minusMinutes(1),task.getId());
        assertFalse(taskRepository.lockOwnedTask(task.getId(),"current"));
        assertFalse(taskRepository.lockOwnedTask(task.getId(),null));
    }

}
