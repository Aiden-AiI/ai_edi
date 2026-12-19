package com.yt.ai.as2;

import com.yt.ai.config.GracefulExecutors;
import com.yt.ai.config.OrderWorkerSettings;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class Order850Workers implements GracefulExecutors.Participant {

    final int global, perPartner;

    final long leaseMs;

    private final ThreadPoolExecutor executor;

    private final AtomicInteger outstanding = new AtomicInteger();

    @Autowired
    public Order850Workers(OrderWorkerSettings settings) {
        this(settings.getConcurrency().getGlobal(), settings.getConcurrency().getPerPartner(), settings.getConcurrency().getQueueCapacity(), settings.getLeaseMs());
    }

    public Order850Workers(int global, int perPartner, int capacity, long leaseMs) {
        OrderWorkerSettings.validate(global, perPartner, capacity, leaseMs);
        this.global = global;
        this.perPartner = perPartner;
        this.leaseMs = leaseMs;
        var sequence = new AtomicInteger();
        executor = new ThreadPoolExecutor(global, global, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(capacity), r -> {
            var t = new Thread(r, "edi850-" + sequence.incrementAndGet());
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.AbortPolicy());
    }

    boolean submit(Runnable action) {
        outstanding.incrementAndGet();
        try {
            executor.execute(() -> {
                try {
                    action.run();
                } finally {
                    outstanding.decrementAndGet();
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            outstanding.decrementAndGet();
            return false;
        }
    }

    public Map<String, Object> metrics() {
        return Map.of("workerActive", executor.getActiveCount(), "workerQueue", executor.getQueue().size(), "workerQueueRemaining", executor.getQueue().remainingCapacity(), "globalLimit", global, "partnerLimit", perPartner);
    }

    public void awaitIdle() throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (outstanding.get() > 0 && System.nanoTime() < until) Thread.sleep(5);
    }

    @Override
    public List<GracefulExecutors.Pool> managedExecutors() {
        return List.of(GracefulExecutors.primary("order850-workers", executor));
    }

    @PreDestroy
    public void close() {
        GracefulExecutors.shutdown(executor, "order850-workers", 30);
    }
}
