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

    public record Session(String account, String displayName, Instant createdAt, Instant expiresAt, long sequence) {
        public boolean expired(Instant now) { return !now.isBefore(expiresAt); }
    }

    private final ConcurrentMap<String, Session> sessions = new ConcurrentHashMap<>();
    /** 同一毫秒内可能建多个会话，用单调序号保证"最旧"的判定确定。 */
    private final java.util.concurrent.atomic.AtomicLong sequence = new java.util.concurrent.atomic.AtomicLong();
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private final Duration ttl;
    private final int maxSessions;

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

    /** 新建会话，返回交给浏览器的原始令牌；服务端只保存其 SHA-256。 */
    public String create(String account, String displayName) {
        evictExpired();
        if (sessions.size() >= maxSessions) evictOldest();
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Instant now = clock.instant();
        sessions.put(digest(token), new Session(account, displayName, now, now.plus(ttl), sequence.incrementAndGet()));
        return token;
    }

    public Optional<Session> find(String token) {
        if (token == null || token.isBlank()) return Optional.empty();
        String key = digest(token);
        Session session = sessions.get(key);
        if (session == null) return Optional.empty();
        if (session.expired(clock.instant())) {
            sessions.remove(key);
            return Optional.empty();
        }
        return Optional.of(session);
    }

    public void revoke(String token) {
        if (token != null && !token.isBlank()) sessions.remove(digest(token));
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
