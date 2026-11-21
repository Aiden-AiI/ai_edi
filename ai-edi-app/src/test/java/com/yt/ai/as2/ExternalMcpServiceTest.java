package com.yt.ai.as2;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class ExternalMcpServiceTest {
    final ObjectMapper json=new ObjectMapper();
    AiEvidenceRepository mockStore() {
        var store=mock(AiEvidenceRepository.class);
        doAnswer(call->((Callable<?>)call.getArgument(0)).call()).when(store).admissionTransaction(any());
        when(store.createIfAbsent(eq("MCP_SERVER"),anyString(),eq(""),any())).thenReturn(true);
        return store;
    }
    @Test void readsTextAndStructuredContentButRejectsToolErrors() throws Exception {
        assertEquals("网页结果",ExternalMcpService.unwrap(json.readTree("{\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"网页结果\"}]}}"),json));
        assertTrue(ExternalMcpService.unwrap(json.readTree("{\"result\":{\"structuredContent\":{\"ok\":true}}}"),json).contains("true"));
        assertThrows(IllegalStateException.class,()->ExternalMcpService.unwrap(json.readTree("{\"result\":{\"isError\":true}}"),json));
    }
    @Test void sseIgnoresNotificationsAndMatchesRequestId() throws Exception {
        String events="event: message\r\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notice\"}\r\n\r\ndata: {\"jsonrpc\":\"2.0\",\"id\":9,\"result\":{}}\r\n\r\ndata: {\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"ok\":true}}\r\n\r\n";
        assertTrue(ExternalMcpService.sseReply(events,json,3).path("result").path("ok").asBoolean());
        var subscriber=new ExternalMcpService.SseBody(json,3);var subscription=mock(Flow.Subscription.class);subscriber.onSubscribe(subscription);
        subscriber.onNext(List.of(ByteBuffer.wrap(events.substring(0,47).getBytes(StandardCharsets.UTF_8))));
        assertFalse(subscriber.getBody().toCompletableFuture().isDone());subscriber.onNext(List.of(ByteBuffer.wrap(events.substring(47).getBytes(StandardCharsets.UTF_8))));
        assertTrue(subscriber.getBody().toCompletableFuture().isDone());verify(subscription).cancel();
    }
    @Test void javaHttpClientCompletesAfterMatchingSseEvent() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var release=new CountDownLatch(1);
        server.createContext("/mcp", exchange -> {
            exchange.getResponseHeaders().set("Content-Type","text/event-stream");
            exchange.sendResponseHeaders(200,0);
            try(var output=exchange.getResponseBody()) {
                output.write("event: message\r\ndata: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"ok\":true}}\r\n\r\n".getBytes(StandardCharsets.UTF_8));
                output.flush();
                try { release.await(3,TimeUnit.SECONDS); } catch(InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        });
        server.start();
        try {
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/mcp"))
                    .timeout(Duration.ofSeconds(2)).POST(HttpRequest.BodyPublishers.noBody()).build();
            var reply=HttpClient.newHttpClient().sendAsync(request,info -> new ExternalMcpService.SseBody(json,1))
                    .get(2,TimeUnit.SECONDS);
            assertTrue(ExternalMcpService.sseReply(new String(reply.body(),StandardCharsets.UTF_8),json,1)
                    .path("result").path("ok").asBoolean());
        } finally { release.countDown();server.stop(0); }
    }
    @Test void credentialsMustBeSeparateAndHttpOnlyLocal() {
        assertThrows(IllegalArgumentException.class,()->ExternalMcpService.validate(config("http://remote.test/mcp")));
        assertThrows(IllegalArgumentException.class,()->ExternalMcpService.validate(config("https://remote.test/mcp?token=secret")));
        ExternalMcpService.validate(config("http://127.0.0.1:1234/mcp"));
    }
    ExternalMcpService.Config config(String url) { return new ExternalMcpService.Config("web",0,"Web",false,url,"2025-06-18","NONE","",List.of()); }
    @Test void validatesRequiredTypesEnumsAndNestedSchema() throws Exception {
        var schema=json.readTree("{\"type\":\"object\",\"required\":[\"count\"],\"additionalProperties\":false,\"properties\":{\"count\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":10}}}");
        AgentToolSchema.validate(schema,json.readTree("{\"count\":2}"));
        for(String bad:List.of("{}","{\"count\":\"2\"}","{\"count\":100}","{\"count\":2,\"sql\":\"delete\"}"))assertThrows(IllegalArgumentException.class,()->AgentToolSchema.validate(schema,json.readTree(bad)));
    }
    @Test void configurationDoesNotExposeStoredCredentialsOrUnknownTools() {
        var store=mockStore();var service=new ExternalMcpService(store,new AiSecretVault("long-test-keystore-password"),json);
        when(store.list("MCP_SERVER",null,ExternalMcpService.Config.class)).thenReturn(List.of());
        var view=service.save(new ExternalMcpService.Config("web",0,"Web",false,"https://web.test/mcp","2025-06-18","BEARER","secret-123",List.of()));
        assertTrue(view.secretConfigured());assertFalse(view.toString().contains("secret-123"));
        assertThrows(IllegalArgumentException.class,()->service.save(new ExternalMcpService.Config("other",0,"Web",true,"https://web.test/mcp","2025-06-18","NONE","",List.of("arbitrary_delete"))));
    }
    @Test void statelessHttpDiscoveryAndCallsUseOnlySelectedTools() throws Exception {
        var store=mockStore();var client=mock(HttpClient.class);var vault=new AiSecretVault("long-test-keystore-password");
        var config=new ExternalMcpService.Config("web",1,"Web",true,"https://web.test/mcp","2025-06-18","BEARER",vault.seal("private-token"),List.of("web_search"));
        when(store.get("MCP_SERVER","web",ExternalMcpService.Config.class)).thenReturn(config);when(store.list("MCP_SERVER",null,ExternalMcpService.Config.class)).thenReturn(List.of(config));
        var selected=new ExternalMcpService.Tool("web_search","搜索网页",json.readTree("{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}},\"required\":[\"query\"]}"),true,true);
        when(store.get("MCP_CATALOG","catalog:web",ExternalMcpService.Catalog.class)).thenReturn(new ExternalMcpService.Catalog("web",List.of(selected),""));
        var requests=new ArrayList<HttpRequest>();var replies=new ArrayDeque<String>(List.of(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{\"tools\":{}}}}", "",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"web_search\",\"description\":\"网页搜索\",\"inputSchema\":{\"type\":\"object\"},\"annotations\":{\"readOnlyHint\":true}}]}}",
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{\"tools\":{}}}}", "",
            "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"实际网页结果\"}]}}"));
        when(client.sendAsync(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenAnswer(invocation->{
            requests.add(invocation.getArgument(0));String text=replies.removeFirst();@SuppressWarnings("unchecked") HttpResponse<byte[]> response=mock(HttpResponse.class);
            when(response.statusCode()).thenReturn(text.isBlank()?202:200);when(response.body()).thenReturn(text.getBytes(StandardCharsets.UTF_8));when(response.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type",List.of("application/json")),(a,b)->true));return CompletableFuture.completedFuture(response);
        });
        var grant=new McpToolAuthorization.Grant();grant.setUrl(config.url());grant.setReadOnlyTools(Set.of("web_search"));var policy=new McpToolAuthorization();policy.setAuthorizations(Map.of("web",grant));policy.validate();
        var service=new ExternalMcpService(store,vault,json,client,policy);assertEquals("web_search",service.discover("web").tools().get(0).name());
        assertEquals("实际网页结果",service.call("mcp__web__web_search",json.readTree("{\"query\":\"EDI\"}"),System.nanoTime()+10000000000L).text());
        assertTrue(requests.stream().allMatch(r->r.headers().firstValue("Authorization").orElse("").equals("Bearer private-token")));assertTrue(requests.stream().noneMatch(r->r.uri().toString().contains("private-token")));
        int called=requests.size();assertThrows(IllegalArgumentException.class,()->service.call("mcp__web__delete",json.createObjectNode(),System.nanoTime()+10000000000L));assertEquals(called,requests.size());
    }
}
