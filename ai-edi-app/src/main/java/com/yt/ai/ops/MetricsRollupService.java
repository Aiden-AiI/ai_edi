package com.yt.ai.ops;

import com.yt.ai.as2.Order850Database;
import com.yt.ai.domain.ops.adapter.repository.IMetricsRollupRepository;
import com.yt.ai.domain.ops.adapter.repository.IMetricsRollupRepository.TrendBucket;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** P2-1 运营 SLA 历史时序聚合服务（持分布式租约增量汇总）。 */
@Slf4j
@Service
public class MetricsRollupService {

    public static final long HOUR_MS = 3_600_000L;
    public static final long DAY_MS = 86_400_000L;

    public record SlaTrendView(
            String range,
            String granularity,
            long totalCount,
            long successCount,
            long failedCount,
            long unconfirmedCount,
            double successRatePct,
            List<TrendBucket> buckets) {}

    private final IMetricsRollupRepository repository;
    private final Clock clock;
    private final String instanceOwner = "ops-metrics-" + UUID.randomUUID();
    private volatile Order850Database orderQueue;

    @Autowired
    public MetricsRollupService(IMetricsRollupRepository repository) {
        this(repository, Clock.systemUTC());
    }

    public MetricsRollupService(IMetricsRollupRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Autowired(required = false)
    void attachOrderQueue(Order850Database orderQueue) {
        this.orderQueue = orderQueue;
    }

    @Scheduled(fixedDelayString = "${edi.ops.metrics-rollup-ms:300000}")
    public void scheduledRollup() {
        var queue = this.orderQueue;
        if (queue != null && !queue.acquireReceive("ops:metrics-rollup", instanceOwner, 120_000L)) {
            return;
        }
        try {
            long now = clock.millis();
            repository.rollupFromEventIndex("HOUR", HOUR_MS, now - 48L * HOUR_MS, now, now);
            repository.rollupFromEventIndex("DAY", DAY_MS, now - 31L * DAY_MS, now, now);
        } catch (Exception ex) {
            log.warn("定时 SLA 指标聚合失败: {}", ex.getMessage());
        } finally {
            if (queue != null) queue.releaseSlots(instanceOwner);
        }
    }

    public SlaTrendView trends(String range, String partnerCode, Set<String> allowedPartners) {
        String normalized = range == null ? "24h" : range.trim().toLowerCase();
        long now = clock.millis();
        String granularity;
        long bucketMs;
        long sinceMs;
        switch (normalized) {
            case "7d" -> {
                granularity = "DAY";
                bucketMs = DAY_MS;
                sinceMs = Math.floorDiv(now - 6L * DAY_MS, DAY_MS) * DAY_MS;
            }
            case "30d" -> {
                granularity = "DAY";
                bucketMs = DAY_MS;
                sinceMs = Math.floorDiv(now - 29L * DAY_MS, DAY_MS) * DAY_MS;
            }
            default -> {
                normalized = "24h";
                granularity = "HOUR";
                bucketMs = HOUR_MS;
                sinceMs = Math.floorDiv(now - 23L * HOUR_MS, HOUR_MS) * HOUR_MS;
            }
        }
        List<TrendBucket> buckets = repository.queryTrends(granularity, sinceMs, now, partnerCode, allowedPartners);
        if (buckets.isEmpty() && (allowedPartners == null || !allowedPartners.isEmpty())) {
            repository.rollupFromEventIndex(granularity, bucketMs, sinceMs, now, now);
            buckets = repository.queryTrends(granularity, sinceMs, now, partnerCode, allowedPartners);
        }
        long total = 0, ok = 0, fail = 0, unc = 0;
        for (TrendBucket b : buckets) {
            total += b.totalCount();
            ok += b.successCount();
            fail += b.failedCount();
            unc += b.unconfirmedCount();
        }
        double rate = total == 0 ? 100.0 : Math.round((ok * 10000.0) / total) / 100.0;
        return new SlaTrendView(normalized, granularity, total, ok, fail, unc, rate, buckets);
    }
}
