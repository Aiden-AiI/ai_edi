package com.yt.ai.types.enums;

import java.util.EnumSet;
import java.util.Set;
import lombok.AllArgsConstructor;
import lombok.Getter;

/** 管理台功能权限点及角色默认权限映射。 */
@AllArgsConstructor
@Getter
public enum PermissionCode {
    VIEW("查看业务数据与配置"),
    EXCEPTION_HANDLE("异常处理、重放与放行"),
    PARTNER_CONFIG("配置交易伙伴、实施指南、工作流与映射"),
    SYSTEM_ADMIN("系统治理、RBAC、告警通道与AI系统设置");

    private final String description;

    public static Set<PermissionCode> permissionsOf(RbacRole role) {
        if (role == null) return Set.of();
        return switch (role) {
            case VIEWER -> Set.copyOf(EnumSet.of(VIEW));
            case OPERATOR -> Set.copyOf(EnumSet.of(VIEW, EXCEPTION_HANDLE));
            case IMPLEMENTER -> Set.copyOf(EnumSet.of(VIEW, EXCEPTION_HANDLE, PARTNER_CONFIG));
            case ADMIN -> Set.copyOf(EnumSet.allOf(PermissionCode.class));
        };
    }
}
