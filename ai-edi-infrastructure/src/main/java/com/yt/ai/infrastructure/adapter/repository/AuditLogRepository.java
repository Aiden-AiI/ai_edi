package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.governance.adapter.repository.IAuditLogRepository;
import com.yt.ai.domain.governance.model.RbacModels.AuditLogEntry;
import com.yt.ai.domain.governance.model.RbacModels.AuditLogPage;
import com.yt.ai.domain.governance.model.RbacModels.AuditLogQuery;
import com.yt.ai.infrastructure.dao.GovernanceMapper;
import org.springframework.stereotype.Repository;

@Repository
public class AuditLogRepository implements IAuditLogRepository {

    private final GovernanceMapper mapper;

    public AuditLogRepository(GovernanceMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void append(AuditLogEntry entry) {
        mapper.appendAudit(entry);
    }

    @Override
    public AuditLogPage page(AuditLogQuery query) {
        return mapper.pageAudit(query);
    }
}
