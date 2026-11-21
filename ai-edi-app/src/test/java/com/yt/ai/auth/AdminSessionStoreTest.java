package com.yt.ai.auth;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class AdminSessionStoreTest {

    /** 可手动拨动的时钟。 */
    private static final class MovableClock extends Clock {
        private Instant now = Instant.parse("2026-10-23T00:00:00Z");
        void advance(Duration duration) { now = now.plus(duration); }
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final MovableClock clock = new MovableClock();

    @Test
    void createdSessionResolvesToAccount() {
        var store = new AdminSessionStore(clock, Duration.ofMinutes(60), 100);
        String token = store.create("E1001", "张三");

        var session = store.find(token).orElseThrow();
        assertEquals("E1001", session.account());
        assertEquals("张三", session.displayName());
        assertEquals(1, store.size());
    }

    @Test
    void unknownOrBlankTokenIsRejected() {
        var store = new AdminSessionStore(clock, Duration.ofMinutes(60), 100);
        assertTrue(store.find(null).isEmpty());
        assertTrue(store.find("").isEmpty());
        assertTrue(store.find("not-a-real-token").isEmpty());
    }

    @Test
    void sessionExpiresAfterTtl() {
        var store = new AdminSessionStore(clock, Duration.ofMinutes(60), 100);
        String token = store.create("E1001", "张三");

        clock.advance(Duration.ofMinutes(59));
        assertTrue(store.find(token).isPresent());

        clock.advance(Duration.ofMinutes(2));
        assertTrue(store.find(token).isEmpty());
    }

    @Test
    void revokeInvalidatesImmediately() {
        var store = new AdminSessionStore(clock, Duration.ofMinutes(60), 100);
        String token = store.create("E1001", "张三");

        store.revoke(token);

        assertTrue(store.find(token).isEmpty());
        assertEquals(0, store.size());
    }

    @Test
    void tokensAreOpaqueAndUnique() {
        var store = new AdminSessionStore(clock, Duration.ofMinutes(60), 100);
        String first = store.create("E1001", "张三");
        String second = store.create("E1001", "张三");

        assertNotEquals(first, second);
        assertTrue(first.length() >= 40, "令牌熵不足: " + first.length());
        assertFalse(first.contains("E1001"), "令牌不得包含账号信息");
    }

    @Test
    void capacityEvictsTheOldestSessionInsteadOfGrowingWithoutBound() {
        var store = new AdminSessionStore(clock, Duration.ofMinutes(600), 2);
        String first = store.create("A", "A");
        String second = store.create("B", "B");
        advanceOneSecond();
        store.create("C", "C");

        assertTrue(store.find(first).isEmpty(), "最旧的会话应被淘汰");
        assertTrue(store.find(second).isPresent());
        assertEquals(2, store.size());
    }

    private void advanceOneSecond() {
        clock.advance(Duration.ofSeconds(1));
    }
}
