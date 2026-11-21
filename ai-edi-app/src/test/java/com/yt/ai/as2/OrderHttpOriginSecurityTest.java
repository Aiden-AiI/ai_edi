package com.yt.ai.as2;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.yt.ai.domain.mapping.adapter.repository.IWorkflowMappingRepository;
import com.yt.ai.domain.order.model.Order850Models.*;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class OrderHttpOriginSecurityTest {
 @TempDir Path dir;
 final ObjectMapper json=new ObjectMapper();
 OrderConfigurationStore store() throws Exception {return new OrderConfigurationStore(new As2FileStore(dir,json),mock(PartnerConfigurationService.class),mock(Order850Database.class),"isolated-key-not-a-real-secret",mock(IWorkflowMappingRepository.class));}
 HttpNode node(String url,String type,String secret){return new HttpNode(true,false,url,"POST","OBJECT",type,"X-Test-Authorization","tester",secret,Map.of(),1000,"HTTP_STATUS");}
 @ParameterizedTest @ValueSource(strings={"BEARER","BASIC","HEADER"})
 void changedOriginCannotInheritOldSecret(String type) throws Exception {
  for(String url:List.of("https://other.example.test/api","https://origin.example.test:444/api","http://origin.example.test/api")) {
   var s=store();s.configureHttp("TEST",node("https://origin.example.test/api",type,"fake-old-test-only"));
   assertThrows(IllegalArgumentException.class,()->s.configureHttp("TEST",node(url,type,"")),"Changed origin must require fresh authorization; credentials omitted");
   assertEquals("https://origin.example.test/api",s.httpConfiguration("TEST").url());
  }
 }
 @Test void normalizedSameOriginPreservesCredential() throws Exception {
  var s=store();s.configureHttp("TEST",node("https://ORIGIN.example.test/a","BEARER","fake-old-test-only"));
  s.configureHttp("TEST",node("https://origin.example.test:443/b","BEARER",""));
  assertEquals("fake-old-test-only",s.decrypt(s.savedHttpNode("TEST").secret()));
 }
 @Test void legacyConfigurationCannotMoveCredentialToNewOrigin() throws Exception {
  var s=store();s.configure("TEST",config("https://origin.example.test/a","fake-old-test-only"));
  assertThrows(IllegalArgumentException.class,()->s.configure("TEST",config("https://other.example.test/a","")));
 }
 Configuration config(String url,String secret){return new Configuration(true,url,"TEST","test","US","test","",false,secret,false,false);}
 @Test void transportRejectsRemotePlaintextCredentialEvenForPreviouslyStoredConfig(){
  assertThrows(IllegalArgumentException.class,()->OrderHttpGateway.httpRequest(node("http://remote.example.test/api","BEARER",""),"fake-old-test-only",json.createObjectNode(),"id",json));
 }
 @Test void emptyAuthorizationRejectedBeforeExecution(){
  for(String type:List.of("BEARER","BASIC","HEADER")) assertThrows(IllegalArgumentException.class,()->OrderHttpGateway.httpRequest(node("https://origin.example.test/api",type,""),"",json.createObjectNode(),"id",json));
 }

 @ParameterizedTest @ValueSource(strings={"BEARER","BASIC","HEADER"})
 void newLoopbackTargetReceivesOnlyFreshCredential(String type) throws Exception {
  var first=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  var next=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  var received=new AtomicReference<String>();
  next.createContext("/api",exchange->{received.set(exchange.getRequestHeaders().getFirst(type.equals("HEADER")?"X-Test-Authorization":"Authorization"));exchange.getRequestBody().readAllBytes();byte[] data="{}".getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,data.length);exchange.getResponseBody().write(data);exchange.close();});
  first.start();next.start();
  try {
   var s=store();String a="http://127.0.0.1:"+first.getAddress().getPort()+"/api", b="http://127.0.0.1:"+next.getAddress().getPort()+"/api";
   s.configureHttp("TEST",node(a,type,"fake-old-test-only"));
   assertThrows(IllegalArgumentException.class,()->s.configureHttp("TEST",node(b,type,"")));assertNull(received.get());
   s.configureHttp("TEST",node(b,type,"fake-new-test-only"));var saved=s.savedHttpNode("TEST");
   new OrderHttpGateway(json).postHttp(saved,s.decrypt(saved.secret()),json.createObjectNode(),"synthetic-test-id");
   String expected=type.equals("BEARER")?"Bearer fake-new-test-only":type.equals("BASIC")?"Basic "+Base64.getEncoder().encodeToString("tester:fake-new-test-only".getBytes(StandardCharsets.UTF_8)):"fake-new-test-only";
   assertEquals(expected,received.get());
  } finally { first.stop(0);next.stop(0); }
 }
 @Test void changedAuthAndHeaderDoNotInheritAndErrorsAreRedacted() throws Exception {
  var s=store();s.configureHttp("TEST",node("https://origin.example.test/a","BEARER","fake-old-test-only"));
  assertThrows(IllegalArgumentException.class,()->s.configureHttp("TEST",node("https://origin.example.test/b","BASIC","")));
  for(String url:List.of("http://remote.example.test/a","https://u:fake-old-test-only@origin.example.test/a")) {
   var e=assertThrows(IllegalArgumentException.class,()->s.configureHttp("TEST",node(url,"BEARER","fake-new-test-only")));
   assertFalse(e.toString().contains("fake-old-test-only"));assertFalse(e.toString().contains("fake-new-test-only"));
  }
 }
 @Test void invalidWireSecretDoesNotLeakThroughException() {
  var e=assertThrows(IllegalArgumentException.class,()->OrderHttpGateway.httpRequest(node("https://origin.example.test/a","BEARER",""),"private-test-only\r\nvalue",json.createObjectNode(),"id",json));
  assertFalse(e.toString().contains("private-test-only"));
 }
}
