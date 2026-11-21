package com.yt.ai.as2;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 管理接口访问控制：免认证路径只能是"本机 + Host 也是本机名"。 */
class AdminAccessFilterTest {

    private static final String TOKEN = "a-management-token-with-24-plus-chars";

    private MockHttpServletRequest request(String uri, String remoteAddr, String host) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setRequestURI(uri);
        request.setRemoteAddr(remoteAddr);
        if (host != null) request.addHeader("Host", host);
        return request;
    }

    private String call(AdminAccessFilter filter, MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response.getStatus() + (response.getContentAsString().isEmpty() ? "" : ":" + response.getContentAsString());
    }

    @Test
    void loopbackWithoutTokenIsAllowedOnlyForLoopbackHost() throws Exception {
        var filter = new AdminAccessFilter("");
        assertEquals("200", call(filter, request("/api/admin/partners", "127.0.0.1", "127.0.0.1:8091")));
        assertEquals("200", call(filter, request("/api/admin/partners", "127.0.0.1", "localhost:8091")));
        assertEquals("200", call(filter, request("/api/admin/partners", "127.0.0.1", "[::1]:8091")));
    }

    @Test
    void dnsRebindingHostIsRejectedEvenFromLoopback() throws Exception {
        var filter = new AdminAccessFilter("");
        String status = call(filter, request("/api/admin/partners", "127.0.0.1", "attacker.example:8091"));
        assertTrue(status.startsWith("403"), "回环地址但 Host 不是本机名必须拒绝，实际: " + status);
    }

    @Test
    void remoteAddressWithoutTokenIsRejected() throws Exception {
        var filter = new AdminAccessFilter("");
        String status = call(filter, request("/api/admin/partners", "203.0.113.9", "edi.example.com"));
        assertTrue(status.startsWith("403"), "非回环且无令牌必须拒绝，实际: " + status);
    }

    @Test
    void configuredTokenRequiresMatchingBearerEvenFromLoopback() throws Exception {
        var filter = new AdminAccessFilter(TOKEN);
        assertTrue(call(filter, request("/api/admin/partners", "127.0.0.1", "localhost:8091")).startsWith("403"));

        var authorized = request("/api/admin/partners", "127.0.0.1", "localhost:8091");
        authorized.addHeader("Authorization", "Bearer " + TOKEN);
        assertEquals("200", call(filter, authorized));

        var wrong = request("/api/admin/partners", "127.0.0.1", "localhost:8091");
        wrong.addHeader("Authorization", "Bearer " + TOKEN + "x");
        assertTrue(call(filter, wrong).startsWith("403"));
    }

    @Test
    void crossOriginRequestIsRejected() throws Exception {
        var filter = new AdminAccessFilter(TOKEN);
        var cross = request("/api/admin/partners", "127.0.0.1", "localhost:8091");
        cross.addHeader("Authorization", "Bearer " + TOKEN);
        cross.addHeader("Origin", "http://different.example");
        assertTrue(call(filter, cross).startsWith("403"));
    }

    @Test
    void nonAdminPathsAreNotFiltered() throws Exception {
        var filter = new AdminAccessFilter(TOKEN);
        assertEquals("200", call(filter, request("/api/as2/receive", "203.0.113.9", "edi.example.com")));
        assertEquals("200", call(filter, request("/readyz", "203.0.113.9", "edi.example.com")));
    }

    private static org.springframework.core.env.Environment profile(String name) {
        var environment = new org.springframework.core.env.StandardEnvironment();
        environment.setActiveProfiles(name);
        return environment;
    }

    private static com.yt.ai.config.As2Settings settings(String token) {
        var settings = new com.yt.ai.config.As2Settings();
        settings.setAdminToken(token);
        return settings;
    }

    @Test
    void productionRefusesToStartWithoutToken() {
        assertThrows(IllegalStateException.class, () -> new AdminAccessFilter(settings(""), noOa(), store(), profile("prod")));
    }

    @Test
    void productionRefusesShortTokenThatCanNeverAuthenticate() {
        assertThrows(IllegalStateException.class, () -> new AdminAccessFilter(settings("too-short"), noOa(), store(), profile("prod")));
        assertDoesNotThrow(() -> new AdminAccessFilter(settings(TOKEN), noOa(), store(), profile("prod")));
    }

    @Test
    void developmentStillStartsWithoutToken() {
        assertDoesNotThrow(() -> new AdminAccessFilter(settings(""), noOa(), store(), profile("dev")));
    }

    // ---- OA 会话通道 ----

    private static com.yt.ai.auth.AdminAuthSettings noOa() {
        return new com.yt.ai.auth.AdminAuthSettings();
    }

    private static com.yt.ai.auth.AdminSessionStore store() {
        return new com.yt.ai.auth.AdminSessionStore(java.time.Clock.systemUTC(), java.time.Duration.ofHours(1), 100);
    }

    private static AdminAccessFilter oaFilter(boolean enabled, String token,
                                              com.yt.ai.auth.AdminSessionStore store) {
        var auth = new com.yt.ai.auth.AdminAuthSettings();
        auth.setEnabled(enabled);
        auth.setOaBaseUrl(enabled ? "https://oa.example" : "");
        return new AdminAccessFilter(settings(token), auth, store, profile("prod"));
    }

    @Test
    void oaSessionCookieGrantsAccessEvenFromRemoteAddress() throws Exception {
        var store = store();
        String token = store.create("E1001", "张三");
        var authorized = request("/api/admin/partners", "203.0.113.9", "edi.example.com");
        authorized.setCookies(new jakarta.servlet.http.Cookie(
                com.yt.ai.auth.AdminAuthController.COOKIE_NAME, token));

        assertEquals("200", call(oaFilter(true, "", store), authorized));
    }

    @Test
    void oaLoginEndpointBypassesTheFilter() throws Exception {
        var filter = oaFilter(true, "", store());
        assertEquals("200", call(filter, request("/api/admin/auth/login", "203.0.113.9", "edi.example.com")));
        assertEquals("200", call(filter, request("/api/admin/auth/me", "203.0.113.9", "edi.example.com")));
    }

    @Test
    void enablingOaClosesTheLoopbackEscapeHatch() throws Exception {
        var filter = oaFilter(true, "", store());
        assertTrue(call(filter, request("/api/admin/partners", "127.0.0.1", "localhost:8091")).startsWith("403"),
                "启用 OA 后本机直连不再免认证");
    }

    @Test
    void staleSessionCookieIsRejected() throws Exception {
        var store = store();
        var stale = request("/api/admin/partners", "203.0.113.9", "edi.example.com");
        stale.setCookies(new jakarta.servlet.http.Cookie(
                com.yt.ai.auth.AdminAuthController.COOKIE_NAME, "forged-token"));

        assertTrue(call(oaFilter(true, "", store), stale).startsWith("403"));
    }

    @Test
    void productionWithOaEnabledStartsWithoutStaticToken() {
        assertDoesNotThrow(() -> oaFilter(true, "", store()));
    }

    @Test
    void productionWithoutOaOrTokenStillRefusesToStart() {
        assertThrows(IllegalStateException.class, () -> oaFilter(false, "", store()));
    }
}
