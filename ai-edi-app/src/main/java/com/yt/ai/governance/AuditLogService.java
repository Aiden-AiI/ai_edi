package com.yt.ai.governance;

import com.yt.ai.domain.governance.adapter.repository.IAuditLogRepository;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.model.RbacModels.AuditLogEntry;
import com.yt.ai.domain.governance.model.RbacModels.AuditLogPage;
import com.yt.ai.domain.governance.model.RbacModels.AuditLogQuery;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

/** 管理台操作审计日志服务（永不记录原始请求口令/密钥）。 */
@Slf4j
@Service
public class AuditLogService {

    private final IAuditLogRepository repository;

    public AuditLogService(IAuditLogRepository repository) {
        this.repository = repository;
    }

    public void record(
            AdminPrincipal principal,
            String action,
            String resourceType,
            String resourceId,
            String partnerCode,
            String beforeSummary,
            String afterSummary,
            String result) {
        AdminPrincipal actor = principal != null
                ? principal
                : AdminPrincipalContext.current().orElse(new AdminPrincipal(
                        RbacModels.DEFAULT_ORG_ID, "anonymous", "anonymous", null, java.util.Set.of(), "NONE"));
        var entry = new AuditLogEntry(
                null,
                actor.orgId(),
                truncate(actor.account(), 128),
                actor.role() == null ? "NONE" : actor.role().name(),
                truncate(defaultText(action, "UNKNOWN"), 64),
                truncate(defaultText(resourceType, "ADMIN_API"), 64),
                truncate(defaultText(resourceId, "-"), 128),
                truncate(defaultText(partnerCode, ""), 64),
                truncate(beforeSummary, 1000),
                truncate(afterSummary, 1000),
                truncate(defaultText(result, "SUCCESS"), 16),
                truncate(Objects.toString(MDC.get("traceId"), ""), 64),
                System.currentTimeMillis());
        try {
            repository.append(entry);
        } catch (RuntimeException ex) {
            log.warn("写入审计日志失败 action={} resourceType={}: {}", entry.action(), entry.resourceType(), ex.getMessage());
        }
    }

    public AuditLogPage page(String actor, String partner, String action, Long from, Long to, int page, int size) {
        return repository.page(new AuditLogQuery(
                RbacModels.DEFAULT_ORG_ID, actor, partner, action, from, to, page, size));
    }

    private static String defaultText(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\r\\n]+", " ").trim();
        return clean.length() <= maxLen ? clean : clean.substring(0, maxLen);
    }
}
