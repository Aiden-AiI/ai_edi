package com.yt.ai.auth;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OaAuthClientTest {

    private HttpServer server;
    private final Map<String, String> bodies = new ConcurrentHashMap<>();
    private final Map<String, Integer> statuses = new ConcurrentHashMap<>();
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private final List<String> signatures = new CopyOnWriteArrayList<>();
    private final List<String> requestBodies = new CopyOnWriteArrayList<>();
    private final AtomicInteger hits = new AtomicInteger();

    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            hits.incrementAndGet();
            String path = exchange.getRequestURI().getPath();
            paths.add(path);
            String signature = exchange.getRequestHeaders().getFirst("signature");
            if (signature != null) signatures.add(signature);
            String sent = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!sent.isEmpty()) requestBodies.add(sent);
            String body = bodies.getOrDefault(path, "{\"code\":0,\"datas\":null}");
            int status = statuses.getOrDefault(path, 200);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private OaAuthClient client(boolean recheck) {
        return new OaAuthClient(json, "http://127.0.0.1:" + server.getAddress().getPort(), 2000, 3000, recheck);
    }

    @Test
    void successfulSignInReturnsIdentityAndVerifiesSignature() throws Exception {
        bodies.put("/oa/signin/check",
                "{\"code\":0,\"datas\":{\"sign\":\"jwt-abc\",\"user\":{\"account\":\"E1001\",\"name\":\"张三\"}}}");
        bodies.put("/oa/api/core/signin/recheck",
                "{\"code\":0,\"datas\":{\"user\":{\"account\":\"E1001\",\"name\":\"张三\"}}}");

        var identity = client(true).signIn("E1001", "secret");

        assertEquals("E1001", identity.account());
        assertEquals("张三", identity.displayName());
        assertEquals(List.of("/oa/signin/check", "/oa/api/core/signin/recheck"), paths);
        assertEquals(List.of("jwt-abc"), signatures, "复核必须带上登录签名");

        // 实测契约：字段名是 loginpw（写成 password 会被 OA 拒绝为 code 1001），且必须加盐哈希。
        var sent = json.readTree(requestBodies.get(0));
        assertEquals("E1001", sent.path("account").asText());
        assertTrue(sent.has("loginpw"), "OA 只接受 loginpw 字段: " + requestBodies.get(0));
        assertFalse(sent.has("password"), "不得使用 password 字段名");
        assertEquals("", sent.path("xtoken").asText());
        assertEquals(OaAuthClient.loginpw(OaAuthClient.DEFAULT_CRYPT_KEY, "secret"), sent.path("loginpw").asText());
        assertFalse(requestBodies.get(0).contains("secret"), "请求体不得包含明文口令");
    }

    @Test
    void displayNamePrefersTheNickFieldUsedByOa() {
        bodies.put("/oa/signin/check",
                "{\"code\":0,\"datas\":{\"sign\":\"jwt-abc\",\"user\":{\"account\":\"YT20243154\",\"nick\":\"徐凌\",\"org\":\"信息技术研发部\"}}}");

        var identity = client(false).signIn("YT20243154", "secret");

        assertEquals("YT20243154", identity.account());
        assertEquals("徐凌", identity.displayName(), "OA 的显示名在 nick，不在 name");
    }

    @Test
    void wrongPasswordIsRejectionNotOutage() {
        bodies.put("/oa/signin/check", "{\"code\":9999,\"msg\":\"请求token异常\"}");

        var rejected = assertThrows(OaAuthClient.OaRejectedException.class,
                () -> client(true).signIn("E1001", "wrong"));
        assertTrue(rejected.getMessage().contains("token"));
    }

    @Test
    void failedLoginIsNeverRetriedBecauseOaLocksAfterFiveAttempts() {
        bodies.put("/oa/signin/check", "{\"code\":9999,\"msg\":\"账号或密码错误\"}");

        assertThrows(OaAuthClient.OaRejectedException.class, () -> client(true).signIn("E1001", "wrong"));
        assertEquals(1, hits.get(), "一次失败只能发一次请求，重试会烧掉 OA 的锁定次数");
    }

    @Test
    void recheckFailureIsTreatedAsOutageNotAsBadPassword() {
        bodies.put("/oa/signin/check", "{\"code\":0,\"datas\":{\"sign\":\"jwt-abc\",\"user\":{\"account\":\"E1001\"}}}");
        bodies.put("/oa/api/core/signin/recheck", "{\"code\":9999,\"msg\":\"请求token异常\"}");

        assertThrows(OaAuthClient.OaUnavailableException.class, () -> client(true).signIn("E1001", "secret"));
    }

    @Test
    void httpErrorStatusIsOutage() {
        statuses.put("/oa/signin/check", 500);

        assertThrows(OaAuthClient.OaUnavailableException.class, () -> client(true).signIn("E1001", "secret"));
    }

    @Test
    void unreachableHostIsOutage() {
        var offline = new OaAuthClient(json, "http://127.0.0.1:1", 1000, 1000, true);

        assertThrows(OaAuthClient.OaUnavailableException.class, () -> offline.signIn("E1001", "secret"));
    }

    @Test
    void missingSignatureIsOutage() {
        bodies.put("/oa/signin/check", "{\"code\":0,\"datas\":{\"user\":{\"account\":\"E1001\"}}}");

        assertThrows(OaAuthClient.OaUnavailableException.class, () -> client(true).signIn("E1001", "secret"));
    }

    @Test
    void recheckCanBeDisabled() {
        bodies.put("/oa/signin/check",
                "{\"code\":0,\"datas\":{\"sign\":\"jwt-abc\",\"user\":{\"account\":\"E1001\",\"name\":\"张三\"}}}");

        var identity = client(false).signIn("E1001", "secret");

        assertEquals("E1001", identity.account());
        assertEquals(List.of("/oa/signin/check"), paths);
    }

    @Test
    void baseUrlTrailingSlashDoesNotDoubleUp() {
        bodies.put("/oa/signin/check",
                "{\"code\":0,\"datas\":{\"sign\":\"jwt-abc\",\"user\":{\"account\":\"E1001\"}}}");

        var client = new OaAuthClient(json, "http://127.0.0.1:" + server.getAddress().getPort() + "/", 2000, 3000, false);
        assertEquals("E1001", client.signIn("E1001", "secret").account());
        assertEquals(List.of("/oa/signin/check"), paths);
    }
}
