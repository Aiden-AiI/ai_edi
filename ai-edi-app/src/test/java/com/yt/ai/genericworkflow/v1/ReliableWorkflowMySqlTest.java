package com.yt.ai.genericworkflow.v1;
import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.HttpServer;
import com.yt.ai.domain.genericworkflow.*;
import com.yt.ai.domain.genericworkflow.CanonicalJson;
import com.yt.ai.genericworkflow.GenericFileStore;
import com.yt.ai.infrastructure.dao.genericworkflow.JdbcWorkflowRepository;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import static com.yt.ai.domain.genericworkflow.WorkflowModel.*;
import static org.junit.jupiter.api.Assertions.*;

class ReliableWorkflowMySqlTest {
    @TempDir Path root;final ObjectMapper json=new ObjectMapper();JdbcWorkflowRepository repo;DurableArtifacts artifacts;ReliableWorkflowRunner runner;
    final AtomicInteger pure=new AtomicInteger(),external=new AtomicInteger();
    @BeforeAll static void guard(){JdbcWorkflowRepositoryMySqlTest.guard();}
    @BeforeEach void setup()throws Exception{JdbcWorkflowRepositoryMySqlTest.clean();repo=new JdbcWorkflowRepository(JdbcWorkflowRepositoryMySqlTest.source,json);repo.initialize();artifacts=new DurableArtifacts(root,repo);runner=new ReliableWorkflowRunner(repo,artifacts,json);runner.register(engine());}
    @AfterEach void close()throws Exception{artifacts.close();JdbcWorkflowRepositoryMySqlTest.clean();}
    WorkflowEngine engine(){return new WorkflowEngine(List.of(handler("WEBHOOK",false),handler("MAP",false),handler("HTTP",true)));}
    NodeHandler handler(String type,boolean effectful){return new NodeHandler(){public String type(){return type;}public void validate(Node n){}public Result execute(Context c,Node n){if(effectful)external.incrementAndGet();else if(type.equals("MAP"))pure.incrementAndGet();return Result.success(c.input());}};}
    Definition definition(){return new Definition("invoice","test","","OUTBOUND","test","810","004010","T",List.of(new Node("trigger","WEBHOOK","trigger",json.createObjectNode(),0,0),new Node("map","MAP","map",json.createObjectNode(),0,0),new Node("http","HTTP","http",json.createObjectNode(),0,0)),List.of(new Edge("trigger","map",null),new Edge("map","http",null)));}
    void publish(){runner.save(0,definition());runner.publish("test","invoice",1);}
    void restart()throws Exception{artifacts.close();repo=new JdbcWorkflowRepository(JdbcWorkflowRepositoryMySqlTest.source,json);artifacts=new DurableArtifacts(root,repo);runner=new ReliableWorkflowRunner(repo,artifacts,json);runner.register(engine());}
    int crash(String mode,int port)throws Exception{
        artifacts.close();String cp=System.getProperty("surefire.test.class.path",System.getProperty("java.class.path"));
        var process=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-cp",cp,V1CrashProcess.class.getName(),root.toString(),mode,Integer.toString(port)).redirectErrorStream(true).redirectOutput(root.resolve("crash-child.log").toFile()).start();
        assertTrue(process.waitFor(20,TimeUnit.SECONDS));int code=process.exitValue();
        artifacts=new DurableArtifacts(root,repo);runner=new ReliableWorkflowRunner(repo,artifacts,json);runner.register(engine());return code;
    }
    @Test void completedNodesAndIdempotencyNeverRepeat()throws Exception{publish();var in=json.createObjectNode().put("amount",1);var result=runner.run("test","invoice",1,"same",in);assertEquals(Status.SUCCESS,result.state());assertEquals(1,external.get());restart();assertEquals(result.id(),runner.run("test","invoice",1,"same",in).id());assertEquals(1,external.get());assertTrue(runner.recover().isEmpty());assertThrows(Exception.class,()->runner.run("test","invoice",1,"same",json.createObjectNode().put("amount",2)));assertEquals(1,external.get());}
    @Test void realJvmCrashAtPureNodeResumesFromCheckpoint()throws Exception{publish();assertEquals(91,crash("pure",0));var before=repo.recoverable().get(0);assertEquals(Status.SUCCESS,repo.attempts(before.id()).stream().filter(a->a.node().equals("trigger")).findFirst().orElseThrow().state());var recovered=runner.recover().get(0);assertEquals(Status.SUCCESS,recovered.state());assertEquals(1,pure.get());assertEquals(1,external.get());assertEquals(1,repo.attempts(before.id()).stream().filter(a->a.node().equals("trigger")).count());assertEquals(2,repo.attempts(before.id()).stream().filter(a->a.node().equals("map")).count());System.out.println("Real JVM halt=91; pure attempt resumed, successful trigger not repeated");}
    @Test void realRemoteCommitThenJvmCrashRequiresManualReconciliation()throws Exception{
        var received=new AtomicInteger();var key=new AtomicReference<String>();var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/commit",e->{e.getRequestBody().readAllBytes();key.set(e.getRequestHeaders().getFirst("Idempotency-Key"));received.incrementAndGet();e.sendResponseHeaders(200,2);e.getResponseBody().write("{}".getBytes());e.close();});server.start();
        try{publish();assertEquals(92,crash("external",server.getAddress().getPort()));var id=repo.recoverable().get(0).id();assertEquals(Status.UNCONFIRMED,runner.recover().get(0).state());assertEquals(1,received.get());assertEquals(0,external.get());assertEquals(JdbcWorkflowRepository.digest(id+"/http"),key.get());assertThrows(Exception.class,()->runner.resume(id));assertTrue(runner.recover().isEmpty());runner.reconcile(id,"http",Result.success(json.createObjectNode().put("verifiedAtReceiver",true)),"Mock receiver verified durable commit by operation ID");assertEquals(Status.SUCCESS,runner.resume(id).state());assertEquals(0,external.get());assertEquals(1,received.get());System.out.println("Real remote HTTP commit then JVM halt=92; no resend before or after confirmed-success reconciliation");}finally{server.stop(0);}
    }
    @Test void frozenRevisionAndArtifactIntegrity()throws Exception{publish();var result=runner.run("test","invoice",1,"same",json.createObjectNode());runner.save(1,definition());runner.publish("test","invoice",2);assertEquals(1,repo.find(result.id()).revision());var ref=artifacts.put("{}".getBytes(),"application/json");Files.writeString(root.resolve(ref.path("artifactId").asText()+".data"),"broken");assertThrows(Exception.class,()->artifacts.read(ref));}
    @Test void fileFailureDoesNotCreateDatabaseReservation()throws Exception{
        publish();String hash=GenericFileStore.digest("{}".getBytes());Files.createSymbolicLink(root.resolve(hash+".data"),Path.of("/dev/null"));
        assertThrows(Exception.class,()->runner.run("test","invoice",1,"bad",json.createObjectNode()));
        assertEquals(0,new JdbcTemplate(JdbcWorkflowRepositoryMySqlTest.source).queryForObject("SELECT COUNT(*) FROM gw_v1_execution",Integer.class));
    }
    @Test void oneArtifactRootOwnerOnly(){assertThrows(Exception.class,()->new DurableArtifacts(root,repo));}    @Test void pureRetryPolicyIsBoundedAndNeverRepeatsSuccess()throws Exception {
        var calls=new AtomicInteger();runner=new ReliableWorkflowRunner(repo,artifacts,json);
        runner.register(new WorkflowEngine(List.of(handler("WEBHOOK",false),new NodeHandler(){public String type(){return "MAP";}public void validate(Node n){}public Result execute(Context c,Node n){calls.incrementAndGet();return new Result(Status.RETRYABLE,null,null,"Transient pure failure");}},handler("HTTP",true))));
        publish();var result=runner.run("test","invoice",1,"retry",json.createObjectNode());assertEquals(Status.RETRYABLE,result.state());
        assertEquals(Status.RETRYABLE,runner.resume(result.id()).state());assertEquals(Status.RETRYABLE,runner.resume(result.id()).state());assertEquals(Status.FAILED,runner.resume(result.id()).state());assertEquals(3,calls.get());assertEquals(0,external.get());assertEquals(1,repo.attempts(result.id()).stream().filter(a->a.node().equals("trigger")).count());
    }
    @Test void realHttpAuditInWorkerThreadIsDurableAndDoesNotDeadlock()throws Exception {
        var received=new AtomicInteger();var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/orders",e->{e.getRequestBody().readAllBytes();received.incrementAndGet();e.sendResponseHeaders(200,11);e.getResponseBody().write("{\"ok\":true}".getBytes());e.close();});server.start();
        runner=new ReliableWorkflowRunner(repo,artifacts,json);var target=new HttpConnector.Target("oms",1,URI.create("http://127.0.0.1:"+server.getAddress().getPort()),"POST","/orders",HttpConnector.Semantics.IDEMPOTENT_BY_KEY,100,500,1000,null,Set.of(),Set.of(422),true);
        try(var connector=new HttpConnector(List.of(target),ref->null,runner.audit(),json)) {
            var cfg=json.createObjectNode().put("connectorId",target.id()).put("connectorRevision",1).put("connectorDigest",connector.fingerprint(target));
            var original=definition();var nodes=new ArrayList<>(original.nodes());nodes.set(2,new Node("http","HTTP","http",cfg,0,0));var d=new Definition(original.code(),original.name(),original.description(),original.direction(),original.partnerId(),original.transactionSet(),original.x12Version(),original.usageIndicator(),nodes,original.edges());
            runner.register(new WorkflowEngine(List.of(handler("WEBHOOK",false),handler("MAP",false),connector)));runner.save(0,d);runner.publish("test","invoice",1);var result=runner.run("test","invoice",1,"real-http",json.createObjectNode().put("amount",1));assertEquals(Status.SUCCESS,result.state());assertEquals(1,received.get());assertEquals(2,repo.audit(result.id()).size());for(var event:repo.audit(result.id()))assertTrue(artifacts.read(event.path("detail").path("artifact")).length>0);
        } finally {server.stop(0);}
    }

    @Test void lateEvidenceCannotAttachToNewAttempt()throws Exception {
        publish();var input=artifacts.put("{}".getBytes(),"application/json");var e=repo.reserve("test/invoice",1,"late","b".repeat(64),input);var first=repo.start(e.id(),"http",true,input);
        var context=new Context(e.id(),"http",repo.revision("test/invoice",1),json.createObjectNode(),json.createObjectNode());
        HttpConnector.Audit bound=runner.audit().bind(context);
        repo.interrupted(first,Status.UNCONFIRMED);assertTrue(repo.transition(e.id(),e.version(),Status.RUNNING,Status.UNCONFIRMED));
        runner.reconcile(e.id(),"http",new Result(Status.RETRYABLE,null,null,"Receiver established no commit"),"Mock receiver confirmed no commit; safe retry authorized");
        var current=repo.find(e.id());assertTrue(repo.transition(e.id(),current.version(),Status.RETRYABLE,Status.RUNNING));var next=repo.start(e.id(),"http",true,input);
        int events=repo.audit(e.id()).size();assertThrows(IllegalStateException.class,()->bound.record(context,json.createObjectNode().put("lateResponse",true)));
        assertNull(repo.attempts(e.id()).stream().filter(a->a.number()==next.number()).findFirst().orElseThrow().evidence());assertEquals(events,repo.audit(e.id()).size());
    }
}
