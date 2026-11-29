package com.yt.ai.domain.ops.adapter.repository;

import java.util.List;
import java.util.Set;

/** 运营 SLA 时序聚合仓储端口（支持小时/天粒度趋势与伙伴范围隔离）。 */
public interface IMetricsRollupRepository {

    record RollupRow(
            String granularity,
            long bucketStart,
            String partnerCode,
            String docType,
            String direction,
            long totalCount,
            long successCount,
            long failedCount,
            long unconfirmedCount,
            long updatedAt) {}

    record TrendBucket(
            long bucketStart,
            long totalCount,
            long successCount,
            long failedCount,
            long unconfirmedCount) {}

    void upsert(RollupRow row);

    int rollupFromEventIndex(String granularity, long bucketMs, long sinceMs, long untilMs, long nowMs);

    List<TrendBucket> queryTrends(
            String granularity, long sinceMs, long untilMs, String partnerCode, Set<String> allowedPartners);
}
