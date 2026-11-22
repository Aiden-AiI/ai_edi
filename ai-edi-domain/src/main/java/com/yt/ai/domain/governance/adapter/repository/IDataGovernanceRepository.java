package com.yt.ai.domain.governance.adapter.repository;

import com.yt.ai.domain.governance.model.DataGovernanceModels.DataGovernancePolicy;
import java.util.Optional;

/** 数据治理策略持久化端口。 */
public interface IDataGovernanceRepository {

    Optional<DataGovernancePolicy> find(String orgId);

    boolean save(DataGovernancePolicy next, int expectedRevision);
}
