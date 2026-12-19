package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.runtime.AgentModelPolicyService;
import com.yt.ai.as2.runtime.AgentTrace;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiModelProviderTest {
    @TempDir Path directory;
    final ObjectMapper json = new ObjectMapper();
    HttpClient client;
    AiEvidenceRepository store;
    AiModelService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        client = mock(HttpClient.class);
        var response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("{\"model\":\"m\",\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"OK\"}}]}".getBytes(StandardCharsets.UTF_8));
        when(client.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(CompletableFuture.completedFuture(response));
        store = mock(AiEvidenceRepository.class);
        when(store.get("AGENT_MODEL_POLICY", "model-policy", AgentModelPolicyService.Settings.class)).thenReturn(new AgentModelPolicyService.Settings(1,
                Map.of("INTENT", new AgentModelPolicyService.Profile("deepseek-chat", 8192, 512, "deepseek")), List.of()));
        service = new AiModelService(json, directory.toString(), "long-test-keystore-password", "", "https://model.example", "/v1/chat/completions", "main-secret", "base", client);
        service.attachModelPolicy(new AgentModelPolicyService(store));
    }

    AiModelService.Provider deepseek(String baseUrl, String key) {
        return new AiModelService.Provider("deepseek", "DeepSeek", baseUrl, "/chat/completions", "deepseek-chat", key);
    }

    @SuppressWarnings("unchecked")
    HttpRequest lastRequest() throws Exception {
        var capture = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client, atLeastOnce()).sendAsync(capture.capture(), any(HttpResponse.BodyHandler.class));
        return capture.getValue();
    }

    @Test
    void roleBoundToProviderUsesThatEndpointAndUnboundRolesUseFirstProvider() throws Exception {
        var saved = service.saveProviders(new AiModelService.Providers(0, List.of(deepseek("https://api.deepseek.example", "ds-secret"))));
        assertTrue(saved.items().get(0).keyConfigured());
        assertFalse(json.writeValueAsString(saved).contains("ds-secret"));
        assertFalse(Files.readString(directory.resolve("ai/providers.json")).contains("ds-secret"));

        try (var trace = AgentTrace.open()) {
            AgentTrace.phase("INTENT");
            assertEquals("api.deepseek.example", java.net.URI.create(service.taskView().baseUrl()).getHost());
            assertEquals("OK", service.completeForHost("s", "p", "api.deepseek.example", 512, 10000));
            var request = lastRequest();
            assertEquals("https://api.deepseek.example/chat/completions", request.uri().toString());
            assertEquals("Bearer ds-secret", request.headers().firstValue("Authorization").orElseThrow());
            assertEquals("DeepSeek", AgentTrace.snapshot().modelCalls().get(0).provider());
        }
        try (var trace = AgentTrace.open()) {
            AgentTrace.phase("ANSWER");
            service.complete("s", "p");
            assertEquals("api.deepseek.example", lastRequest().uri().getHost());
            assertEquals("Bearer ds-secret", lastRequest().headers().firstValue("Authorization").orElseThrow());
        }
    }

    @Test
    void blankKeyIsKeptOnlyWhileTheEndpointIsUnchanged() throws Exception {
        service.saveProviders(new AiModelService.Providers(0, List.of(deepseek("https://api.deepseek.example", "ds-secret"))));
        service.saveProviders(new AiModelService.Providers(1, List.of(deepseek("https://api.deepseek.example/", ""))));
        assertThrows(IllegalArgumentException.class, () -> service.saveProviders(new AiModelService.Providers(2, List.of(deepseek("https://evil.example", "")))));
        assertThrows(IllegalStateException.class, () -> service.saveProviders(new AiModelService.Providers(0, List.of())));
    }

    @Test
    void providersInUseCannotBeDeletedAndRolesCannotNameUnknownProviders() throws Exception {
        service.saveProviders(new AiModelService.Providers(0, List.of(deepseek("https://api.deepseek.example", "ds-secret"))));
        var removal = assertThrows(IllegalArgumentException.class, () -> service.saveProviders(new AiModelService.Providers(1, List.of())));
        assertTrue(removal.getMessage().contains("INTENT"));
        var policy = new AgentModelPolicyService(store);
        policy.attachProviderCatalog(id -> id.equals("deepseek"));
        assertThrows(IllegalArgumentException.class, () -> policy.save(new AgentModelPolicyService.Settings(1,
                Map.of("ANSWER", new AgentModelPolicyService.Profile("x", 8192, 512, "missing")), List.of())));
        assertThrows(IllegalArgumentException.class, () -> service.saveProviders(new AiModelService.Providers(1,
                List.of(new AiModelService.Provider("Bad Id", "n", "https://a.example", "", "m", "k")))));
    }

    @Test
    void roleSettingsWithoutProviderStillDeserialize() throws Exception {
        var profile = json.readValue("{\"model\":\"small\",\"contextTokens\":8192,\"maxOutputTokens\":512}", AgentModelPolicyService.Profile.class);
        assertNull(profile.providerId());
        assertFalse(json.writeValueAsString(profile).contains("providerId"));
    }

    @Test
    void catalogPreservesPerModelLimitsAndMessageOverrideSelectsConfiguredModel() throws Exception {
        var models = List.of(
                new AiModelService.ModelSpec("flash", "Flash", 1_000_000, 128_000),
                new AiModelService.ModelSpec("large", "Large", 1_048_576, 384_000));
        var provider = new AiModelService.Provider("deepseek", "DeepSeek", "https://api.deepseek.example", "/chat/completions", "flash", "ds-secret", models);
        var saved = service.saveProviders(new AiModelService.Providers(0, List.of(provider)));
        assertEquals(models, saved.items().get(0).models());
        assertEquals(new AgentModelPolicyService.Profile("large", 1_048_576, 384_000, "deepseek"), service.chatProfile("deepseek", "large"));
        assertThrows(IllegalArgumentException.class, () -> service.chatProfile("deepseek", "missing"));
        try (var trace = AgentTrace.open()) {
            AgentTrace.phase("INTENT");
            AgentTrace.modelOverride(service.chatProfile("deepseek", "large"));
            var view = service.taskView();
            assertEquals("large", view.model());
            assertEquals(1_048_576, view.contextTokens());
            assertEquals(384_000, view.maxOutputTokens());
        }
    }

    @Test
    void previousWorkBuddyProviderGetsFreeChannelCapacityWithoutSwitchingModelId() throws Exception {
        when(store.get("AGENT_MODEL_POLICY", "model-policy", AgentModelPolicyService.Settings.class))
                .thenReturn(AgentModelPolicyService.Settings.EMPTY);
        var file = directory.resolve("ai/providers.json");
        Files.createDirectories(file.getParent());
        json.writeValue(file.toFile(), new AiModelService.Providers(1, List.of(
                new AiModelService.Provider("dsh-workbuddy-ai", "WorkBuddy 国际版 (DSH)", "http://127.0.0.1:18326", "/v1/chat/completions", "workbuddy-ai/deepseek-v4.1-flash", ""))));
        var saved = service.providers();
        var model = saved.items().get(0).models().get(0);
        assertEquals("workbuddy-ai/deepseek-v4.1-flash", model.id());
        assertEquals(1_000_000, model.contextTokens());
        assertEquals(128_000, model.maxOutputTokens());
        try (var trace = AgentTrace.open()) {
            AgentTrace.phase("ANSWER");
            var view = service.taskView();
            assertEquals(model.id(), view.model());
            assertEquals(1_000_000, view.contextTokens());
            assertEquals(128_000, view.maxOutputTokens());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void discoversModelsFromSavedProviderWithoutReturningItsKey() throws Exception {
        service.saveProviders(new AiModelService.Providers(0, List.of(deepseek("https://api.deepseek.example", "ds-secret"))));
        var response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn(("{\"data\":["
                + "{\"id\":\"deepseek-chat\",\"name\":\"DeepSeek Chat\",\"context_window\":65536,\"max_output_tokens\":8192},"
                + "{\"id\":\"deepseek-reasoner\"}]}").getBytes(StandardCharsets.UTF_8));
        when(client.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(CompletableFuture.completedFuture(response));

        var result = service.discoverModels("deepseek", new AiModelService.DiscoveryRequest(
                "https://api.deepseek.example", "/v1/models", ""));

        assertEquals(2, result.models().size());
        assertEquals(65536, result.models().get(0).contextTokens());
        assertNull(result.models().get(1).contextTokens());
        assertFalse(result.metadataComplete());
        var request = lastRequest();
        assertEquals("https://api.deepseek.example/v1/models", request.uri().toString());
        assertEquals("Bearer ds-secret", request.headers().firstValue("Authorization").orElseThrow());
        assertFalse(json.writeValueAsString(result).contains("ds-secret"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void discoversGatewayTokenLimitsForConfiguredModelsBeyondTheCandidateLimit() throws Exception {
        service.saveProviders(new AiModelService.Providers(0, List.of(deepseek("https://api.deepseek.example", "ds-secret"))));
        var payload = json.createObjectNode();
        var listing = payload.putArray("data");
        listing.addObject().put("id", "other/invalid-limits")
                .put("context_window", 1024).put("max_tokens", 4096.5);
        for (int i = 1; i < 64; i++) listing.addObject().put("id", "other/model-" + i);
        listing.addObject().put("id", "deepseek-chat")
                .put("contextWindow", "1000000").put("max_tokens", 128000);
        var response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn(json.writeValueAsBytes(payload));
        when(client.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(CompletableFuture.completedFuture(response));

        var result = service.discoverModels("deepseek", null);

        assertEquals(64, result.models().size());
        assertEquals(new AiModelService.DiscoveredModel("deepseek-chat", "deepseek-chat", 1000000, 128000),
                result.models().get(0));
        assertNull(result.models().get(1).contextTokens());
        assertNull(result.models().get(1).maxOutputTokens());
        assertFalse(result.metadataComplete());
    }

    @Test
    void newProviderUsesGenericBudgetEvenWhenModelMatchesLegacyRelay() throws Exception {
        when(store.get("AGENT_MODEL_POLICY", "model-policy", AgentModelPolicyService.Settings.class))
                .thenReturn(AgentModelPolicyService.Settings.EMPTY);
        String model = "workbuddy-ai/deepseek-v4.1-flash";
        var saved = service.saveProviders(new AiModelService.Providers(0, List.of(
                new AiModelService.Provider("dsh-workbuddy-ai", "网关", "http://127.0.0.1:18326/v1", "/v1/chat/completions", model, ""))));
        assertEquals(List.of(new AiModelService.ModelSpec(model, model, 32768, AiModelService.MAX_OUTPUT_AUTO)),
                saved.items().get(0).models());
    }

    @Test
    void loopbackHttpBypassAcceptsOnlyLiteralLoopbackIps() {
        assertTrue(AiModelService.isLoopbackHttpUrl("http://127.0.0.1:18899"));
        assertTrue(AiModelService.isLoopbackHttpUrl("http://[::1]:11434"));
        assertFalse(AiModelService.isLoopbackHttpUrl("http://localhost:18899"));
        assertFalse(AiModelService.isLoopbackHttpUrl("http://127.0.0.2:18899"));
        assertFalse(AiModelService.isLoopbackHttpUrl("http://example.com"));
        assertFalse(AiModelService.isLoopbackHttpUrl("https://127.0.0.1:18899"));
    }

    @Test
    void localCapacityMetadataIsScopedToConnectionAndExactCatalogUrl() throws Exception {
        mockModelListing("{\"data\":[{\"id\":\"team/chat\"}]}");
        var file = directory.resolve("ai/model-capacities/team-a.json");
        Files.createDirectories(file.getParent());
        json.writeValue(file.toFile(), Map.of(
                "endpoint", "http://127.0.0.1:12001/proxy/models",
                "generatedAt", System.currentTimeMillis(),
                "models", Map.of("team/chat", Map.of("context_window", 65536, "max_tokens", 4096))));
        var draft = new AiModelService.DiscoveryRequest("http://127.0.0.1:12001", "/proxy/models", "");
        assertEquals(List.of(new AiModelService.DiscoveredModel("team/chat", "team/chat", 65536, 4096)),
                service.discoverModels("team-a", draft).models());
        assertNull(service.discoverModels("team-b", draft).models().get(0).contextTokens());
        assertNull(service.discoverModels("team-a", new AiModelService.DiscoveryRequest(
                draft.baseUrl(), "/other/models", "")).models().get(0).contextTokens());
    }

    @Test
    void supplementsOnlyCompatibleMissingLimitsForAdvertisedDshModels() throws Exception {
        mockModelListing("""
                {"data":[
                    {"id":"trae/glm"},
                    {"id":"codearts/glm"},
                    {"id":"minimax/flash","context_window":600000},
                    {"id":"qoder/chat","max_tokens":8192},
                    {"id":"trae/small","context_window":8192},
                    {"id":"trae/complete","context_window":65536,"max_tokens":4096}
                ]}
                """);
        writeCapacitySnapshot("http://127.0.0.1:18326/v1/models", System.currentTimeMillis(), Map.of(
                "trae/glm", Map.of("context_window", 1000000, "max_tokens", 64000),
                "minimax/flash", Map.of("context_window", 1000000, "max_tokens", 128000),
                "qoder/chat", Map.of("context_window", 2048, "max_tokens", 2048),
                "trae/small", Map.of("context_window", 1000000, "max_tokens", 64000),
                "trae/complete", Map.of("context_window", 1000000, "max_tokens", 64000),
                "trae/removed", Map.of("context_window", 1000000, "max_tokens", 64000)));

        var result = service.discoverModels("dsh-workbuddy-ai", new AiModelService.DiscoveryRequest(
                "http://127.0.0.1:18326", "/v1/models", "relay-key"));

        assertEquals(List.of(
                new AiModelService.DiscoveredModel("trae/glm", "trae/glm", 1000000, 64000),
                new AiModelService.DiscoveredModel("codearts/glm", "codearts/glm", null, null),
                new AiModelService.DiscoveredModel("minimax/flash", "minimax/flash", 600000, 128000),
                new AiModelService.DiscoveredModel("qoder/chat", "qoder/chat", null, 8192),
                new AiModelService.DiscoveredModel("trae/small", "trae/small", 8192, null),
                new AiModelService.DiscoveredModel("trae/complete", "trae/complete", 65536, 4096)), result.models());
        assertFalse(result.metadataComplete());
    }

    @Test
    void ignoresExpiredAndMismatchedDshCapacitySnapshots() throws Exception {
        mockModelListing("""
                {"data":[{"id":"trae/glm"}]}
                """);
        var discovery = new AiModelService.DiscoveryRequest("http://127.0.0.1:18326", "/v1/models", "relay-key");
        var capacities = Map.of("trae/glm", Map.of("context_window", 1000000, "max_tokens", 64000));
        var expected = List.of(new AiModelService.DiscoveredModel("trae/glm", "trae/glm", null, null));
        long now = System.currentTimeMillis();

        writeCapacitySnapshot("http://127.0.0.1:18326/v1/models", now - 16 * 60 * 1000L, capacities);
        assertEquals(expected, service.discoverModels("dsh-workbuddy-ai", discovery).models());

        writeCapacitySnapshot("http://127.0.0.1:8326/v1/models", now, capacities);
        assertEquals(expected, service.discoverModels("dsh-workbuddy-ai", discovery).models());
    }

    @SuppressWarnings("unchecked")
    private void mockModelListing(String body) {
        var response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn(body.getBytes(StandardCharsets.UTF_8));
        when(client.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(CompletableFuture.completedFuture(response));
    }

    private void writeCapacitySnapshot(String endpoint, long generatedAt, Map<String, Map<String, Integer>> models) throws Exception {
        var file = directory.resolve("ai/dsh-model-capacities.json");
        Files.createDirectories(file.getParent());
        json.writeValue(file.toFile(), Map.of("endpoint", endpoint, "generatedAt", generatedAt, "models", models));
    }
}
