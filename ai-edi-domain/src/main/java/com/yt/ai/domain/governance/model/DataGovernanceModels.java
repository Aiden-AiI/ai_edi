package com.yt.ai.domain.governance.model;

import java.util.List;

/** 数据治理策略领域模型（保留期、PII 脱敏规则与 AI 外发合规策略）。 */
public final class DataGovernanceModels {

    private DataGovernanceModels() {}

    public enum AiOutboundMode {
        LOCAL_ONLY,
        REDACTED_ONLY,
        FULL_SANITIZED
    }

    public record DataGovernancePolicy(
            String orgId,
            int revision,
            int hotRetentionDays,
            int coldArchiveDays,
            int auditRetentionDays,
            AiOutboundMode aiOutboundMode,
            boolean maskEmail,
            boolean maskPhone,
            boolean maskTaxId,
            boolean maskBankAccount,
            boolean allowRawPayloadToAi,
            boolean allowExternalWebSearch,
            List<String> allowedAiFields,
            String updatedBy,
            long updatedAt) {

        public DataGovernancePolicy {
            orgId = orgId == null || orgId.isBlank() ? RbacModels.DEFAULT_ORG_ID : orgId.trim();
            aiOutboundMode = aiOutboundMode == null ? AiOutboundMode.REDACTED_ONLY : aiOutboundMode;
            allowedAiFields =
                    allowedAiFields == null ? defaultAllowedAiFields() : List.copyOf(allowedAiFields);
            updatedBy = updatedBy == null ? "system" : updatedBy;
        }

        public static List<String> defaultAllowedAiFields() {
            return List.of(
                    "partnerCode",
                    "docType",
                    "orderId",
                    "status",
                    "errorCode",
                    "traceId",
                    "eventId",
                    "summary",
                    "timestamp");
        }

        public static DataGovernancePolicy defaults(String orgId) {
            return new DataGovernancePolicy(
                    orgId,
                    1,
                    90,
                    365,
                    730,
                    AiOutboundMode.REDACTED_ONLY,
                    true,
                    true,
                    true,
                    true,
                    false,
                    false,
                    defaultAllowedAiFields(),
                    "system",
                    0L);
        }
    }

    public record RedactionPreviewResult(
            AiOutboundMode aiOutboundMode,
            int maskedFieldCount,
            List<String> appliedRules,
            String sanitizedText) {}
}
