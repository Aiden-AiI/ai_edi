package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.governance.adapter.repository.IDataGovernanceRepository;
import com.yt.ai.domain.governance.model.DataGovernanceModels.DataGovernancePolicy;
import com.yt.ai.infrastructure.dao.DataGovernanceMapper;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** 数据治理策略持久化适配器。 */
@Repository
public class DataGovernanceRepository implements IDataGovernanceRepository {

    private final DataGovernanceMapper mapper;

    public DataGovernanceRepository(DataGovernanceMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<DataGovernancePolicy> find(String orgId) {
        return mapper.find(orgId);
    }

    @Override
    public boolean save(DataGovernancePolicy next, int expectedRevision) {
        return mapper.save(next, expectedRevision);
    }
}
