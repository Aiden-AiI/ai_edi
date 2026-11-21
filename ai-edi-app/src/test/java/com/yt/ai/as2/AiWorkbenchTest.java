package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.io.*;
import java.net.http.*;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class AiWorkbenchTest {
 @TempDir Path dir;ObjectMapper json=new ObjectMapper();Order850Database db;AiEvidenceRepository repository;
 @BeforeEach void setup(){var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");db=PersistenceTestSupport.orderDatabase(ds,json);repository=PersistenceTestSupport.evidence(ds,json,db,dir.toString());}
 As2Runtime.Event event(String id,String partner,String msg,String hash,String status){return new As2Runtime.Event(id,partner,"IN",msg,status,Instant.ofEpochMilli(10000).toString(),"received",hash,42);}
 AiEvidenceRepository.Scope scope(String partner,String order,int page){return new AiEvidenceRepository.Scope(partner,0,20000,"850",order,page,1);}
 @Test void rangeOrdersUseReceiptsNotLatestStatusAndDeduplicateRetries(){
  db.insertJob(new Order850Runtime.Job("j1","s","P","ORDER1","T","h",null,"UNCONFIRMED","error",Instant.ofEpochMilli(90000).toString()));
  db.insertJob(new Order850Runtime.Job("j2","s","Q","ORDER2","T","h",null,"SYNCED","ok",Instant.ofEpochMilli(5000).toString()));
  repository.index(event("e1","P","m1","h","RECEIVED"),new As2Runtime.MessageMetadata(List.of("850"),List.of("ORDER1")));
  repository.index(event("e2","P","m2","h","DUPLICATE_RECEIVED"),new As2Runtime.MessageMetadata(List.of("850"),List.of("ORDER1")));
  repository.index(event("e3","Q","m3","h","RECEIVED"),new As2Runtime.MessageMetadata(List.of("850"),List.of("ORDER2")));
  var all=db.receivedJobs("",0,20000,"",1,1);assertEquals(2,all.total());assertEquals(1,all.items().size());assertEquals(1L,all.counts().get("UNCONFIRMED"));assertEquals(1,db.receivedJobs("P",0,20000,"UNCONFIRMED",1,50).total());assertEquals(0,db.receivedJobs("P",20001,100000,"",1,50).total());assertThrows(IllegalArgumentException.class,()->db.receivedJobs("",0,32L*86400000,"",1,50));
 }
 @Test void agentSearchesTimeRangeWithoutOrderNumber()throws Exception{
  var model=mock(AiModelService.class);var partners=mock(PartnerConfigurationService.class);var runtime=mock(Order850Runtime.class);var logs=mock(OpenObserveLogService.class);var as2=mock(As2Runtime.class);
  when(model.completeForHost(anyString(),anyString(),anyString())).thenReturn("{\"action\":\"search_orders\",\"lastMinutes\":60,\"page\":1}");
  var agent=new EdiAgentService(repository,model,db,runtime,partners,logs,as2,json);
  try{var c=agent.create("");agent.send(c.id(),"帮我查一下最近1小时的订单");EdiAgentService.Message reply=null;for(int n=0;n<100;n++){reply=agent.messages(c.id()).stream().filter(m->m.role().equals("assistant")).findFirst().orElse(null);if(reply!=null&&reply.status().equals("COMPLETED"))break;Thread.sleep(10);}assertNotNull(reply);assertEquals("COMPLETED",reply.status(),reply.text());assertTrue(reply.text().contains("共 0 条"));assertFalse(reply.text().contains("请提供完整订单号"));verifyNoInteractions(logs);}
  finally{agent.stop();}
 }
 @Test void countsEveryReceiptDespitePaginationAndPreservesMultiOrderLinks(){
  var meta=new As2Runtime.MessageMetadata(List.of("850"),List.of("ORDER1","ORDER2"));
  repository.index(event("a","P","same","hash","RECEIVED"),meta);repository.index(event("b","P","same","hash","DUPLICATE_RECEIVED"),meta);repository.index(event("c","P","same","hash","DUPLICATE_RECEIVED"),meta);repository.index(event("d","Q","same","hash","RECEIVED"),meta);
  var result=repository.activity(scope("P","ORDER2",1),db);assertEquals(3,result.total());assertEquals(1,result.events().size());assertEquals(2,result.duplicateReceipts());assertEquals(2,result.duplicates().get(0).extra());assertEquals(3,result.duplicates().get(0).receipts());assertEquals(1,result.duplicates().get(0).messageIds());assertEquals(3,repository.activity(scope("P","ORDER1",2),db).total());assertEquals(0,repository.activity(scope("P","not-an-order",1),db).total());
  repository.index(event("a","P","same","hash","UPDATED"),meta);assertEquals(3,repository.activity(scope("P","",1),db).total());
 }
 @Test void distinguishesNewMessageIdFromTransportRetry(){var meta=new As2Runtime.MessageMetadata(List.of("850"),List.of("O"));repository.index(event("a","P","id1","hash","RECEIVED"),meta);repository.index(event("b","P","id2","hash","RECEIVED"),meta);var result=repository.activity(scope("P","",1),db);assertEquals(1,result.duplicates().size());assertEquals("CONTENT",result.duplicates().get(0).kind());assertEquals(2,result.duplicates().get(0).messageIds());assertEquals(0,result.duplicateReceipts());}
 @Test void backfillsFilesAndRepairsUpdatedStatus()throws Exception{var files=new As2FileStore(dir,json);files.write("events/a.json",event("a","P","id","hash","RECEIVED"));files.write("metadata/a.json",new As2Runtime.MessageMetadata(List.of("850"),List.of("O")));repository.repair();assertTrue(repository.activity(scope("P","O",1),db).indexComplete());files.write("events/a.json",event("a","P","id","hash","RECEIVE_FAILED"));repository.repair();assertEquals("RECEIVE_FAILED",repository.activity(scope("P","O",1),db).events().get(0).status());}
 @Test void connectorCredentialsAreEncryptedAndSqlIsConstrained(){var vault=new AiSecretVault("long-test-keystore-password");var logs=PersistenceTestSupport.logs(repository,vault,json);var c=new OpenObserveLogService.Config(0,true,"https://logs.example.com","default","stream","BASIC","reader","secret-test","log","service_name","");logs.save(c);assertTrue(logs.view().secretConfigured());assertFalse(repository.get("CONNECTOR","openobserve",OpenObserveLogService.Config.class).secret().contains("secret-test"));assertFalse(json.valueToTree(logs.view()).has("secret"));assertThrows(IllegalStateException.class,()->logs.save(c));assertThrows(IllegalArgumentException.class,()->OpenObserveLogService.validate(new OpenObserveLogService.Config(0,true,"http://example.com","default","stream","BASIC","reader","x","log","service_name","")));assertTrue(logs.sql(c,"O' OR 1=1 --").contains("O'' OR 1=1 --"));assertThrows(IllegalArgumentException.class,()->logs.sql(c,"bad\nquery"));}
 @Test void queryUsesMicrosecondsAndExportsAuthorizedLogText()throws Exception{
  var client=mock(HttpClient.class);@SuppressWarnings("unchecked") HttpResponse<byte[]> response=mock(HttpResponse.class);when(response.statusCode()).thenReturn(200);when(response.body()).thenReturn("{\"total\":101,\"hits\":[{\"_timestamp\":10000000,\"service_name\":\"private-service\",\"log\":\"内部接口OMS同步失败 orderId=SECRET_ORDER email=person@example.com listing sku没有维护\",\"level\":\"ERROR\"}]}".getBytes(StandardCharsets.UTF_8));when(client.sendAsync(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenReturn(CompletableFuture.completedFuture(response));
  var logs=PersistenceTestSupport.logs(repository,new AiSecretVault("long-test-keystore-password"),json,client);logs.save(new OpenObserveLogService.Config(0,true,"https://logs.example.com","default","stream","BASIC","reader","secret-test","log","service_name",""));var result=logs.search("SECRET_ORDER",1000,20000);assertEquals("EVIDENCE_FOUND",result.status());assertTrue(result.truncated());assertTrue(result.logs().get(0).summary().contains("OMS同步失败"));var summary=json.writeValueAsString(AiActivityService.modelEvidence(result));assertTrue(summary.contains("SECRET_ORDER"));assertFalse(summary.contains("private-service"));assertTrue(summary.contains("person@example.com"));assertEquals(1L,AiActivityService.modelEvidence(result).get("omsFailureEvidenceCount"));var captor=ArgumentCaptor.forClass(HttpRequest.class);verify(client).sendAsync(captor.capture(),any(HttpResponse.BodyHandler.class));assertEquals("/api/default/_search",captor.getValue().uri().getPath());
 }
 @Test void rejectsUnknownAgentToolsAndKeepsDraftPartnerDisabled()throws Exception{assertThrows(IllegalArgumentException.class,()->EdiAgentService.intent(json,"{\"action\":\"execute_sql\"}"));assertEquals("list_partners",EdiAgentService.intent(json,"```json\n{\"action\":\"list_partners\"}\n```").path("action").asText());var f=new HashMap<String,Object>();for(String key:List.of("partnerCode","partnerName","as2Id","selfAs2Id","as2Url","signAlgorithm","encryptAlgorithm","mdnMode"))f.put(key,"test");f.put("mdnMode","SYNC");f.put("compress",false);f.put("mdnSigned",true);assertTrue(EdiAgentService.missing(f).isEmpty());assertFalse(EdiAgentService.entity(f).isEnabled());f.remove("compress");assertTrue(EdiAgentService.missing(f).contains("compress"));}
 @Test void optimisticClaimAllowsOnePlanExecution(){Map<String,Object> a=Map.of("status","DRAFT"),b=Map.of("status","APPLYING");repository.put("PLAN","p","",a);assertTrue(repository.replace("PLAN","p",a,b));assertFalse(repository.replace("PLAN","p",a,b));}
 @Test void expiredJobsCannotBeOverwrittenByLateWorkers(){var a=new AiActivityService.Analysis("expired","RUNNING",scope("P","",1),"","",Instant.now().toString(),List.of());repository.put("ANALYSIS",a.id(),"P",a);repository.expireTasks(System.currentTimeMillis()+1000);var expired=repository.get("ANALYSIS",a.id(),AiActivityService.Analysis.class);assertEquals("ERROR",expired.status());assertFalse(repository.replace("ANALYSIS",a.id(),a,new AiActivityService.Analysis(a.id(),"COMPLETED",a.scope(),"late","",a.updatedAt(),List.of())));}
 @Test void boundedLogSubscriberCancelsOversizedBodies(){var subscriber=new OpenObserveLogService.LimitedBody(8);var subscription=mock(Flow.Subscription.class);subscriber.onSubscribe(subscription);subscriber.onNext(List.of(ByteBuffer.wrap(new byte[9])));verify(subscription).cancel();assertTrue(subscriber.getBody().toCompletableFuture().isCompletedExceptionally());}

 @Test void sameBusinessOrderWithChangedPayloadIsNotIgnoredAsRawRetry(){var meta=new As2Runtime.MessageMetadata(List.of("850"),List.of("ORDER1"));repository.index(event("a","P","id1","hash1","RECEIVED"),meta);repository.index(event("b","P","id2","hash2","RECEIVED"),meta);var groups=repository.activity(scope("P","",1),db).duplicates();assertEquals("BUSINESS_ORDER",groups.get(0).kind());assertEquals("ORDER1",groups.get(0).reference());}
 @Test void agentDraftDoesNotWriteActiveConfigurationAndApplyIsIdempotent()throws Exception{
  var model=mock(AiModelService.class);var partners=mock(PartnerConfigurationService.class);var runtime=mock(Order850Runtime.class);var logs=mock(OpenObserveLogService.class);var as2=mock(As2Runtime.class);
  when(as2.self()).thenReturn(new As2Runtime.SelfView(true,true,"SELF","https://self.example.com","https://self.example.com/as2/receive","fingerprint","2027-01-01"));
  when(model.completeForHost(anyString(),anyString(),anyString())).thenReturn("{\"action\":\"prepare_partner\",\"fields\":{\"partnerCode\":\"NEW\",\"partnerName\":\"New partner\",\"as2Id\":\"OTHER\",\"as2Url\":\"https://other.example.com/as2\",\"signAlgorithm\":\"SHA-256\",\"encryptAlgorithm\":\"AES256_CBC\",\"mdnMode\":\"SYNC\",\"compress\":true,\"mdnSigned\":true}}");
  when(partners.list()).thenReturn(List.of());when(runtime.workflow("NEW")).thenReturn(new Order850Runtime.Workflow("NEW",true,1,List.of("AS2","X12","MAP","REST")));
  var agent=new EdiAgentService(repository,model,db,runtime,partners,logs,as2,json);try{var c=agent.create("");agent.send(c.id(),"新增测试伙伴 NEW");long deadline=System.currentTimeMillis()+3000;EdiAgentService.Message m=null;while(System.currentTimeMillis()<deadline){m=agent.messages(c.id()).stream().filter(x->x.role().equals("assistant")).findFirst().orElse(null);if(m!=null&&m.status().equals("COMPLETED"))break;Thread.sleep(10);}assertNotNull(m);assertEquals("COMPLETED",m.status());var plan=agent.plan(m.planId());assertEquals("DRAFT",plan.status());verify(partners,never()).create(any());verify(runtime,never()).configureWorkflow(anyString(),anyBoolean(),anyInt());assertThrows(IllegalArgumentException.class,()->agent.apply(plan.id(),false));assertEquals("APPLIED",agent.apply(plan.id(),true).status());agent.apply(plan.id(),true);var captor=ArgumentCaptor.forClass(PartnerEntity.class);verify(partners,times(1)).create(captor.capture());assertFalse(captor.getValue().isEnabled());verify(runtime,times(1)).configureWorkflow("NEW",false,1);}finally{agent.stop();}
 }

 @Test void searchesTraceChainAfterOrderHitsAndDeduplicatesRepeatedEvidence()throws Exception{
  var client=mock(HttpClient.class);@SuppressWarnings("unchecked") HttpResponse<byte[]> response=mock(HttpResponse.class);when(response.statusCode()).thenReturn(200);when(response.body()).thenReturn("{\"total\":1,\"hits\":[{\"_timestamp\":10000000,\"service\":\"yangteng-trading-platform-service\",\"content\":\"内部接口OMS同步失败 orderId=SECRET_ORDER\",\"trace\":\"83a1250bbcadc88281d145e9db9714b9\",\"level\":\"error\"}]}".getBytes(StandardCharsets.UTF_8));when(client.sendAsync(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenReturn(CompletableFuture.completedFuture(response));var logs=PersistenceTestSupport.logs(repository,new AiSecretVault("long-test-keystore-password"),json,client);logs.save(new OpenObserveLogService.Config(0,true,"https://logs.example.com","default","stream","BASIC","reader","secret-test","content","service",""));var result=logs.search("SECRET_ORDER",1000,20000);verify(client,times(2)).sendAsync(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));assertEquals(1,result.logs().size());assertEquals("ERROR",result.logs().get(0).level());assertEquals("83a1250bbcadc88281d145e9db9714b9",result.logs().get(0).trace());assertEquals("yangteng-trading-platform-service",result.logs().get(0).service());assertFalse(json.writeValueAsString(AiActivityService.modelEvidence(result)).contains("83a1250"));
 }

 @Test void mcpRejectsNonLocalPlainHttpAndDownstreamBusinessErrors()throws Exception{assertThrows(IllegalArgumentException.class,()->McpReadToolsService.validate(new McpReadToolsService.Config(0,true,"http://remote.example.com","edi_test","2024-11-05","key")));McpReadToolsService.validate(new McpReadToolsService.Config(0,true,"http://127.0.0.1:18091/api-gateway","edi_test","2024-11-05","key"));assertThrows(IllegalStateException.class,()->McpReadToolsService.unwrap(json.readTree("{\"result\":{\"isError\":true}}"),json));var block=json.createObjectNode();block.put("type","text");block.put("text","{\"code\":\"0000\",\"data\":{\"success\":false}}");var response=json.createObjectNode();response.putObject("result").putArray("content").add(block);assertThrows(IllegalStateException.class,()->McpReadToolsService.unwrap(response,json));}

 @Test void applyingStaleWorkflowDraftRequiresFreshReview()throws Exception{var runtime=mock(Order850Runtime.class);when(runtime.workflow("P")).thenReturn(new Order850Runtime.Workflow("P",true,2,List.of("AS2","X12","MAP","REST")));var agent=new EdiAgentService(repository,mock(AiModelService.class),db,runtime,mock(PartnerConfigurationService.class),mock(OpenObserveLogService.class),mock(As2Runtime.class),json);try{repository.put("PLAN","stale","",new EdiAgentService.Plan("stale","c","WORKFLOW","DRAFT",Map.of("partnerCode","P","workflowRevision",1),List.of(),"",Instant.now().toString()));assertThrows(IllegalStateException.class,()->agent.apply("stale",true));verify(runtime,never()).configureWorkflow(anyString(),anyBoolean(),anyInt());assertEquals("DRAFT",agent.plan("stale").status());}finally{agent.stop();}}

 @Test void historicalFailureDoesNotReplaceCurrentHttpResultOrDeclareOmsState()throws Exception{
  var job=mock(Order850Runtime.Job.class);when(job.id()).thenReturn("a".repeat(64));when(job.status()).thenReturn("SYNCED");when(job.detail()).thenReturn("内部接口确认 success=true、errCode=0");
  var latest=new IOrder850Repository.Attempt("latest","SYNCED","接口成功","2026-10-05T01:00:00Z","2026-10-05T01:00:01Z","hash","key");
  var old=new IOrder850Repository.Attempt("old","ERROR","listing sku没有维护，orderId=SECRET","2026-10-04T01:00:00Z","2026-10-04T01:00:01Z","hash","key");
  var facts=AiActivityService.orderEvidence(job,List.of(latest,old));assertEquals("SYNCED",facts.get("currentHttpStatus"));assertEquals("PENDING_VERIFICATION",facts.get("omsFinalStatus"));assertEquals("SYNCED",((Map<?,?>)facts.get("latestHttpAttempt")).get("status"));assertEquals("ERROR",((Map<?,?>)((List<?>)facts.get("historicalHttpAttempts")).get(0)).get("status"));String payload=json.writeValueAsString(facts);assertFalse(payload.contains("SECRET"));assertFalse(payload.contains("2026-10"));
 }

 @Test void workflowPlanningOnlyPersistsDraftUntilReviewed()throws Exception{
  var model=mock(AiModelService.class);var runtime=mock(Order850Runtime.class);var partners=mock(PartnerConfigurationService.class);
  when(model.completeForHost(anyString(),anyString(),anyString())).thenReturn("{\"action\":\"prepare_workflow\",\"partner\":\"P\",\"template\":\"inbound_850_to_http\"}");when(runtime.workflow("P")).thenReturn(new Order850Runtime.Workflow("P",true,4,List.of("AS2","X12","MAP","REST")));
  var agent=new EdiAgentService(repository,model,db,runtime,partners,mock(OpenObserveLogService.class),mock(As2Runtime.class),json);try{var c=agent.create("P");agent.send(c.id(),"为当前伙伴生成850工作流草稿");long deadline=System.currentTimeMillis()+3000;EdiAgentService.Message m=null;while(System.currentTimeMillis()<deadline){m=agent.messages(c.id()).stream().filter(x->x.role().equals("assistant")).findFirst().orElse(null);if(m!=null&&m.status().equals("COMPLETED"))break;Thread.sleep(10);}assertNotNull(m);assertEquals("COMPLETED",m.status());var draft=agent.plan(m.planId());assertEquals("DRAFT",draft.status());assertEquals("WORKFLOW",draft.kind());assertEquals(4,draft.fields().get("workflowRevision"));verify(runtime,never()).configureWorkflow(anyString(),anyBoolean(),anyInt());agent.apply(draft.id(),true);verify(runtime).configureWorkflow("P",false,4);}finally{agent.stop();}
  assertTrue(AiModelService.connectionFailure(new ExecutionException(new HttpTimeoutException("private-message"))).contains("请求超时"));
 }

}
