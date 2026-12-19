package com.yt.ai.auth;

import com.yt.ai.config.RbacSettings;
import com.yt.ai.domain.governance.adapter.repository.IRbacRepository;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.types.enums.RbacRole;
import com.yt.ai.domain.governance.service.RbacPolicy;
import com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository;
import com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.AuthInviteRecord;
import com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.AuthUserRecord;
import com.yt.ai.governance.RbacService;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** 独立本地账号服务（auth_source='LOCAL'，支持审批注册、邀请码、锁定与强制改密）。 */
@Service
public class LocalAuthService {

    public static final String AUTH_SOURCE_LOCAL = "LOCAL";
    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final long LOCK_DURATION_MS = 15L * 60 * 1000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final IP1PlatformRepository repo;
    private final AdminSessionStore sessions;
    private final RbacService rbac;
    private volatile RbacSettings rbacSettings;
    private volatile IRbacRepository rbacRepository;

    @Autowired
    public LocalAuthService(IP1PlatformRepository repo, AdminSessionStore sessions, RbacService rbac) {
        this.repo = repo;
        this.sessions = sessions;
        this.rbac = rbac;
    }

    @Autowired(required = false)
    public void attachRbacGuard(RbacSettings rbacSettings, IRbacRepository rbacRepository) {
        this.rbacSettings = rbacSettings;
        this.rbacRepository = rbacRepository;
    }

    private void assertAccountNotReservedForExternalAuth(String cleanAccount) {
        if (rbacSettings != null && rbacSettings.bootstrapAdminSet().stream()
                .anyMatch(admin -> admin.equalsIgnoreCase(cleanAccount))) {
            throw new IllegalArgumentException("该账号保留给统一身份管理员，不能注册为本地账号");
        }
        if (rbacRepository != null && rbacRepository.find(RbacModels.DEFAULT_ORG_ID, cleanAccount).isPresent()) {
            throw new IllegalArgumentException("该账号已在角色权限体系中登记，不能注册冲突的本地账号");
        }
    }

    public AuthUserRecord register(String account, String password, String displayName, String email) {
        String cleanAccount = normalizeAccount(account);
        assertAccountNotReservedForExternalAuth(cleanAccount);
        if (repo.findUserByAccount(RbacModels.DEFAULT_ORG_ID, AUTH_SOURCE_LOCAL, cleanAccount).isPresent()) {
            throw new IllegalArgumentException("账号已存在");
        }
        String hash = PasswordHasher.hash(password);
        long now = System.currentTimeMillis();
        AuthUserRecord user = new AuthUserRecord(
                UUID.randomUUID().toString(),
                RbacModels.DEFAULT_ORG_ID,
                cleanAccount,
                AUTH_SOURCE_LOCAL,
                cleanDisplay(displayName, cleanAccount),
                email == null ? "" : email.trim(),
                hash,
                "PENDING",
                false,
                0,
                0L,
                "",
                null,
                null,
                now,
                now);
        repo.insertUser(user);
        return sanitize(user);
    }

    public AuthUserRecord registerWithInvite(
            String account, String password, String displayName, String email, String inviteCode) {
        String cleanAccount = normalizeAccount(account);
        assertAccountNotReservedForExternalAuth(cleanAccount);
        if (inviteCode == null || inviteCode.isBlank()) {
            throw new IllegalArgumentException("请填写邀请码");
        }
        if (repo.findUserByAccount(RbacModels.DEFAULT_ORG_ID, AUTH_SOURCE_LOCAL, cleanAccount).isPresent()) {
            throw new IllegalArgumentException("账号已存在");
        }
        long now = System.currentTimeMillis();
        AuthInviteRecord invite = repo.findInviteByCodeHash(
                        RbacModels.DEFAULT_ORG_ID, PasswordHasher.sha256Hex(inviteCode.trim()))
                .orElseThrow(() -> new IllegalArgumentException("邀请码无效或已过期"));
        if (invite.expiresAt() <= now || invite.usedCount() >= invite.maxUses()) {
            throw new IllegalArgumentException("邀请码无效或已用尽");
        }
        String hash = PasswordHasher.hash(password);
        if (!repo.consumeInvite(RbacModels.DEFAULT_ORG_ID, invite.id(), now)) {
            throw new IllegalArgumentException("邀请码已被使用或已过期");
        }
        AuthUserRecord user = new AuthUserRecord(
                UUID.randomUUID().toString(),
                RbacModels.DEFAULT_ORG_ID,
                cleanAccount,
                AUTH_SOURCE_LOCAL,
                cleanDisplay(displayName, cleanAccount),
                email == null ? "" : email.trim(),
                hash,
                "ACTIVE",
                false,
                0,
                0L,
                "INVITE:" + invite.createdBy(),
                now,
                null,
                now,
                now);
        repo.insertUser(user);
        RbacRole role = RbacRole.valueOf(invite.presetRole().toUpperCase(Locale.ROOT));
        List<String> scopes = List.of(invite.partnerScopes().split(","));
        rbac.saveBinding(cleanAccount, role, scopes, "INVITE:" + invite.createdBy());
        return sanitize(user);
    }

    public AuthUserRecord login(String account, String password) {
        String cleanAccount = normalizeAccount(account);
        AuthUserRecord user = repo.findUserByAccount(RbacModels.DEFAULT_ORG_ID, AUTH_SOURCE_LOCAL, cleanAccount)
                .orElseThrow(() -> new IllegalArgumentException("账号或密码错误"));
        if ("PENDING".equals(user.status())) {
            throw new IllegalArgumentException("账号尚待管理员审批");
        }
        if (!"ACTIVE".equals(user.status())) {
            throw new IllegalArgumentException("账号已停用或被拒绝");
        }
        long now = System.currentTimeMillis();
        if (user.lockedUntil() > now) {
            throw new IllegalArgumentException("账号已临时锁定，请稍后再试");
        }
        if (!PasswordHasher.verify(password, user.passwordHash())) {
            int fails = user.failedAttempts() + 1;
            long lockUntil = fails >= MAX_FAILED_ATTEMPTS ? now + LOCK_DURATION_MS : 0L;
            repo.updateUserAuthState(RbacModels.DEFAULT_ORG_ID, user.id(), fails, lockUntil, user.lastLoginAt(), now);
            throw new IllegalArgumentException(lockUntil > 0
                    ? "连续输错 5 次，账号已锁定 15 分钟"
                    : "账号或密码错误");
        }
        repo.updateUserAuthState(RbacModels.DEFAULT_ORG_ID, user.id(), 0, 0L, now, now);
        return sanitize(user);
    }

    public void changePassword(String account, String oldPassword, String newPassword) {
        AuthUserRecord user = repo.findUserByAccount(RbacModels.DEFAULT_ORG_ID, AUTH_SOURCE_LOCAL, normalizeAccount(account))
                .orElseThrow(() -> new IllegalArgumentException("账号不存在"));
        if (!PasswordHasher.verify(oldPassword, user.passwordHash())) {
            throw new IllegalArgumentException("原密码错误");
        }
        String newHash = PasswordHasher.hash(newPassword);
        repo.updateUserPassword(RbacModels.DEFAULT_ORG_ID, user.id(), newHash, false, System.currentTimeMillis());
    }

    public List<AuthUserRecord> listUsers(String status) {
        return repo.listUsers(RbacModels.DEFAULT_ORG_ID, status).stream().map(LocalAuthService::sanitize).toList();
    }

    public void approveUser(String userId, String actor, RbacRole role, List<String> partnerScopes) {
        AuthUserRecord user = repo.findUserById(RbacModels.DEFAULT_ORG_ID, userId)
                .orElseThrow(() -> new IllegalArgumentException("账号不存在"));
        if (!AUTH_SOURCE_LOCAL.equals(user.authSource())) {
            throw new IllegalArgumentException("仅本地账号可在此审批");
        }
        long now = System.currentTimeMillis();
        repo.updateUserStatus(RbacModels.DEFAULT_ORG_ID, userId, "ACTIVE", actor, now, now);
        rbac.saveBinding(user.account(), role == null ? RbacRole.OPERATOR : role, partnerScopes, actor);
    }

    public void updateUserStatus(String userId, String status, String actor) {
        String s = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        if (!List.of("ACTIVE", "DISABLED", "REJECTED").contains(s)) {
            throw new IllegalArgumentException("无效账号状态: " + status);
        }
        AuthUserRecord user = repo.findUserById(RbacModels.DEFAULT_ORG_ID, userId)
                .orElseThrow(() -> new IllegalArgumentException("账号不存在"));
        long now = System.currentTimeMillis();
        repo.updateUserStatus(RbacModels.DEFAULT_ORG_ID, userId, s, actor, now, now);
        if (!"ACTIVE".equals(s)) {
            sessions.revokeAccount(user.account(), AUTH_SOURCE_LOCAL);
        }
    }

    public void resetPassword(String userId, String temporaryPassword) {
        AuthUserRecord user = repo.findUserById(RbacModels.DEFAULT_ORG_ID, userId)
                .orElseThrow(() -> new IllegalArgumentException("账号不存在"));
        String hash = PasswordHasher.hash(temporaryPassword);
        repo.updateUserPassword(RbacModels.DEFAULT_ORG_ID, userId, hash, true, System.currentTimeMillis());
        sessions.revokeAccount(user.account(), AUTH_SOURCE_LOCAL);
    }

    public record CreatedInvite(AuthInviteRecord invite, String rawCode) {}

    public CreatedInvite createInvite(RbacRole role, List<String> partnerScopes, int maxUses, int ttlHours, String actor) {
        byte[] raw = new byte[12];
        RANDOM.nextBytes(raw);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        long now = System.currentTimeMillis();
        long expiresAt = now + Math.max(1, ttlHours) * 3600_000L;
        String scopeCol = RbacPolicy.formatScopeColumn(partnerScopes);
        AuthInviteRecord rec = new AuthInviteRecord(
                UUID.randomUUID().toString(),
                RbacModels.DEFAULT_ORG_ID,
                PasswordHasher.sha256Hex(code),
                (role == null ? RbacRole.OPERATOR : role).name(),
                scopeCol,
                Math.max(1, maxUses),
                0,
                expiresAt,
                actor,
                now);
        repo.createInvite(rec);
        return new CreatedInvite(rec, code);
    }

    public List<AuthInviteRecord> listInvites() {
        return repo.listInvites(RbacModels.DEFAULT_ORG_ID);
    }

    public boolean mustChangePassword(String account) {
        if (account == null || account.isBlank()) return false;
        String clean = account.trim().toLowerCase(Locale.ROOT);
        if (!clean.matches("[a-z0-9._@-]{3,64}")) return false;
        return repo.findUserByAccount(RbacModels.DEFAULT_ORG_ID, AUTH_SOURCE_LOCAL, clean)
                .map(AuthUserRecord::mustChangePassword)
                .orElse(false);
    }

    private static String normalizeAccount(String account) {
        String clean = account == null ? "" : account.trim().toLowerCase(Locale.ROOT);
        if (!clean.matches("[a-z0-9._@-]{3,64}")) {
            throw new IllegalArgumentException("账号须为 3-64 位字母、数字或 . _ @ -");
        }
        return clean;
    }

    private static String cleanDisplay(String displayName, String fallback) {
        String d = displayName == null ? "" : displayName.trim();
        return d.isEmpty() ? fallback : d;
    }

    private static AuthUserRecord sanitize(AuthUserRecord u) {
        return new AuthUserRecord(
                u.id(), u.orgId(), u.account(), u.authSource(), u.displayName(), u.email(),
                "", u.status(), u.mustChangePassword(), u.failedAttempts(), u.lockedUntil(),
                u.approvedBy(), u.approvedAt(), u.lastLoginAt(), u.createdAt(), u.updatedAt());
    }
}
