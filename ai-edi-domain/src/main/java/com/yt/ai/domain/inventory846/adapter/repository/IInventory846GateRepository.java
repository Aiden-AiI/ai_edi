package com.yt.ai.domain.inventory846.adapter.repository;

import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateBaseline;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GatePolicyConfig;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateRecord;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateStatus;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 846 库存质量闸门仓储端口（严格遵循领域依赖倒置原则）。 */
public interface IInventory846GateRepository {

    GatePolicyConfig getConfig(String orgId, String partnerCode);

    GatePolicyConfig saveConfig(GatePolicyConfig config);

    Optional<GateBaseline> findLatestBaseline(
            String orgId, String partnerCode, String excludeBatchId);

    GateRecord saveRecord(GateRecord record);

    Optional<GateRecord> findByBatchId(String orgId, String batchId);

    Map<String, GateRecord> findByBatchIds(String orgId, List<String> batchIds);

    Optional<GateRecord> decide(
            String orgId,
            String batchId,
            GateStatus expectedCurrentStatus,
            GateStatus targetStatus,
            String decidedBy,
            String note,
            long decidedAt);
}
