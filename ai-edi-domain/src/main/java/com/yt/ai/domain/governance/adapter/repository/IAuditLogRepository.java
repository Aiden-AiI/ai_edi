package com.yt.ai.domain.governance.adapter.repository;

import com.yt.ai.domain.governance.model.RbacModels.AuditLogEntry;
import com.yt.ai.domain.governance.model.RbacModels.AuditLogPage;
import com.yt.ai.domain.governance.model.RbacModels.AuditLogQuery;

/** 管理操作审计日志仓储端口。 */
public interface IAuditLogRepository {

    void append(AuditLogEntry entry);

    AuditLogPage page(AuditLogQuery query);
}
