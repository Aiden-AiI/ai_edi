package com.yt.ai.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Component;

/**
 * 管理台会话。OA 只负责证明"你是谁"，这里负责"这次请求是否已登录"。
 *
 * <p>刻意选择内存实现：会话随进程重启失效（对内部管理台是可接受甚至更安全的默认），
 * 也不引入新的表结构。代价是**不能多实例部署**——这一点已写入文档，多实例化时需换成共享存储。
 */
@Component
public class AdminSessionStore {

    public record Session(
            String account,
            String displayName,
            Instant createdAt,
            Instant expiresAt,
            long sequence,
            String authSource) {
        public Session(String account, String displayName, Instant createdAt, Instant expiresAt, long sequence) {
            this(account, displayName, createdAt, expiresAt, sequence, "LOCAL");
        }
        public boolean expired(Instant now) { return !now.isBefore(expiresAt); }
    }

    private final ConcurrentMap<String, Session> sessions = new ConcurrentHashMap<>();
    /** 同一毫秒内可能建多个会话，用单调序号保证"最旧"的判定确定。 */
    private final java.util.concurrent.atomic.AtomicLong sequence = new java.util.concurrent.atomic.AtomicLong();
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private final Duration ttl;
    private final int maxSessions;
    private volatile com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository platformRepo;

    @org.springframework.beans.factory.annotation.Autowired
    public AdminSessionStore(AdminAuthSettings settings) {
        this(Clock.systemUTC(), Duration.ofMinutes(Math.max(1, settings.getSessionTtlMinutes())),
                Math.max(1, settings.getMaxSessions()));
    }

    public AdminSessionStore(Clock clock, Duration ttl, int maxSessions) {
        this.clock = clock;
        this.ttl = ttl;
        this.maxSessions = maxSessions;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void attachPlatformRepository(com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository platformRepo) {
        this.platformRepo = platformRepo;
    }

    /** 新建会话，返回交给浏览器的原始令牌；服务端只保存其 SHA-256。 */
    public String create(String account, String displayName) {
        return create(account, displayName, "LOCAL");
    }

    /** 新建带认证来源的会话，支持多实例共享。 */
    public String create(String account, String displayName, String authSource) {
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Instant now = clock.instant();
        Instant expiresAt = now.plus(ttl);
        long seq = sequence.incrementAndGet();
        String hash = digest(token);
        String cleanSource = (authSource == null || authSource.isBlank()) ? "LOCAL" : authSource.trim();
        var repo = this.platformRepo;
        if (repo != null) {
            repo.createSession(
                    new com.yt.ai.domain.platform.adapter.repository.IP1PlatformRepository.SessionRecord(
                            hash, "default", account, cleanSource,
                            displayName, now.toEpochMilli(), expiresAt.toEpochMilli(), seq),
                    maxSessions);
            return token;
        }
        evictExpired();
        if (sessions.size() >= maxSessions) evictOldest();
        sessions.put(hash, new Session(account, displayName, now, expiresAt, seq, cleanSource));
        return token;
    }

    public Optional<Session> find(String token) {
        if (token == null || token.isBlank()) return Optional.empty();
        String key = digest(token);
        var repo = this.platformRepo;
        if (repo != null) {
            return repo.findSession(key, clock.instant().toEpochMilli())
                    .map(r -> new Session(
                            r.account(),
                            r.displayName(),
                            Instant.ofEpochMilli(r.createdAt()),
                            Instant.ofEpochMilli(r.expiresAt()),
                            r.sequenceNo(),
                            r.authSource() == null || r.authSource().isBlank() ? "LOCAL" : r.authSource()));
        }
        Session session = sessions.get(key);
        if (session == null) return Optional.empty();
        if (session.expired(clock.instant())) {
            sessions.remove(key);
            return Optional.empty();
        }
        return Optional.of(session);
    }

    public void revoke(String token) {
        if (token == null || token.isBlank()) return;
        String key = digest(token);
        var repo = this.platformRepo;
        if (repo != null) {
            repo.revokeSession(key);
        }
        sessions.remove(key);
    }

    public int revokeAccount(String account) {
        return revokeAccount(account, null);
    }

    public int revokeAccount(String account, String authSource) {
        if (account == null || account.isBlank()) return 0;
        int removed = 0;
        var repo = this.platformRepo;
        if (repo != null) {
            removed += (authSource == null || authSource.isBlank())
                    ? repo.revokeSessionsForAccount("default", account)
                    : repo.revokeSessionsForAccount("default", account, authSource);
        }
        sessions.entrySet().removeIf(e -> account.equals(e.getValue().account())
                && (authSource == null || authSource.isBlank() || authSource.equals(e.getValue().authSource())));
        return removed;
    }

    public int size() {
        return sessions.size();
    }

    public Duration ttl() {
        return ttl;
    }

    private void evictExpired() {
        Instant now = clock.instant();
        sessions.entrySet().removeIf(entry -> entry.getValue().expired(now));
    }

    private void evictOldest() {
        sessions.entrySet().stream()
                .min(Comparator.comparingLong(entry -> entry.getValue().sequence()))
                .map(java.util.Map.Entry::getKey)
                .ifPresent(sessions::remove);
    }

    private static String digest(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception impossible) {
            throw new IllegalStateException("SHA-256 不可用", impossible);
        }
    }
}
