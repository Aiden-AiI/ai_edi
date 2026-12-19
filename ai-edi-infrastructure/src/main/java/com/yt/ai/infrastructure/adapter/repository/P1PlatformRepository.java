package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository;
import com.yt.ai.infrastructure.dao.P1PlatformMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/** P1 平台化共享持久化仓储实现。 */
@Repository
public class P1PlatformRepository implements IP1PlatformRepository {

    private final P1PlatformMapper mapper;

    public P1PlatformRepository(P1PlatformMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void createSession(SessionRecord session, int maxSessionsPerOrg) {
        mapper.createSession(session, maxSessionsPerOrg);
    }

    @Override
    public Optional<SessionRecord> findSession(String tokenHash, long nowMs) {
        return mapper.findSession(tokenHash, nowMs);
    }

    @Override
    public void revokeSession(String tokenHash) {
        mapper.revokeSession(tokenHash);
    }

    @Override
    public int revokeSessionsForAccount(String orgId, String account) {
        return mapper.revokeSessionsForAccount(orgId, account);
    }

    @Override
    public int revokeSessionsForAccount(String orgId, String account, String authSource) {
        return mapper.revokeSessionsForAccount(orgId, account, authSource);
    }

    @Override
    public int purgeExpiredSessions(long nowMs) {
        return mapper.purgeExpiredSessions(nowMs);
    }

    @Override
    public boolean tryAcquireAs2Inbound(As2DedupRecord candidate) {
        return mapper.tryAcquireAs2Inbound(candidate);
    }

    @Override
    public Optional<As2DedupRecord> findAs2Inbound(String partnerCode, String messageId) {
        return mapper.findAs2Inbound(partnerCode, messageId);
    }

    @Override
    public void completeAs2Inbound(
            String partnerCode, String messageId, String status, String replyBlobKey, long updatedAt) {
        mapper.completeAs2Inbound(partnerCode, messageId, status, replyBlobKey, updatedAt);
    }

    @Override
    public Optional<IncidentPlaybookRecord> loadIncidentState(String orgId) {
        return mapper.loadIncidentState(orgId);
    }

    @Override
    public void saveIncidentState(IncidentPlaybookRecord record) {
        mapper.saveIncidentState(record);
    }

    @Override
    public Optional<AuthUserRecord> findUserByAccount(String orgId, String authSource, String account) {
        return mapper.findUserByAccount(orgId, authSource, account);
    }

    @Override
    public Optional<AuthUserRecord> findUserById(String orgId, String id) {
        return mapper.findUserById(orgId, id);
    }

    @Override
    public List<AuthUserRecord> listUsers(String orgId, String status) {
        return mapper.listUsers(orgId, status);
    }

    @Override
    public void insertUser(AuthUserRecord user) {
        mapper.insertUser(user);
    }

    @Override
    public void updateUserAuthState(
            String orgId, String id, int failedAttempts, long lockedUntil, Long lastLoginAt, long updatedAt) {
        mapper.updateUserAuthState(orgId, id, failedAttempts, lockedUntil, lastLoginAt, updatedAt);
    }

    @Override
    public void updateUserStatus(
            String orgId, String id, String status, String approvedBy, Long approvedAt, long updatedAt) {
        mapper.updateUserStatus(orgId, id, status, approvedBy, approvedAt, updatedAt);
    }

    @Override
    public void updateUserPassword(
            String orgId, String id, String passwordHash, boolean mustChangePassword, long updatedAt) {
        mapper.updateUserPassword(orgId, id, passwordHash, mustChangePassword, updatedAt);
    }

    @Override
    public void createInvite(AuthInviteRecord invite) {
        mapper.createInvite(invite);
    }

    @Override
    public Optional<AuthInviteRecord> findInviteByCodeHash(String orgId, String codeHash) {
        return mapper.findInviteByCodeHash(orgId, codeHash);
    }

    @Override
    public List<AuthInviteRecord> listInvites(String orgId) {
        return mapper.listInvites(orgId);
    }

    @Override
    public boolean consumeInvite(String orgId, String id, long nowMs) {
        return mapper.consumeInvite(orgId, id, nowMs);
    }
}
