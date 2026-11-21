package com.yt.ai.as2;

import java.time.Instant;
import java.util.function.BooleanSupplier;

/** One monotonic deadline for recognition, model waits, tools and final answers. */
public final class TaskBudget {
    private final long started = System.nanoTime();
    private final String startedAt = Instant.now().toString();
    private final long deadline;
    private final AgentRuntimeService.Config config;
    public TaskBudget(int timeoutMs) { this(timeoutMs, null); }
    public TaskBudget(AgentRuntimeService.Config config) { this(config.timeoutMs(), config); }
    private TaskBudget(int timeoutMs, AgentRuntimeService.Config config) {
        this.config = config;
        if (timeoutMs < 1) throw new IllegalArgumentException("任务超时必须为正数");
        deadline = started + timeoutMs * 1_000_000L;
    }
    public AgentRuntimeService.Config config() { return config; }
    public long started() { return started; }
    public String startedAt() { return startedAt; }
    public long deadline() { return deadline; }
    public long elapsedMs() { return (System.nanoTime() - started) / 1_000_000L; }
    public int remainingMs() { return (int) Math.max(1, (deadline - System.nanoTime()) / 1_000_000L); }
    public void check(BooleanSupplier cancelled) throws InterruptedException {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new InterruptedException();
        if (System.nanoTime() >= deadline) throw new Expired();
    }
    public static final class Expired extends RuntimeException {
        public Expired() { super("已达到任务执行时间上限"); }
    }
}
