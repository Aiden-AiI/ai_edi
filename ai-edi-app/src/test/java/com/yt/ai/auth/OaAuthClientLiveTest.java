package com.yt.ai.auth;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 对真实 OA 环境验证登录链路。
 *
 * <p>默认跳过——CI 不应依赖公司内网，也不应反复消耗账号的登录尝试。本地手动验收：
 * <pre>
 *   EDI_OA_LIVE_TEST=1 \
 *   EDI_OA_ACCOUNT=&lt;测试工号&gt; EDI_OA_PASSWORD=&lt;测试口令&gt; \
 *   mvn -pl ai-edi-app test -Dtest=OaAuthClientLiveTest -DskipFrontend=true
 * </pre>
 *
 * 只验证**成功**路径：输错口令的路径不能用真实账号去试，那会消耗 OA 的锁定次数。
 */
@EnabledIfEnvironmentVariable(named = "EDI_OA_LIVE_TEST", matches = "1")
class OaAuthClientLiveTest {

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Test
    void realAccountSignsInThroughTheSameClientUsedInProduction() {
        String baseUrl = env("EDI_OA_BASE_URL", "https://test-mrp-api.sandbox.cht-group.net");
        String account = env("EDI_OA_ACCOUNT", "");
        String password = env("EDI_OA_PASSWORD", "");
        assertFalse(account.isBlank(), "需要 EDI_OA_ACCOUNT");
        assertFalse(password.isBlank(), "需要 EDI_OA_PASSWORD");

        var client = new OaAuthClient(new ObjectMapper(), baseUrl, 5000, 15000, true);

        var identity = client.signIn(account, password);

        assertEquals(account, identity.account());
        assertFalse(identity.displayName().isBlank(), "应能从 user.nick 取到显示名");
        System.out.println("OA 实测通过: account=" + identity.account()
                + " displayName=" + identity.displayName());
    }
}