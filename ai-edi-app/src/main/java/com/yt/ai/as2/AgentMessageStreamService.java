package com.yt.ai.as2;

import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
public class AgentMessageStreamService implements com.yt.ai.config.GracefulExecutors.Participant {
    private static final int MAX_STREAMS = 32;
    private static final Set<String> ACTIVE = Set.of("QUEUED", "RUNNING");
    private static final long TICK_MS = 100;
    private static final int SNAPSHOT_TICKS = 5;
    private static final int KEEPALIVE_TICKS = 150;
    private final EdiAgentService agent;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2, task -> {
        var thread = new Thread(task, "agent-message-stream");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicInteger streams = new AtomicInteger();

    public AgentMessageStreamService(EdiAgentService agent) {
        this.agent = agent;
    }

    public SseEmitter stream(String conversationId, String messageId) {
        // Validate ownership before opening the async response.
        final AdminPrincipal caller = AdminPrincipalContext.current().orElse(null);
        agent.assistantMessage(conversationId, messageId);
        if (streams.incrementAndGet() > MAX_STREAMS) {
            streams.decrementAndGet();
            throw new IllegalStateException("实时连接已达上限，请稍后重试");
        }
        var emitter = new SseEmitter(360_000L);
        var closed = new AtomicBoolean();
        var future = new ScheduledFuture<?>[1];
        Runnable close = () -> {
            if (closed.compareAndSet(false, true)) {
                if (future[0] != null) future[0].cancel(false);
                streams.decrementAndGet();
            }
        };
        emitter.onCompletion(close);
        emitter.onTimeout(close);
        emitter.onError(error -> close.run());
        future[0] = scheduler.scheduleAtFixedRate(new Runnable() {
            private EdiAgentService.Message previous;
            private long generation = -1;
            private int sent;
            private int ticks;

            @Override public void run() {
                if (closed.get()) return;
                if (caller != null) AdminPrincipalContext.set(caller);
                try {
                    int tick = ticks++;
                    var live = agent.liveText(messageId);
                    if (live != null && (live.generation() != generation || live.text().length() > sent)) {
                        if (live.generation() != generation) { generation = live.generation(); sent = 0; }
                        emitter.send(SseEmitter.event().name("delta").data(Map.of(
                                "generation", generation, "from", sent, "text", live.text().substring(sent))));
                        sent = live.text().length();
                    }
                    if (tick % SNAPSHOT_TICKS != 0) return;
                    var current = agent.assistantMessage(conversationId, messageId);
                    if (!current.equals(previous)) {
                        emitter.send(SseEmitter.event().name("message").data(current));
                        previous = current;
                    } else if (tick % KEEPALIVE_TICKS == 0) {
                        emitter.send(SseEmitter.event().comment("keepalive"));
                    }
                    if (!ACTIVE.contains(current.status())) {
                        close.run();
                        emitter.complete();
                    }
                } catch (IOException | RuntimeException error) {
                    close.run();
                    emitter.completeWithError(error);
                } finally {
                    AdminPrincipalContext.clear();
                }
            }
        }, 0, TICK_MS, TimeUnit.MILLISECONDS);
        if (closed.get()) future[0].cancel(false);
        return emitter;
    }

    @Override public java.util.List<com.yt.ai.config.GracefulExecutors.Pool> managedExecutors() {
        return java.util.List.of(com.yt.ai.config.GracefulExecutors.primary("agent-stream-scheduler", scheduler));
    }

    @PreDestroy public void shutdown() {
        com.yt.ai.config.GracefulExecutors.shutdown(scheduler, "agent-stream-scheduler", 3);
    }
}
