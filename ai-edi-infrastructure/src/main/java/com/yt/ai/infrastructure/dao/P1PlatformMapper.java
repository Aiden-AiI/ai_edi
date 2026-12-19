package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.As2DedupRecord;
import com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.AuthInviteRecord;
import com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.AuthUserRecord;
import com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.IncidentPlaybookRecord;
import com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.SessionRecord;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** P1 平台化共享持久化 JDBC Mapper：会话、AS2 入站去重、AI Playbook 与本地账号/邀请码。 */
public class P1PlatformMapper {

    private final JdbcTemplate jdbc;

    public P1PlatformMapper(DataSource source, boolean initialize) {
        this.jdbc = new JdbcTemplate(source);
        if (initialize) {
            try (var stream = getClass().getResourceAsStream("/db/p1-platform.sql")) {
                if (stream == null) {
                    throw new IllegalStateException("Missing p1-platform schema");
                }
                for (String statement : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!statement.isBlank()) {
                        jdbc.execute(statement);
                    }
                }
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to initialize p1-platform schema", ex);
            }
        }
    }

    // ---- Session ----

    public void createSession(SessionRecord s, int maxSessionsPerOrg) {
        jdbc.update("DELETE FROM edi_auth_session WHERE expires_at <= ?", s.createdAt());
        if (maxSessionsPerOrg > 0) {
            List<String> existing = jdbc.queryForList(
                    "SELECT token_hash FROM edi_auth_session WHERE org_id=? ORDER BY created_at ASC, token_hash ASC",
                    String.class,
                    s.orgId());
            int overflow = existing.size() - maxSessionsPerOrg + 1;
            for (int i = 0; i < overflow && i < existing.size(); i++) {
                jdbc.update("DELETE FROM edi_auth_session WHERE token_hash=?", existing.get(i));
            }
        }
        jdbc.update(
                "INSERT INTO edi_auth_session (token_hash, org_id, account, auth_source, display_name, created_at, expires_at, sequence_no) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                s.tokenHash(),
                s.orgId(),
                s.account(),
                s.authSource(),
                s.displayName(),
                s.createdAt(),
                s.expiresAt(),
                s.sequenceNo());
    }

    public Optional<SessionRecord> findSession(String tokenHash, long nowMs) {
        List<SessionRecord> rows = jdbc.query(
                "SELECT * FROM edi_auth_session WHERE token_hash=?",
                this::mapSession,
                tokenHash);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        SessionRecord found = rows.get(0);
        if (found.expiresAt() <= nowMs) {
            jdbc.update("DELETE FROM edi_auth_session WHERE token_hash=?", tokenHash);
            return Optional.empty();
        }
        return Optional.of(found);
    }

    public void revokeSession(String tokenHash) {
        jdbc.update("DELETE FROM edi_auth_session WHERE token_hash=?", tokenHash);
    }

    public int revokeSessionsForAccount(String orgId, String account) {
        return jdbc.update(
                "DELETE FROM edi_auth_session WHERE org_id=? AND account=?",
                orgId,
                account);
    }

    public int revokeSessionsForAccount(String orgId, String account, String authSource) {
        return jdbc.update(
                "DELETE FROM edi_auth_session WHERE org_id=? AND account=? AND auth_source=?",
                orgId,
                account,
                authSource);
    }

    public int purgeExpiredSessions(long nowMs) {
        return jdbc.update("DELETE FROM edi_auth_session WHERE expires_at <= ?", nowMs);
    }

    // ---- AS2 Inbound Dedup ----

    public boolean tryAcquireAs2Inbound(As2DedupRecord r) {
        try {
            jdbc.update(
                    "INSERT INTO edi_as2_inbound_dedup (partner_code, message_id, event_id, payload_hash, status, reply_blob_key, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    r.partnerCode(),
                    r.messageId(),
                    r.eventId(),
                    r.payloadHash(),
                    r.status(),
                    r.replyBlobKey() == null ? "" : r.replyBlobKey(),
                    r.createdAt(),
                    r.updatedAt());
            return true;
        } catch (DuplicateKeyException dup) {
            return false;
        }
    }

    public Optional<As2DedupRecord> findAs2Inbound(String partnerCode, String messageId) {
        List<As2DedupRecord> rows = jdbc.query(
                "SELECT * FROM edi_as2_inbound_dedup WHERE partner_code=? AND message_id=?",
                this::mapAs2Dedup,
                partnerCode,
                messageId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public void completeAs2Inbound(String partnerCode, String messageId, String status, String replyBlobKey, long updatedAt) {
        jdbc.update(
                "UPDATE edi_as2_inbound_dedup SET status=?, reply_blob_key=?, updated_at=? WHERE partner_code=? AND message_id=?",
                status,
                replyBlobKey == null ? "" : replyBlobKey,
                updatedAt,
                partnerCode,
                messageId);
    }

    // ---- AI Incident Playbooks ----

    public Optional<IncidentPlaybookRecord> loadIncidentState(String orgId) {
        List<IncidentPlaybookRecord> rows = jdbc.query(
                "SELECT * FROM edi_ai_incident_playbook WHERE org_id=? ORDER BY updated_at DESC",
                this::mapPlaybook,
                orgId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public void saveIncidentState(IncidentPlaybookRecord r) {
        int updated = jdbc.update(
                "UPDATE edi_ai_incident_playbook SET org_id=?, automatic=?, playbooks_json=?, updated_at=? WHERE id=?",
                r.orgId(),
                r.automatic(),
                r.playbooksJson(),
                r.updatedAt(),
                r.id());
        if (updated == 0) {
            try {
                jdbc.update(
                        "INSERT INTO edi_ai_incident_playbook (id, org_id, automatic, playbooks_json, updated_at) VALUES (?, ?, ?, ?, ?)",
                        r.id(),
                        r.orgId(),
                        r.automatic(),
                        r.playbooksJson(),
                        r.updatedAt());
            } catch (DuplicateKeyException ignored) {
                jdbc.update(
                        "UPDATE edi_ai_incident_playbook SET org_id=?, automatic=?, playbooks_json=?, updated_at=? WHERE id=?",
                        r.orgId(),
                        r.automatic(),
                        r.playbooksJson(),
                        r.updatedAt(),
                        r.id());
            }
        }
    }

    // ---- Local Auth Users & Invites ----

    public Optional<AuthUserRecord> findUserByAccount(String orgId, String authSource, String account) {
        List<AuthUserRecord> rows = jdbc.query(
                "SELECT * FROM edi_auth_user WHERE org_id=? AND auth_source=? AND account=?",
                this::mapUser,
                orgId,
                authSource,
                account);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Optional<AuthUserRecord> findUserById(String orgId, String id) {
        List<AuthUserRecord> rows = jdbc.query(
                "SELECT * FROM edi_auth_user WHERE org_id=? AND id=?",
                this::mapUser,
                orgId,
                id);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public List<AuthUserRecord> listUsers(String orgId, String status) {
        if (status == null || status.isBlank()) {
            return jdbc.query(
                    "SELECT * FROM edi_auth_user WHERE org_id=? ORDER BY updated_at DESC",
                    this::mapUser,
                    orgId);
        }
        return jdbc.query(
                "SELECT * FROM edi_auth_user WHERE org_id=? AND status=? ORDER BY updated_at DESC",
                this::mapUser,
                orgId,
                status);
    }

    public void insertUser(AuthUserRecord u) {
        jdbc.update(
                "INSERT INTO edi_auth_user (id, org_id, account, auth_source, display_name, email, password_hash, status, "
                        + "must_change_password, failed_attempts, locked_until, approved_by, approved_at, last_login_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                u.id(),
                u.orgId(),
                u.account(),
                u.authSource(),
                u.displayName(),
                u.email() == null ? "" : u.email(),
                u.passwordHash() == null ? "" : u.passwordHash(),
                u.status(),
                u.mustChangePassword(),
                u.failedAttempts(),
                u.lockedUntil(),
                u.approvedBy() == null ? "" : u.approvedBy(),
                u.approvedAt(),
                u.lastLoginAt(),
                u.createdAt(),
                u.updatedAt());
    }

    public void updateUserAuthState(
            String orgId, String id, int failedAttempts, long lockedUntil, Long lastLoginAt, long updatedAt) {
        jdbc.update(
                "UPDATE edi_auth_user SET failed_attempts=?, locked_until=?, last_login_at=?, updated_at=? WHERE org_id=? AND id=?",
                failedAttempts,
                lockedUntil,
                lastLoginAt,
                updatedAt,
                orgId,
                id);
    }

    public void updateUserStatus(
            String orgId, String id, String status, String approvedBy, Long approvedAt, long updatedAt) {
        jdbc.update(
                "UPDATE edi_auth_user SET status=?, approved_by=?, approved_at=?, updated_at=? WHERE org_id=? AND id=?",
                status,
                approvedBy == null ? "" : approvedBy,
                approvedAt,
                updatedAt,
                orgId,
                id);
    }

    public void updateUserPassword(
            String orgId, String id, String passwordHash, boolean mustChangePassword, long updatedAt) {
        jdbc.update(
                "UPDATE edi_auth_user SET password_hash=?, must_change_password=?, failed_attempts=0, locked_until=0, updated_at=? WHERE org_id=? AND id=?",
                passwordHash,
                mustChangePassword,
                updatedAt,
                orgId,
                id);
    }

    public void createInvite(AuthInviteRecord inv) {
        jdbc.update(
                "INSERT INTO edi_auth_invite (id, org_id, code_hash, preset_role, partner_scopes, max_uses, used_count, expires_at, created_by, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                inv.id(),
                inv.orgId(),
                inv.codeHash(),
                inv.presetRole(),
                inv.partnerScopes(),
                inv.maxUses(),
                inv.usedCount(),
                inv.expiresAt(),
                inv.createdBy(),
                inv.createdAt());
    }

    public Optional<AuthInviteRecord> findInviteByCodeHash(String orgId, String codeHash) {
        List<AuthInviteRecord> rows = jdbc.query(
                "SELECT * FROM edi_auth_invite WHERE org_id=? AND code_hash=?",
                this::mapInvite,
                orgId,
                codeHash);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public List<AuthInviteRecord> listInvites(String orgId) {
        return jdbc.query(
                "SELECT * FROM edi_auth_invite WHERE org_id=? ORDER BY created_at DESC",
                this::mapInvite,
                orgId);
    }

    public boolean consumeInvite(String orgId, String id, long nowMs) {
        int rows = jdbc.update(
                "UPDATE edi_auth_invite SET used_count = used_count + 1 WHERE org_id=? AND id=? AND used_count < max_uses AND expires_at > ?",
                orgId,
                id,
                nowMs);
        return rows > 0;
    }

    private SessionRecord mapSession(ResultSet rs, int rowNum) throws SQLException {
        return new SessionRecord(
                rs.getString("token_hash"),
                rs.getString("org_id"),
                rs.getString("account"),
                rs.getString("auth_source"),
                rs.getString("display_name"),
                rs.getLong("created_at"),
                rs.getLong("expires_at"),
                rs.getLong("sequence_no"));
    }

    private As2DedupRecord mapAs2Dedup(ResultSet rs, int rowNum) throws SQLException {
        return new As2DedupRecord(
                rs.getString("partner_code"),
                rs.getString("message_id"),
                rs.getString("event_id"),
                rs.getString("payload_hash"),
                rs.getString("status"),
                rs.getString("reply_blob_key"),
                rs.getLong("created_at"),
                rs.getLong("updated_at"));
    }

    private IncidentPlaybookRecord mapPlaybook(ResultSet rs, int rowNum) throws SQLException {
        return new IncidentPlaybookRecord(
                rs.getString("id"),
                rs.getString("org_id"),
                rs.getBoolean("automatic"),
                rs.getString("playbooks_json"),
                rs.getLong("updated_at"));
    }

    private AuthUserRecord mapUser(ResultSet rs, int rowNum) throws SQLException {
        long approvedAt = rs.getLong("approved_at");
        Long approvedObj = rs.wasNull() ? null : approvedAt;
        long lastLoginAt = rs.getLong("last_login_at");
        Long lastLoginObj = rs.wasNull() ? null : lastLoginAt;
        return new AuthUserRecord(
                rs.getString("id"),
                rs.getString("org_id"),
                rs.getString("account"),
                rs.getString("auth_source"),
                rs.getString("display_name"),
                rs.getString("email"),
                rs.getString("password_hash"),
                rs.getString("status"),
                rs.getBoolean("must_change_password"),
                rs.getInt("failed_attempts"),
                rs.getLong("locked_until"),
                rs.getString("approved_by"),
                approvedObj,
                lastLoginObj,
                rs.getLong("created_at"),
                rs.getLong("updated_at"));
    }

    private AuthInviteRecord mapInvite(ResultSet rs, int rowNum) throws SQLException {
        return new AuthInviteRecord(
                rs.getString("id"),
                rs.getString("org_id"),
                rs.getString("code_hash"),
                rs.getString("preset_role"),
                rs.getString("partner_scopes"),
                rs.getInt("max_uses"),
                rs.getInt("used_count"),
                rs.getLong("expires_at"),
                rs.getString("created_by"),
                rs.getLong("created_at"));
    }
}
