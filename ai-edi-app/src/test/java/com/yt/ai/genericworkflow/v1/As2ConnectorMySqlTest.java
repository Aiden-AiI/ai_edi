package com.yt.ai.genericworkflow.v1;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.yt.ai.domain.genericworkflow.*;
import com.yt.ai.domain.genericworkflow.CanonicalJson;
import com.yt.ai.genericworkflow.GenericFileStore;
import com.yt.ai.infrastructure.dao.genericworkflow.JdbcWorkflowRepository;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import com.yt.ai.infrastructure.transport.as2.SynchronousAs2Channel;
import java.io.IOException;
import java.math.BigInteger;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.*;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import static com.yt.ai.domain.genericworkflow.WorkflowModel.*;
import static org.junit.jupiter.api.Assertions.*;

class As2ConnectorMySqlTest {
    record Identity(String id,PrivateKey key,X509Certificate cert) {}
    static Identity self,peer;
    @TempDir Path root;final ObjectMapper json=new ObjectMapper();JdbcWorkflowRepository repo;DurableArtifacts artifacts;ReliableWorkflowRunner runner;
    final AtomicInteger accepted=new AtomicInteger();HttpServer server;As2Connector connector;As2Connector.Target target;
    @BeforeAll static void keys()throws Exception{JdbcWorkflowRepositoryMySqlTest.guard();self=identity("SELF_TEST");peer=identity("PEER_TEST");}
    static Identity identity(String id)throws Exception{var g=KeyPairGenerator.getInstance("RSA");g.initialize(2048);var pair=g.generateKeyPair();var name=new X500Name("CN="+id);var cert=new JcaX509CertificateConverter().getCertificate(new JcaX509v3CertificateBuilder(name,new BigInteger(80,new SecureRandom()),Date.from(Instant.now().minusSeconds(60)),Date.from(Instant.now().plusSeconds(86400)),name,pair.getPublic()).build(new JcaContentSignerBuilder("SHA256withRSA").build(pair.getPrivate())));return new Identity(id,pair.getPrivate(),cert);}
    SynchronousAs2Channel.Settings settings(Identity a,Identity b){return new SynchronousAs2Channel.Settings(a.id(),b.id(),a.key(),a.cert(),b.cert(),"SHA-256","AES256_CBC",false,true,true,true,true,true,true,1000,2000);}
    @BeforeEach void setup()throws Exception{JdbcWorkflowRepositoryMySqlTest.clean();repo=new JdbcWorkflowRepository(JdbcWorkflowRepositoryMySqlTest.source,json);repo.initialize();artifacts=new DurableArtifacts(root,repo);runner=new ReliableWorkflowRunner(repo,artifacts,json);}
    @AfterEach void close()throws Exception{if(server!=null)server.stop(0);artifacts.close();JdbcWorkflowRepositoryMySqlTest.clean();}
    void configure(String mode)throws Exception {
        var receiver=new SynchronousAs2Channel(settings(peer,self));server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/as2",e->{try {
            var response=receiver.receive(e.getRequestHeaders(),e.getRequestBody().readAllBytes(),message->{if(mode.equals("negative"))throw new IOException("test persistence failure");accepted.incrementAndGet();});
            if(mode.equals("drop")){e.close();return;}
            if(mode.equals("tampered"))response.body()[0]^=1;
            response.headers().forEach((k,v)->e.getResponseHeaders().put(k,v));e.sendResponseHeaders(response.status(),response.body().length);e.getResponseBody().write(response.body());
        }catch(Exception error){try{e.sendResponseHeaders(400,-1);}catch(Exception ignore){}}finally{e.close();}});server.start();
        target=new As2Connector.Target("peer",1,URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/as2"),"TESTSELF","TESTPARTNER","TESTSELF","TESTPARTNER",self.id(),peer.id(),GenericFileStore.digest(self.cert().getEncoded()),GenericFileStore.digest(peer.cert().getEncoded()),"SHA-256","AES256_CBC",false,1000,2000,new HttpConnector.SecretReference("AS2_TEST_KEY",1));
        connector=new As2Connector(List.of(target),ref->settings(self,peer),artifacts,new StaediTranslationService((p,d,t)->{throw new AssertionError("No production control allocation");}),runner.audit(),json);
        runner.register(new WorkflowEngine(List.of(new NodeHandler(){public String type(){return "WEBHOOK";}public void validate(Node n){}public Result execute(Context c,Node n){return Result.success(c.input());}},connector)));
        var cfg=json.createObjectNode().put("connectorId",target.id()).put("connectorRevision",1).put("connectorDigest",connector.fingerprint(target));
        var definition=new Definition("invoice","local AS2","","OUTBOUND","test","810","004010","T",List.of(new Node("trigger","WEBHOOK","trigger",json.createObjectNode(),0,0),new Node("send","AS2","send",cfg,0,0)),List.of(new Edge("trigger","send",null)));
        runner.save(0,definition);runner.publish("test","invoice",1);
    }
    JsonNode payload()throws Exception{return artifacts.put(Files.readAllBytes(Path.of("../docs/architecture/evidence/generic-workflow/generated-810.edi")),"application/edi-x12");}
    @Test void realSignedEncrypted810AndVerifiedMdnEvidence()throws Exception{configure("normal");var ref=payload();var result=runner.run("test","invoice",1,"as2",ref);assertEquals(Status.SUCCESS,result.state());assertEquals(1,accepted.get());var attempt=repo.attempts(result.id()).stream().filter(a->a.node().equals("send")).findFirst().orElseThrow();assertTrue(attempt.result().output().path("mdnVerified").asBoolean());assertTrue(attempt.result().output().path("signedMdn").asBoolean());assertEquals("<gw-"+attempt.operationId()+"@test.invalid>",attempt.result().output().path("messageId").asText());assertNotNull(attempt.evidence());assertTrue(artifacts.read(attempt.result().output().path("rawMdn")).length>0);assertArrayEquals(CanonicalJson.bytes(json,attempt.result()),artifacts.read(attempt.evidence()));assertEquals(result.id(),runner.run("test","invoice",1,"as2",ref).id());assertEquals(1,accepted.get());}
    @Test void negativeMdnIsNeverSuccessOrAutomaticallyRepeated()throws Exception{configure("negative");var result=runner.run("test","invoice",1,"negative",payload());assertEquals(Status.UNCONFIRMED,result.state());assertEquals(0,accepted.get());assertThrows(Exception.class,()->runner.resume(result.id()));assertTrue(runner.recover().isEmpty());}
    @Test void remoteAcceptedButMdnLostRequiresReconciliation()throws Exception{configure("drop");var result=runner.run("test","invoice",1,"lost",payload());assertEquals(Status.UNCONFIRMED,result.state());assertEquals(1,accepted.get());assertThrows(Exception.class,()->runner.resume(result.id()));assertTrue(runner.recover().isEmpty());assertEquals(1,accepted.get());}
    @Test void frozenCertificateContractRejectsChangedReference()throws Exception{configure("normal");var altered=new As2Connector(List.of(target),ref->settings(peer,self),artifacts,new StaediTranslationService((p,d,t)->1L),runner.audit(),json);var node=repo.revision("test/invoice",1).definition().nodes().get(1);var ref=payload();var context=new Context("a".repeat(64),"send",repo.revision("test/invoice",1),ref,ref);assertEquals(Status.FAILED,altered.execute(context,node).status());assertEquals(0,accepted.get());}    @Test void fullConfiguredSixNode810UsesRealAs2AndMysql()throws Exception {
        configure("normal");var translation=new StaediTranslationService((p,d,t)->{throw new AssertionError("Production counter must not be used");});
        for(String id:List.of("invoice-json-test","invoice-x12-test"))try(var in=getClass().getResourceAsStream("/generic-workflow/"+id+".json")){repo.register(id,1,json.readTree(in));}
        var handlers=new ArrayList<>(new BuiltinNodes(repo,artifacts,translation,repo::nextControl,BuiltinNodes.mockConnectors(),json).handlers());handlers.add(connector);
        runner=new ReliableWorkflowRunner(repo,artifacts,json);runner.register(new WorkflowEngine(handlers));
        ObjectNode definition;
        try(var in=getClass().getResourceAsStream("/generic-workflow/invoice-workflow.json")){definition=(ObjectNode)json.readTree(in);}
        var send=(ObjectNode)definition.path("nodes").get(5);send.put("type","AS2");send.set("configuration",json.createObjectNode().put("connectorId",target.id()).put("connectorRevision",1).put("connectorDigest",connector.fingerprint(target)));
        runner.save(0,json.treeToValue(definition,Definition.class));runner.publish("test","invoice-test",1);
        JsonNode sample;try(var in=getClass().getResourceAsStream("/generic-workflow/invoice-sample.json")){sample=json.readTree(in);}
        var result=runner.run("test","invoice-test",1,"configured-real-as2",sample);assertEquals(Status.SUCCESS,result.state());assertEquals(6,repo.attempts(result.id()).size());assertEquals(1,accepted.get());
        var generated=repo.attempts(result.id()).stream().filter(a->a.node().equals("generate")).findFirst().orElseThrow().result().output();String edi=new String(artifacts.read(generated),StandardCharsets.US_ASCII);assertTrue(edi.contains("ST*810*"));assertTrue(edi.contains("TDS*3250~TXI*TX*2.50~"));System.out.println("V1 real six-node configured 810 + native MySQL + signed encrypted AS2 + verified synchronous MDN passed");
    }
    @Test void frozenX12VersionRejectsDifferentGroupVersionBeforeSending()throws Exception {
        configure("normal");String edi=Files.readString(Path.of("../docs/architecture/evidence/generic-workflow/generated-810.edi"));var ref=artifacts.put(edi.replace("004010","004020").getBytes(StandardCharsets.US_ASCII),"application/edi-x12");
        var node=repo.revision("test/invoice",1).definition().nodes().get(1);var context=new Context("a".repeat(64),"send",repo.revision("test/invoice",1),ref,ref);assertEquals(Status.FAILED,connector.execute(context,node).status());assertEquals(0,accepted.get());
    }

    @Test void corruptedSignedMdnAfterCommitStaysUnknownAndRetainsRawEvidence()throws Exception{
        configure("tampered");var result=runner.run("test","invoice",1,"tampered",payload());assertEquals(Status.UNCONFIRMED,result.state());assertEquals(1,accepted.get());
        var attempt=repo.attempts(result.id()).stream().filter(a->a.node().equals("send")).findFirst().orElseThrow();assertFalse(attempt.result().output().path("mdnVerified").asBoolean());assertTrue(artifacts.read(attempt.result().output().path("rawMdn")).length>0);
        assertThrows(Exception.class,()->runner.resume(result.id()));assertTrue(runner.recover().isEmpty());assertEquals(1,accepted.get());
    }
}
