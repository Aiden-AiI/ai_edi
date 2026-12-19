package com.yt.ai.domain.shared.contract;

/**
 * Schema / Mapping / ReconcileScheme / Workflow 的不可变版本锁定引用。
 * 在途业务单据绑定该引用后不受后续草稿变更影响，支持审计溯源与回退。
 */
public record RuleVersionRef(
        String ruleType,
        String ruleId,
        String version,
        String contentHash) {

    public RuleVersionRef {
        requireNonBlank(ruleType, "ruleType");
        requireNonBlank(ruleId, "ruleId");
        requireNonBlank(version, "version");
        requireNonBlank(contentHash, "contentHash");
    }

    private static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
