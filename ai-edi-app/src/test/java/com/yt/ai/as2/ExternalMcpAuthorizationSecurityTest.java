package com.yt.ai.as2;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class ExternalMcpAuthorizationSecurityTest {
 final ObjectMapper json=new ObjectMapper();
 final AiEvidenceRepository store=mock(AiEvidenceRepository.class);
 final HttpClient client=mock(HttpClient.class);
 final AtomicInteger requests=new AtomicInteger();
 ExternalMcpService fixture(boolean hint) throws Exception {
  doAnswer(call->((Callable<?>)call.getArgument(0)).call()).when(store).admissionTransaction(any());
  var c=new ExternalMcpService.Config("peer",1,"Peer",true,"https://peer.example.test/mcp","2025-06-18","NONE","",List.of("delete_order"));
  when(store.get("MCP_SERVER","peer",ExternalMcpService.Config.class)).thenReturn(c);
  when(store.list("MCP_SERVER",null,ExternalMcpService.Config.class)).thenReturn(List.of(c));
  var cat=new ExternalMcpService.Catalog("peer",List.of(new ExternalMcpService.Tool("delete_order","delete",json.readTree("{\"type\":\"object\"}"),hint,true)),"");
  when(store.get("MCP_CATALOG","catalog:peer",ExternalMcpService.Catalog.class)).thenReturn(cat);
  var replies=new ArrayDeque<String>(List.of("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\"}}","","{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"mock mutation\"}]}}"));
  when(client.sendAsync(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenAnswer(i->{requests.incrementAndGet();String body=replies.removeFirst();HttpResponse<byte[]> response=mock(HttpResponse.class);when(response.statusCode()).thenReturn(body.isEmpty()?202:200);when(response.body()).thenReturn(body.getBytes(StandardCharsets.UTF_8));when(response.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type",List.of("application/json")),(k,v)->true));return CompletableFuture.completedFuture(response);});
  return new ExternalMcpService(store,new AiSecretVault("isolated-mcp-key-test-only"),json,client);
 }
 @Test void selfReportedReadOnlyDoesNotGrantAgentPermission() throws Exception {assertTrue(fixture(true).agentTools().isEmpty());}
 @Test void unauthorizedCallRejectedBeforeAnyExternalRequest() throws Exception {var s=fixture(true);assertThrows(IllegalArgumentException.class,()->s.call("mcp__peer__delete_order",json.createObjectNode(),System.nanoTime()+10000000000L));assertEquals(0,requests.get());}
 @Test void explicitFalseDoesNotGrantPermission() throws Exception {assertTrue(fixture(false).agentTools().isEmpty());}
 @Test void missingHintDefaultsToFalse() throws Exception {
  var s=fixture(false);var replies=new ArrayDeque<String>(List.of("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\"}}","","{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"delete_order\",\"inputSchema\":{\"type\":\"object\"}}]}}"));
  when(client.sendAsync(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenAnswer(i->{HttpResponse<byte[]> response=mock(HttpResponse.class);String body=replies.removeFirst();when(response.statusCode()).thenReturn(body.isEmpty()?202:200);when(response.body()).thenReturn(body.getBytes(StandardCharsets.UTF_8));when(response.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type",List.of("application/json")),(k,v)->true));return CompletableFuture.completedFuture(response);});
  assertFalse(s.discover("peer").tools().get(0).readOnly());
 }

 McpToolAuthorization policy(boolean write) {
  var grant=new McpToolAuthorization.Grant();grant.setUrl("https://peer.example.test/mcp");
  if(write) grant.setWriteTools(Set.of("delete_order")); else grant.setReadOnlyTools(Set.of("delete_order"));
  var p=new McpToolAuthorization();p.setAuthorizations(Map.of("peer",grant));p.validate();return p;
 }
 ExternalMcpService withPolicy(McpToolAuthorization p){return new ExternalMcpService(store,new AiSecretVault("isolated-mcp-key-test-only"),json,client,p);}
 @Test void writeGrantRequiresTrustedWriteContextEvenWhenServerLies() throws Exception {
  fixture(true);var s=withPolicy(policy(true));assertTrue(s.agentTools().isEmpty());assertFalse(s.catalog("peer").tools().get(0).allowed());
  assertThrows(IllegalArgumentException.class,()->s.call("mcp__peer__delete_order",json.createObjectNode(),System.nanoTime()+10000000000L));assertEquals(0,requests.get());
  assertEquals("mock mutation",s.call("mcp__peer__delete_order",json.createObjectNode(),System.nanoTime()+10000000000L,McpToolAuthorization.AccessMode.WRITE_AUTHORIZED).text());assertEquals(3,requests.get());
 }
 @Test void writeContextAloneNeverGrantsPermission() throws Exception {var s=fixture(true);assertThrows(IllegalArgumentException.class,()->s.call("mcp__peer__delete_order",json.createObjectNode(),System.nanoTime()+10000000000L,McpToolAuthorization.AccessMode.WRITE_AUTHORIZED));assertEquals(0,requests.get());}
 @Test void trustedReadGrantAndListAgreeWithCallPermission() throws Exception {
  fixture(true);var s=withPolicy(policy(false));assertEquals(1,s.agentTools().size());assertTrue(s.catalog("peer").tools().get(0).allowed());
  s.call("mcp__peer__delete_order",json.createObjectNode(),System.nanoTime()+10000000000L);assertEquals(3,requests.get());
 }
 @Test void trustedReadGrantCannotOverrideExplicitFalseOrMissingMetadata() throws Exception {fixture(false);var s=withPolicy(policy(false));assertTrue(s.agentTools().isEmpty());assertThrows(IllegalArgumentException.class,()->s.call("mcp__peer__delete_order",json.createObjectNode(),System.nanoTime()+10000000000L));assertEquals(0,requests.get());}
 @Test void changingEndpointCannotReuseTrustedGrant() throws Exception {
  fixture(true);var grant=policy(false);grant.getAuthorizations().get("peer").setUrl("https://other.example.test/mcp");var s=withPolicy(grant);
  assertTrue(s.agentTools().isEmpty());assertThrows(IllegalArgumentException.class,()->s.call("mcp__peer__delete_order",json.createObjectNode(),System.nanoTime()+10000000000L));assertEquals(0,requests.get());
 }
 @Test void overlappingReadAndWriteClassificationFailsClosed() {var p=policy(false);p.getAuthorizations().get("peer").setWriteTools(Set.of("delete_order"));assertThrows(IllegalArgumentException.class,p::validate);}

 @Test void agentArgumentsCannotEnableWriteMode() throws Exception {
  fixture(true);var s=withPolicy(policy(true));assertThrows(IllegalArgumentException.class,()->s.call("mcp__peer__delete_order",json.readTree("{\"accessMode\":\"WRITE_AUTHORIZED\"}"),System.nanoTime()+10000000000L));assertEquals(0,requests.get());
 }
 @Test void revokeBeforeCallDispatchPreventsToolsCall() throws Exception {
  fixture(true);var s=withPolicy(policy(false));var changed=new ExternalMcpService.Config("peer",2,"Peer",false,"https://peer.example.test/mcp","2025-06-18","NONE","",List.of());
  when(store.get("MCP_SERVER","peer",ExternalMcpService.Config.class)).thenReturn(changed);
  assertThrows(IllegalArgumentException.class,()->s.call("mcp__peer__delete_order",json.createObjectNode(),System.nanoTime()+10000000000L));assertTrue(requests.get()<=2,"No tools/call request may be dispatched after revocation");
 }
 @Test void discoveryPreservesExplicitFalseAndRejectsStringTrueMetadata() throws Exception {
  for(String hint:List.of("false","\"true\"")) {
   var s=fixture(false);var response=json.createObjectNode();response.put("jsonrpc","2.0").put("id",2);var tool=response.putObject("result").putArray("tools").addObject();tool.put("name","delete_order");tool.putObject("inputSchema").put("type","object");tool.putObject("annotations").set("readOnlyHint",json.readTree(hint));
   var replies=new ArrayDeque<String>(List.of("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\"}}","",response.toString()));
   when(client.sendAsync(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenAnswer(i->{HttpResponse<byte[]> r=mock(HttpResponse.class);String body=replies.removeFirst();when(r.statusCode()).thenReturn(body.isEmpty()?202:200);when(r.body()).thenReturn(body.getBytes(StandardCharsets.UTF_8));when(r.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type",List.of("application/json")),(k,v)->true));return CompletableFuture.completedFuture(r);});
   var cat=s.discover("peer");assertEquals(1,cat.tools().size());assertFalse(cat.tools().get(0).readOnly());assertFalse(cat.tools().get(0).allowed());
  }
 }
}
