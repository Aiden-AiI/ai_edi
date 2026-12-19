package com.yt.ai.as2;

import com.fasterxml.jackson.databind.*;
import org.springframework.stereotype.Service;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

@Service
public class McpReadToolsService {

    public record Config(int revision, boolean enabled, String baseUrl, String gatewayId, String protocolVersion, String secret) {
    }

    public record View(int revision, boolean enabled, String baseUrl, String gatewayId, String protocolVersion, boolean secretConfigured) {
    }

    public record Tool(String name, String description, JsonNode schema, boolean allowed) {
    }

    private static final Set<String> ALLOWED = Set.of("edi_search_order", "edi_search_order_logs");

    private final AiEvidenceRepository store;

    private final AiSecretVault vault;

    private final ObjectMapper json;

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();

    private final Semaphore slots = new Semaphore(2);

    public McpReadToolsService(AiEvidenceRepository store, AiSecretVault vault, ObjectMapper json) {
        this.store = store;
        this.vault = vault;
        this.json = json;
    }

    private Config config() {
        var c = store.get("CONNECTOR", "mcp", Config.class);
        return c == null ? new Config(0, false, "http://127.0.0.1:18091/api-gateway", "edi_test", "2024-11-05", "") : c;
    }

    public View view() {
        var c = config();
        return new View(c.revision(), c.enabled(), c.baseUrl(), c.gatewayId(), c.protocolVersion(), !c.secret().isBlank());
    }

    public synchronized View save(Config c) {
        validate(c);
        var old = config();
        if (old.revision() != c.revision())
            throw new IllegalStateException("MCP配置已变化，请刷新");
        boolean same = old.baseUrl().equals(c.baseUrl()) && old.gatewayId().equals(c.gatewayId());
        String key = c.secret() == null || c.secret().isBlank() ? same ? old.secret() : "" : vault.seal(c.secret());
        if (c.enabled() && key.isBlank())
            throw new IllegalArgumentException("启用网关需要有效凭据");
        store.put("CONNECTOR", "mcp", "", new Config(old.revision() + 1, c.enabled(), c.baseUrl().replaceAll("/+$", ""), c.gatewayId(), c.protocolVersion(), key));
        return view();
    }

    static void validate(Config c) {
        var uri = URI.create(c.baseUrl());
        boolean loopback = Set.of("127.0.0.1", "localhost", "[::1]").contains(Objects.toString(uri.getHost(), ""));
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null || !("https".equals(uri.getScheme()) || loopback && "http".equals(uri.getScheme())))
            throw new IllegalArgumentException("网关需使用HTTPS，HTTP仅限本机联调");
        com.yt.ai.domain.security.OutboundUrlGuard.validateAtSave(c.baseUrl(), loopback);
        if (!c.gatewayId().matches("[a-zA-Z0-9_-]{1,64}") || !c.protocolVersion().matches("20[0-9]{2}-[0-9]{2}-[0-9]{2}"))
            throw new IllegalArgumentException("网关ID或协议版本无效");
        if (c.secret() != null && (c.secret().length() > 4096 || c.secret().chars().anyMatch(x -> x < 32)))
            throw new IllegalArgumentException("网关凭据无效");
    }

    private String endpoint(Config c) {
        return c.baseUrl() + "/" + c.gatewayId() + "/mcp";
    }

    private record Reply(JsonNode body, String session) {
    }

    private Reply rpc(Config c, String session, String method, Object params, long id) throws Exception {
        URI targetUri = URI.create(endpoint(c));
        com.yt.ai.domain.security.OutboundUrlGuard.validateBeforeConnect(targetUri, true);
        var payload = new LinkedHashMap<String, Object>();
        payload.put("jsonrpc", "2.0");
        payload.put("method", method);
        if (id > 0)
            payload.put("id", id);
        if (params != null)
            payload.put("params", params);
        var builder = HttpRequest.newBuilder(targetUri)
                .timeout(Duration.ofSeconds(12))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .header("MCP-Protocol-Version", c.protocolVersion())
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        attachAuthHeaders(c, builder);
        if (!session.isBlank())
            builder.header("Mcp-Session-Id", session);
        var pending = client.sendAsync(builder.build(), info -> new OpenObserveLogService.LimitedBody(1024 * 1024));
        HttpResponse<byte[]> response;
        try {
            response = pending.get(14, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw ex;
        } catch (Exception ex) {
            pending.cancel(true);
            throw new IllegalStateException("MCP网关连接失败或超时");
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new IllegalStateException("MCP网关 HTTP " + response.statusCode());
        JsonNode node = response.body().length == 0 ? json.createObjectNode() : json.readTree(response.body());
        if (node.has("error"))
            throw new IllegalStateException("MCP请求被拒绝，请检查凭据、工具及协议版本");
        return new Reply(node, response.headers().firstValue("Mcp-Session-Id").orElse(session));
    }

    private String initialize(Config c) throws Exception {
        var r = rpc(c, "", "initialize", Map.of("protocolVersion", c.protocolVersion(), "capabilities", Map.of(), "clientInfo", Map.of("name", "edi-read-tools", "version", "1.0")), 1);
        if (r.session().isBlank())
            throw new IllegalStateException("网关未返回会话ID");
        rpc(c, r.session(), "notifications/initialized", Map.of(), 0);
        return r.session();
    }

    private void close(Config c, String session) {
        if (session.isBlank())
            return;
        try {
            var builder = HttpRequest.newBuilder(URI.create(endpoint(c)))
                    .timeout(Duration.ofSeconds(2))
                    .header("Mcp-Session-Id", session)
                    .DELETE();
            attachAuthHeaders(c, builder);
            client.sendAsync(builder.build(), HttpResponse.BodyHandlers.discarding()).get(3, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
    }

    private void attachAuthHeaders(Config c, HttpRequest.Builder builder) {
        if (c.secret() == null || c.secret().isBlank()) {
            return;
        }
        String key = vault.open(c.secret());
        if (!key.isBlank()) {
            builder.header("Authorization", "Bearer " + key);
            builder.header("X-API-Key", key);
        }
    }

    public List<Tool> tools() throws Exception {
        var c = ready();
        if (!slots.tryAcquire())
            throw new IllegalStateException("MCP查询并发已满");
        String session = "";
        try {
            session = initialize(c);
            return readTools(rpc(c, session, "tools/list", Map.of(), 2).body());
        } finally {
            close(c, session);
            slots.release();
        }
    }

    static List<Tool> readTools(JsonNode body) {
        var tools = new ArrayList<Tool>();
        for (var n : body.path("result").path("tools")) tools.add(new Tool(n.path("name").asText(), n.path("description").asText(), n.path("inputSchema"), ALLOWED.contains(n.path("name").asText())));
        return List.copyOf(tools);
    }

    private Config ready() {
        var c = config();
        validate(c);
        if (!c.enabled())
            throw new IllegalStateException("MCP连接未启用");
        return c;
    }

    public JsonNode call(String name, Map<String, Object> arguments) throws Exception {
        if (!ALLOWED.contains(name))
            throw new IllegalArgumentException("不允许执行此MCP工具");
        var c = ready();
        if (!slots.tryAcquire())
            throw new IllegalStateException("MCP查询并发已满");
        String session = "";
        try {
            session = initialize(c);
            var tools = readTools(rpc(c, session, "tools/list", Map.of(), 2).body());
            if (tools.stream().noneMatch(t -> t.name().equals(name) && t.allowed()))
                throw new IllegalArgumentException("网关尚未注册所需只读工具");
            return unwrap(rpc(c, session, "tools/call", Map.of("name", name, "arguments", arguments), 3).body(), json);
        } finally {
            close(c, session);
            slots.release();
        }
    }

    static JsonNode unwrap(JsonNode reply, ObjectMapper json) throws Exception {
        var result = reply.path("result");
        if (result.path("isError").asBoolean())
            throw new IllegalStateException("网关工具执行失败");
        for (var block : result.path("content")) {
            if (!block.path("type").asText().equals("text"))
                continue;
            var value = json.readTree(block.path("text").asText());
            if (value.has("code") && !value.path("code").asText().equals("0000"))
                throw new IllegalStateException("下游查询返回业务异常");
            var data = value.has("data") ? value.get("data") : value;
            if (data != null && data.has("success") && !data.path("success").asBoolean())
                throw new IllegalStateException("下游查询返回success=false");
            return data;
        }
        throw new IllegalStateException("网关工具未返回结构化查询结果");
    }
}
