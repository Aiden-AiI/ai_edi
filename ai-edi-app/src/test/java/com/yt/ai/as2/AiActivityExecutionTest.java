package com.yt.ai.as2;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.runtime.AgentTrace;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiActivityExecutionTest {
    @TempDir Path dir;
    private final ObjectMapper json = new ObjectMapper();
    private final AiEvidenceRepository.Scope scope =
            new AiEvidenceRepository.Scope("P", 0, 200000, "", "", 1, 20);
    private AiEvidenceRepository store;
    private Order850Database orders;
    private AiModelService model;
    private OpenObserveLogService logs;
    private AiActivityService service;

    @BeforeEach void setup() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var initialized = PersistenceTestSupport.orderDatabase(ds, json);
        store = spy(PersistenceTestSupport.evidence(ds, json, initialized, dir.toString()));
        orders = mock(Order850Database.class);
        model = mock(AiModelService.class);
        logs = mock(OpenObserveLogService.class);
        service = new AiActivityService(store, orders, model, logs);
        facts(List.of());
        when(model.completeForHost(anyString(), anyString(), nullable(String.class), eq(4096))).thenAnswer(call -> {
            assertEquals("ACTIVITY",AgentTrace.phase());
            return "分析结果";
        });
    }

    @AfterEach void close() { service.stop(); }

    private void facts(List<Order850Runtime.Job> jobs) {
        var duplicate = new AiEvidenceRepository.Duplicate("MESSAGE_ID", "PRIVATE_PARTNER",
                "PRIVATE_REFERENCE", 4, 3, 1, "PRIVATE_FIRST", "PRIVATE_LAST");
        doReturn(new AiEvidenceRepository.Activity(scope, true, "", 20, 18, 2, 3, 1, 1,
                Map.of("IN:RECEIVED", 18L), List.of(duplicate), List.of(), jobs))
                .when(store).activity(scope, orders);
    }

    private List<Order850Runtime.Job> jobs(int count) {
        return IntStream.range(0, count).mapToObj(n -> new Order850Runtime.Job("job-" + n,
                "source", "P", "PRIVATE_ORDER_" + n, "T", "hash", null, "UNCONFIRMED", "",
                Instant.ofEpochMilli(100000).toString())).toList();
    }

    private OpenObserveLogService.Result logResult(String order) {
        return new OpenObserveLogService.Result(order, 0, 200000, "EVIDENCE_FOUND", "",
                List.of(), "", false);
    }

    private AiActivityService.Analysis await(String id) {
        return assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            while (true) {
                var result = service.get(id);
                if (Set.of("COMPLETED", "ERROR").contains(result.status())) return result;
                Thread.sleep(5);
            }
        });
    }

    private JsonNode modelPayload() throws Exception {
        var capture = ArgumentCaptor.forClass(String.class);
        verify(model).completeForHost(anyString(), capture.capture(), isNull(), eq(4096));
        return json.readTree(capture.getValue());
    }

    @Test void samplingAndAliasesPreserveStatisticsWithoutExportingOrderIdentifiers() throws Exception {
        facts(jobs(25));
        when(logs.search(anyString(), anyLong(), anyLong()))
                .thenAnswer(call -> logResult(call.getArgument(0)));
        var result = await(service.start(scope).id());
        assertEquals("COMPLETED", result.status());
        assertEquals("分析结果", result.text());
        assertEquals(3, result.evidence().size());
        var payload = modelPayload();
        assertEquals(18, payload.path("receipts").asInt());
        assertEquals(2, payload.path("outgoing").asInt());
        assertEquals(3, payload.path("duplicateReceipts").asInt());
        assertTrue(payload.path("indexComplete").asBoolean());
        assertEquals(20, payload.path("orderEvidence").size());
        assertEquals("ORDER-20", payload.path("orderEvidence").get(19).path("alias").asText());
        assertEquals(3, payload.path("externalEvidence").size());
        assertEquals("ORDER-3", payload.path("externalEvidence").get(2).path("orderAlias").asText());
        assertTrue(payload.path("orderEvidence").findValuesAsText("omsFinalStatus")
                .stream().allMatch("PENDING_VERIFICATION"::equals));
        for (String identifier : List.of("PRIVATE_ORDER", "PRIVATE_PARTNER", "PRIVATE_REFERENCE")) {
            assertFalse(payload.toString().contains(identifier));
        }
        verify(orders, times(20)).attempts(eq("P"), anyString());
        verify(logs, times(3)).search(anyString(), eq(0L), eq(1900000L));
        verify(logs, never()).search(eq("PRIVATE_ORDER_3"), anyLong(), anyLong());
    }

    @Test void logFailureDegradesEvidenceButDoesNotStopModelAnalysis() throws Exception {
        facts(jobs(1));
        when(logs.search(anyString(), anyLong(), anyLong())).thenThrow(new IllegalStateException("log unavailable"));
        var result = await(service.start(scope).id());
        assertEquals("COMPLETED", result.status());
        assertEquals("QUERY_ERROR", result.evidence().get(0).status());
        assertEquals("log unavailable", result.evidence().get(0).detail());
        assertEquals(scope.start(), result.evidence().get(0).start());
        assertEquals(scope.end(), result.evidence().get(0).end());
        assertEquals(1, modelPayload().path("externalEvidence").size());
    }

    @Test void modelFailureRetainsAlreadyCollectedExternalEvidence() throws Exception {
        facts(jobs(1));
        when(logs.search(anyString(), anyLong(), anyLong())).thenReturn(logResult("PRIVATE_ORDER_0"));
        when(model.completeForHost(anyString(), anyString(), nullable(String.class), eq(4096)))
                .thenThrow(new IllegalStateException("model unavailable"));
        var result = await(service.start(scope).id());
        assertEquals("ERROR", result.status());
        assertEquals("model unavailable", result.error());
        assertEquals("", result.text());
        assertEquals(1, result.evidence().size());
        assertEquals("PRIVATE_ORDER_0", result.evidence().get(0).orderId());
    }

    @Test void failedInitialClaimDoesNotCollectEvidenceOrCallModel() throws Exception {
        var attempted = new CountDownLatch(1);
        doAnswer(call -> { attempted.countDown(); return false; })
                .when(store).replace(eq("ANALYSIS"), anyString(), any(), any());
        var result = service.start(scope);
        assertTrue(attempted.await(5, TimeUnit.SECONDS));
        assertEquals("QUEUED", service.get(result.id()).status());
        verifyNoInteractions(model, logs);
    }

    @Test void expiredTaskCannotBeOverwrittenByLateModelCompletion() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var completed = new CountDownLatch(1);
        when(model.completeForHost(anyString(), anyString(), nullable(String.class), eq(4096))).thenAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return "晚返回结果";
        });
        doAnswer(call -> {
            Object result = call.callRealMethod();
            Object next = call.getArgument(3);
            if (next instanceof AiActivityService.Analysis analysis && analysis.status().equals("COMPLETED")) {
                completed.countDown();
            }
            return result;
        }).when(store).replace(eq("ANALYSIS"), anyString(), any(), any());
        try {
            var task = service.start(scope);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            store.expireTasks(System.currentTimeMillis() + 1000);
            var expired = service.get(task.id());
            assertEquals("ERROR", expired.status());
            release.countDown();
            assertTrue(completed.await(5, TimeUnit.SECONDS));
            assertEquals(expired, service.get(task.id()));
            assertEquals("", service.get(task.id()).text());
        } finally { release.countDown(); }
    }

    @Test void rejectedSubmissionAfterShutdownPersistsQueueErrorWithoutModelCall() {
        service.stop();
        var result = service.start(scope);
        assertEquals("ERROR", result.status());
        assertEquals("分析队列已满", result.error());
        verifyNoInteractions(model, logs);
    }

    @Test void invalidScopeFailsBeforeTaskIsSaved() {
        doThrow(new IllegalArgumentException("invalid scope")).when(store).activity(scope, orders);
        assertThrows(IllegalArgumentException.class, () -> service.start(scope));
        assertTrue(service.recent("P").isEmpty());
        verifyNoInteractions(model, logs);
    }
}
