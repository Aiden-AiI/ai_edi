package com.yt.ai.auth;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 登录与注册防爆破滑动窗口限流器（按 IP 与账号独立计数，有界存储防止内存膨胀）。
 */
@Component
public class AuthRateLimiter {

    private static final int MAX_BUCKETS = 10_000;

    private final Clock clock;
    private final AdminAuthSettings settings;
    private final ConcurrentMap<String, Deque<Long>> buckets = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong lastSweepAt = new java.util.concurrent.atomic.AtomicLong();

    @Autowired
    public AuthRateLimiter(AdminAuthSettings settings) {
        this(settings, Clock.systemUTC());
    }

    public AuthRateLimiter(AdminAuthSettings settings, Clock clock) {
        this.settings = settings;
        this.clock = clock;
    }

    /** 检查并记录本次认证请求；超限时返回 false。 */
    public boolean tryAcquire(String action, String clientIp, String account) {
        long now = clock.millis();
        long windowMs = Math.max(10, settings.getRateLimit().getWindowSeconds()) * 1000L;
        int ipLimit = Math.max(1, settings.getRateLimit().getMaxPerIp());
        int accountLimit = Math.max(1, settings.getRateLimit().getMaxPerAccount());

        String ipKey = "ip:" + action + ":" + normalize(clientIp);
        if (!record(ipKey, now, windowMs, ipLimit)) {
            return false;
        }
        if (account != null && !account.isBlank()) {
            String accKey = "acct:" + action + ":" + normalize(account);
            if (!record(accKey, now, windowMs, accountLimit)) {
                return false;
            }
        }
        return true;
    }

    public int retryAfterSeconds() {
        return Math.max(10, settings.getRateLimit().getWindowSeconds());
    }

    private boolean record(String key, long now, long windowMs, int limit) {
        if (buckets.size() >= MAX_BUCKETS && !buckets.containsKey(key)) {
            long prev = lastSweepAt.get();
            if (now - prev >= 1000L && lastSweepAt.compareAndSet(prev, now)) {
                evictExpired(now, windowMs);
            }
            if (buckets.size() >= MAX_BUCKETS) {
                return false;
            }
        }
        Deque<Long> timestamps = buckets.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            long cutoff = now - windowMs;
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= limit) {
                return false;
            }
            timestamps.addLast(now);
            return true;
        }
    }

    private void evictExpired(long now, long windowMs) {
        long cutoff = now - windowMs;
        buckets.entrySet().removeIf(entry -> {
            Deque<Long> q = entry.getValue();
            synchronized (q) {
                while (!q.isEmpty() && q.peekFirst() <= cutoff) {
                    q.pollFirst();
                }
                return q.isEmpty();
            }
        });
    }

    private static String normalize(String raw) {
        return raw == null ? "unknown" : raw.trim().toLowerCase(Locale.ROOT);
    }
}
