package com.yt.ai.config;

import com.yt.ai.types.enums.RbacRole;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** RBAC 初始管理员与默认降级角色配置。 */
@Data
@Component
@ConfigurationProperties(prefix = "edi.rbac")
public class RbacSettings {

    /** OA 已登录但尚未在 edi_rbac_user_role 分配角色时的默认角色（默认 VIEWER）。 */
    private RbacRole defaultRole = RbacRole.VIEWER;

    /** 逗号分隔的初始管理员账号，首次上线无需先操作数据库即可进入治理页。 */
    private String bootstrapAdmins = "";

    /**
     * OA 已登录但未在 edi_rbac_user_role 分配角色时的默认伙伴范围。
     * 默认留空（Fail-Closed，零伙伴权限）；仅在灰度迁移期间可由运维显式配置为 "*"。
     */
    private String unboundDefaultScopes = "";

    public Set<String> bootstrapAdminSet() {
        return parseCsv(bootstrapAdmins);
    }

    public Set<String> unboundDefaultScopeSet() {
        return parseCsv(unboundDefaultScopes);
    }

    private static Set<String> parseCsv(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        var result = new LinkedHashSet<String>();
        Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .forEach(result::add);
        return Set.copyOf(result);
    }
}
