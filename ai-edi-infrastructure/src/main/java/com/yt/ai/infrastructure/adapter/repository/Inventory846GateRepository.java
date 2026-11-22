package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.inventory846.adapter.repository.IInventory846GateRepository;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateBaseline;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GatePolicyConfig;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateRecord;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateStatus;
import com.yt.ai.infrastructure.dao.Inventory846GateMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** 846 发送前质量闸门仓储实现（委托给 Inventory846GateMapper）。 */
@Repository
public class Inventory846GateRepository implements IInventory846GateRepository {

    private final Inventory846GateMapper mapper;

    public Inventory846GateRepository(Inventory846GateMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public GatePolicyConfig getConfig(String orgId, String partnerCode) {
        return mapper.getConfig(orgId, partnerCode);
    }

    @Override
    public GatePolicyConfig saveConfig(GatePolicyConfig config) {
        return mapper.saveConfig(config);
    }

    @Override
    public Optional<GateBaseline> findLatestBaseline(
            String orgId, String partnerCode, String excludeBatchId) {
        return mapper.findLatestBaseline(orgId, partnerCode, excludeBatchId);
    }

    @Override
    public GateRecord saveRecord(GateRecord record) {
        return mapper.saveRecord(record);
    }

    @Override
    public Optional<GateRecord> findByBatchId(String orgId, String batchId) {
        return mapper.findByBatchId(orgId, batchId);
    }

    @Override
    public Map<String, GateRecord> findByBatchIds(String orgId, List<String> batchIds) {
        return mapper.findByBatchIds(orgId, batchIds);
    }

    @Override
    public Optional<GateRecord> decide(
            String orgId,
            String batchId,
            GateStatus expectedCurrentStatus,
            GateStatus targetStatus,
            String decidedBy,
            String note,
            long decidedAt) {
        return mapper.decide(
                orgId, batchId, expectedCurrentStatus, targetStatus, decidedBy, note, decidedAt);
    }
}
