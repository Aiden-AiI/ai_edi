package com.yt.ai.domain.shared.contract;

/**
 * 外部 OMS / WMS / ERP 连接的不可变逻辑引用。
 * 仅携带凭据槽位引用 secretKeyRef 与策略版本，禁止在值对象中承载明文秘钥。
 */
public record ConnectionRef(
        String connectionId,
        String protocol,
        String authMode,
        String secretKeyRef,
        String allowedPolicyVersion) {

    public ConnectionRef {
        requireNonBlank(connectionId, "connectionId");
        requireNonBlank(protocol, "protocol");
        requireNonBlank(authMode, "authMode");
        requireNonBlank(secretKeyRef, "secretKeyRef");
        requireNonBlank(allowedPolicyVersion, "allowedPolicyVersion");
    }

    private static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
