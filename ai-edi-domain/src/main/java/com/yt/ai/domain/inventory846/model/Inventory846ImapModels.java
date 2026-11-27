package com.yt.ai.domain.inventory846.model;

import java.util.List;

/** 846 邮箱附件（IMAP）自动接入与隔离区领域模型。 */
public final class Inventory846ImapModels {

    private Inventory846ImapModels() {}

    public enum SslMode {
        IMAPS,
        STARTTLS,
        PLAIN
    }

    public enum QuarantineReason {
        ZERO_MATCH,
        MULTI_MATCH,
        UNTRUSTED_SENDER,
        INVALID_ATTACHMENT,
        PROCESS_ERROR
    }

    public enum QuarantineStatus {
        OPEN,
        ASSIGNED,
        DISCARDED
    }

    public record SubjectRouteRule(
            String partnerCode,
            String subjectRegex,
            String description) {}

    public record ImapChannel(
            String id,
            String orgId,
            String name,
            String host,
            int port,
            SslMode sslMode,
            String username,
            String encryptedPassword,
            String folder,
            int pollIntervalSeconds,
            List<String> allowedSenders,
            List<String> allowedExtensions,
            long maxAttachmentBytes,
            List<SubjectRouteRule> subjectRules,
            boolean enabled,
            String updatedBy,
            long updatedAt) {}

    public record ImapCursor(
            String channelId,
            String folder,
            long uidValidity,
            long lastUid,
            long updatedAt) {}

    public record ImapQuarantineRecord(
            String id,
            String orgId,
            String channelId,
            String folder,
            long uidValidity,
            long mailUid,
            int attachmentIndex,
            String sender,
            String subject,
            String attachmentName,
            long attachmentBytes,
            String stagedPath,
            QuarantineReason reasonCode,
            List<String> matchedPartners,
            String detail,
            QuarantineStatus status,
            String assignedPartner,
            String inventoryJobId,
            String handledBy,
            String handledNote,
            long createdAt,
            long updatedAt) {}

    public record QuarantinePage(
            List<ImapQuarantineRecord> items,
            long total,
            int page,
            int size) {}
}
