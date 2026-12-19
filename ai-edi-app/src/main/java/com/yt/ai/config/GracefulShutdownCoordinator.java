package com.yt.ai.config;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Spring 容器关闭协同器（{@link SmartLifecycle}，phase = 0）：
 * <p>Spring 停机时按 phase 从高到低停止组件，因此 Tomcat（{@code WebServerGracefulShutdownLifecycle} /
 * {@code WebServerStartStopLifecycle}，高 phase）先暂停接收并排空在途 HTTP 请求；
 * 随后本协同器在 phase 0 以共享有界时限（40s 主池 + 3s 租约续期池）并发排空当前上下文内所有后台线程池，
 * 最后由 Spring 销毁 {@code HikariDataSource}，确保总耗时严格低于容器 120s 停机宽限期。
 */
@Component
public class GracefulShutdownCoordinator implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(GracefulShutdownCoordinator.class);
    static final long PRIMARY_DRAIN_BUDGET_SECONDS = 40L;
    static final long POST_DRAIN_BUDGET_SECONDS = 3L;

    private final ApplicationContext context;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean drained = new AtomicBoolean(false);

    public GracefulShutdownCoordinator(ApplicationContext context) {
        this.context = context;
    }

    @Override
    public void start() {
        running.set(true);
    }

    @Override
    public void stop() {
        running.set(false);
        if (!drained.compareAndSet(false, true)) {
            return;
        }
        List<GracefulExecutors.Pool> pools = new ArrayList<>();
        for (GracefulExecutors.Participant participant : context.getBeansOfType(GracefulExecutors.Participant.class).values()) {
            List<GracefulExecutors.Pool> managed = participant.managedExecutors();
            if (managed != null) {
                pools.addAll(managed);
            }
        }
        if (!pools.isEmpty()) {
            boolean clean = GracefulExecutors.drainAll(pools, PRIMARY_DRAIN_BUDGET_SECONDS, POST_DRAIN_BUDGET_SECONDS);
            log.info("Graceful shutdown coordinator drained {} executor pools (clean={})", pools.size(), clean);
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        // 严格低于 Spring Boot WebServerGracefulShutdownLifecycle / WebServerStartStopLifecycle，
        // 保证先停 HTTP 入站流量，再并发排空后台工作池，最后销毁数据源。
        return 0;
    }
}
