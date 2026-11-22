package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.governance.adapter.repository.IRbacRepository;
import com.yt.ai.domain.governance.model.RbacModels.UserRoleBinding;
import com.yt.ai.infrastructure.dao.GovernanceMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class RbacRepository implements IRbacRepository {

    private final GovernanceMapper mapper;

    public RbacRepository(GovernanceMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<UserRoleBinding> find(String orgId, String account) {
        return mapper.findRole(orgId, account);
    }

    @Override
    public List<UserRoleBinding> list(String orgId) {
        return mapper.listRoles(orgId);
    }

    @Override
    public UserRoleBinding upsert(UserRoleBinding binding) {
        return mapper.upsertRole(binding);
    }

    @Override
    public void delete(String orgId, String account) {
        mapper.deleteRole(orgId, account);
    }
}
