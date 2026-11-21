package com.yt.ai.as2.runtime;

import com.yt.ai.as2.AiEvidenceRepository;
import com.yt.ai.as2.EdiAgentService.Message;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.domain.ai.service.AiTaskRecoveryPolicy;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.Callable;

/** Durable admission and publication fencing. Lease rows are retained to preserve generations. */
public final class AgentConversationLease {
    public static final long LIFETIME_MS = 10 * 60_000L;
    public static final String KIND = "AGENT_LEASE";
    public record Lease(String conversationId, String taskId, long generation, long expiresAt) {}
    private final AiEvidenceRepository store;
    public AgentConversationLease(AiEvidenceRepository store) { this.store = store; }
    public static String key(String conversationId) { return "lease:" + conversationId; }

    /** Must be called inside the same transaction as the queued message. */
    public void acquire(String conversationId, String taskId) {
        var previous = store.get(KIND, key(conversationId), Lease.class);
        long now = System.currentTimeMillis();
        if (previous != null && previous.expiresAt() > now) {
            var task = store.get("MESSAGE", previous.taskId(), Message.class);
            if (task == null || Set.of("QUEUED", "RUNNING").contains(task.status()))
                throw new IllegalStateException("CONVERSATION_BUSY");
        }
        var next = new Lease(conversationId, taskId, previous == null ? 1 : Math.addExact(previous.generation(), 1), now + LIFETIME_MS);
        boolean claimed = previous == null
                ? store.createIfAbsent(KIND, key(conversationId), conversationId, next)
                : store.replace(KIND, key(conversationId), previous, next);
        if (!claimed) throw new IllegalStateException("CONVERSATION_BUSY");
        // Taking over an expired generation closes its message before the new request commits.
        if (previous != null) {
            var old = store.get("MESSAGE", previous.taskId(), Message.class);
            if (old != null && Set.of("QUEUED", "RUNNING").contains(old.status())) {
                var document = store.decode(store.encode(old), ObjectNode.class);
                var interrupted = AiTaskRecoveryPolicy.interrupt("MESSAGE", document, false, Instant.now());
                var stopped = store.decode(store.encode(interrupted), Message.class);
                if (!store.replace("MESSAGE", old.id(), old, stopped)) throw new IllegalStateException("CONVERSATION_BUSY");
                store.recordTaskInterruption(old,stopped);
            }
        }
    }

    public boolean owns(Message task) {
        var lease = store.get(KIND, key(task.conversationId()), Lease.class);
        return lease != null && lease.taskId().equals(task.id()) && lease.expiresAt() > System.currentTimeMillis();
    }

    /** Lock the lease row through CAS, then publish under that lock in the same transaction. */
    public boolean replace(Message expected, Message next) {
        try {
            return guarded(expected, () -> store.replace("MESSAGE", expected.id(), expected, next));
        } catch (LostLease lost) { return false; }
    }

    public static final class LostLease extends IllegalStateException {
        public LostLease() { super("会话执行租约失效"); }
    }

    public <T> T guarded(Message task, Callable<T> action) {
        return store.transaction(() -> {
            var lease = store.get(KIND, key(task.conversationId()), Lease.class);
            if (lease == null || !lease.taskId().equals(task.id()) || lease.expiresAt() <= System.currentTimeMillis()) throw new LostLease();
            if (!store.replace(KIND, key(task.conversationId()), lease, lease)) throw new LostLease();
            if (lease.expiresAt() <= System.currentTimeMillis()) throw new LostLease();
            var current = store.get("MESSAGE", task.id(), Message.class);
            if (current == null || !Set.of("QUEUED", "RUNNING").contains(current.status())) throw new LostLease();
            if (!store.replace("MESSAGE", current.id(), current, current)) throw new LostLease();
            T result = action.call();
            var updated = store.get("MESSAGE", task.id(), Message.class);
            store.recordTaskTransition(current,updated);
            if (lease.expiresAt() <= System.currentTimeMillis()) throw new LostLease();
            return result;
        });
    }

    public void release(Message task) {
        var current=store.get("MESSAGE",task.id(),Message.class);
        // A committed terminal message already releases admission. Do not race the next generation's CAS.
        if(current!=null && !Set.of("QUEUED","RUNNING").contains(current.status())) return;
        var lease = store.get(KIND, key(task.conversationId()), Lease.class);
        if (lease != null && lease.taskId().equals(task.id()))
            store.replace(KIND, key(task.conversationId()), lease, new Lease(lease.conversationId(), lease.taskId(), lease.generation(), 0));
    }
}
