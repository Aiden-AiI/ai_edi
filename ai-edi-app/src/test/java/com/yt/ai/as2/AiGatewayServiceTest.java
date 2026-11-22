package com.yt.ai.as2;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.yt.ai.config.AiEnvironmentSettings;
import com.yt.ai.config.AiGovernanceSettings;
import com.yt.ai.config.As2Settings;
import com.yt.ai.domain.ai.model.AiCapabilitySpec;
import com.yt.ai.domain.ai.model.AiGatewayState;
import com.yt.ai.infrastructure.adapter.repository.AiUsageRepository;
import com.yt.ai.infrastructure.dao.AiUsageMapper;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

class AiGatewayServiceTest {

    @TempDir
    Path tempDir;

    private static AiUsageRepository newH2UsageRepo(String dbName) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + dbName + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        return new AiUsageRepository(new AiUsageMapper(ds, true));
    }

    private AiModelService newModelService(Path dir) {
        As2Settings as2 = new As2Settings();
        as2.setDataDir(dir.toString());
        as2.setKeystorePassword("test-keystore-password-123456");
        return new AiModelService(new ObjectMapper(), as2, new AiEnvironmentSettings(new MockEnvironment()));
    }

    @Test
    void supportsLoopbackOllamaWithoutApiKeyCachesAndTracksUsage() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        List<Boolean> sawAuthHeader = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requests.incrementAndGet();
            sawAuthHeader.add(exchange.getRequestHeaders().containsKey("Authorization"));
            byte[] body = ("{\"choices\":[{\"message\":{\"content\":\"OK_FROM_OLLAMA\"}}],"
                    + "\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":8}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            AiModelService models = newModelService(tempDir.resolve("ollama"));
            AiGovernanceSettings gov = new AiGovernanceSettings();
            gov.setDailyTokenBudget(1000L);
            models.attachGovernance(gov);
            models.save(new AiModelService.Config(
                    0,
                    true,
                    "ollama",
                    "http://127.0.0.1:" + port,
                    "/v1/chat/completions",
                    "qwen2.5:14b",
                    32768,
                    4096,
                    0.2,
                    0.9,
                    5000,
                    ""));

            AiUsageRepository usage = newH2UsageRepo("ai_gw_ollama");
            AiGatewayService gateway = new AiGatewayService(models, new AiCapabilityRegistry(gov), gov, usage);

            assertEquals(AiGatewayState.AI_ON, gateway.health().state());

            var req = new AiGatewayService.GatewayRequest(
                    AiCapabilityRegistry.CAP_INCIDENT_ANALYSIS,
                    "INCIDENT",
                    "sys",
                    "user",
                    256,
                    3000,
                    "same-evidence-hash");
            var first = gateway.invoke(req);
            assertTrue(first.isPresent());
            assertEquals("OK_FROM_OLLAMA", first.get().content());
            assertFalse(first.get().cached());
            assertEquals(List.of(Boolean.FALSE), sawAuthHeader);

            var second = gateway.invoke(req);
            assertTrue(second.isPresent());
            assertTrue(second.get().cached());
            assertEquals(1, requests.get());
            assertTrue(gateway.health().dailyTokensUsed() > 0);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void enforcesCapabilityContractsDailyBudgetAndCircuitReset() throws Exception {
        AtomicInteger statusToReturn = new AtomicInteger(500);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requests.incrementAndGet();
            int code = statusToReturn.get();
            byte[] body = (code == 200
                    ? "{\"choices\":[{\"message\":{\"content\":\"RECOVERED\"}}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}"
                    : "{\"error\":{\"message\":\"upstream boom\"}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            AiModelService models = newModelService(tempDir.resolve("circuit"));
            AiGovernanceSettings gov = new AiGovernanceSettings();
            gov.setDailyTokenBudget(1000L);
            gov.setCircuitWindowSize(3);
            gov.setCircuitFailureThreshold(2);
            gov.setCircuitCooldownSeconds(300);
            gov.setCacheTtlSeconds(0);
            models.attachGovernance(gov);
            models.save(new AiModelService.Config(
                    0,
                    true,
                    "ollama",
                    "http://127.0.0.1:" + port,
                    "/v1/chat/completions",
                    "qwen2.5:7b",
                    16384,
                    2048,
                    0.2,
                    0.9,
                    5000,
                    ""));

            AiUsageRepository usage = newH2UsageRepo("ai_gw_circuit");
            AiCapabilityRegistry registry = new AiCapabilityRegistry(gov);
            assertThrows(IllegalArgumentException.class, () ->
                    registry.register(new AiCapabilitySpec("bad.cap", "无兜底能力", "bad", "", "gate", true)));

            AiGatewayService gateway = new AiGatewayService(models, registry, gov, usage);
            var req = new AiGatewayService.GatewayRequest(
                    AiCapabilityRegistry.CAP_ACTIVITY_ANALYSIS, "ACTIVITY", "sys", "user", 128, 3000, "");

            assertTrue(gateway.invoke(req).isEmpty());
            assertEquals(AiGatewayState.AI_ON, gateway.health().state());
            assertTrue(gateway.invoke(req).isEmpty());
            assertEquals(AiGatewayState.DEGRADED, gateway.health().state());

            int beforeShortCircuit = requests.get();
            assertTrue(gateway.invoke(req).isEmpty());
            assertEquals(beforeShortCircuit, requests.get(), "DEGRADED 状态下不应继续发起远程请求");

            gateway.resetCircuit();
            assertEquals(AiGatewayState.HALF_OPEN, gateway.health().state());
            statusToReturn.set(200);
            var recovered = gateway.invoke(req);
            assertTrue(recovered.isPresent());
            assertEquals("RECOVERED", recovered.get().content());
            assertEquals(AiGatewayState.AI_ON, gateway.health().state());

            gov.setDailyTokenBudget(10L);
            assertEquals(AiGatewayState.AI_OFF, gateway.health().state());
            assertTrue(gateway.invoke(req).isEmpty());
        } finally {
            server.stop(0);
        }
    }
}
