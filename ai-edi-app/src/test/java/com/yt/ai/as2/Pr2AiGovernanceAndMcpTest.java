package com.yt.ai.as2;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.yt.ai.config.AiEnvironmentSettings;
import com.yt.ai.config.AiGovernanceSettings;
import com.yt.ai.config.As2Settings;
import com.yt.ai.domain.governance.model.DataGovernanceModels.AiOutboundMode;
import com.yt.ai.domain.governance.model.DataGovernanceModels.DataGovernancePolicy;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.governance.AuditLogService;
import com.yt.ai.governance.DataGovernanceService;
import com.yt.ai.infrastructure.adapter.repository.AiUsageRepository;
import com.yt.ai.infrastructure.adapter.repository.AuditLogRepository;
import com.yt.ai.infrastructure.adapter.repository.DataGovernanceRepository;
import com.yt.ai.infrastructure.dao.AiUsageMapper;
import com.yt.ai.infrastructure.dao.DataGovernanceMapper;
import com.yt.ai.infrastructure.dao.GovernanceMapper;
import com.yt.ai.ops.OpsForbiddenException;
import com.yt.ai.types.enums.RbacRole;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;

class Pr2AiGovernanceAndMcpTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper json = new ObjectMapper();

    private static DataGovernanceService newGovService(JdbcDataSource ds, AiOutboundMode mode, boolean allowRaw) {
        var govMapper = new GovernanceMapper(ds, true);
        var audit = new AuditLogService(new AuditLogRepository(govMapper));
        var svc = new DataGovernanceService(
                new DataGovernanceRepository(new DataGovernanceMapper(ds, new ObjectMapper(), true)),
                audit,
                Clock.systemUTC());
        var admin = new AdminPrincipal("default", "admin", "Admin", RbacRole.ADMIN, Set.of("*"), "OA_SESSION");
        svc.save(admin, new DataGovernanceService.UpdatePolicyRequest(
                1, 90, 365, 730, mode, true, true, true, true, allowRaw, false, DataGovernancePolicy.defaultAllowedAiFields()));
        return svc;
    }

    @Test
    void localOnlyAndRedactionAreEnforcedInAiGatewayAndAiModelService() throws Exception {
        var ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:pr2_aigov_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        var dataGov = newGovService(ds, AiOutboundMode.LOCAL_ONLY, false);

        var as2 = new As2Settings();
        as2.setDataDir(tempDir.resolve("model").toString());
        as2.setKeystorePassword("test-keystore-password-123456");
        var models = new AiModelService(json, as2, new AiEnvironmentSettings(new MockEnvironment()));
        var aiSettings = new AiGovernanceSettings();
        models.attachGovernance(aiSettings);
        models.attachDataGovernance(dataGov);
        models.save(new AiModelService.Config(
                0, true, "OpenAI", "https://api.openai.com", "/v1/chat/completions", "gpt-4o", 32768, 4096, 0, 1, 10000, "sk-test-key"));

        var usageRepo = new AiUsageRepository(new AiUsageMapper(ds, true));
        var gateway = new AiGatewayService(models, new AiCapabilityRegistry(aiSettings), aiSettings, usageRepo);
        gateway.attachDataGovernance(dataGov);

        // 1. Gateway disables capability cleanly and reports AI_OFF when LOCAL_ONLY hits cloud URL
        assertFalse(gateway.isCapabilityAvailable(AiCapabilityRegistry.CAP_INCIDENT_ANALYSIS));
        assertTrue(gateway.invoke(new AiGatewayService.GatewayRequest(
                AiCapabilityRegistry.CAP_INCIDENT_ANALYSIS, "INCIDENT", "sys", "hello")).isEmpty());

        // 2. Direct AiModelService call & discoverModels must fail-closed under LOCAL_ONLY
        var ex = assertThrows(IllegalStateException.class, () -> models.complete("sys", "hello"));
        assertTrue(ex.getMessage().contains("本地模型"));
        var discEx = assertThrows(IllegalStateException.class, () -> models.discoverModels(
                "openai", new AiModelService.DiscoveryRequest("https://api.openai.com", "/v1/models", "sk-test")));
        assertTrue(discEx.getMessage().contains("本地模型"));

        // 3. Switch to REDACTED_ONLY + local mock HTTP server: gateway strips raw EDI + PII before transport
        var capturedBody = new AtomicReference<String>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] reply = "{\"choices\":[{\"message\":{\"content\":\"SAFE_OK\"}}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(reply);
            }
        });
        server.start();
        try {
            var current = dataGov.currentPolicy();
            dataGov.save(new AdminPrincipal("default", "admin", "Admin", RbacRole.ADMIN, Set.of("*"), "OA_SESSION"),
                    new DataGovernanceService.UpdatePolicyRequest(
                            current.revision(), 90, 365, 730, AiOutboundMode.REDACTED_ONLY,
                            true, true, true, true, false, false, DataGovernancePolicy.defaultAllowedAiFields()));
            models.save(new AiModelService.Config(
                    1, true, "ollama", "http://127.0.0.1:" + server.getAddress().getPort(),
                    "/v1/chat/completions", "qwen", 32768, 4096, 0, 1, 10000, ""));

            assertTrue(gateway.isCapabilityAvailable(AiCapabilityRegistry.CAP_INCIDENT_ANALYSIS));
            var reply = gateway.invoke(new AiGatewayService.GatewayRequest(
                    AiCapabilityRegistry.CAP_INCIDENT_ANALYSIS,
                    "INCIDENT",
                    "sys",
                    "Contact alice@example.com ISA*00*0000000000*00*          *ZZ*SENDER*ZZ*RECEIVER*260101*0000*U*00401*000000001*0*T*>~IEA*1*000000001~"));
            assertTrue(reply.isPresent());
            assertFalse(capturedBody.get().contains("alice@example.com"));
            assertFalse(capturedBody.get().contains("ISA*00*"));
            assertTrue(capturedBody.get().contains("[RAW_EDI_STRIPPED]"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void mappingAiControllerBlocksRawSampleUnlessAllowedAndRedactsPii() throws Exception {
        var ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:pr2_map_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        var dataGov = newGovService(ds, AiOutboundMode.REDACTED_ONLY, false);

        var orders = mock(Order850Runtime.class);
        when(orders.mapConfiguration("P1")).thenReturn(new com.yt.ai.domain.mapping.service.OrderMappingEngine.Config(
                1, List.of(), json.createObjectNode(), "lines", null, null, null, null, "JSON", null));
        when(orders.aiMappingSample(eq("P1"), any())).thenReturn(
                new Order850Runtime.AiMappingSample("<Order><Email>buyer@example.com</Email></Order>", "{}", 1));
        var models = mock(AiModelService.class);
        var controller = new MappingAiController(orders, json, models);
        controller.attachDataGovernance(dataGov);

        var file = new MockMultipartFile("file", "sample.xml", "text/xml", "<Order/>".getBytes(StandardCharsets.UTF_8));
        assertThrows(OpsForbiddenException.class,
                () -> controller.fromSample("P1", file, "{\"email\":\"buyer@example.com\"}", "", 1));
        verifyNoInteractions(models);

        // Allow raw payload -> still redacts PII before calling AI model
        var cur = dataGov.currentPolicy();
        dataGov.save(new AdminPrincipal("default", "admin", "Admin", RbacRole.ADMIN, Set.of("*"), "OA_SESSION"),
                new DataGovernanceService.UpdatePolicyRequest(
                        cur.revision(), 90, 365, 730, AiOutboundMode.REDACTED_ONLY,
                        true, true, true, true, true, false, DataGovernancePolicy.defaultAllowedAiFields()));
        var promptCap = org.mockito.ArgumentCaptor.forClass(String.class);
        when(models.complete(anyString(), promptCap.capture()))
                .thenThrow(new IllegalStateException("stop-after-capture"));
        assertThrows(IllegalStateException.class,
                () -> controller.fromSample("P1", file, "{\"email\":\"buyer@example.com\"}", "", 1));
        assertFalse(promptCap.getValue().contains("buyer@example.com"));
        assertTrue(promptCap.getValue().contains("b***@example.com"));
    }

    @Test
    void agentTokenAccountingEnforcesDailyBudgetAndMcpUsesHeaderAuthOnly() throws Exception {
        var ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:pr2_budget_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        var usageRepo = new AiUsageRepository(new AiUsageMapper(ds, true));
        var aiSettings = new AiGovernanceSettings();
        aiSettings.setDailyTokenBudget(50L);

        var as2 = new As2Settings();
        as2.setDataDir(tempDir.resolve("agent-budget").toString());
        as2.setKeystorePassword("test-keystore-password-123456");
        var models = new AiModelService(json, as2, new AiEnvironmentSettings(new MockEnvironment()));
        models.attachGovernance(aiSettings);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] reply = "{\"choices\":[{\"message\":{\"content\":\"{\\\"action\\\":\\\"final\\\",\\\"text\\\":\\\"已查询订单。\\\"}\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":35,\"completion_tokens\":25}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(reply);
            }
        });
        server.start();
        var db = PersistenceTestSupport.orderDatabase(ds, json);
        var evidence = PersistenceTestSupport.evidence(ds, json, db, tempDir.resolve("agent-ev").toString());
        var gateway = new AiGatewayService(models, new AiCapabilityRegistry(aiSettings), aiSettings, usageRepo);
        var agent = new EdiAgentService(
                evidence, models, db, mock(Order850Runtime.class),
                mock(com.yt.ai.domain.partner.service.PartnerConfigurationService.class),
                mock(OpenObserveLogService.class), mock(As2Runtime.class), json);
        agent.attachAiGateway(gateway);
        agent.attachRuntime(new AgentRuntimeService(evidence, models, json), null);

        try {
            models.save(new AiModelService.Config(
                    0, true, "ollama", "http://127.0.0.1:" + server.getAddress().getPort(),
                    "/v1/chat/completions", "qwen", 32768, 4096, 0, 1, 10000, ""));

            var conv = agent.create("");
            agent.send(conv.id(), "你好");
            long deadline = System.currentTimeMillis() + 5000;
            EdiAgentService.Message reply = null;
            while (System.currentTimeMillis() < deadline) {
                reply = agent.messages(conv.id()).stream()
                        .filter(m -> "assistant".equals(m.role()))
                        .findFirst()
                        .orElse(null);
                if (reply != null && "COMPLETED".equals(reply.status())) break;
                Thread.sleep(20);
            }
            assertNotNull(reply);
            assertEquals("COMPLETED", reply.status(), reply.text());

            // Token accounting recorded 35 + 25 = 60 >= 50 budget -> next turn degrades cleanly to AI_OFF
            assertFalse(gateway.isCapabilityAvailable(AiCapabilityRegistry.CAP_AGENT_CHAT));
            assertEquals(60L, gateway.health().dailyTokensUsed());
        } finally {
            agent.stop();
            server.stop(0);
        }

        // MCP gateway must send secret in headers (Authorization & X-API-Key), never ?api_key= in URI
        var sentRequests = new ArrayList<HttpRequest>();
        var mockClient = mock(HttpClient.class);
        var replies = new java.util.ArrayDeque<>(List.of(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2024-11-05\"}}",
                "",
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"edi_search_order_logs\",\"description\":\"logs\",\"inputSchema\":{\"type\":\"object\"}}]}}"));
        when(mockClient.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(inv -> {
            sentRequests.add(inv.getArgument(0));
            String body = replies.isEmpty() ? "" : replies.removeFirst();
            @SuppressWarnings("unchecked")
            HttpResponse<byte[]> resp = mock(HttpResponse.class);
            when(resp.statusCode()).thenReturn(200);
            when(resp.body()).thenReturn(body.getBytes(StandardCharsets.UTF_8));
            when(resp.headers()).thenReturn(HttpHeaders.of(Map.of("Mcp-Session-Id", List.of("sess-1")), (a, b) -> true));
            return CompletableFuture.completedFuture(resp);
        });

        var mcp = new McpReadToolsService(evidence, new AiSecretVault("test-keystore-password-123456"), json);
        var clientField = McpReadToolsService.class.getDeclaredField("client");
        clientField.setAccessible(true);
        clientField.set(mcp, mockClient);
        mcp.save(new McpReadToolsService.Config(0, true, "http://127.0.0.1:18091/api-gateway", "edi_test", "2024-11-05", "top-secret-key"));
        assertEquals(1, mcp.tools().size());
        assertTrue(sentRequests.stream().noneMatch(r -> r.uri().toString().contains("api_key=")));
        assertTrue(sentRequests.stream().allMatch(r ->
                "Bearer top-secret-key".equals(r.headers().firstValue("Authorization").orElse(""))
                        && "top-secret-key".equals(r.headers().firstValue("X-API-Key").orElse(""))));

        // ExternalMcpService rejects GATEWAY_QUERY by default
        assertThrows(IllegalArgumentException.class, () -> ExternalMcpService.validate(
                new ExternalMcpService.Config("ext", 0, "Ext", true, "https://mcp.example.com/mcp", "2025-06-18", "GATEWAY_QUERY", "k", List.of())));
    }
}
