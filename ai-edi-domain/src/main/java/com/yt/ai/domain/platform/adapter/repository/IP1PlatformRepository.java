package com.yt.ai.domain.platform.adapter.repository;

import java.util.List;
import java.util.Optional;

/**
 * P1 平台化共享持久化端口：分布式会话、AS2 入站分布式去重、AI 诊断共享状态、独立账号与邀请码。
 */
public interface IP1PlatformRepository {

    record SessionRecord(
            String tokenHash,
            String orgId,
            String account,
            String authSource,
            String displayName,
            long createdAt,
            long expiresAt,
            long sequenceNo) {}

    record As2DedupRecord(
            String partnerCode,
            String messageId,
            String eventId,
            String payloadHash,
            String status,
            String replyBlobKey,
            long createdAt,
            long updatedAt) {}

    record IncidentPlaybookRecord(
            String id,
            String orgId,
            boolean automatic,
            String playbooksJson,
            long updatedAt) {}

    record AuthUserRecord(
            String id,
            String orgId,
            String account,
            String authSource,
            String displayName,
            String email,
            String passwordHash,
            String status,
            boolean mustChangePassword,
            int failedAttempts,
            long lockedUntil,
            String approvedBy,
            Long approvedAt,
            Long lastLoginAt,
            long createdAt,
            long updatedAt) {}

    record AuthInviteRecord(
            String id,
            String orgId,
            String codeHash,
            String presetRole,
            String partnerScopes,
            int maxUses,
            int usedCount,
            long expiresAt,
            String createdBy,
            long createdAt) {}

    // ---- Session ----
    void createSession(SessionRecord session, int maxSessionsPerOrg);

    Optional<SessionRecord> findSession(String tokenHash, long nowMs);

    void revokeSession(String tokenHash);

    int revokeSessionsForAccount(String orgId, String account);

    default int revokeSessionsForAccount(String orgId, String account, String authSource) {
        return revokeSessionsForAccount(orgId, account);
    }

    int purgeExpiredSessions(long nowMs);

    // ---- AS2 Inbound Dedup ----
    boolean tryAcquireAs2Inbound(As2DedupRecord candidate);

    Optional<As2DedupRecord> findAs2Inbound(String partnerCode, String messageId);

    void completeAs2Inbound(String partnerCode, String messageId, String status, String replyBlobKey, long updatedAt);

    // ---- AI Incident Playbooks ----
    Optional<IncidentPlaybookRecord> loadIncidentState(String orgId);

    void saveIncidentState(IncidentPlaybookRecord record);

    // ---- Local Auth Users & Invites ----
    Optional<AuthUserRecord> findUserByAccount(String orgId, String authSource, String account);

    Optional<AuthUserRecord> findUserById(String orgId, String id);

    List<AuthUserRecord> listUsers(String orgId, String status);

    void insertUser(AuthUserRecord user);

    void updateUserAuthState(
            String orgId,
            String id,
            int failedAttempts,
            long lockedUntil,
            Long lastLoginAt,
            long updatedAt);

    void updateUserStatus(String orgId, String id, String status, String approvedBy, Long approvedAt, long updatedAt);

    void updateUserPassword(String orgId, String id, String passwordHash, boolean mustChangePassword, long updatedAt);

    void createInvite(AuthInviteRecord invite);

    Optional<AuthInviteRecord> findInviteByCodeHash(String orgId, String codeHash);

    List<AuthInviteRecord> listInvites(String orgId);

    boolean consumeInvite(String orgId, String id, long nowMs);
}
