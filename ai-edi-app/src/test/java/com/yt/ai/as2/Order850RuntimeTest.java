package com.yt.ai.as2;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.mapping.service.Order850MappingPreset;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.service.X12TestMessageGenerator;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.types.enums.EdiEnum;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class Order850RuntimeTest {
    @TempDir Path dir;
    final ObjectMapper json=new ObjectMapper();
    Order850Database database;
    Order850Workers workers;
    Order850Runtime runtime(PartnerConfigurationService partners,ObjectMapper json,String directory,String password,Order850Runtime.Transport transport)throws Exception {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        database=PersistenceTestSupport.orderDatabase(ds,json);workers=new Order850Workers(4,2,16,120000);
        var runtime=new Order850Runtime(partners,json,directory,password,transport,database,workers,PersistenceTestSupport.mappings(ds,json));runtime.migrate();return runtime;
    }
    @AfterEach void close(){if(workers!=null)workers.close();}
    PartnerEntity partner(){return PartnerEntity.builder().partnerCode("TEST").status(EdiEnum.PartnerStatus.ENABLED).mode(EdiEnum.PartnerMode.SHADOW)
        .isaQualifier("ZZ").isaId("PEER").selfIsaQualifier("ZZ").selfIsaId("SELF").gsId("PEER").selfGsId("SELF")
        .x12Version("00401").gsVersion("004010").usageIndicator("T").elementSeparator('*').segmentTerminator('~').componentSeparator('>').build();}
    PartnerConfigurationService partners(PartnerEntity p){var service=mock(PartnerConfigurationService.class);when(service.get("TEST")).thenReturn(p);when(service.list()).thenReturn(List.of(p));return service;}
    Order850Runtime.Configuration config(){return new Order850Runtime.Configuration(true,Order850Runtime.TEST_ENDPOINT,"DIST","SUP","US","STANDARD","",false,"dummy-unit-test-token");}
    @Test void savedPartnerRulesAffectBothPreviewAndReceivedOrders()throws Exception {
        var p=partner();var runtime=runtime(partners(p),json,dir.toString(),"test-long-keystore-password",(c,body,key)->new Order850Runtime.Delivery(true,"ok"));runtime.configure("TEST",config());
        var draft=new OrderMappingEngine.Config(0,List.of(new OrderMappingEngine.Rule("DETAIL","","aces_part_name","CONSTANT","CUSTOM-ACES",true)));
        assertEquals(1,runtime.configureMap("TEST",draft).revision());assertThrows(IllegalStateException.class,()->runtime.configureMap("TEST",draft));
        byte[] payload=X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8);
        assertEquals("CUSTOM-ACES",runtime.preview("TEST",payload).orders().get(0).json().path("yt_order").path("yt_order_detail").path("aces_part_name").asText());
        inbox(new As2FileStore(dir,json),"custom-map",payload);runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();assertEquals("CUSTOM-ACES",runtime.jobs("TEST").get(0).body().path("yt_order").path("yt_order_detail").path("aces_part_name").asText());
        assertFalse(Files.exists(dir.resolve("order850/mapping/TEST.json")));
        assertEquals(1, runtime.mapConfiguration("TEST").revision());
    }
    @Test void legacyMappingMigratesWithItsVersionAndDatabaseWinsOnRestart() throws Exception {
        var legacy=new OrderMappingEngine.Config(7,List.of(new OrderMappingEngine.Rule("DETAIL","","aces_part_name","CONSTANT","LEGACY",true)));
        var store=new As2FileStore(dir,json);
        store.write("order850/mapping/TEST.json",legacy);
        var runtime=runtime(partners(partner()),json,dir.toString(),"test-long-keystore-password",(c,body,key)->new Order850Runtime.Delivery(true,"ok"));
        assertEquals(json.valueToTree(legacy),json.valueToTree(runtime.mapConfiguration("TEST")));
        var next=new OrderMappingEngine.Config(7,List.of(new OrderMappingEngine.Rule("DETAIL","","aces_part_name","CONSTANT","DATABASE",true)));
        assertEquals(8,runtime.configureMap("TEST",next).revision());
        runtime.migrate();
        assertEquals("DATABASE",runtime.mapConfiguration("TEST").rules().get(0).value());
        assertEquals(json.valueToTree(legacy),json.valueToTree(store.read("order850/mapping/TEST.json",OrderMappingEngine.Config.class)));
        assertThrows(IllegalStateException.class,()->runtime.configureMap("TEST",legacy));
    }
    @Test void migratedVersionZeroCanBeSavedAndWorkflowsStayIsolated() throws Exception {
        var legacy=new OrderMappingEngine.Config(0,List.of());
        new As2FileStore(dir,json).write("order850/mapping/TEST.json",legacy);
        var runtime=runtime(partners(partner()),json,dir.toString(),"test-long-keystore-password",(c,body,key)->new Order850Runtime.Delivery(true,"ok"));
        var repository=PersistenceTestSupport.mappings(PersistenceTestSupport.jdbc(database).getDataSource(),json);
        assertEquals(json.valueToTree(legacy),json.valueToTree(repository.get("TEST","850")));
        assertTrue(repository.save("TEST","855",new OrderMappingEngine.Config(0,List.of(new OrderMappingEngine.Rule("DETAIL","","aces_part_name","CONSTANT","855-ONLY",true)))));
        assertEquals(1,runtime.configureMap("TEST",legacy).revision());
        assertEquals("855-ONLY",repository.get("TEST","855").rules().get(0).value());
        assertFalse(repository.save("TEST","855",legacy));
        assertNull(repository.get("OTHER","850"));
    }
    @Test void customOutputIsDispatchedWithExactSchemaAndTypedValues()throws Exception{
        var p=partner();p.setMode(EdiEnum.PartnerMode.LIVE);var sent=new AtomicReference<JsonNode>();
        var runtime=runtime(partners(p),json,dir.toString(),"test-long-keystore-password",(c,body,key)->{sent.set(body.deepCopy());return new Order850Runtime.Delivery(true,"ok");});var c=config();runtime.configure("TEST",new Order850Runtime.Configuration(c.enabled(),c.endpoint(),c.distributorId(),c.supplierId(),c.country(),c.shipVia(),c.storeName(),c.detailArray(),c.token(),false,true));
        var template=json.readTree("{\"purchaseOrder\":{\"id\":\"\",\"items\":[{\"qty\":0}]}}");
        runtime.configureMap("TEST",new OrderMappingEngine.Config(0,List.of(new OrderMappingEngine.Rule("ORDER","Context/OrderId","purchaseOrder.id","COPY","",true),new OrderMappingEngine.Rule("DETAIL","PO1/PO102","qty","NUMBER","",true)),template,"purchaseOrder.items"));
        inbox(new As2FileStore(dir,json),"template-http",X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8));
        for(int i=0;i<4;i++){runtime.poll();runtime.awaitIdle();}
        assertNotNull(sent.get());assertFalse(sent.get().has("yt_order"));assertTrue(sent.get().path("purchaseOrder").path("items").isArray());assertTrue(sent.get().path("purchaseOrder").path("items").get(0).path("qty").isNumber());assertEquals("SYNCED",runtime.jobs("TEST").get(0).status());
    }
    @Test void x12SourceUploadDoesNotRequireRestMappingDefaults() throws Exception {
        var p=partner();var runtime=runtime(partners(p),json,dir.toString(),"test-long-keystore-password",(c,body,key)->new Order850Runtime.Delivery(true,"ok"));
        var payload=X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8);
        assertTrue(runtime.sourceTemplate("TEST",payload).sourceXml().contains("PO1Loop"));
    }
    @Test void editorPresetPopulatesEmptySourceWithoutReplacingSavedTemplates() throws Exception {
        var original=OrderMappingEngine.defaults();
        var preset=Order850MappingPreset.forEditor(original);
        assertNotNull(preset.sourceTemplate());
        assertTrue(preset.sourceTemplate().contains("SAMPLE-PO-850"));
        assertEquals(original.rules(),preset.rules());
        assertNull(original.sourceTemplate());
        OrderMappingEngine.parseTemplate(preset.sourceTemplate());
        assertSame(preset,Order850MappingPreset.forEditor(preset));
    }
    @Test void sourceTemplateAndNamesSurviveConfigurationSave()throws Exception{
        var p=partner();var runtime=runtime(partners(p),json,dir.toString(),"test-long-keystore-password",(c,body,key)->new Order850Runtime.Delivery(true,"ok"));runtime.configure("TEST",config());
        var payload=X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8);var preview=runtime.previewMap("TEST",payload,new OrderMappingEngine.Config(0,List.of()));
        runtime.configureMap("TEST",new OrderMappingEngine.Config(0,List.of(),null,null,preview.sourceXml(),"source.xml","default"));var saved=runtime.mapConfiguration("TEST");assertEquals(preview.sourceXml(),saved.sourceTemplate());assertEquals("source.xml",saved.sourceName());assertEquals(preview.orders().get(0).json(),runtime.previewMap("TEST",preview.sourceXml().getBytes(StandardCharsets.UTF_8),saved).orders().get(0).json());
    }
    @Test void successRequiresBothHttpAndBusinessConfirmation()throws Exception {
        byte[] success="{\"success\":true,\"errCode\":\"0\",\"errMessage\":null}".getBytes(StandardCharsets.UTF_8);
        assertTrue(Order850Runtime.response(200,success,json).success());
        assertTrue(Order850Runtime.response(200,"{}".getBytes(StandardCharsets.UTF_8),json).uncertain());
        assertFalse(Order850Runtime.response(500,success,json).success());
        for(String body:List.of("{\"success\":false,\"errCode\":\"0\"}","{\"success\":true,\"errCode\":\"1\"}","{\"success\":\"true\",\"errCode\":\"0\"}","{}"))
            assertFalse(Order850Runtime.response(200,body.getBytes(StandardCharsets.UTF_8),json).success());
    }
    String inbox(As2FileStore store,String id,byte[] payload)throws Exception {
        String key=As2FileStore.hash(id.getBytes(StandardCharsets.UTF_8));
        store.write("inbox/"+key+".json",new As2Runtime.StoredPayload(id,As2FileStore.hash(payload),payload,true,true));
        store.write("events/"+key+".json",new As2Runtime.Event(key,"TEST","IN",id,"RECEIVED","now","", "",payload.length));
        store.write("receipts/"+key+".json",new As2Runtime.StoredReceipt(200,Map.of(),new byte[0]));database.enqueue(key,"TEST",id);return key;
    }
    @Test void manualModeRequiresConfirmationAndDuplicateOrderIsNotPushedTwice()throws Exception {
        var p=partner();var service=partners(p);var calls=new AtomicInteger();
        var runtime=runtime(service,json,dir.toString(),"test-long-keystore-password",(c,body,key)->{calls.incrementAndGet();assertEquals(Order850Runtime.TEST_ENDPOINT,c.endpoint());assertTrue(body.isObject());assertTrue(body.path("yt_order").path("yt_order_detail").isObject());assertEquals("dummy-unit-test-token",c.token());return new Order850Runtime.Delivery(true,"success");});
        assertTrue(runtime.configure("TEST",config()).tokenConfigured());
        String saved=Files.readString(dir.resolve("order850/config/TEST.json"));assertFalse(saved.contains("dummy-unit-test-token"));
        var store=new As2FileStore(dir,json);byte[] payload=X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8);
        inbox(store,"first",payload);runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();assertEquals(0,calls.get());var job=runtime.jobs("TEST").get(0);
        assertThrows(IllegalArgumentException.class,()->runtime.push("TEST",job.id(),false));
        assertEquals("SYNCED",runtime.push("TEST",job.id(),true).status());runtime.push("TEST",job.id(),true);assertEquals(1,calls.get());
        inbox(store,"resend-new-message-id",payload);runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();assertEquals(1,runtime.jobs("TEST").size());assertEquals(1,calls.get());
        assertTrue(runtime.runs("TEST").stream().anyMatch(r->r.messageId().equals("resend-new-message-id")&&r.steps().get(3).status().equals("SKIPPED")));
        inbox(store,"changed-order",new String(payload,StandardCharsets.UTF_8).replace("PO1*1*1*EA*1", "PO1*1*2*EA*1").getBytes(StandardCharsets.UTF_8));runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();
        assertTrue(runtime.sources("TEST").stream().anyMatch(s->s.status().equals("CONFLICT")));assertEquals(1,calls.get());
    }
    @Test void normalModeAutoPushesButTimeoutDoesNotAutomaticallyRetry()throws Exception {
        var p=partner();p.setMode(EdiEnum.PartnerMode.LIVE);var calls=new AtomicInteger();
        var runtime=runtime(partners(p),json,dir.toString(),"test-long-keystore-password",(c,body,key)->{calls.incrementAndGet();throw new IOException("simulated uncertain response");});
        var c=config();runtime.configure("TEST",new Order850Runtime.Configuration(c.enabled(),c.endpoint(),c.distributorId(),c.supplierId(),c.country(),c.shipVia(),c.storeName(),c.detailArray(),c.token(),false,true));inbox(new As2FileStore(dir,json),"first",X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8));
        runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();assertEquals(1,calls.get());var job=runtime.jobs("TEST").get(0);assertEquals("UNCONFIRMED",job.status());
        assertThrows(IllegalStateException.class,()->runtime.push("TEST",job.id(),true));
    }
    @Test void explicitAutoPushProcessesShadowOrdersWithoutConfirmationThroughBatchEndpoint()throws Exception {
        var p=partner();var calls=new AtomicInteger();
        var runtime=runtime(partners(p),json,dir.toString(),"test-long-keystore-password",(c,body,key)->{
            calls.incrementAndGet();assertEquals(Order850Runtime.BATCH_TEST_ENDPOINT,c.endpoint());assertTrue(body.isArray());
            return new Order850Runtime.Delivery(true,"success");});
        var c=config();runtime.configure("TEST",new Order850Runtime.Configuration(c.enabled(),c.endpoint(),c.distributorId(),c.supplierId(),c.country(),c.shipVia(),c.storeName(),c.detailArray(),c.token(),true,true));
        assertTrue(runtime.configuration("TEST").autoPush());
        inbox(new As2FileStore(dir,json),"auto-shadow",X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8));
        for(int i=0;i<4;i++){runtime.poll();runtime.awaitIdle();}
        assertEquals(1,calls.get());assertEquals("SYNCED",runtime.jobs("TEST").get(0).status());
        for(int i=0;i<3;i++){runtime.poll();runtime.awaitIdle();}assertEquals(1,calls.get());
        runtime.configure("TEST",c);assertTrue(runtime.configuration("TEST").autoPush());
    }
    @Test void explicitManualModeOverridesLiveAndEnablingAutoProcessesPendingOrders()throws Exception {
        var p=partner();p.setMode(EdiEnum.PartnerMode.LIVE);var calls=new AtomicInteger();
        var runtime=runtime(partners(p),json,dir.toString(),"test-long-keystore-password",(c,b,k)->{calls.incrementAndGet();return new Order850Runtime.Delivery(true,"success");});
        var c=config();runtime.configure("TEST",new Order850Runtime.Configuration(c.enabled(),c.endpoint(),c.distributorId(),c.supplierId(),c.country(),c.shipVia(),c.storeName(),c.detailArray(),c.token(),false,false));
        inbox(new As2FileStore(dir,json),"manual-live",X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8));
        for(int i=0;i<4;i++){runtime.poll();runtime.awaitIdle();}
        assertEquals(0,calls.get());assertEquals("READY",runtime.jobs("TEST").get(0).status());
        runtime.configure("TEST",new Order850Runtime.Configuration(c.enabled(),c.endpoint(),c.distributorId(),c.supplierId(),c.country(),c.shipVia(),c.storeName(),c.detailArray(),c.token(),false,true));
        for(int i=0;i<3;i++){runtime.poll();runtime.awaitIdle();}
        assertEquals(1,calls.get());assertEquals("SYNCED",runtime.jobs("TEST").get(0).status());
    }
    @Test void pausedWorkflowRetainsInboxAndResumesAllRealNodes()throws Exception {
        var p=partner();var calls=new AtomicInteger();
        var runtime=runtime(partners(p),json,dir.toString(),"test-long-keystore-password",(c,b,k)->{calls.incrementAndGet();return new Order850Runtime.Delivery(true,"success");});
        runtime.configure("TEST",config());var w=runtime.workflow("TEST");runtime.configureWorkflow("TEST",false,w.revision());
        inbox(new As2FileStore(dir,json),"paused",X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8));
        runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();assertTrue(runtime.jobs("TEST").isEmpty());assertEquals("WAITING_WORKFLOW",runtime.sources("TEST").get(0).status());
        assertThrows(IllegalStateException.class,()->runtime.configureWorkflow("TEST",true,w.revision()));
        runtime.configureWorkflow("TEST",true,runtime.workflow("TEST").revision());database.wake("TEST");runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();
        var run=runtime.runs("TEST").get(0);assertEquals(List.of("AS2","X12","MAP","REST"),run.steps().stream().map(Order850Runtime.Step::node).toList());
        assertTrue(run.steps().subList(0,3).stream().allMatch(n->n.status().equals("SUCCESS")));
        var job=runtime.jobs("TEST").get(0);assertEquals("WAITING",run.steps().get(3).status());
        runtime.configureWorkflow("TEST",false,runtime.workflow("TEST").revision());
        assertThrows(IllegalStateException.class,()->runtime.push("TEST",job.id(),true));assertEquals(0,calls.get());
        runtime.configureWorkflow("TEST",true,runtime.workflow("TEST").revision());runtime.push("TEST",job.id(),true);
        assertEquals("SUCCESS",runtime.runs("TEST").get(0).steps().get(3).status());assertEquals(1,calls.get());
    }
    @Test void non850RoutesAwayWithoutRequiringOrderMapping()throws Exception {
        var p=partner();var calls=new AtomicInteger();
        var runtime=runtime(partners(p),json,dir.toString(),"test-long-keystore-password",(c,b,k)->{calls.incrementAndGet();return new Order850Runtime.Delivery(true,"success");});
        String text=X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content().replace("ST*850*","ST*997*").replace("GS*PO*","GS*FA*");
        inbox(new As2FileStore(dir,json),"ack",text.getBytes(StandardCharsets.UTF_8));runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();
        assertTrue(runtime.jobs("TEST").isEmpty());assertEquals("SKIPPED",runtime.sources("TEST").get(0).status());
        var last=runtime.runs("TEST").get(0).steps().get(2);assertEquals("ROUTE_850",last.node());assertEquals("SKIPPED",last.status());assertEquals(0,calls.get());
    }
    @Test void mappingFailureStopsBeforeRest()throws Exception {
        var p=partner();var calls=new AtomicInteger();var runtime=runtime(partners(p),json,dir.toString(),"test-long-keystore-password",(c,b,k)->{calls.incrementAndGet();return new Order850Runtime.Delivery(true,"success");});
        runtime.configure("TEST",config());String text=X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content().replace("BEG*00*","BEG*01*");
        inbox(new As2FileStore(dir,json),"invalid-business",text.getBytes(StandardCharsets.UTF_8));runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();
        var steps=runtime.runs("TEST").get(0).steps();assertEquals("MAP",steps.get(steps.size()-1).node());assertEquals("ERROR",steps.get(steps.size()-1).status());assertTrue(runtime.jobs("TEST").isEmpty());assertEquals(0,calls.get());
    }

    @Test void mixedTransactionsStopBeforeMappingAnyOrder()throws Exception {
        var p=partner();var runtime=runtime(partners(p),json,dir.toString(),"test-long-keystore-password",(c,b,k)->{fail("REST must not execute");return null;});runtime.configure("TEST",config());
        String original=X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content();
        int start=original.indexOf("ST*"),end=original.indexOf("GE*");String tx=original.substring(start,end);
        String control=tx.split("~")[0].split("\\*")[2];
        String second=tx.replace("ST*850*"+control,"ST*997*OTHER").replace("*"+control+"~","*OTHER~");
        String mixed=original.substring(0,end)+second+original.substring(end).replace("GE*1*","GE*2*");
        inbox(new As2FileStore(dir,json),"mixed",mixed.getBytes(StandardCharsets.UTF_8));runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();assertTrue(runtime.jobs("TEST").isEmpty());
        var steps=runtime.runs("TEST").get(0).steps();assertEquals("ROUTE_850",steps.get(steps.size()-1).node());assertEquals("ERROR",steps.get(steps.size()-1).status());
    }

    @Test void batchPostsOneArrayAndKeepsUncertainOrdersFromBeingRetried()throws Exception {
        var p=partner();var calls=new AtomicInteger();
        var runtime=runtime(partners(p),json,dir.toString(),"test-long-keystore-password",(c,body,key)->{
            calls.incrementAndGet();assertEquals(Order850Runtime.BATCH_TEST_ENDPOINT,c.endpoint());assertTrue(body.isArray());assertEquals(2,body.size());
            for(var wrapper:body){var order=wrapper.path("yt_order");assertTrue(order.path("yt_order_detail").isObject());assertTrue(order.path("yt_order_detail").path("quantity").isTextual());}
            throw new IOException("response lost");
        });
        runtime.configure("TEST",new Order850Runtime.Configuration(true,Order850Runtime.LEGACY_ENDPOINT,"DIST","SUP","US","STANDARD","",false,"dummy-unit-test-token"));
        assertEquals(Order850Runtime.TEST_ENDPOINT,runtime.configuration("TEST").endpoint());
        var store=new As2FileStore(dir,json);String first=X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content();
        String second=first.replaceFirst("BEG\\*00\\*DS\\*[^*]+", "BEG*00*DS*SECOND-ORDER");
        inbox(store,"first",first.getBytes(StandardCharsets.UTF_8));inbox(store,"second",second.getBytes(StandardCharsets.UTF_8));runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();
        var ids=runtime.jobs("TEST").stream().map(Order850Runtime.Job::id).toList();assertEquals(2,ids.size());
        assertThrows(IllegalArgumentException.class,()->runtime.pushBatch("TEST",ids,false));
        assertThrows(IllegalArgumentException.class,()->runtime.pushBatch("TEST",List.of(ids.get(0),ids.get(0)),true));
        assertEquals(0,calls.get());var result=runtime.pushBatch("TEST",ids,true);
        assertTrue(result.stream().allMatch(j->j.status().equals("UNCONFIRMED")));assertEquals(1,calls.get());
        assertThrows(IllegalStateException.class,()->runtime.pushBatch("TEST",ids,true));assertEquals(1,calls.get());
    }
    @Test void legacyJobConversionPreservesStoredBodyAndDecimalPrecision()throws Exception {
        var runtime=runtime(partners(partner()),json,dir.toString(),"test-long-keystore-password",(c,b,k)->null);
        var original=json.readTree("{\"yt_order\":{\"order_date\":\"2026-10-02\",\"yt_distributor_info\":{},\"yt_order_detail\":{\"quantity\":\"2\",\"unit_price\":\"20.870000000001\"}}}");
        var converted=runtime.omsBody(original).path("yt_order");
        assertTrue(original.path("yt_order").path("yt_order_detail").isObject());
        assertTrue(converted.path("yt_order_detail").isObject());assertTrue(converted.path("yt_supplier_info").isObject());
        assertEquals("20.870000000001",converted.path("yt_order_detail").path("unit_price").asText());
    }

    @Test void oneSelectedOrderUsesBatchEndpointAndArrayAfterSinglePushFailed()throws Exception {
        var p=partner();var calls=new AtomicInteger();
        var runtime=runtime(partners(p),json,dir.toString(),"test-long-keystore-password",(c,body,key)->{
            int attempt=calls.incrementAndGet();
            if(attempt==1){assertEquals(Order850Runtime.TEST_ENDPOINT,c.endpoint());assertTrue(body.isObject());return new Order850Runtime.Delivery(false,"HTTP 500");}
            assertEquals(Order850Runtime.BATCH_TEST_ENDPOINT,c.endpoint());assertTrue(body.isArray());assertEquals(1,body.size());
            assertTrue(body.get(0).path("yt_order").path("yt_order_detail").isObject());return new Order850Runtime.Delivery(true,"success");
        });
        runtime.configure("TEST",config());inbox(new As2FileStore(dir,json),"first",X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8));runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();
        String id=runtime.jobs("TEST").get(0).id();assertEquals("ERROR",runtime.push("TEST",id,true).status());
        assertEquals("SYNCED",runtime.pushBatch("TEST",List.of(id),true).get(0).status());assertEquals(2,calls.get());
    }

    @Test void retryFillsMissingNullOrEmptyShippingDateWithoutChangingArchivedPayload()throws Exception {
        var runtime=runtime(partners(partner()),json,dir.toString(),"test-long-keystore-password",(c,b,k)->null);
        for(String value:List.of("",",\"ship_no_later\":null",",\"ship_no_later\":\"\"")){
            var original=json.readTree("{\"yt_order\":{\"order_date\":\"2026-10-02\",\"yt_distributor_info\":{\"supplier_id\":\"SUP\""+value+"},\"yt_order_detail\":{\"quantity\":\"1\",\"unit_price\":\"2.50\"}}}");
            assertEquals("2026-10-03",runtime.omsBody(original).path("yt_order").path("yt_distributor_info").path("ship_no_later").asText());
            assertTrue(original.path("yt_order").path("yt_distributor_info").path("ship_no_later").asText("").isEmpty());
        }
        var explicit=json.readTree("{\"yt_order\":{\"order_date\":\"2026-10-02\",\"yt_distributor_info\":{\"ship_no_later\":\"2026-10-05\"},\"yt_order_detail\":{\"quantity\":\"1\",\"unit_price\":\"2.50\"}}}");
        assertEquals("2026-10-05",runtime.omsBody(explicit).path("yt_order").path("yt_distributor_info").path("ship_no_later").asText());
    }

    @Test void slowTransportDoesNotBlockQueriesAndConcurrentManualPushCannotSendTwice()throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var calls=new AtomicInteger();
        var runtime=runtime(partners(partner()),json,dir.toString(),"test-long-keystore-password",(c,b,k)->{calls.incrementAndGet();entered.countDown();release.await();return new Order850Runtime.Delivery(true,"success");});
        runtime.configure("TEST",config());inbox(new As2FileStore(dir,json),"slow",X12TestMessageGenerator.generate(partner(),X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8));runtime.poll();runtime.awaitIdle();String id=runtime.jobs("TEST").get(0).id();
        var pool=Executors.newFixedThreadPool(3);
        try{var push=pool.submit(()->runtime.push("TEST",id,true));assertTrue(entered.await(2,TimeUnit.SECONDS));assertEquals("DISPATCHING",pool.submit(()->runtime.jobs("TEST").get(0).status()).get(1,TimeUnit.SECONDS));assertThrows(IllegalStateException.class,()->runtime.push("TEST",id,true));release.countDown();assertEquals("SYNCED",push.get(2,TimeUnit.SECONDS).status());assertEquals(1,calls.get());}
        finally{release.countDown();pool.shutdownNow();}
    }
    @Test void inflightAttemptBlocksSecondDispatchWithoutCallingTransport()throws Exception {
        var calls=new AtomicInteger();
        var runtime=runtime(partners(partner()),json,dir.toString(),"test-long-keystore-password",(c,b,k)->{calls.incrementAndGet();return new Order850Runtime.Delivery(true,"success");});
        runtime.configure("TEST",config());inbox(new As2FileStore(dir,json),"inflight",X12TestMessageGenerator.generate(partner(),X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8));runtime.poll();runtime.awaitIdle();
        String id=runtime.jobs("TEST").get(0).id();
        database.createAttempt("other-inflight","TEST",List.of(database.job(id)),id,"hash");
        var blocked=assertThrows(IllegalStateException.class,()->runtime.push("TEST",id,true));
        assertTrue(blocked.getMessage().contains("在途"));
        assertEquals(0,calls.get());
        assertEquals("READY",database.job(id).status());
        database.finishAttempt("other-inflight","ERROR","对端已失败，允许补偿");
        assertEquals("SYNCED",runtime.push("TEST",id,true).status());
        assertEquals(1,calls.get());
    }
    @Test void fileMigrationIsIdempotentAndNeverResendsOldDispatchingJob()throws Exception {
        var store=new As2FileStore(dir,json);String id=As2FileStore.hash("legacy".getBytes());var old=new Order850Runtime.Job(id,"source","TEST","OLD","T","hash",json.createObjectNode(),"DISPATCHING","old in progress",Instant.now().toString());store.write("order850/jobs/"+id+".json",old);
        var runtime=runtime(partners(partner()),json,dir.toString(),"test-long-keystore-password",(c,b,k)->{fail("migration must never send");return null;});runtime.migrate();runtime.poll();runtime.awaitIdle();assertEquals(1,runtime.jobs("TEST").size());assertEquals("UNCONFIRMED",runtime.jobs("TEST").get(0).status());assertTrue(Files.exists(dir.resolve("order850/jobs/"+id+".json")));
    }

    @Test void forceBatchAppliesToManualAndAutomaticSingleOrderPush()throws Exception {
        for(boolean automatic:List.of(false,true)) {
            var h=new Order850RuntimeTest();var p=h.partner();if(automatic)p.setMode(EdiEnum.PartnerMode.LIVE);var calls=new AtomicInteger();
            try {
                var runtime=h.runtime(h.partners(p),h.json,dir.resolve(automatic?"auto":"manual").toString(),"test-long-keystore-password",(c,b,k)->{calls.incrementAndGet();assertEquals(Order850Runtime.BATCH_TEST_ENDPOINT,c.endpoint());assertTrue(b.isArray());assertEquals(1,b.size());return new Order850Runtime.Delivery(true,"success");});
                var old=h.config();runtime.configure("TEST",new Order850Runtime.Configuration(old.enabled(),old.endpoint(),old.distributorId(),old.supplierId(),old.country(),old.shipVia(),old.storeName(),old.detailArray(),old.token(),true,automatic));
                assertTrue(runtime.configuration("TEST").forceBatch());h.inbox(new As2FileStore(dir.resolve(automatic?"auto":"manual"),h.json),"first",X12TestMessageGenerator.generate(p,X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8));runtime.poll();runtime.awaitIdle();runtime.poll();runtime.awaitIdle();
                var job=runtime.jobs("TEST").get(0);if(!automatic)runtime.push("TEST",job.id(),true);assertEquals(1,calls.get());assertEquals("SYNCED",runtime.jobs("TEST").get(0).status());
                runtime.configure("TEST",new Order850Runtime.Configuration(true,old.endpoint(),old.distributorId(),old.supplierId(),old.country(),old.shipVia(),old.storeName(),false,"",false));assertFalse(runtime.configuration("TEST").forceBatch());assertTrue(runtime.configuration("TEST").tokenConfigured());
            }finally{h.close();}
        }
    }

    @Test void storedHttpResponseDeterminesResultWithoutResendingAndKeepsAudit()throws Exception {
        var runtime=runtime(partners(partner()),json,dir.toString(),"test-long-keystore-password",(c,b,k)->{fail("recheck must not submit");return null;});
        String id="a".repeat(64);var job=new Order850Runtime.Job(id,"b".repeat(64),"TEST","OLD","T","hash",json.createObjectNode(),"UNCONFIRMED","批量接口已受理；OMS异步处理结果未返回",Instant.now().toString());database.insertJob(job);
        database.createAttempt("batch-old","TEST",List.of(job),id,"hash");database.finishAttempt("batch-old","UNCONFIRMED","批量接口已受理；OMS异步处理结果未返回");
        var store=new As2FileStore(dir,json);store.write("order850/responses/batch-old.json",new Order850Runtime.ResponseSnapshot("TEST",200,"{\"success\":true,\"errCode\":\"0\"}",false,null,Instant.now().toString()));
        runtime.migrate();runtime.migrate();
        assertEquals("UNCONFIRMED",database.job(id).status());
        assertEquals("UNCONFIRMED",database.attempts("TEST",id).get(0).status());
        assertEquals("SYNCED",runtime.refreshResponse("TEST",id).status());assertEquals("RESPONSE_RECHECKED",database.attempts("TEST",id).get(0).status());
        store.write("order850/responses/batch-old.json",new Order850Runtime.ResponseSnapshot("TEST",200,"{\"success\":false,\"errCode\":\"SKU_MISSING\",\"errMessage\":\"listing SKU missing\"}",false,null,Instant.now().toString()));
        assertEquals("ERROR",runtime.refreshResponse("TEST",id).status());
        assertTrue(database.job(id).detail().contains("listing SKU missing"));
    }

    @Test void startupMigrationDoesNotInventSuccessWhenHttpResponseIsMissing()throws Exception {
        var runtime=runtime(partners(partner()),json,dir.toString(),"test-long-keystore-password",(c,b,k)->{fail("missing response must not submit");return null;});
        String id="c".repeat(64);var job=new Order850Runtime.Job(id,"d".repeat(64),"TEST","OLD","T","hash",json.createObjectNode(),"UNCONFIRMED","批量接口已受理；OMS异步处理结果未返回",Instant.now().toString());
        database.insertJob(job);database.createAttempt("batch-missing","TEST",List.of(job),id,"hash");database.finishAttempt("batch-missing","UNCONFIRMED","批量接口已受理；OMS异步处理结果未返回");
        runtime.migrate();runtime.migrate();runtime.poll();runtime.awaitIdle();
        assertEquals("UNCONFIRMED",database.job(id).status());
        assertEquals("没有可用于核对的HTTP响应",assertThrows(IllegalStateException.class,()->runtime.refreshResponse("TEST",id)).getMessage());
        assertEquals("UNCONFIRMED",database.job(id).status());
        assertThrows(IllegalStateException.class,()->runtime.push("TEST",id,true));
    }

    @Test void expiredDispatchLeaseStaysUnconfirmedThroughRestartAndNeverResends()throws Exception {
        var runtime=runtime(partners(partner()),json,dir.toString(),"test-long-keystore-password",(c,b,k)->{fail("lease expiry must not submit");return null;});
        String id="e".repeat(64);var job=new Order850Runtime.Job(id,"f".repeat(64),"TEST","OLD","T","hash",json.createObjectNode(),"READY","ready",Instant.now().toString());
        database.insertJob(job);
        database.transaction(()->{database.claimJobs(List.of(job),"crash-owner",120000);return null;});
        database.createAttempt("crash-owner","TEST",List.of(job),id,"hash");
        PersistenceTestSupport.jdbc(database).update("UPDATE edi_850_job SET lease_until=0 WHERE id=?",id);
        database.recover();
        assertEquals("UNCONFIRMED",database.job(id).status());
        assertEquals("UNCONFIRMED",database.attempts("TEST",id).get(0).status());
        runtime.migrate();runtime.poll();runtime.awaitIdle();
        assertEquals("UNCONFIRMED",database.job(id).status());
        assertTrue(database.job(id).detail().contains("禁止自动重发"));
        assertThrows(IllegalStateException.class,()->runtime.push("TEST",id,true));
    }

}
