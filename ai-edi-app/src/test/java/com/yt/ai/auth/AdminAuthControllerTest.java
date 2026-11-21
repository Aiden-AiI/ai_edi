package com.yt.ai.auth;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AdminAuthControllerTest {

    /** 可控的登录端口替身。 */
    private static final class FakeProvider implements OaIdentityProvider {
        private OaAuthClient.Identity identity = new OaAuthClient.Identity("E1001", "张三");
        private RuntimeException failure;
        private String seenAccount;

        @Override
        public OaAuthClient.Identity signIn(String account, String password) {
            seenAccount = account;
            if (failure != null) throw failure;
            return identity;
        }

        @Override
        public String dingTalkClientId() { return "client-123"; }

        @Override
        public OaAuthClient.Identity signInWithDingTalk(String authCode) {
            if (!"valid-code".equals(authCode)) throw new OaAuthClient.OaRejectedException("invalid");
            return identity;
        }
    }

    private final FakeProvider provider = new FakeProvider();
    private final AdminSessionStore sessions = new AdminSessionStore(Clock.systemUTC(), Duration.ofHours(1), 100);

    private AdminAuthSettings settings(boolean enabled) {
        var settings = new AdminAuthSettings();
        settings.setEnabled(enabled);
        settings.setOaBaseUrl(enabled ? "https://oa.example" : "");
        return settings;
    }

    private MockMvc mvc(boolean enabled) {
        return MockMvcBuilders
                .standaloneSetup(new AdminAuthController(provider, sessions, settings(enabled)))
                .build();
    }

    private static String sessionCookie(MockHttpServletResponse response) {
        String header = response.getHeader("Set-Cookie");
        assertNotNull(header, "登录成功必须下发会话 Cookie");
        return header.split(";")[0].split("=", 2)[1];
    }

    @Test
    void successfulLoginIssuesHttpOnlyStrictCookie() throws Exception {
        var response = mvc(true)
                .perform(post("/api/admin/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"E1001\",\"password\":\"secret\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0000"))
                .andExpect(jsonPath("$.data.account").value("E1001"))
                .andReturn().getResponse();

        String cookie = response.getHeader("Set-Cookie");
        assertTrue(cookie.contains("HttpOnly"), cookie);
        assertTrue(cookie.contains("SameSite=Strict"), cookie);
        assertTrue(cookie.contains("Path=/"), cookie);
        assertFalse(cookie.contains("secret"), "Cookie 不得包含密码");
        assertEquals("E1001", provider.seenAccount);
    }

    @Test
    void dingTalkCodeAlsoIssuesSessionCookie() throws Exception {
        mvc(true).perform(get("/api/admin/auth/dingtalk/client-id"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value("client-123"));
        var response = mvc(true).perform(post("/api/admin/auth/dingtalk/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"authCode\":\"valid-code\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value("E1001"))
                .andReturn().getResponse();
        assertTrue(response.getHeader("Set-Cookie").contains("HttpOnly"));
    }

    @Test
    void wrongPasswordReportsLockoutRiskAndNeverLeaksWhetherAccountExists() throws Exception {
        provider.failure = new OaAuthClient.OaRejectedException("账号不存在");

        var body = mvc(true)
                .perform(post("/api/admin/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"E9999\",\"password\":\"bad\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("8001"))
                .andReturn().getResponse().getContentAsString();

        assertTrue(body.contains("5 次"), "必须提示锁定风险: " + body);
        assertFalse(body.contains("账号不存在"), "不得回显 OA 原文案，避免枚举工号: " + body);
    }

    @Test
    void lockedAccountGetsActionableMessage() throws Exception {
        provider.failure = new OaAuthClient.OaRejectedException("账号已锁定");

        var body = mvc(true)
                .perform(post("/api/admin/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"E1001\",\"password\":\"bad\"}"))
                .andReturn().getResponse().getContentAsString();

        assertTrue(body.contains("锁定"), body);
    }

    @Test
    void oaOutageIs503NotAuthFailure() throws Exception {
        provider.failure = new OaAuthClient.OaUnavailableException("connect timed out");

        mvc(true).perform(post("/api/admin/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"E1001\",\"password\":\"secret\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("8003"));
    }

    @Test
    void blankCredentialsAreRejectedBeforeCallingOa() throws Exception {
        mvc(true).perform(post("/api/admin/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"  \",\"password\":\"\"}"))
                .andExpect(jsonPath("$.code").value("0002"));
        assertNull(provider.seenAccount, "参数不合法时不应调用 OA");
    }

    @Test
    void disabledLoginExplainsWhy() throws Exception {
        mvc(false).perform(post("/api/admin/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"E1001\",\"password\":\"secret\"}"))
                .andExpect(jsonPath("$.code").value("8004"));
    }

    @Test
    void meReportsNotConfiguredSoFrontendCanSkipTheLoginGate() throws Exception {
        mvc(false).perform(get("/api/admin/auth/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("8004"));
    }

    @Test
    void meRequiresSessionAndReturnsIdentityAfterLogin() throws Exception {
        mvc(true).perform(get("/api/admin/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("8002"));

        String token = sessions.create("E1001", "张三");
        mvc(true).perform(get("/api/admin/auth/me").cookie(new Cookie(AdminAuthController.COOKIE_NAME, token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value("E1001"))
                .andExpect(jsonPath("$.data.displayName").value("张三"));
    }

    @Test
    void logoutRevokesSessionAndClearsCookie() throws Exception {
        String token = sessions.create("E1001", "张三");

        var response = mvc(true)
                .perform(post("/api/admin/auth/logout").cookie(new Cookie(AdminAuthController.COOKIE_NAME, token)))
                .andExpect(jsonPath("$.code").value("0000"))
                .andReturn().getResponse();

        assertTrue(sessions.find(token).isEmpty(), "登出后会话必须立即失效");
        assertTrue(response.getHeader("Set-Cookie").contains("Max-Age=0"), response.getHeader("Set-Cookie"));
    }
}
