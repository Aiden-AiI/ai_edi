package com.yt.ai.domain.alert.model;

import java.time.Instant;
import java.util.List;

/** 运维告警通道、规则、投递审计与证书到期域模型。 */
public final class AlertModels {

    private AlertModels() {}

    public enum AlertChannelType {
        DINGTALK_ROBOT
    }

    public enum AlertCategory {
        EXCEPTION,
        CERT_EXPIRY,
        GATE846,
        SLA
    }

    public enum AlertSeverity {
        INFO(1),
        WARN(2),
        CRITICAL(3);

        private final int rank;

        AlertSeverity(int rank) {
            this.rank = rank;
        }

        public int rank() {
            return rank;
        }
    }

    public enum DeliveryStatus {
        SENT,
        FAILED,
        SUPPRESSED
    }

    public record AlertChannel(
            String id,
            String orgId,
            String name,
            AlertChannelType channelType,
            boolean enabled,
            String configEncrypted,
            String updatedBy,
            long updatedAt) {}

    public record AlertRule(
            String id,
            String orgId,
            String name,
            String partnerCode,
            String docType,
            AlertCategory eventCategory,
            AlertSeverity minSeverity,
            String channelId,
            int dedupWindowSeconds,
            boolean enabled,
            long updatedAt) {}

    public record AlertDelivery(
            Long id,
            String orgId,
            String ruleId,
            String channelId,
            String dedupKey,
            AlertSeverity severity,
            String title,
            String body,
            int suppressedCount,
            DeliveryStatus status,
            String errorDetail,
            long createdAt) {}

    public record AlertDeliveryPage(List<AlertDelivery> items, long total, int page, int size) {
        public AlertDeliveryPage {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    public record AlertMessage(
            AlertCategory category,
            AlertSeverity severity,
            String partnerCode,
            String docType,
            String errorCode,
            String title,
            String body,
            String dedupKey,
            String linkHash) {}

    public record CertificateExpiryItem(
            String subjectId,
            String ownerType,
            String partnerCode,
            String subjectName,
            String fingerprintSha256,
            String certStatus,
            Instant expiresAt,
            long daysRemaining,
            String alertBucket) {}
}
