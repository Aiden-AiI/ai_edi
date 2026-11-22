package com.yt.ai.domain.ai.adapter.repository;

import java.util.List;

/** AI 每日 Token 消耗与预算统计仓储端口。 */
public interface IAiUsageRepository {

    record DailyCapabilityUsage(
            String usageDate,
            String orgId,
            String providerId,
            String capabilityId,
            long promptTokens,
            long completionTokens,
            long requestCount,
            long updatedAt) {
        public long totalTokens() {
            return Math.max(0L, promptTokens) + Math.max(0L, completionTokens);
        }
    }

    void recordUsage(
            String usageDate,
            String orgId,
            String providerId,
            String capabilityId,
            long promptTokens,
            long completionTokens,
            long now);

    long dailyTotalTokens(String usageDate, String orgId);

    List<DailyCapabilityUsage> dailyBreakdown(String usageDate, String orgId);
}
