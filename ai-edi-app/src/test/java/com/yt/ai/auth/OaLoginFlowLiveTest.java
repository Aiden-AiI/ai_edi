package com.yt.ai.auth;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.yt.ai.Application;
import jakarta.servlet.http.Cookie;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 服务端完整链路验收：真实 OA 登录 → 签发会话 Cookie → 用 Cookie 打通管理接口 → 无 Cookie 被拒。
 *
 * <p>默认跳过。手动执行：
 * <pre>
 *   EDI_OA_LIVE_TEST=1 EDI_OA_ACCOUNT=&lt;测试工号&gt; EDI_OA_PASSWORD=&lt;测试口令&gt; \
 *   mvn -pl ai-edi-app test -Dtest=OaLoginFlowLiveTest -DskipFrontend=true
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "EDI_OA_LIVE_TEST", matches = "1")
@SpringBootTest(classes = Application.class, properties = {
        "spring.datasource.url=jdbc:h2:mem:oa_login_flow;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "spring.sql.init.schema-locations=file:../docs/dev-ops/mysql/sql/ai_edi.sql,file:../docs/dev-ops/mysql/sql/governance.sql,file:../docs/dev-ops/mysql/sql/ops-foundation.sql",
        "logging.config=classpath:logback-test.xml",
        // 打开 OA 登录，并清掉静态令牌，确保放行只能来自会话
        "edi.auth.enabled=true",
        "edi.as2.admin-token=",
        "edi.order850.schema-init-enabled=false",
        "edi.order850.schema-guard-enabled=false"
})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class OaLoginFlowLiveTest {

    @Autowired
    MockMvc mvc;

    @DynamicPropertySource
    static void wireOa(DynamicPropertyRegistry registry) throws Exception {
        registry.add("edi.auth.oa-base-url",
                () -> System.getenv().getOrDefault("EDI_OA_BASE_URL", "https://test-mrp-api.sandbox.cht-group.net"));
        registry.add("edi.as2.data-dir", () -> {
            try {
                return Files.createTempDirectory("oa-live-as2").toString();
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    @Test
    void realLoginIssuesSessionThatActuallyOpensTheManagementApi() throws Exception {
        String account = System.getenv().getOrDefault("EDI_OA_ACCOUNT", "");
        String password = System.getenv().getOrDefault("EDI_OA_PASSWORD", "");
        assertFalse(account.isBlank(), "需要 EDI_OA_ACCOUNT");
        assertFalse(password.isBlank(), "需要 EDI_OA_PASSWORD");

        // 未登录时管理接口必须拒绝
        mvc.perform(get("/api/admin/partners")).andExpect(status().isForbidden());

        // 真实 OA 登录
        var login = mvc.perform(post("/api/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account\":\"" + account + "\",\"password\":" + quote(password) + "}"))
                .andExpect(jsonPath("$.code").value("0000"))
                .andExpect(jsonPath("$.data.account").value(account))
                .andReturn();

        String cookie = login.getResponse().getHeader("Set-Cookie");
        assertNotNull(cookie, "登录成功必须下发会话 Cookie");
        assertTrue(cookie.contains("HttpOnly"), cookie);
        String token = cookie.split(";")[0].split("=", 2)[1];

        // 会话必须真的能打通管理接口
        mvc.perform(get("/api/admin/partners").cookie(new Cookie(AdminAuthController.COOKIE_NAME, token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0000"));

        // 身份可自查，且带出 OA 的显示名
        mvc.perform(get("/api/admin/auth/me").cookie(new Cookie(AdminAuthController.COOKIE_NAME, token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value(account));

        // 伪造令牌不行
        mvc.perform(get("/api/admin/partners").cookie(new Cookie(AdminAuthController.COOKIE_NAME, "forged")))
                .andExpect(status().isForbidden());
    }

    private static String quote(String value) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(value);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
}