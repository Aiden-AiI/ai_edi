package com.yt.ai.domain.governance.model;

import com.yt.ai.types.enums.RbacRole;
import java.util.List;
import java.util.Set;

/** RBAC 权限与操作审计领域模型。 */
public final class RbacModels {
    private RbacModels() {}

    public static final String DEFAULT_ORG_ID = "default";

    public record AdminPrincipal(
            String orgId,
            String account,
            String displayName,
            RbacRole role,
            Set<String> partnerScopes,
            String authChannel) {

        public AdminPrincipal {
            orgId = (orgId == null || orgId.isBlank()) ? DEFAULT_ORG_ID : orgId;
            account = account == null ? "" : account;
            displayName = displayName == null ? account : displayName;
            role = role == null ? RbacRole.VIEWER : role;
            partnerScopes = (partnerScopes == null || partnerScopes.isEmpty()) ? Set.of() : Set.copyOf(partnerScopes);
            authChannel = authChannel == null ? "UNKNOWN" : authChannel;
        }

        public boolean allPartners() {
            return partnerScopes.contains("*");
        }
    }

    public record UserRoleBinding(
            String orgId,
            String account,
            RbacRole role,
            List<String> partnerScopes,
            String updatedBy,
            long updatedAt) {

        public UserRoleBinding {
            orgId = (orgId == null || orgId.isBlank()) ? DEFAULT_ORG_ID : orgId;
            partnerScopes = partnerScopes == null ? List.of("*") : List.copyOf(partnerScopes);
        }
    }

    public record AuditLogEntry(
            Long id,
            String orgId,
            String actorAccount,
            String actorRole,
            String action,
            String resourceType,
            String resourceId,
            String partnerCode,
            String beforeSummary,
            String afterSummary,
            String result,
            String traceId,
            long createdAt) {

        public AuditLogEntry {
            orgId = (orgId == null || orgId.isBlank()) ? DEFAULT_ORG_ID : orgId;
            partnerCode = partnerCode == null ? "" : partnerCode;
            beforeSummary = beforeSummary == null ? "" : beforeSummary;
            afterSummary = afterSummary == null ? "" : afterSummary;
            traceId = traceId == null ? "" : traceId;
        }
    }

    public record AuditLogQuery(
            String orgId,
            String actor,
            String partner,
            String action,
            Long from,
            Long to,
            int page,
            int size) {
        public AuditLogQuery {
            orgId = (orgId == null || orgId.isBlank()) ? DEFAULT_ORG_ID : orgId;
            page = Math.max(1, page);
            size = Math.min(100, Math.max(1, size));
        }
    }

    public record AuditLogPage(List<AuditLogEntry> items, long total, int page, int size) {
        public AuditLogPage {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }
}
