package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.ops.adapter.repository.IMetricsRollupRepository;
import com.yt.ai.infrastructure.dao.MetricsRollupMapper;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Repository;

/** P2 运营 SLA 时序聚合仓储实现。 */
@Repository
public class MetricsRollupRepository implements IMetricsRollupRepository {

    private final MetricsRollupMapper mapper;

    public MetricsRollupRepository(MetricsRollupMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void upsert(RollupRow row) {
        mapper.upsert(row);
    }

    @Override
    public int rollupFromEventIndex(String granularity, long bucketMs, long sinceMs, long untilMs, long nowMs) {
        return mapper.rollupFromEventIndex(granularity, bucketMs, sinceMs, untilMs, nowMs);
    }

    @Override
    public List<TrendBucket> queryTrends(
            String granularity, long sinceMs, long untilMs, String partnerCode, Set<String> allowedPartners) {
        return mapper.queryTrends(granularity, sinceMs, untilMs, partnerCode, allowedPartners);
    }
}
