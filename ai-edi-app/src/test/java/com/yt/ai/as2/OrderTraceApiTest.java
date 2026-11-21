package com.yt.ai.as2;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.translation.service.X12TestMessageGenerator;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import com.yt.ai.infrastructure.adapter.repository.WorkflowPortLogRepository;
import com.yt.ai.infrastructure.dao.WorkflowPortLogMapper;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.workflow.WorkflowPortArchive;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class OrderTraceApiTest {
 @TempDir Path dir;
 @Test void traceKeepsOriginalAndExactRequestWithoutCredentials() throws Exception {
  var h=new Order850RuntimeTest(); var p=h.partner(); var partners=h.partners(p);
  when(partners.get("OTHER")).thenReturn(p);
  var sent=new AtomicReference<JsonNode>();
  try {
   var runtime=h.runtime(partners,h.json,dir.toString(),"test-long-keystore-password",(c,b,k)->{sent.set(b.deepCopy());return new Order850Runtime.Delivery(true,"success");});
   var portLogs=new WorkflowPortLogRepository(new WorkflowPortLogMapper(PersistenceTestSupport.jdbc(h.database).getDataSource(),true));
   runtime.attachPortArchive(new WorkflowPortArchive(portLogs,mock(IWorkflowRepository.class)));
   runtime.configure("TEST",h.config());
   var raw=X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content();
   h.inbox(new As2FileStore(dir,h.json),"original-id",raw.getBytes(StandardCharsets.UTF_8));
   runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();
   var job=runtime.jobs("TEST").get(0);runtime.push("TEST",job.id(),true);
   var trace=runtime.orderTrace("TEST",job.id());
   assertEquals(raw,trace.rawX12());assertEquals("original-id",trace.event().messageId());assertNotNull(trace.source().xml());assertNotNull(trace.run());
   assertEquals(1,trace.attempts().size());assertEquals(sent.get(),trace.requests().values().iterator().next().body());
   assertFalse(h.json.writeValueAsString(trace).contains("dummy-unit-test-token"));
   var x12Input=portLogs.page("TEST","850","X12","X12","INPUT","",1,20).items().get(0);
   assertEquals(raw,portLogs.get("TEST","850","X12","X12",x12Input.id()).body());
   assertEquals(1,portLogs.page("TEST","850","MAP","MAP","INPUT","",1,20).total());
   assertEquals(1,portLogs.page("TEST","850","MAP","MAP","OUTPUT","",1,20).total());
   var rest=portLogs.page("TEST","850","REST","REST","INPUT","",1,20).items().get(0);
   assertEquals(sent.get(),h.json.readTree(portLogs.get("TEST","850","REST","REST",rest.id()).body()));
   assertThrows(NoSuchElementException.class,()->runtime.orderTrace("OTHER",job.id()));
   assertThrows(IllegalArgumentException.class,()->runtime.orderTrace("TEST","../other"));
  } finally {h.close();}
 }
 @Test void eventPaginationIncludesAllSavedMessagesAndIsolatesPartners() throws Exception {
  var h=new Order850RuntimeTest();var partners=h.partners(h.partner());var json=new ObjectMapper();var store=new As2FileStore(dir,json);
  var runtime=new As2Runtime(partners,json,dir.toString(),"test-long-keystore-password");
  for(int i=0;i<126;i++){
   String id=String.format("%064x",i);store.write("events/"+id+".json",new As2Runtime.Event(id,i==125?"OTHER":"TEST","IN","message-"+i,"RECEIVED",Instant.ofEpochMilli(i).toString(),"","",1));
   store.write("metadata/"+id+".json",new As2Runtime.MessageMetadata(List.of(i%2==0?"850":"860"),List.of("ORDER-"+i)));
  }
  var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
  var database=PersistenceTestSupport.orderDatabase(ds,json);var repository=PersistenceTestSupport.evidence(ds,json,database,dir.toString());
  runtime.attachEvidence(repository);repository.repair();
  assertEquals(100,runtime.events("TEST").size());
  var page=runtime.eventsPage("TEST",null,null,null,null,3,50);assertEquals(125,page.total());assertEquals(25,page.items().size());
  assertTrue(page.items().stream().allMatch(e->e.event().partnerCode().equals("TEST")));
  assertEquals(63,runtime.eventsPage("TEST","IN","850",null,null,1,100).total());
  assertEquals(1,runtime.eventsPage("TEST",null,null,"ORDER-124",null,1,20).total());
  assertThrows(IllegalArgumentException.class,()->runtime.eventsPage("TEST",null,null,null,null,0,20));
  repository.close();
 }
 @Test void identifiesTransactionTypesAndOrderNumbersWithCustomSeparators() {
  var h=new Order850RuntimeTest();var raw=X12TestMessageGenerator.generate(h.partner(),X12TestMessageGenerator.Direction.INBOUND).content();
  var types=As2Runtime.classify((raw+"ST*860*2~ST*997*3~").getBytes(StandardCharsets.UTF_8));
  assertEquals(List.of("850","860","997"),types.docTypes());assertFalse(types.orderNumbers().isEmpty());
  assertEquals(List.of("850"),As2Runtime.classify(raw.replace('*','|').replace('~','!').getBytes(StandardCharsets.UTF_8)).docTypes());
  assertEquals(List.of("PO-855"),As2Runtime.classify(raw.substring(0,106).concat("ST*855*1~BAK*00*AC*PO-855*20261005~").getBytes(StandardCharsets.UTF_8)).orderNumbers());
  assertEquals(List.of("PO-856-A","PO-856-B"),As2Runtime.classify(raw.substring(0,106).concat("ST*856*1~PRF*PO-856-A~PRF*PO-856-B~").getBytes(StandardCharsets.UTF_8)).orderNumbers());
  assertTrue(As2Runtime.classify("not X12".getBytes(StandardCharsets.UTF_8)).docTypes().isEmpty());
 }
 @Test void failedResponseIsStoredAndCredentialsAreRedacted() throws Exception {
  var h=new Order850RuntimeTest();var p=h.partner();
  try {
   var runtime=h.runtime(h.partners(p),h.json,dir.toString(),"test-long-keystore-password",(c,b,k)->Order850Runtime.response(500,("{\"success\":false,\"errCode\":\"DB_ERROR\",\"errMessage\":\"ship_no_later required\",\"token\":\""+c.token()+"\"}").getBytes(StandardCharsets.UTF_8),h.json));
   var portLogs=new WorkflowPortLogRepository(new WorkflowPortLogMapper(PersistenceTestSupport.jdbc(h.database).getDataSource(),true));
   runtime.attachPortArchive(new WorkflowPortArchive(portLogs,mock(IWorkflowRepository.class)));
   runtime.configure("TEST",h.config());h.inbox(new As2FileStore(dir,h.json),"failure",X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8));runtime.poll();runtime.awaitIdle();
   var job=runtime.jobs("TEST").get(0);assertEquals("UNCONFIRMED",runtime.push("TEST",job.id(),true).status());var trace=runtime.orderTrace("TEST",job.id());
   var response=trace.responses().values().iterator().next();assertEquals(500,response.httpStatus());assertTrue(response.body().contains("ship_no_later required"));assertTrue(response.body().contains("[REDACTED]"));assertTrue(trace.attempts().get(0).detail().contains("DB_ERROR"));assertFalse(h.json.writeValueAsString(trace).contains("dummy-unit-test-token"));
   var row=portLogs.page("TEST","850","REST","REST","OUTPUT","",1,20).items().get(0);
   assertEquals(response.body(),portLogs.get("TEST","850","REST","REST",row.id()).body());
   assertTrue(row.detail().contains("HTTP 500"));
  }finally{h.close();}
 }
 @Test void nonJsonAndOversizeResponsesKeepHttpStatusAndBoundedBody() throws Exception {
  var json=new ObjectMapper();var html=Order850Runtime.response(500,"<h1>Bad Gateway</h1>".getBytes(StandardCharsets.UTF_8),json);assertEquals(500,html.httpStatus());assertEquals("<h1>Bad Gateway</h1>",html.responseBody());assertTrue(html.uncertain());
  var broken=Order850Runtime.response(200,"invalid JSON".getBytes(StandardCharsets.UTF_8),json);assertTrue(broken.uncertain());assertEquals("invalid JSON",broken.responseBody());
  var huge=Order850Runtime.response(500,"x".repeat(70000).getBytes(StandardCharsets.UTF_8),json);assertTrue(huge.truncated());assertEquals(65536,huge.responseBody().length());assertEquals(500,huge.httpStatus());
 }

}
