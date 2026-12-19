package com.yt.ai.domain.as2.model;

import java.util.List;
import java.util.Map;

/** 异步 MDN 等待登记与入站异步 MDN 可靠回推队列领域模型。 */
public final class As2AsyncMdnModels {

    private As2AsyncMdnModels() {}

    public enum AsyncMdnStatus {
        WAITING_MDN,
        MDN_VERIFIED,
        MDN_NEGATIVE,
        MDN_VERIFY_FAILED,
        MDN_TIMEOUT
    }

    public enum MdnOutboxStatus {
        PENDING,
        SENDING,
        SENT,
        FAILED
    }

    public record PendingAsyncMdn(
            String id,
            String orgId,
            String partnerCode,
            String eventId,
            String docType,
            String jobId,
            String messageId,
            String expectedMic,
            boolean requireSignedMdn,
            long dueAt,
            AsyncMdnStatus status,
            String receiptEventId,
            String disposition,
            String detail,
            long createdAt,
            long updatedAt) {}

    public record MdnOutboxLease(String id, String owner, long generation, long leaseUntil) {}

    public record MdnOutboxTask(
            String id,
            String orgId,
            String partnerCode,
            String eventId,
            String originalMessageId,
            String callbackUrl,
            Map<String, List<String>> headers,
            byte[] body,
            MdnOutboxStatus status,
            int attempts,
            int maxAttempts,
            long nextAttemptAt,
            Integer httpStatus,
            String lastError,
            long createdAt,
            long updatedAt) {}
}
