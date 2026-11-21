package com.yt.ai.order856;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.as2.As2Runtime;
import com.yt.ai.as2.Order850Database;
import com.yt.ai.config.OrderWorkerSettings;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.domain.order856.service.Order856MappedTranslator;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.adapter.repository.IControlNumberRepository;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import com.yt.ai.infrastructure.adapter.repository.Order850Repository;
import com.yt.ai.infrastructure.adapter.repository.Order856Repository;
import com.yt.ai.infrastructure.adapter.repository.WorkflowMappingRepository;
import com.yt.ai.infrastructure.adapter.repository.WorkflowPortLogRepository;
import com.yt.ai.infrastructure.dao.Order850Mapper;
import com.yt.ai.infrastructure.dao.Order856Mapper;
import com.yt.ai.infrastructure.dao.WorkflowMappingMapper;
import com.yt.ai.infrastructure.dao.WorkflowPortLogMapper;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.workflow.WorkflowMappingService;
import com.yt.ai.workflow.WorkflowPortArchive;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class Order856ServiceTest {
    WorkflowMappingService mapping;
    Order856Service service; IOrder856Repository repository; StaediTranslationService translation;
    PartnerEntity partner; As2Runtime as2; JdbcTemplate jdbc; String sample; Order850Database slots;
    static final String TOKEN="0123456789abcdef0123456789abcdef";
    @Test void longRunningSendRetainsOwnerAndCompletesAfterTenMinutes() throws Exception {
        partner.setConnectTimeoutMs(600000); partner.setReadTimeoutMs(3600000);
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        when(as2.sendShipNotice(anyString(), any())).thenAnswer(invocation -> {
            // Advance recovery's clock, without sleeping or contacting a partner.
            repository.recover(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(15));
            assertEquals("SENDING", service.get("TEST", job.id()).status());
            return new As2Runtime.Event("event", "TEST", "OUT", "m", "MDN_VERIFIED", "", "valid", "", 1);
        });
        service.dispatch(job);
        assertEquals("SENT", service.get("TEST", job.id()).status());
        assertEquals("SENT", service.attempts("TEST", job.id()).get(0).status());
        assertTrue(repository.candidates(16).isEmpty());
        service.dispatch(job); // stale queued candidate cannot send again
        verify(as2, times(1)).sendShipNotice(anyString(), any());
    }
    @Test void concurrencySlotCoversAllSupportedTransportTimeouts() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        when(as2.sendShipNotice(anyString(), any())).thenReturn(
            new As2Runtime.Event("event", "TEST", "OUT", "m", "MDN_VERIFIED", "", "valid", "", 1));
        service.dispatch(job);
        var duration = ArgumentCaptor.forClass(Long.class);
        verify(slots).acquireSlots(eq("TEST"), anyString(), anyInt(), anyInt(), duration.capture());
        assertTrue(duration.getValue() > 600000L + 3600000L,
            "slot must cover maximum connect + response timeout and completion budget");
    }
    @BeforeEach void setup() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(source); repository = new Order856Repository(new Order856Mapper(source, true));
        var p = PartnerEntity.builder().partnerCode("TEST").status(EdiEnum.PartnerStatus.ENABLED)
            .selfIsaQualifier("ZZ").isaQualifier("ZZ").selfIsaId("PremiumPartsYT").isaId("DICTURN5")
            .selfGsId("PremiumPartsYT").gsId("DICTURN5").x12Version("00401").gsVersion("004010")
            .usageIndicator("P").elementSeparator('*').segmentTerminator('^').componentSeparator('>').build();
        partner = p;
        var partners = mock(PartnerConfigurationService.class); when(partners.get("TEST")).thenReturn(p);
        var numbers = mock(IControlNumberRepository.class); var counter = new AtomicLong();
        when(numbers.next(anyString(), any(), any())).thenAnswer(i -> counter.incrementAndGet());
        translation = new StaediTranslationService(numbers); as2 = mock(As2Runtime.class); slots = mock(Order850Database.class);
        when(slots.acquireSlots(anyString(), anyString(), anyInt(), anyInt(), anyLong())).thenReturn(true);
        mapping = new WorkflowMappingService(new WorkflowMappingRepository(new WorkflowMappingMapper(source, new ObjectMapper(), true)), mock(IOrder855Repository.class), partners, repository);
        service = new Order856Service(repository, partners, new ObjectMapper(), translation, as2, slots, new OrderWorkerSettings(), mapping);
        sample = new String(getClass().getResourceAsStream("/order856/asn.json").readAllBytes(), StandardCharsets.UTF_8);
        service.attachWorkflow("TEST");
        service.configure("TEST", new Order856Service.ConfigurationInput(true, false, TOKEN));
    }
    @AfterEach void close() { service.shutdown(); }
    @Test void capturesWebhookMapAndX12ActualIOWithoutRecordingPreviews() throws Exception {
        var logs=new WorkflowPortLogRepository(new WorkflowPortLogMapper(jdbc.getDataSource(),true));
        service.attachPortArchive(new WorkflowPortArchive(logs,mock(IWorkflowRepository.class)));
        service.preview("TEST",sample);
        assertEquals(0,logs.page("TEST","856","MAP","MAP","OUTPUT","",1,20).total());
        var job=service.receive("TEST",sample);
        var input=logs.page("TEST","856","WEBHOOK","WEBHOOK","INPUT","",1,20).items().get(0);
        assertEquals(sample,logs.get("TEST","856","WEBHOOK","WEBHOOK",input.id()).body());
        var mapped=logs.page("TEST","856","MAP","MAP","OUTPUT","",1,20).items().get(0);
        String xml=logs.get("TEST","856","MAP","MAP",mapped.id()).body();
        assertTrue(xml.contains("<X12Business>"));assertTrue(xml.contains("<BSN02>SP1598836963</BSN02>"));
        var x12input=logs.page("TEST","856","X12","X12","INPUT","",1,20).items().get(0);
        assertEquals(xml,logs.get("TEST","856","X12","X12",x12input.id()).body());
        var output=logs.page("TEST","856","X12","X12","OUTPUT","",1,20).items().get(0);
        assertEquals(job.x12(),logs.get("TEST","856","X12","X12",output.id()).body());
        verifyNoInteractions(as2);
    }
    @Test void exactPartnerBusinessSegmentsAndValidEnvelope() {
        var x12=service.preview("TEST",sample).x12();
        assertTrue(x12.contains("BSN*00*SP1598836963*20261005*1304^HL*1**S^TD1*******1*LB^REF*IA*4659^HL*2*1*O^PRF*5844557^HL*3*2*P^TD1*******1*LB^TD5*****USPS*******G2^MAN*CP*9235990407538200948438^DTM*011*20261006^HL*4*3*I^LIN*1*VP*APAPT014*BP*SD56821^SN1**1*EA^"));
        assertTrue(x12.contains("SE*16*"));
        var parsed=translation.parse(new ByteArrayInputStream(x12.getBytes(StandardCharsets.US_ASCII)));
        assertFalse(parsed.hasErrors());
        assertEquals("SH",parsed.interchange().groups().get(0).functionalId());
        assertEquals("856",parsed.interchange().groups().get(0).transactions().get(0).transactionSetCode());
        verifyNoInteractions(as2);
    }
    @Test void standaloneRegisterIncludesUnmatchedOrdersAcrossPartnersAndPaginates() {
        var first=service.receive("TEST",sample);
        repository.createOrGet(new IOrder856Repository.Job("OTHER-JOB","OTHER",first.asnNumber(),first.purchaseOrder(),first.payloadHash(),first.json(),first.x12(),"ERROR",null,"test",first.createdAt()+1,first.updatedAt(),first.mappingProfile()));
        var controller=new ShipmentRecordsController(service);
        var all=controller.page("",1,20,null,null).getData();
        assertEquals(2,all.total());
        assertEquals(Set.of("TEST","OTHER"),all.items().stream().map(Order856Controller.Summary::partnerCode).collect(Collectors.toSet()));
        assertTrue(all.items().stream().allMatch(j -> j.progress().status().equals("UNKNOWN")));
        assertEquals(1,controller.page("TEST",1,20,first.purchaseOrder(),"READY").getData().total());
        var next=controller.page("",2,1,null,null).getData();
        assertEquals(2,next.total());assertEquals(1,next.items().size());
        assertEquals(1,controller.page("",1,20,null,"ERROR").getData().total());
        assertThrows(IllegalArgumentException.class,()->controller.page("",0,20,null,null));
        verifyNoInteractions(as2);
    }
    @Test void keepsExisting850PurchaseOrderIntactInWireAndStorage() {
        String po = "TEST850-20261005-170490356";
        var job = service.receive("TEST", sample.replace("5844557", po));
        assertEquals(po, job.purchaseOrder());
        assertTrue(job.x12().contains("PRF*" + po + "^"));
        assertEquals(po, repository.get("TEST", job.id()).purchaseOrder());
        assertThrows(IllegalArgumentException.class,
            () -> service.preview("TEST", sample.replace("5844557", "X".repeat(129))));
    }
    @Test void upgradesOldPurchaseOrderColumnWithoutChangingExistingRows() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
            + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(source);
        db.execute("CREATE TABLE edi_order856_job (id VARCHAR(36) PRIMARY KEY, partner_code VARCHAR(128), asn_number VARCHAR(50), purchase_order VARCHAR(22), x12_body LONGTEXT, event_id VARCHAR(36), environment CHAR(1) GENERATED ALWAYS AS (SUBSTRING(x12_body,103,1)), CONSTRAINT uq_order856_environment UNIQUE(partner_code,environment,asn_number))");
        db.update("INSERT INTO edi_order856_job(id,partner_code,asn_number,purchase_order,x12_body) VALUES('old','TEST','ASN','5844557',?)", service.preview("TEST",sample).x12());
        new Order856Mapper(source, true);
        db.update("UPDATE edi_order856_job SET purchase_order=? WHERE id='old'", "TEST850-20261005-170490356");
        new Order856Mapper(source, true);
        assertEquals("TEST850-20261005-170490356", db.queryForObject("SELECT purchase_order FROM edi_order856_job WHERE id='old'", String.class));
    }
    @Test void nestedPackagesKeepParentIdsAndItems() throws Exception {
        var tree=new ObjectMapper().readTree(sample);
        var packages=(ArrayNode)tree.at("/ASN/Packages");
        var second=(ObjectNode)packages.get(0).deepCopy();
        second.withObject("/Tracking").put("TrackingNumber","SECOND");
        var items=second.withArray("Items");
        var third=(ObjectNode)items.get(0).deepCopy();third.put("ACESPartName","THIRD");items.add(third);
        packages.add(second);
        var x12=service.preview("TEST",tree.toString()).x12();
        assertTrue(x12.contains("HL*5*2*P^"));
        assertTrue(x12.contains("MAN*CP*SECOND^"));
        assertTrue(x12.contains("HL*6*5*I^LIN*2*VP*APAPT014"));
        assertTrue(x12.contains("HL*7*5*I^LIN*3*VP*THIRD"));
        assertTrue(x12.contains("SE*27*"));
    }
    @Test void idempotencyIsByAsnNumberAllowsSplitShipmentsAndConflictsOnChanges() {
        var first=service.receive("TEST",sample);
        assertEquals(first.id(),service.receive("TEST",sample.replace("\n","")).id());
        assertEquals("READY",first.status());
        var conflict=assertThrows(ResponseStatusException.class,()->service.receive("TEST",sample.replace("APAPT014","OTHER")));
        assertEquals(409,conflict.getStatusCode().value());
        service.receive("TEST",sample.replace("SP1598836963","SP1598836964"));
        assertEquals(2,repository.page("TEST",1,20).total());
        verifyNoInteractions(as2);
    }
    @Test void rejectsMissingOrInvalidShipmentFields() {
        assertThrows(IllegalArgumentException.class,()->service.preview("TEST",sample.replace("20261006","20260230")));
        assertThrows(IllegalArgumentException.class,()->service.preview("TEST",sample.replace("1304","2561")));
        assertThrows(IllegalArgumentException.class,()->service.preview("TEST",sample.replace("APAPT014","BAD*SKU")));
        assertThrows(IllegalArgumentException.class,()->service.preview("TEST",sample.replace("\"QtyShipped\": 1","\"QtyShipped\": 0")));
    }
    @Test void validatesTokensAndOnlyInstalledWorkflowCanConfigure() {
        assertThrows(ResponseStatusException.class,()->service.authenticate("TEST","Bearer wrong"));
        service.authenticate("TEST","Bearer "+TOKEN);
        service.updateWorkflow("TEST",false,service.workflow("TEST").revision());
        assertThrows(ResponseStatusException.class,()->service.authenticate("TEST","Bearer "+TOKEN));
    }
    @Test void durableDispatchUsesSharedAs2AndRequiresReviewBeforeUncertainRetry() throws Exception {
        var job=service.receive("TEST",sample);
        assertThrows(IllegalArgumentException.class,()->service.queue("TEST",job.id(),false,""));
        var queued=service.queue("TEST",job.id(),true,"");
        when(as2.sendShipNotice(eq("TEST"),any())).thenReturn(new As2Runtime.Event("EVENT","TEST","OUT","MSG","MDN_VERIFIED","now","","ok",1));
        service.dispatch(queued);
        assertEquals("SENT",service.get("TEST",job.id()).status());
        assertEquals(1,service.attempts("TEST",job.id()).size());
        assertThrows(IllegalArgumentException.class,()->service.queue("TEST",job.id(),true,""));
    }
    @Test void savedWorkflowMappingChangesActualWebhookAndSurvivesReload() throws Exception {
        var c=mapping.get("TEST","856");
        var rules=new ArrayList<>(c.rules());
        rules.replaceAll(r->r.scope().equals("ITEM")&&r.target().equals("LIN.LIN03")?new OrderMappingEngine.Rule("ITEM","","LIN.LIN03","CONSTANT","CUSTOM-PART",true):r);
        var next=new OrderMappingEngine.Config(c.revision(),rules,c.template(),c.detailPath(),c.sourceTemplate(),"custom.json",c.targetName(),c.sourceLoop(),c.outputFormat(),c.targetXmlTemplate(),c.loops());
        assertEquals(1,mapping.save("TEST","856",next).revision());
        assertEquals(2,mapping.get("TEST","856").loops().size());
        assertTrue(service.receive("TEST",sample).x12().contains("VP*CUSTOM-PART"));
        assertThrows(IllegalArgumentException.class,()->mapping.save("TEST","856",next));
    }
    @Test void existing856X12SampleImportsAsNestedTargetModel() throws Exception {
        var model=Order856MappedTranslator.templateFromX12(service.preview("TEST",sample).x12());
        assertEquals("9235990407538200948438",model.at("/PackageLoop/0/MAN/MAN02").asText());
        assertEquals("APAPT014",model.at("/PackageLoop/0/ItemLoop/0/LIN/LIN03").asText());
        assertEquals(1,model.path("PackageLoop").size());
        assertFalse(model.has("HL"));assertFalse(model.has("ISA"));
    }

    @Test void aggregatesSplitAsnsRegardlessOfDeliveryWithoutDoubleCountingRetriesAndIsolatesUsage() throws Exception {
        var body=new ObjectMapper().createObjectNode();
        var order=new Order850Models.Job("O1","SRC","TEST","5844557","P","HASH",body,"SUCCESS","","now");
        String xml="<Interchange><BEG><BEG03>5844557</BEG03></BEG><PO1><PO102>2</PO102><PO103>EA</PO103><PO106>VP</PO106><PO107>APAPT014</PO107><PO108>BP</PO108><PO109>SD56821</PO109></PO1></Interchange>";
        when(slots.shipmentOrders(anyList())).thenReturn(List.of(new IOrder850Repository.ShipmentOrder(order,xml)));
        assertEquals("NONE",service.currentStates(List.of(order)).get("O1").progress().status());
        var first=service.receive("TEST",sample);
        assertEquals("PARTIAL",service.currentStates(List.of(order)).get("O1").progress().status());
        service.receive("TEST",sample); // idempotent webhook retry
        var second=service.receive("TEST",sample.replace("SP1598836963","SP1598836964"));
        var progress=service.detail("TEST",second.id()).progress();
        assertEquals("COMPLETE",progress.status());assertEquals(2,progress.notices());
        jdbc.update("UPDATE edi_order856_job SET status='ERROR' WHERE id=?",first.id());
        assertEquals("COMPLETE",service.currentStates(List.of(order)).get("O1").progress().status());
        partner.setUsageIndicator("T");
        service.receive("TEST",sample.replace("SP1598836963","TEST-ASN"));
        assertEquals(2,service.currentStates(List.of(order)).get("O1").notices());
        assertEquals(2,repository.page("TEST",1,20,"5844557","READY").total());
        assertEquals(0,repository.page("TEST",1,20,"OTHER","").total());
    }
    @Test void shipmentOrderBatchMapperJoinsOriginalXmlAndKeepsPartnerBoundary() throws Exception {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        var mapper=new Order850Mapper(source,new ObjectMapper());
        var repo=new Order850Repository(mapper);
        var body=new ObjectMapper().createObjectNode();
        repo.source(new Order850Models.Source("SRC","TEST","MSG","PARSED","","<Interchange/>","2026-10-06T00:00:00Z"));
        repo.insertJob(new Order850Models.Job("O1","SRC","TEST","PO","P","HASH",body,"READY","","2026-10-06T00:00:00Z"));
        var rows=repo.shipmentOrders(List.of(new IOrder850Repository.ShipmentOrderKey("TEST","PO")));
        assertEquals(1,rows.size());assertEquals("<Interchange/>",rows.get(0).sourceXml());
        assertTrue(repo.shipmentOrders(List.of(new IOrder850Repository.ShipmentOrderKey("OTHER","PO"))).isEmpty());
    }

    @Test void sameBusinessNumberInTestAndProductionCreatesSeparateFrozenTasks() {
        partner.setUsageIndicator("T");
        var test = service.receive("TEST", sample);
        partner.setUsageIndicator("P");
        var production = service.receive("TEST", sample);
        assertNotEquals(test.id(), production.id());
        assertEquals(production.id(), service.receive("TEST", sample).id());
        assertEquals(1, service.page("TEST",1,20,"","").total());
        assertEquals(production.id(), service.page("TEST",1,20,"","").items().get(0).id());
        assertEquals(2, service.browse("TEST",1,20,"","").total());
        assertEquals(1, service.browse("TEST",1,20,"","","T").total());
        assertEquals(test.id(), service.browse("TEST",1,20,"","","T").items().get(0).id());
        assertEquals(production.id(), service.browse("TEST",1,20,"","","P").items().get(0).id());
        assertThrows(IllegalArgumentException.class, () -> service.browse("TEST",1,20,"","","UNKNOWN"));
        verifyNoInteractions(as2);
    }


    @Test void r020SlotDenialDoesNotClaimOrSendAndStillReleasesOwner() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        when(slots.acquireSlots(anyString(), anyString(), anyInt(), anyInt(), anyLong())).thenReturn(false);
        service.dispatch(job);
        assertEquals("QUEUED", service.get("TEST", job.id()).status());
        assertTrue(service.attempts("TEST", job.id()).isEmpty());
        verify(as2, never()).sendShipNotice(anyString(), any());
        verify(slots, times(1)).releaseSlots(anyString());
    }
    @Test void r020ClaimLoserCannotSendOrCreateAnAttempt() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        var guarded = spy(repository);
        doReturn(false).when(guarded).claim(anyString(), anyString(), anyString(), anyLong());
        ReflectionTestUtils.setField(service, "repository", guarded);
        service.dispatch(job);
        assertEquals("QUEUED", service.get("TEST", job.id()).status());
        assertTrue(service.attempts("TEST", job.id()).isEmpty());
        verify(as2, never()).sendShipNotice(anyString(), any());
        verify(slots, times(1)).releaseSlots(anyString());
    }
    @Test void r020ExpiredOwnerCannotSendOrOverwriteRecoveredState() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        var guarded = spy(repository);
        doAnswer(call -> { repository.recover(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(76)); return false; })
                .when(guarded).owns(anyString(), anyString(), anyLong());
        ReflectionTestUtils.setField(service, "repository", guarded);
        service.dispatch(job);
        assertEquals("UNCONFIRMED", service.get("TEST", job.id()).status());
        assertEquals("UNCONFIRMED", service.attempts("TEST", job.id()).get(0).status());
        verify(as2, never()).sendShipNotice(anyString(), any());
        verify(slots).releaseSlots(anyString());
    }
    @Test void r020ConcurrentDispatchSendsAndCreatesAttemptOnlyOnce() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        when(as2.sendShipNotice(anyString(), any())).thenReturn(new As2Runtime.Event("event", "TEST", "OUT", "message", "MDN_VERIFIED", "", "valid", "hash", 1));
        var pool = Executors.newFixedThreadPool(8); var start = new CountDownLatch(1);
        try {
            var results = new ArrayList<Future<?>>();
            for (int i = 0; i < 8; i++) results.add(pool.submit(() -> { try { start.await(); service.dispatch(job); } catch (InterruptedException e) { throw new RuntimeException(e); } }));
            start.countDown(); for (var result : results) result.get(10, TimeUnit.SECONDS);
        } finally { pool.shutdownNow(); }
        assertEquals("SENT", service.get("TEST", job.id()).status());
        assertEquals(1, service.attempts("TEST", job.id()).size());
        verify(as2, times(1)).sendShipNotice(anyString(), any());
        verify(slots, times(8)).releaseSlots(anyString());
    }
    @Test void r020TransportTimeoutRemainsUnconfirmedAndNeverAutoReplays() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        when(as2.sendShipNotice(anyString(), any())).thenThrow(new IOException("timeout"));
        service.dispatch(job); repository.recover(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(76)); service.dispatch(job);
        assertEquals("UNCONFIRMED", service.get("TEST", job.id()).status());
        assertEquals("UNCONFIRMED", service.attempts("TEST", job.id()).get(0).status());
        assertTrue(repository.candidates(16).isEmpty());
        verify(as2, times(1)).sendShipNotice(anyString(), any());
        verify(slots, times(2)).releaseSlots(anyString());
    }
    @Test void r020DefiniteTransportFailurePreservesEvidenceAndErrorStatus() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        when(as2.sendShipNotice(anyString(), any())).thenReturn(new As2Runtime.Event("failed-event", "TEST", "OUT", "message", "SEND_FAILED", "", "failure-detail", "hash", 1));
        service.dispatch(job);
        assertEquals("ERROR", service.get("TEST", job.id()).status());
        assertEquals("failed-event", service.get("TEST", job.id()).eventId());
        assertEquals("ERROR", service.attempts("TEST", job.id()).get(0).status());
        verify(as2, times(1)).sendShipNotice(anyString(), any());
        verify(slots).releaseSlots(anyString());
    }
    @Test void r020PostSendAuditFailureIsUnconfirmedRatherThanAnAutomaticRetry() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        when(as2.sendShipNotice(anyString(), any())).thenReturn(new As2Runtime.Event("event", "TEST", "OUT", "message", "MDN_VERIFIED", "", "valid", "hash", 1));
        var archive = mock(WorkflowPortArchive.class);
        doThrow(new IllegalStateException("audit failed after network")).when(archive).linkExecutions(anyString(), anyString(), anyString(), anyString());
        service.attachPortArchive(archive); service.dispatch(job); service.dispatch(job);
        assertEquals("UNCONFIRMED", service.get("TEST", job.id()).status());
        assertEquals("UNCONFIRMED", service.attempts("TEST", job.id()).get(0).status());
        assertTrue(repository.candidates(16).isEmpty());
        verify(as2, times(1)).sendShipNotice(anyString(), any());
        verify(slots, times(2)).releaseSlots(anyString());
    }
    @Test void r020ChangedFrozenIdentityFailsBeforeNetworkAndReleasesSlot() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        partner.setUsageIndicator("T"); service.dispatch(job);
        assertEquals("ERROR", service.get("TEST", job.id()).status());
        assertEquals("ERROR", service.attempts("TEST", job.id()).get(0).status());
        verify(as2, never()).sendShipNotice(anyString(), any());
        verify(slots).releaseSlots(anyString());
    }
    @Test void r020FrozenWireAndLeaseBudgetRemainExactAndNetworkIsOutsideTransaction() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        when(as2.sendShipNotice(anyString(), any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertArrayEquals(job.x12().getBytes(StandardCharsets.US_ASCII), (byte[]) call.getArgument(1));
            return new As2Runtime.Event("event", "TEST", "OUT", "message", "MDN_VERIFIED", "", "valid", "hash", 1);
        });
        service.dispatch(job);
        verify(slots).acquireSlots(eq("TEST"), anyString(), anyInt(), anyInt(), eq(TimeUnit.MINUTES.toMillis(75)));
        verify(slots).releaseSlots(anyString());
        assertEquals("SENT", service.get("TEST", job.id()).status());
        assertEquals("SENT", service.attempts("TEST", job.id()).get(0).status());
    }
}
