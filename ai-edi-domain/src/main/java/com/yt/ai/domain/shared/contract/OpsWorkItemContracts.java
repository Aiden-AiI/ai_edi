package com.yt.ai.domain.shared.contract;

import java.util.Objects;

/**
 * 统一待办投影、幂等命令与伙伴账号身份绑定的纯领域契约（零 Spring/ORM 依赖）。
 * 与 ma1-foundation.sql 表结构及 25-CORE-DATA-AND-COMMAND-CONTRACT.md 保持严格一致。
 */
public final class OpsWorkItemContracts {

    private OpsWorkItemContracts() {}

    /** 统一待办来源类型。 */
    public enum SourceType {
        EXCEPTION,
        RISK_850,
        GATE_846,
        LATE_RECEIPT,
        RECONCILE_DIFF,
        CERT_EXPIRY
    }

    /** 统一待办处理状态。 */
    public enum WorkItemStatus {
        OPEN,
        IN_PROGRESS,
        RESOLVED,
        IGNORED
    }

    /** 幂等命令执行状态。 */
    public enum CommandStatus {
        PENDING,
        SUCCEEDED,
        FAILED,
        CONFLICT
    }

    /** 伙伴级 PO 唯一性作用域：默认伙伴全局唯一，多账号伙伴显式配置为账号内唯一。 */
    public enum PoUniquenessScope {
        PARTNER_GLOBAL,
        PER_ACCOUNT
    }

    /** 人工处置标准动作枚举（对应 7 层事实映射表）。 */
    public enum ResolutionOutcome {
        DELIVERED,
        NOT_DELIVERED,
        AUTHORIZE_RESEND,
        ACCEPT_LATE_MDN,
        APPROVE_GATE,
        ACKNOWLEDGE_REJECT,
        CONFIRM_DIFF,
        DISMISS_DIFF
    }

    /** 统一待办投影记录（对应 edi_ops_work_item）。 */
    public record WorkItem(
            String workItemId,
            String orgId,
            String partnerCode,
            String environment,
            SourceType sourceType,
            String sourceId,
            String businessRef,
            String docType,
            int riskRank,
            WorkItemStatus status,
            String assignee,
            Long dueAt,
            long firstSeenAt,
            Long lastEvidenceAt,
            long sourceVersion,
            String summary,
            long updatedAt) {
        public WorkItem {
            requireNonBlank(workItemId, "workItemId");
            requireNonBlank(orgId, "orgId");
            requireNonBlank(partnerCode, "partnerCode");
            requireNonBlank(environment, "environment");
            Objects.requireNonNull(sourceType, "sourceType must not be null");
            requireNonBlank(sourceId, "sourceId");
            Objects.requireNonNull(status, "status must not be null");
            requireNonBlank(summary, "summary");
            if (sourceVersion < 0) {
                throw new IllegalArgumentException("sourceVersion must be >= 0");
            }
        }
    }

    /** 统一幂等命令与审计存根（对应 edi_ops_command）。 */
    public record CommandRecord(
            String id,
            String orgId,
            String commandType,
            String idempotencyKey,
            String requestHash,
            String workItemId,
            String actorAccount,
            CommandStatus status,
            String resultCode,
            String resultJson,
            long createdAt,
            Long finishedAt) {
        public CommandRecord {
            requireNonBlank(id, "id");
            requireNonBlank(orgId, "orgId");
            requireNonBlank(commandType, "commandType");
            requireNonBlank(idempotencyKey, "idempotencyKey");
            requireNonBlank(requestHash, "requestHash");
            requireNonBlank(workItemId, "workItemId");
            requireNonBlank(actorAccount, "actorAccount");
            Objects.requireNonNull(status, "status must not be null");
        }
    }

    /** 伙伴账号身份绑定契约（对应 edi_partner_account_binding）。 */
    public record PartnerAccountBinding(
            String id,
            String orgId,
            String partnerCode,
            String usageIndicator,
            String localAccountCode,
            String externalSystem,
            String externalAccountCode,
            PoUniquenessScope poUniquenessScope,
            boolean enabled,
            long createdAt,
            long updatedAt) {
        public PartnerAccountBinding {
            requireNonBlank(id, "id");
            requireNonBlank(orgId, "orgId");
            requireNonBlank(partnerCode, "partnerCode");
            requireNonBlank(usageIndicator, "usageIndicator");
            if (usageIndicator.length() != 1) {
                throw new IllegalArgumentException("usageIndicator must be a single character");
            }
            requireNonBlank(localAccountCode, "localAccountCode");
            requireNonBlank(externalSystem, "externalSystem");
            requireNonBlank(externalAccountCode, "externalAccountCode");
            Objects.requireNonNull(poUniquenessScope, "poUniquenessScope must not be null");
        }
    }

    private static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
