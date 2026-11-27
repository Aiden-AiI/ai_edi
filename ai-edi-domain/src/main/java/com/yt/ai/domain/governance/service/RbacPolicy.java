package com.yt.ai.domain.governance.service;

import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.model.RbacModels.UserRoleBinding;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.enums.RbacRole;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 纯领域 RBAC 判定规则：功能权限点 × 交易伙伴范围校验。 */
public final class RbacPolicy {

    private RbacPolicy() {}

    public static boolean canAccess(AdminPrincipal principal, PermissionCode required, String partnerCode) {
        if (principal == null || required == null) {
            return false;
        }
        if (!PermissionCode.permissionsOf(principal.role()).contains(required)) {
            return false;
        }
        if (partnerCode == null || partnerCode.isBlank()) {
            return true;
        }
        return principal.allPartners() || principal.partnerScopes().contains(partnerCode.trim());
    }

    public static ResolvedRole resolveRole(
            String account,
            UserRoleBinding binding,
            Set<String> bootstrapAdmins,
            RbacRole fallbackRole) {
        if (binding != null && binding.role() != null) {
            return new ResolvedRole(binding.role(), normalizeScopes(binding.partnerScopes()));
        }
        if (account != null && !account.isBlank() && bootstrapAdmins != null && bootstrapAdmins.contains(account.trim())) {
            return new ResolvedRole(RbacRole.ADMIN, Set.of("*"));
        }
        RbacRole effective = fallbackRole == null ? RbacRole.VIEWER : fallbackRole;
        return new ResolvedRole(effective, Set.of("*"));
    }

    public static Set<String> normalizeScopes(List<String> scopes) {
        if (scopes == null || scopes.isEmpty()) {
            return Set.of();
        }
        var clean = new LinkedHashSet<String>();
        for (String item : scopes) {
            if (item == null) continue;
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) {
                clean.add(trimmed);
            }
        }
        if (clean.isEmpty()) {
            return Set.of();
        }
        if (clean.contains("*")) {
            return Set.of("*");
        }
        return Set.copyOf(clean);
    }

    public static Set<String> parseScopeColumn(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        return normalizeScopes(List.of(raw.split(",")));
    }

    public static String formatScopeColumn(List<String> scopes) {
        return String.join(",", normalizeScopes(scopes));
    }

    public record ResolvedRole(RbacRole role, Set<String> partnerScopes) {}
}
