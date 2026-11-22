package com.yt.ai.domain.governance.adapter.repository;

import com.yt.ai.domain.governance.model.RbacModels.UserRoleBinding;
import java.util.List;
import java.util.Optional;

/** 用户角色与伙伴范围绑定仓储端口。 */
public interface IRbacRepository {

    Optional<UserRoleBinding> find(String orgId, String account);

    List<UserRoleBinding> list(String orgId);

    UserRoleBinding upsert(UserRoleBinding binding);

    void delete(String orgId, String account);
}
