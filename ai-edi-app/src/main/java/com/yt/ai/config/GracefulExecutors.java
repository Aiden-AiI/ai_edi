package com.yt.ai.config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 线程池优雅停机工具：
 * <ul>
 *   <li>支持单池独立排空（供单元测试或非 Spring 路径调用）；</li>
 *   <li>支持多池共享统一截止时间的并发协同排空（由 {@link GracefulShutdownCoordinator} 在
 *   {@code ContextClosedEvent} 时一次性发起，防止串行 {@code @PreDestroy} 累加超逾容器停机宽限期）。</li>
 * </ul>
 */
public final class GracefulExecutors {

    private static final Logger log = LoggerFactory.getLogger(GracefulExecutors.class);

    public record Pool(String name, ExecutorService executor, boolean postDrain) {}

    public interface Participant {
        List<Pool> managedExecutors();
    }

    private GracefulExecutors() {
    }

    public static Pool primary(String name, ExecutorService executor) {
        return new Pool(name, executor, false);
    }

    public static Pool postDrain(String name, ExecutorService executor) {
        return new Pool(name, executor, true);
    }

    /**
     * 并发协同排空一组线程池：先对全部主池同时调用 {@code shutdown()} 拒绝新任务，
     * 并在单一共享截止时间内并行等待结束；全部主池结束后再排空 {@code postDrain} 池（如租约续期心跳线程）。
     */
    public static boolean drainAll(
            Collection<Pool> pools, long primaryTotalTimeoutSeconds, long postDrainTimeoutSeconds) {
        if (pools == null || pools.isEmpty()) {
            return true;
        }
        List<Pool> primaryPools = new ArrayList<>();
        List<Pool> postPools = new ArrayList<>();
        for (Pool p : pools) {
            if (p == null || p.executor() == null || p.executor().isTerminated()) {
                continue;
            }
            if (p.postDrain()) {
                postPools.add(p);
            } else {
                primaryPools.add(p);
            }
        }
        boolean allPrimaryClean = drainPhase(primaryPools, Math.max(1L, primaryTotalTimeoutSeconds));
        boolean allPostClean = drainPhase(postPools, Math.max(1L, postDrainTimeoutSeconds));
        return allPrimaryClean && allPostClean;
    }

    private static boolean drainPhase(List<Pool> phasePools, long totalTimeoutSeconds) {
        if (phasePools.isEmpty()) {
            return true;
        }
        // 第一步：立即对本阶段所有线程池同时发起 shutdown()，杜绝后续池在等待前面池时继续接收新任务
        for (Pool p : phasePools) {
            p.executor().shutdown();
        }
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(totalTimeoutSeconds);
        boolean allClean = true;
        List<Pool> stragglers = new ArrayList<>();
        for (Pool p : phasePools) {
            if (p.executor().isTerminated()) {
                continue;
            }
            long remainingNanos = Math.max(0L, deadlineNanos - System.nanoTime());
            try {
                if (!p.executor().awaitTermination(remainingNanos, TimeUnit.NANOSECONDS)) {
                    stragglers.add(p);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                stragglers.add(p);
                allClean = false;
                break;
            }
        }
        if (!stragglers.isEmpty()) {
            allClean = false;
            for (Pool p : stragglers) {
                if (!p.executor().isTerminated()) {
                    log.warn("Executor {} did not terminate within shared {}s budget, forcing shutdownNow()",
                            p.name(), totalTimeoutSeconds);
                    p.executor().shutdownNow();
                }
            }
            long forceDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2L);
            for (Pool p : stragglers) {
                if (p.executor().isTerminated()) {
                    continue;
                }
                long rem = Math.max(0L, forceDeadline - System.nanoTime());
                try {
                    p.executor().awaitTermination(rem, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return allClean;
    }

    public static boolean shutdown(ExecutorService executor, String name, long timeoutSeconds) {
        if (executor == null || executor.isTerminated()) {
            return true;
        }
        long boundedSeconds = Math.max(1L, timeoutSeconds);
        executor.shutdown();
        try {
            if (executor.awaitTermination(boundedSeconds, TimeUnit.SECONDS)) {
                return true;
            }
            log.warn("Executor {} did not terminate within {}s, forcing shutdownNow()", name, boundedSeconds);
            executor.shutdownNow();
            return executor.awaitTermination(2L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while draining executor {}, forcing shutdownNow()", name);
            executor.shutdownNow();
            return false;
        }
    }
}
