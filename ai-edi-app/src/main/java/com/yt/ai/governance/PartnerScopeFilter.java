package com.yt.ai.governance;

import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.ops.OpsForbiddenException;
import java.util.List;
import java.util.function.Function;

/** 全链路伙伴数据隔离守卫（Fail-closed）。 */
public final class PartnerScopeFilter {

    private PartnerScopeFilter() {}

    public static void requirePartner(String partner) {
        AdminPrincipal p = AdminPrincipalContext.current().orElse(null);
        if (p == null) return;
        if (partner != null && !partner.isBlank() && !(p.partnerScopes().contains("*") || p.partnerScopes().contains(partner))) {
            throw new OpsForbiddenException("无权访问伙伴 " + partner);
        }
    }

    public static boolean isEmptyDenied() {
        AdminPrincipal p = AdminPrincipalContext.current().orElse(null);
        return p != null && p.partnerScopes().isEmpty();
    }

    public static boolean allows(String partner) {
        AdminPrincipal p = AdminPrincipalContext.current().orElse(null);
        if (p == null) return true;
        return partner != null && (p.partnerScopes().contains("*") || p.partnerScopes().contains(partner));
    }

    public static java.util.Set<String> allowedPartners() {
        AdminPrincipal p = AdminPrincipalContext.current().orElse(null);
        if (p == null || p.partnerScopes().contains("*")) return null;
        return p.partnerScopes();
    }

    public static <T> List<T> filter(List<T> items, Function<T, String> partnerOf) {
        AdminPrincipal p = AdminPrincipalContext.current().orElse(null);
        if (p == null || p.partnerScopes().contains("*")) return items;
        if (p.partnerScopes().isEmpty()) return List.of();
        return items.stream().filter(it -> allows(partnerOf.apply(it))).toList();
    }
}
