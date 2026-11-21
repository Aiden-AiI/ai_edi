package com.yt.ai.order855;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.as2.As2Runtime;
import com.yt.ai.as2.Order850Database;
import com.yt.ai.config.OrderWorkerSettings;
import com.yt.ai.domain.mapping.service.MappingFormats;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.adapter.repository.IControlNumberRepository;
import com.yt.ai.infrastructure.adapter.repository.Order855Repository;
import com.yt.ai.infrastructure.adapter.repository.WorkflowMappingRepository;
import com.yt.ai.infrastructure.dao.Order855Mapper;
import com.yt.ai.infrastructure.dao.WorkflowMappingMapper;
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

class Order855ServiceTest {
    WorkflowMappingService mapping;
    Order855Service service; IOrder855Repository repository; StaediTranslationService translation;
    PartnerEntity partner; As2Runtime as2; JdbcTemplate jdbc; String sample; Order850Database slots;
    static final String TOKEN="0123456789abcdef0123456789abcdef";
    @Test void longRunningSendRetainsOwnerAndCompletesAfterTenMinutes() throws Exception {
        partner.setConnectTimeoutMs(600000); partner.setReadTimeoutMs(3600000);
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        when(as2.sendOrderConfirmation(anyString(), any())).thenAnswer(invocation -> {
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
        verify(as2, times(1)).sendOrderConfirmation(anyString(), any());
    }
    @Test void concurrencySlotCoversAllSupportedTransportTimeouts() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        when(as2.sendOrderConfirmation(anyString(), any())).thenReturn(
            new As2Runtime.Event("event", "TEST", "OUT", "m", "MDN_VERIFIED", "", "valid", "", 1));
        service.dispatch(job);
        var duration = ArgumentCaptor.forClass(Long.class);
        verify(slots).acquireSlots(eq("TEST"), anyString(), anyInt(), anyInt(), duration.capture());
        assertTrue(duration.getValue() > 600000L + 3600000L,
            "slot must cover maximum connect + response timeout and completion budget");
    }
    @BeforeEach void setup() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(source); repository = new Order855Repository(new Order855Mapper(source, true));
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
        mapping = new WorkflowMappingService(new WorkflowMappingRepository(new WorkflowMappingMapper(source, new ObjectMapper(), true)), repository, partners);
        service = new Order855Service(repository, partners, new ObjectMapper(), translation, as2, slots, new OrderWorkerSettings(), mapping);
        sample = new String(getClass().getResourceAsStream("/order855/confirmation.json").readAllBytes(), StandardCharsets.UTF_8);
        service.attachWorkflow("TEST");
        service.configure("TEST", new Order855Service.ConfigurationInput(true, false, TOKEN));
    }
    @AfterEach void close() { service.shutdown(); }
    @Test void independentRegisterIncludesAllPartnersAndKeepsHistoryWhenWorkflowRemoved() {
        var first = service.receive("TEST", sample);
        repository.createOrGet(new IOrder855Repository.Job("other-job", "OTHER", "SO-OTHER", first.purchaseOrder(), "hash",
                first.json(), first.x12(), "ERROR", null, "test", first.createdAt() + 1, first.updatedAt()));
        jdbc.update("DELETE FROM edi_order855_workflow WHERE partner_code='TEST'");
        var controller = new ConfirmationRecordsController(service);
        var all = controller.page(null, 1, 20, null, null).getData();
        assertEquals(2, all.total());
        assertEquals(Set.of("TEST", "OTHER"), all.items().stream().map(Order855Controller.Summary::partnerCode)
                .collect(Collectors.toSet()));
        assertEquals(1, controller.page("TEST", 1, 20, " " + first.purchaseOrder() + " ", "READY").getData().total());
        assertEquals(0, controller.page("TEST", 1, 20, null, "ERROR").getData().total());
        assertEquals(1, controller.page("", 1, 20, null, "ERROR").getData().total());
        var next = controller.page("", 2, 1, null, null).getData();
        assertEquals(2, next.total()); assertEquals(first.id(), next.items().get(0).id());
        assertEquals(0, controller.page("", 1, 20, "' OR 1=1 --", null).getData().total());
        assertThrows(IllegalArgumentException.class, () -> controller.page("", 0, 20, null, null));
        assertThrows(IllegalArgumentException.class, () -> controller.page("", 1, 101, null, null));
        assertThrows(IllegalArgumentException.class, () -> controller.page("", 1, 20, null, "BOGUS"));
        verifyNoInteractions(as2);
    }
    @Test void directlyGeneratesExactBusinessSegmentsAndValidEnvelope() {
        var preview = service.preview("TEST", sample);
        assertTrue(preview.x12().contains("BAK*00*AC*5843944*20261005*SO1060528461*20261005^REF*IA*4659^TD5*****STANDARD SHIPPING^PO1*1*1*EA*99.00000000**VP*YHTFF00007*BP*S176192^DTM*017*20261007^CTT*1^AMT*TT*99.00000000^"));
        var parsed = translation.parse(new ByteArrayInputStream(preview.x12().getBytes(StandardCharsets.US_ASCII)));
        assertFalse(parsed.hasErrors()); assertEquals("PR", parsed.interchange().groups().get(0).functionalId());
        assertEquals("855", parsed.interchange().groups().get(0).transactions().get(0).transactionSetCode());
        assertEquals("BAK", preview.businessSegments().get(0).tag());
        assertTrue(preview.businessSegments().stream().noneMatch(segment -> Set.of("ISA", "GS", "ST", "SE").contains(segment.tag())));
        assertTrue(preview.x12().contains("SE*9*")); assertEquals("P", parsed.interchange().usageIndicator());
        assertEquals(0, repository.page("TEST", 1, 20).total());
    }
    @Test void decimalPrecisionIsPreservedAndBadSummaryRejected() {
        assertThrows(IllegalArgumentException.class, () -> service.preview("TEST", sample.replace("\"TotalAmountOfOrder\": \"99.00000000\"", "\"TotalAmountOfOrder\": \"98.99\"")));
        assertThrows(IllegalArgumentException.class, () -> service.preview("TEST", sample.replace("\"TotalNumberOfItems\": \"1\"", "\"TotalNumberOfItems\": \"2\"")));
    }
    @Test void invalidDatesDelimiterInjectionAndUnknownStatusRejected() {
        assertThrows(IllegalArgumentException.class, () -> service.preview("TEST", sample.replace("20261007", "20260230")));
        assertThrows(IllegalArgumentException.class, () -> service.preview("TEST", sample.replace("YHTFF00007", "BAD*SKU")));
        assertThrows(IllegalArgumentException.class, () -> service.preview("TEST", sample.replace("\"AC\"", "\"RJ\"")));
        assertThrows(IllegalArgumentException.class, () -> service.preview("TEST", sample.replace("20261007", "20261004")));
    }
    @Test void multiLineCountsSegmentsAndRejectsDuplicateLineNumbers() throws Exception {
        var tree = new ObjectMapper().readTree(sample);
        var items = (ArrayNode) tree.at("/OrderConfirmation/OrderDetails/OrderItem");
        var next = items.get(0).deepCopy(); items.add(next);
        ((ObjectNode)tree.at("/OrderConfirmation/OrderSummary")).put("TotalNumberOfItems", "2").put("TotalAmountOfOrder", "198.00000000");
        assertThrows(IllegalArgumentException.class, () -> service.preview("TEST", tree.toString()));
        ((ObjectNode) next).put("LineNumber", "2");
        var x12 = service.preview("TEST", tree.toString()).x12(); assertTrue(x12.contains("SE*11*")); assertTrue(x12.contains("CTT*2^"));
    }
    @Test void repeatedWebhookKeepsOneFrozenTaskAndChangedContentConflicts() {
        var first = service.receive("TEST", sample); var duplicate = service.receive("TEST", sample.replace("\n", ""));
        assertEquals(first.id(), duplicate.id()); assertEquals(first.x12(), duplicate.x12()); assertEquals("READY", first.status());
        var conflict = assertThrows(ResponseStatusException.class, () -> service.receive("TEST", sample.replace("20261007", "20261008")));
        assertEquals(409, conflict.getStatusCode().value()); assertEquals(1, repository.page("TEST", 1, 20).total());
        verifyNoInteractions(as2);
    }
    @Test void partnerScopedTokenIsHashedAndNeverReturned() {
        service.authenticate("TEST", "Bearer " + TOKEN);
        assertThrows(ResponseStatusException.class, () -> service.authenticate("TEST", "Bearer wrong"));
        assertThrows(ResponseStatusException.class, () -> service.authenticate("OTHER", "Bearer " + TOKEN));
        assertNotEquals(TOKEN, repository.configuration("TEST").tokenHash());
        assertFalse(service.configuration("TEST").toString().contains(TOKEN));
        service.configure("TEST", new Order855Service.ConfigurationInput(false, false, ""));
        assertThrows(ResponseStatusException.class, () -> service.authenticate("TEST", "Bearer " + TOKEN));
    }
    @Test void sendRequiresConfirmationAndSuccessDoesNotRepeat() throws Exception {
        var job = service.receive("TEST", sample);
        assertThrows(IllegalArgumentException.class, () -> service.queue("TEST", job.id(), false, null));
        service.queue("TEST", job.id(), true, null);
        when(as2.sendOrderConfirmation(eq("TEST"), any())).thenReturn(new As2Runtime.Event("event", "TEST", "OUT", "m", "MDN_VERIFIED", "", "valid MDN", "", 1));
        service.dispatch(job); service.dispatch(job);
        assertEquals("SENT", service.get("TEST", job.id()).status()); assertEquals("event", service.get("TEST", job.id()).eventId());
        verify(as2, times(1)).sendOrderConfirmation(eq("TEST"), any()); assertEquals(1, service.attempts("TEST", job.id()).size());
        assertThrows(IllegalArgumentException.class, () -> service.queue("TEST", job.id(), true, null));
    }
    @Test void uncertaintyNeedsExplicitReviewAndRetainsAttemptHistory() throws Exception {
        service.configure("TEST", new Order855Service.ConfigurationInput(true, true, ""));
        var job = service.receive("TEST", sample);
        when(as2.sendOrderConfirmation(anyString(), any())).thenThrow(new IOException("timeout"));
        service.dispatch(job); assertEquals("UNCONFIRMED", service.get("TEST", job.id()).status()); assertTrue(repository.candidates(16).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> service.queue("TEST", job.id(), true, ""));
        service.queue("TEST", job.id(), true, "已向买方核对未收到，允许重新发送");
        doReturn(new As2Runtime.Event("event", "TEST", "OUT", "m", "MDN_VERIFIED", "", "valid", "", 1)).when(as2).sendOrderConfirmation(anyString(), any());
        service.dispatch(job); assertEquals(2, service.attempts("TEST", job.id()).size());
    }
    @Test void expiredLeaseCannotBeFinishedByOldOwnerOrAutoReplayed() {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        assertTrue(repository.claim("TEST", job.id(), "owner", System.currentTimeMillis() - 1)); repository.recover(System.currentTimeMillis());
        repository.finish(job.id(), "owner", "SENT", "old-event", "late completion");
        assertEquals("UNCONFIRMED", service.get("TEST", job.id()).status()); assertEquals("UNCONFIRMED", service.attempts("TEST", job.id()).get(0).status());
        assertTrue(repository.candidates(16).isEmpty());
    }
    @Test void competingClaimsOnlyStartOneAttempt() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        var pool = Executors.newFixedThreadPool(4);
        try {
            var tasks = new ArrayList<Callable<Boolean>>();
            for (int i=0;i<8;i++) tasks.add(() -> repository.claim("TEST", job.id(), UUID.randomUUID().toString(), System.currentTimeMillis()+600000));
            long successes=0; for (var f:pool.invokeAll(tasks)) if(f.get()) successes++;
            assertEquals(1, successes); assertEquals(1, service.attempts("TEST", job.id()).size());
        } finally { pool.shutdownNow(); }
    }
    @Test void disablePausesQueuedJobsAndOtherPartnerCannotReadThem() {
        service.configure("TEST", new Order855Service.ConfigurationInput(true, true, "")); var job=service.receive("TEST",sample);
        service.configure("TEST", new Order855Service.ConfigurationInput(false, false, ""));
        assertTrue(repository.candidates(16).isEmpty()); service.dispatch(job); verifyNoInteractions(as2);
        assertThrows(IllegalArgumentException.class, () -> repository.get("OTHER", job.id()));
    }
    @Test void malformedMissingDuplicateAndTrailingJsonAreRejected() {
        for (String invalid : List.of("null", "{}", "[]", sample + " {}", sample.replace("\"ConfirmationStatus\": \"AC\"", "\"ConfirmationStatus\": \"AC\", \"ConfirmationStatus\": \"AC\"")))
            assertThrows(IllegalArgumentException.class, () -> service.receive("TEST", invalid));
    }
    @Test void changedPartnerIdentityBlocksFrozenConfirmationBeforeTransport() {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        partner.setUsageIndicator("T"); service.dispatch(job);
        assertEquals("ERROR", service.get("TEST", job.id()).status()); verifyNoInteractions(as2);
        var fresh = service.receive("TEST", sample);
        assertNotEquals(job.id(), fresh.id());
        assertEquals("ERROR", service.get("TEST", job.id()).status());
        verifyNoInteractions(as2);
    }
    @Test void webhookConfigurationRequiresAttachedWorkflow() {
        jdbc.update("DELETE FROM edi_order855_workflow WHERE partner_code='TEST'");
        assertThrows(IllegalArgumentException.class, () -> service.configuration("TEST"));
        assertThrows(IllegalArgumentException.class, () -> service.configure("TEST", new Order855Service.ConfigurationInput(true, true, TOKEN)));
        assertThrows(ResponseStatusException.class, () -> service.authenticate("TEST", "Bearer " + TOKEN));
        service.attachWorkflow("TEST");
        assertTrue(service.configuration("TEST").enabled());
    }
    @Test void pausingWorkflowBlocksWebhookAndQueuedDeliveryWithoutDiscardingHistory() {
        service.configure("TEST", new Order855Service.ConfigurationInput(true, true, ""));
        var job = service.receive("TEST", sample);
        service.updateWorkflow("TEST", false, 1);
        assertThrows(IllegalArgumentException.class, () -> service.updateWorkflow("TEST", true, 1));
        assertThrows(ResponseStatusException.class, () -> service.authenticate("TEST", "Bearer " + TOKEN));
        assertThrows(IllegalArgumentException.class, () -> service.receive("TEST", sample));
        assertTrue(repository.candidates(16).isEmpty()); service.dispatch(job); verifyNoInteractions(as2);
        assertEquals("QUEUED", service.get("TEST", job.id()).status());
        service.updateWorkflow("TEST", true, 2); assertEquals(1, repository.candidates(16).size());
    }
    @Test void currentOrderStateMatchesPurchaseOrderPartnerAndUsageAndTracksDelivery() throws Exception {
        var body = new ObjectMapper().readTree("{\"yt_order\":{}}");
        var production = new Order850Models.Job("p", "source", "TEST", "5843944", "P", "h", body, "SYNCED", "synced", "now");
        var test = new Order850Models.Job("t", "source", "TEST", "5843944", "T", "h", body, "SYNCED", "synced", "now");
        var other = new Order850Models.Job("o", "source", "OTHER", "5843944", "P", "h", body, "SYNCED", "synced", "now");
        var page = List.of(production, test, other);
        assertEquals("待订单确认", service.currentStates(page).get("p").label());
        var confirmation = service.receive("TEST", sample);
        var states = service.currentStates(page);
        assertEquals(confirmation.id(), states.get("p").confirmationId()); assertEquals("AC", states.get("p").confirmationStatus());
        assertNull(states.get("t").confirmationId()); assertNull(states.get("o").confirmationId());
        service.queue("TEST", confirmation.id(), true, null);
        when(as2.sendOrderConfirmation(eq("TEST"), any())).thenReturn(new As2Runtime.Event("event", "TEST", "OUT", "m", "MDN_VERIFIED", "", "valid", "", 1));
        service.dispatch(confirmation); assertEquals("SENT", service.currentStates(page).get("p").deliveryStatus());
    }
    @Test void editableMappingChangesLiveWebhookButKeepsExistingFrozenMessagesAndRejectsStaleSaves() throws Exception {
        var first = service.receive("TEST", sample);
        var old = mapping.get("TEST", "855");
        var rules = old.rules().stream().map(r -> r.target().equals("TD5.TD505")
            ? new OrderMappingEngine.Rule("ORDER", "", r.target(), "CONSTANT", "GROUND", true) : r).toList();
        var changed = new OrderMappingEngine.Config(old.revision(), rules, old.template(), old.detailPath(), old.sourceTemplate(), old.sourceName(), old.targetName(), old.sourceLoop(), old.outputFormat(), old.targetXmlTemplate());
        assertEquals(1, mapping.save("TEST", "855", changed).revision());
        assertThrows(IllegalArgumentException.class, () -> mapping.save("TEST", "855", changed));
        assertTrue(service.preview("TEST", sample).x12().contains("TD5*****GROUND^"));
        assertEquals(first.x12(), service.receive("TEST", sample).x12());
        var next = service.receive("TEST", sample.replace("SO1060528461", "SO-NEW"));
        assertTrue(next.x12().contains("TD5*****GROUND^"));
        assertTrue(service.get("TEST", first.id()).x12().contains("TD5*****STANDARD SHIPPING^"));
        assertEquals("WORKFLOW_MAP_855_R1", service.preview("TEST", sample).profile());
        verifyNoInteractions(as2);
    }
    @Test void changingSourceTemplateSupportsAnotherJsonShapeWithoutChangingWebhookCode() throws Exception {
        var old = mapping.get("TEST", "855");
        var alternate = sample.replace("OrderConfirmation", "Confirmation");
        var rules = old.rules().stream().map(r -> new OrderMappingEngine.Rule(r.scope(), r.source().replace("OrderConfirmation/", "Confirmation/"), r.target(), r.transform(), r.value(), r.required(), r.sourceScope(), r.condition())).toList();
        var changed = new OrderMappingEngine.Config(0, rules, old.template(), old.detailPath(), MappingFormats.source(alternate), "alternate.json", old.targetName(), "Confirmation/OrderDetails/OrderItem", "X12", null);
        mapping.save("TEST", "855", changed);
        var job = service.receive("TEST", alternate);
        assertEquals("SO1060528461", job.orderId()); assertEquals("5843944", job.purchaseOrder());
        assertTrue(job.x12().contains("PO1*1*1*EA*99.00000000**VP*YHTFF00007*BP*S176192^"));
        assertThrows(IllegalArgumentException.class, () -> service.preview("TEST", sample));
    }
    @Test void retriesOfLegacyHashRecordsKeepTheirOriginalFrozenX12() {
        var preview = service.preview("TEST", sample);
        var legacy = new IOrder855Repository.Job("legacy", "TEST", preview.orderId(), preview.purchaseOrder(), "legacy-property-order-hash", sample, preview.x12(), "READY", null, "old", 1, 1);
        repository.createOrGet(legacy);
        assertEquals("legacy", service.receive("TEST", sample).id());
        assertEquals(legacy.x12(), service.receive("TEST", sample).x12());
        partner.setUsageIndicator("T");
        assertNotEquals(legacy.id(), service.receive("TEST", sample).id());
        assertEquals(legacy.x12(), repository.get("TEST", legacy.id()).x12());
    }
    @Test void mappingSaveRejectsWrongOutputAndInvalidBusinessTemplateBeforePersisting() {
        var old = mapping.get("TEST", "855");
        var wrong = new OrderMappingEngine.Config(0, old.rules(), old.template(), old.detailPath(), old.sourceTemplate(), old.sourceName(), old.targetName(), old.sourceLoop(), "JSON", null);
        assertThrows(IllegalArgumentException.class, () -> mapping.save("TEST", "855", wrong));
        var missing = new OrderMappingEngine.Config(0, List.of(), new ObjectMapper().createObjectNode(), null, old.sourceTemplate(), old.sourceName(), old.targetName(), null, "X12", null);
        assertThrows(IllegalArgumentException.class, () -> mapping.save("TEST", "855", missing));
        assertEquals(0, mapping.get("TEST", "855").revision());
    }
    @Test void upgradeMigratesConfiguredPortsAndPreservesPausedWorkflow() {
        service.updateWorkflow("TEST", false, 1);
        new Order855Mapper(jdbc.getDataSource(), true);
        assertFalse(service.workflow("TEST").enabled()); assertEquals(2, service.workflow("TEST").revision());
        jdbc.update("DELETE FROM edi_order855_workflow WHERE partner_code='TEST'");
        new Order855Mapper(jdbc.getDataSource(), true);
        assertNotNull(service.workflow("TEST")); assertTrue(service.configuration("TEST").tokenConfigured());
    }
    @Test void sameBusinessNumberInTestAndProductionCreatesSeparateFrozenTasks() {
        partner.setUsageIndicator("T");
        var test = service.receive("TEST", sample);
        partner.setUsageIndicator("P");
        var production = service.receive("TEST", sample);
        assertNotEquals(test.id(), production.id());
        assertEquals(production.id(), service.receive("TEST", sample).id());
        assertEquals(1, service.page("TEST",1,20).total());
        assertEquals(production.id(), service.page("TEST",1,20).items().get(0).id());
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
        verify(as2, never()).sendOrderConfirmation(anyString(), any());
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
        verify(as2, never()).sendOrderConfirmation(anyString(), any());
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
        verify(as2, never()).sendOrderConfirmation(anyString(), any());
        verify(slots).releaseSlots(anyString());
    }
    @Test void r020ConcurrentDispatchSendsAndCreatesAttemptOnlyOnce() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        when(as2.sendOrderConfirmation(anyString(), any())).thenReturn(new As2Runtime.Event("event", "TEST", "OUT", "message", "MDN_VERIFIED", "", "valid", "hash", 1));
        var pool = Executors.newFixedThreadPool(8); var start = new CountDownLatch(1);
        try {
            var results = new ArrayList<Future<?>>();
            for (int i = 0; i < 8; i++) results.add(pool.submit(() -> { try { start.await(); service.dispatch(job); } catch (InterruptedException e) { throw new RuntimeException(e); } }));
            start.countDown(); for (var result : results) result.get(10, TimeUnit.SECONDS);
        } finally { pool.shutdownNow(); }
        assertEquals("SENT", service.get("TEST", job.id()).status());
        assertEquals(1, service.attempts("TEST", job.id()).size());
        verify(as2, times(1)).sendOrderConfirmation(anyString(), any());
        verify(slots, times(8)).releaseSlots(anyString());
    }
    @Test void r020TransportTimeoutRemainsUnconfirmedAndNeverAutoReplays() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        when(as2.sendOrderConfirmation(anyString(), any())).thenThrow(new IOException("timeout"));
        service.dispatch(job); repository.recover(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(76)); service.dispatch(job);
        assertEquals("UNCONFIRMED", service.get("TEST", job.id()).status());
        assertEquals("UNCONFIRMED", service.attempts("TEST", job.id()).get(0).status());
        assertTrue(repository.candidates(16).isEmpty());
        verify(as2, times(1)).sendOrderConfirmation(anyString(), any());
        verify(slots, times(2)).releaseSlots(anyString());
    }
    @Test void r020DefiniteTransportFailurePreservesEvidenceAndErrorStatus() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        when(as2.sendOrderConfirmation(anyString(), any())).thenReturn(new As2Runtime.Event("failed-event", "TEST", "OUT", "message", "SEND_FAILED", "", "failure-detail", "hash", 1));
        service.dispatch(job);
        assertEquals("ERROR", service.get("TEST", job.id()).status());
        assertEquals("failed-event", service.get("TEST", job.id()).eventId());
        assertEquals("ERROR", service.attempts("TEST", job.id()).get(0).status());
        verify(as2, times(1)).sendOrderConfirmation(anyString(), any());
        verify(slots).releaseSlots(anyString());
    }
    @Test void r020PostSendAuditFailureIsUnconfirmedRatherThanAnAutomaticRetry() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        when(as2.sendOrderConfirmation(anyString(), any())).thenReturn(new As2Runtime.Event("event", "TEST", "OUT", "message", "MDN_VERIFIED", "", "valid", "hash", 1));
        var archive = mock(WorkflowPortArchive.class);
        doThrow(new IllegalStateException("audit failed after network")).when(archive).linkExecutions(anyString(), anyString(), anyString(), anyString());
        service.attachPortArchive(archive); service.dispatch(job); service.dispatch(job);
        assertEquals("UNCONFIRMED", service.get("TEST", job.id()).status());
        assertEquals("UNCONFIRMED", service.attempts("TEST", job.id()).get(0).status());
        assertTrue(repository.candidates(16).isEmpty());
        verify(as2, times(1)).sendOrderConfirmation(anyString(), any());
        verify(slots, times(2)).releaseSlots(anyString());
    }
    @Test void r020ChangedFrozenIdentityFailsBeforeNetworkAndReleasesSlot() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        partner.setUsageIndicator("T"); service.dispatch(job);
        assertEquals("ERROR", service.get("TEST", job.id()).status());
        assertEquals("ERROR", service.attempts("TEST", job.id()).get(0).status());
        verify(as2, never()).sendOrderConfirmation(anyString(), any());
        verify(slots).releaseSlots(anyString());
    }
    @Test void r020FrozenWireAndLeaseBudgetRemainExactAndNetworkIsOutsideTransaction() throws Exception {
        var job = service.receive("TEST", sample); service.queue("TEST", job.id(), true, null);
        when(as2.sendOrderConfirmation(anyString(), any())).thenAnswer(call -> {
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
