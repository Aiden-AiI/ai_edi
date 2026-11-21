package com.yt.ai.genericworkflow.v1;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.yt.ai.domain.genericworkflow.CanonicalJson;
import com.yt.ai.infrastructure.dao.genericworkflow.JdbcWorkflowRepository;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.*;

import static com.yt.ai.domain.genericworkflow.WorkflowModel.*;
import static org.junit.jupiter.api.Assertions.*;

class HttpConnectorTest {
    final ObjectMapper json=new ObjectMapper();HttpServer server;ExecutorService threads;
    final AtomicInteger redirected=new AtomicInteger();final AtomicInteger committed=new AtomicInteger();final Map<String,String> accepted=new ConcurrentHashMap<>();
    final List<JsonNode> audit=new CopyOnWriteArrayList<>();final AtomicReference<String> auth=new AtomicReference<>();
    @BeforeEach void server()throws Exception{
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);threads=Executors.newCachedThreadPool();server.setExecutor(threads);
        server.createContext("/",e->{try{
            String body=new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);auth.set(e.getRequestHeaders().getFirst("Authorization"));
            String old=accepted.putIfAbsent(e.getRequestHeaders().getFirst("Idempotency-Key"),body);int status=200;
            if(old!=null&&!old.equals(body))status=409;else if(old==null)committed.incrementAndGet();
            String path=e.getRequestURI().getPath();if(path.equals("/business"))status=422;
            if(path.equals("/trap"))redirected.incrementAndGet();
            if(path.equals("/redirect")){status=302;e.getResponseHeaders().add("Location","http://127.0.0.1:"+server.getAddress().getPort()+"/trap");}
            if(path.equals("/accepted"))status=202;if(path.equals("/unknown"))status=503;
            if(path.equals("/drop")){e.close();return;}
            if(path.equals("/slow"))Thread.sleep(600);
            if(path.equals("/drip")){e.sendResponseHeaders(200,0);for(int i=0;i<20;i++){e.getResponseBody().write(' ');e.getResponseBody().flush();Thread.sleep(70);}return;}
            byte[] response="{\"ok\":true,\"token\":\"response-secret\",\"invoiceId\":\"I-1\"}".getBytes(StandardCharsets.UTF_8);
            if(path.equals("/echo"))response=("{\"message\":\"echo "+auth.get()+"\",\"nested\":[\"request-secret\"],\"request-secret\":\"echoed-key\"}").getBytes(StandardCharsets.UTF_8);
            e.sendResponseHeaders(status,response.length);e.getResponseBody().write(response);
        }catch(Exception ignore){}finally{e.close();}});server.start();
    }
    @AfterEach void stop(){server.stop(0);threads.shutdownNow();}
    HttpConnector.Target target(String path,HttpConnector.Semantics semantics){return new HttpConnector.Target("oms",1,URI.create("http://127.0.0.1:"+server.getAddress().getPort()),"POST",path,semantics,100,200,400,new HttpConnector.SecretReference("OMS_TOKEN",1),Set.of("customerSecret"),Set.of(409,422),true);}
    HttpConnector connector(HttpConnector.Target t){return new HttpConnector(List.of(t),r->"request-secret",(c,e)->audit.add(e.deepCopy()),json);}
    Node node(HttpConnector connector,HttpConnector.Target target) {var cfg=json.createObjectNode().put("connectorId",target.id()).put("connectorRevision",1).put("connectorDigest",connector.fingerprint(target));return new Node("http","HTTP","http",cfg,0,0);}
    Context context(Node node,JsonNode input){var d=new Definition("invoice","test","","OUTBOUND","test","810","004010","T",List.of(node),List.of());return new Context("a".repeat(64),node.id(),new Revision(1,d),input,input);}
    @Test void normalResponseMappingAndSecretRedaction()throws Exception{var t=target("/orders/{id}",HttpConnector.Semantics.IDEMPOTENT_BY_KEY);try(var c=connector(t)){
        var n=node(c,t);var cfg=(ObjectNode)n.configuration();cfg.set("pathParameters",json.readTree("{\"id\":\"/id\"}"));cfg.set("requestMapping",json.readTree("{\"fields\":{\"id\":{\"path\":\"/id\"},\"customerSecret\":{\"path\":\"/customerSecret\"}}}"));cfg.set("responseMapping",json.readTree("{\"path\":\"/invoiceId\"}"));n=new Node(n.id(),n.type(),n.name(),cfg,0,0);var input=json.readTree("{\"id\":\"123\",\"customerSecret\":\"private\"}");var result=c.execute(context(n,input),n);assertEquals(Status.SUCCESS,result.status());assertEquals("I-1",result.output().asText());assertEquals("Bearer request-secret",auth.get());assertFalse(audit.toString().contains("private"));assertFalse(audit.toString().contains("response-secret"));assertFalse(audit.toString().contains("request-secret"));assertEquals(2,audit.size());}}
    @Test void businessErrorIsExplicitFailure(){var t=target("/business",HttpConnector.Semantics.IDEMPOTENT_BY_KEY);try(var c=connector(t)){var n=node(c,t);assertEquals(Status.FAILED,c.execute(context(n,json.createObjectNode()),n).status());}}
    @Test void connectFailureBeforeDispatchUsesContract(){var t=target("/ok",HttpConnector.Semantics.IDEMPOTENT_BY_KEY);server.stop(0);try(var c=connector(t)){var n=node(c,t);assertEquals(Status.RETRYABLE,c.execute(context(n,json.createObjectNode()),n).status());assertEquals(0,committed.get());}}
    @Test void timeoutAfterRemoteCommitIsUnknown(){var t=target("/slow",HttpConnector.Semantics.IDEMPOTENT_BY_KEY);try(var c=connector(t)){var n=node(c,t);assertEquals(Status.UNCONFIRMED,c.execute(context(n,json.createObjectNode()),n).status());assertEquals(1,committed.get());}}
    @Test void lostResponseCannotBeAutomaticallyRetried(){var t=target("/drop",HttpConnector.Semantics.NON_IDEMPOTENT);try(var c=connector(t)){var n=node(c,t);assertEquals(Status.UNCONFIRMED,c.execute(context(n,json.createObjectNode()),n).status());assertEquals(1,committed.get());}}
    @Test void receiverDeduplicatesSameKeyAndRejectsDifferentPayload(){var t=target("/ok",HttpConnector.Semantics.IDEMPOTENT_BY_KEY);try(var c=connector(t)){var n=node(c,t);var in=json.createObjectNode().put("amount",1);assertEquals(Status.SUCCESS,c.execute(context(n,in),n).status());assertEquals(Status.SUCCESS,c.execute(context(n,in),n).status());assertEquals(1,committed.get());assertEquals(Status.FAILED,c.execute(context(n,json.createObjectNode().put("amount",2)),n).status());assertEquals(1,committed.get());}}
    @Test void destinationTemplateAndRevisionFailClosed(){
        assertThrows(IllegalArgumentException.class,()->new HttpConnector.Target("bad",1,URI.create("http://169.254.169.254:80"),"POST","/",HttpConnector.Semantics.NON_IDEMPOTENT,100,100,200,null,Set.of(),Set.of(),true));
        assertThrows(IllegalArgumentException.class,()->new HttpConnector.Target("bad",1,URI.create("https://example.org:443"),"POST","/",HttpConnector.Semantics.NON_IDEMPOTENT,100,100,200,null,Set.of(),Set.of(),false));
        for(String ip:List.of("10.1.2.3","172.16.0.1","192.168.0.1","169.254.169.254","127.0.0.1","100.64.0.1","0.0.0.1","224.0.0.1","240.0.0.1"))assertThrows(IllegalArgumentException.class,()->new HttpConnector.Target("bad",1,URI.create("https://"+ip+":443"),"POST","/",HttpConnector.Semantics.NON_IDEMPOTENT,100,100,200,null,Set.of(),Set.of(),false));
        var t=target("/ok",HttpConnector.Semantics.IDEMPOTENT_BY_KEY);try(var c=connector(t)){var n=node(c,t);var cfg=(ObjectNode)n.configuration();cfg.put("url","http://127.0.0.1:22");var bad=new Node(n.id(),n.type(),n.name(),cfg,0,0);assertThrows(IllegalArgumentException.class,()->c.validate(bad));cfg.remove("url");cfg.put("connectorDigest","0".repeat(64));assertThrows(IllegalArgumentException.class,()->c.validate(new Node(n.id(),n.type(),n.name(),cfg,0,0)));assertEquals(0,committed.get());}}    @Test void totalBudgetStopsContinuousReadsWithoutBlockingCleanup(){var t=target("/drip",HttpConnector.Semantics.IDEMPOTENT_BY_KEY);try(var c=connector(t)){var n=node(c,t);long start=System.nanoTime();var result=c.execute(context(n,json.createObjectNode()),n);long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);assertEquals(Status.UNCONFIRMED,result.status());assertTrue(elapsed<1000,"total budget=400ms, elapsed="+elapsed);assertEquals(1,committed.get());}}

    @Test void receiverCannotPersistSecretUnderUnexpectedField(){var t=target("/echo",HttpConnector.Semantics.IDEMPOTENT_BY_KEY);try(var c=connector(t)){var n=node(c,t);var result=c.execute(context(n,json.createObjectNode()),n);assertEquals(Status.SUCCESS,result.status());assertFalse(result.output().toString().contains("request-secret"));assertFalse(audit.toString().contains("request-secret"));}}
    @Test void secretResolutionConsumesTotalBudgetAndNeverDispatchesLate()throws Exception{var t=target("/ok",HttpConnector.Semantics.IDEMPOTENT_BY_KEY);try(var c=new HttpConnector(List.of(t),ref->{long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(700);while(System.nanoTime()<end)LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));return "request-secret";},(ctx,e)->audit.add(e.deepCopy()),json)){var n=node(c,t);long start=System.nanoTime();assertEquals(Status.UNCONFIRMED,c.execute(context(n,json.createObjectNode()),n).status());assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)<650);Thread.sleep(800);assertEquals(0,committed.get());}}
    @Test void redirectNeverCallsAnotherPathOrForwardsCredential(){var t=target("/redirect",HttpConnector.Semantics.IDEMPOTENT_BY_KEY);try(var c=connector(t)){var n=node(c,t);assertEquals(Status.UNCONFIRMED,c.execute(context(n,json.createObjectNode()),n).status());assertEquals(0,redirected.get());}}
    @Test void invalidAuthenticationMaterialNeverDispatches(){var t=target("/ok",HttpConnector.Semantics.IDEMPOTENT_BY_KEY);try(var c=new HttpConnector(List.of(t),ref->"secret\r\nInjected: true",(ctx,e)->audit.add(e.deepCopy()),json)){var n=node(c,t);assertEquals(Status.FAILED,c.execute(context(n,json.createObjectNode()),n).status());assertEquals(0,committed.get());assertTrue(audit.isEmpty());}}
    @Test void acceptedAndUndeclaredErrorsRequireReconciliation(){for(String path:List.of("/accepted","/unknown")){var t=target(path,HttpConnector.Semantics.IDEMPOTENT_BY_KEY);try(var c=connector(t)){var n=node(c,t);assertEquals(path.equals("/accepted")?Status.WAITING_EXTERNAL:Status.UNCONFIRMED,c.execute(context(n,json.createObjectNode()),n).status());}}}
}
