package com.yt.ai.types.enums;

import lombok.AllArgsConstructor;
import lombok.Getter;

/** 管理台 RBAC 角色枚举。 */
@AllArgsConstructor
@Getter
public enum RbacRole {
    VIEWER("只读访客"),
    OPERATOR("运维操作员"),
    IMPLEMENTER("实施配置员"),
    ADMIN("系统管理员");

    private final String label;
}
