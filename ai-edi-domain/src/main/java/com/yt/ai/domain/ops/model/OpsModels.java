package com.yt.ai.domain.ops.model;

import java.util.List;

/** 统一异常中心、确定性错误码处置手册与安全重放域模型。 */
public final class OpsModels {

    private OpsModels() {}

    public enum ExceptionStatus {
        OPEN,
        IN_PROGRESS,
        RESOLVED,
        IGNORED
    }

    public enum ReplayStatus {
        ACCEPTED,
        DISPATCHED,
        SUCCEEDED,
        FAILED
    }

    public record ExceptionCase(
            String id,
            String orgId,
            String partnerCode,
            String docType,
            String sourceStage,
            String sourceRefId,
            String orderNumber,
            String errorCode,
            String severity,
            String summary,
            ExceptionStatus status,
            String assignee,
            String resolutionNote,
            long createdAt,
            long updatedAt) {}

    public record ExceptionQuery(
            String orgId,
            String partner,
            String docType,
            ExceptionStatus status,
            String errorCode,
            List<String> allowedPartners,
            int page,
            int size) {
        public ExceptionQuery {
            page = Math.max(1, page);
            size = Math.min(100, Math.max(1, size));
            allowedPartners = allowedPartners == null ? List.of("*") : List.copyOf(allowedPartners);
        }
    }

    public record ExceptionPage(List<ExceptionCase> items, long total, int page, int size) {
        public ExceptionPage {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    public record UpsertOutcome(ExceptionCase item, boolean newlyTriggered) {}

    public record ReplayAudit(
            Long id,
            String orgId,
            String idempotencyKey,
            String exceptionId,
            String partnerCode,
            String sourceStage,
            String sourceRefId,
            String operatorAccount,
            String confirmReason,
            ReplayStatus status,
            String resultDetail,
            long createdAt,
            Long completedAt) {}

    public record ReplayInsertResult(ReplayAudit audit, boolean inserted) {}

    public record ErrorCodePlaybook(
            String errorCode,
            String category,
            String title,
            List<String> likelyCauses,
            List<String> checkSteps,
            boolean replayable,
            String replayHint) {
        public ErrorCodePlaybook {
            likelyCauses = likelyCauses == null ? List.of() : List.copyOf(likelyCauses);
            checkSteps = checkSteps == null ? List.of() : List.copyOf(checkSteps);
        }
    }
}
