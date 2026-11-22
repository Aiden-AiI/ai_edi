package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.ai.adapter.repository.IAiUsageRepository;
import com.yt.ai.infrastructure.dao.AiUsageMapper;
import java.util.List;
import org.springframework.stereotype.Repository;

@Repository
public class AiUsageRepository implements IAiUsageRepository {

    private final AiUsageMapper mapper;

    public AiUsageRepository(AiUsageMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void recordUsage(
            String usageDate,
            String orgId,
            String providerId,
            String capabilityId,
            long promptTokens,
            long completionTokens,
            long now) {
        mapper.recordUsage(usageDate, orgId, providerId, capabilityId, promptTokens, completionTokens, now);
    }

    @Override
    public long dailyTotalTokens(String usageDate, String orgId) {
        return mapper.dailyTotalTokens(usageDate, orgId);
    }

    @Override
    public List<DailyCapabilityUsage> dailyBreakdown(String usageDate, String orgId) {
        return mapper.dailyBreakdown(usageDate, orgId);
    }
}
