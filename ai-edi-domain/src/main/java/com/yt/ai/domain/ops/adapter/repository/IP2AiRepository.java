package com.yt.ai.domain.ops.adapter.repository;

import com.yt.ai.domain.ops.model.P2AiModels.RiskGateRecord;
import com.yt.ai.domain.ops.model.P2AiModels.RiskStatus;
import com.yt.ai.domain.ops.model.P2AiModels.SkuMapping;
import com.yt.ai.domain.ops.model.P2AiModels.SkuMappingStatus;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** P2-3 850 风控闸门与 SKU 智能匹配仓储端口。 */
public interface IP2AiRepository {

    SkuMapping upsertSkuMapping(SkuMapping mapping);

    Optional<SkuMapping> findSkuMapping(String orgId, String partnerCode, String externalSku);

    List<SkuMapping> listSkuMappings(
            String orgId, String partnerCode, SkuMappingStatus status, Set<String> allowedPartners, int limit);

    boolean hasConfirmedSkuCatalog(String orgId, String partnerCode);

    RiskGateRecord saveRiskGate(RiskGateRecord record);

    Optional<RiskGateRecord> findRiskGateByJob(String orgId, String jobId);

    List<RiskGateRecord> listRiskGates(
            String orgId, String partnerCode, RiskStatus status, Set<String> allowedPartners, int limit);

    Optional<RiskGateRecord> decideRiskGate(
            String orgId, String jobId, RiskStatus status, String decidedBy, String note, long decidedAt);
}
