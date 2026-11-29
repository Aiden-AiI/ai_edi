package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.ops.adapter.repository.IP2AiRepository;
import com.yt.ai.domain.ops.model.P2AiModels.RiskGateRecord;
import com.yt.ai.domain.ops.model.P2AiModels.RiskStatus;
import com.yt.ai.domain.ops.model.P2AiModels.SkuMapping;
import com.yt.ai.domain.ops.model.P2AiModels.SkuMappingStatus;
import com.yt.ai.infrastructure.dao.P2AiMapper;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Repository;

@Repository
public class P2AiRepository implements IP2AiRepository {

    private final P2AiMapper mapper;

    public P2AiRepository(P2AiMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public SkuMapping upsertSkuMapping(SkuMapping mapping) {
        return mapper.upsertSkuMapping(mapping);
    }

    @Override
    public Optional<SkuMapping> findSkuMapping(String orgId, String partnerCode, String externalSku) {
        return mapper.findSkuMapping(orgId, partnerCode, externalSku);
    }

    @Override
    public List<SkuMapping> listSkuMappings(
            String orgId, String partnerCode, SkuMappingStatus status, Set<String> allowedPartners, int limit) {
        return mapper.listSkuMappings(orgId, partnerCode, status, allowedPartners, limit);
    }

    @Override
    public boolean hasConfirmedSkuCatalog(String orgId, String partnerCode) {
        return mapper.hasConfirmedSkuCatalog(orgId, partnerCode);
    }

    @Override
    public RiskGateRecord saveRiskGate(RiskGateRecord record) {
        return mapper.saveRiskGate(record);
    }

    @Override
    public Optional<RiskGateRecord> findRiskGateByJob(String orgId, String jobId) {
        return mapper.findRiskGateByJob(orgId, jobId);
    }

    @Override
    public List<RiskGateRecord> listRiskGates(
            String orgId, String partnerCode, RiskStatus status, Set<String> allowedPartners, int limit) {
        return mapper.listRiskGates(orgId, partnerCode, status, allowedPartners, limit);
    }

    @Override
    public Optional<RiskGateRecord> decideRiskGate(
            String orgId, String jobId, RiskStatus status, String decidedBy, String note, long decidedAt) {
        return mapper.decideRiskGate(orgId, jobId, status, decidedBy, note, decidedAt);
    }
}
