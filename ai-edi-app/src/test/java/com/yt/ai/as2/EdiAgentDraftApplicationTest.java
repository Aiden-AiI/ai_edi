package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.types.enums.EdiEnum;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EdiAgentDraftApplicationTest {
    @TempDir Path dir;
    private AiEvidenceRepository store;
    private EdiAgentService agent;
    private PartnerConfigurationService partners;
    private Order850Runtime orders;
    private As2Runtime as2;

    @BeforeEach void setup() throws Exception {
        var json = new ObjectMapper();
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var db = PersistenceTestSupport.orderDatabase(ds, json);
        store = spy(PersistenceTestSupport.evidence(ds, json, db, dir.toString()));
        partners = mock(PartnerConfigurationService.class);
        orders = mock(Order850Runtime.class);
        when(orders.workflow("P")).thenReturn(new Order850Runtime.Workflow("P", true, 7, List.of()));
        as2 = mock(As2Runtime.class);
        agent = new EdiAgentService(store, mock(AiModelService.class), db, orders, partners,
                mock(OpenObserveLogService.class), as2, json);
    }

    @AfterEach void close() { agent.stop(); }

    private EdiAgentService.Plan save(String kind, String status, List<String> missing) {
        Map<String, Object> fields = kind.equals("WORKFLOW")
                ? Map.of("partnerCode", "P", "workflowRevision", 7, "template", "inbound_850_to_http")
                : Map.of("partnerCode", "P", "partnerName", "Partner", "as2Id", "REMOTE", "selfAs2Id", "SELF",
                         "as2Url", "https://example.com/as2", "signAlgorithm", "SHA-256",
                         "encryptAlgorithm", "AES256_CBC", "compress", false, "mdnMode", "SYNC", "mdnSigned", true);
        var plan = new EdiAgentService.Plan("plan", "conversation", kind, status, fields,
                missing, "", Instant.now().toString());
        store.put("PLAN", plan.id(), plan.conversationId(), plan);
        return plan;
    }

    private void noWrites() throws Exception {
        verify(partners, never()).create(any());
        verify(orders, never()).configureWorkflow(anyString(), anyBoolean(), anyInt());
    }

    @Test void connectivityTestSendsOnlyAfterConfirmationAndOnlyOnce() throws Exception {
        var plan = new EdiAgentService.Plan("plan", "conversation", "AS2_TEST", "DRAFT", Map.of("partnerCode", "P", "as2Url", "https://example.com/as2"),
                List.of(), "", Instant.now().toString());
        store.put("PLAN", plan.id(), plan.conversationId(), plan);
        var sample = mock(com.yt.ai.domain.translation.service.X12TestMessageGenerator.Sample.class);
        when(sample.content()).thenReturn("ISA*00~");
        when(as2.testMessage(eq("P"), any())).thenReturn(sample);
        when(as2.send(eq("P"), any(), eq(true))).thenReturn(new As2Runtime.Event("evt-1", "P", "OUT", "m", "MDN_VERIFIED", "", "", "h", 7));

        assertThrows(IllegalArgumentException.class, () -> agent.apply("plan", false));
        verify(as2, never()).send(anyString(), any(), anyBoolean());
        var done = agent.apply("plan", true);
        assertEquals("APPLIED", done.status()); assertEquals("evt-1", done.fields().get("eventId"));
        assertTrue(done.detail().contains("已收到并验证通过"));
        assertEquals("APPLIED", agent.apply("plan", true).status());
        verify(as2, times(1)).send(anyString(), any(), anyBoolean());
        noWrites();
    }

    @Test void failedConnectivitySendIsRecordedAsFailed() throws Exception {
        var plan = new EdiAgentService.Plan("plan", "conversation", "AS2_TEST", "DRAFT", Map.of("partnerCode", "P"),
                List.of(), "", Instant.now().toString());
        store.put("PLAN", plan.id(), plan.conversationId(), plan);
        when(as2.testMessage(eq("P"), any())).thenThrow(new IllegalStateException("缺少伙伴证书"));
        assertThrows(IllegalStateException.class, () -> agent.apply("plan", true));
        assertEquals("FAILED", agent.plan("plan").status());
        assertTrue(agent.plan("plan").detail().contains("缺少伙伴证书"));
    }

    @Test void confirmationIsCheckedBeforeLoadingPlan() {
        assertEquals("请核对并确认应用草稿",
                assertThrows(IllegalArgumentException.class, () -> agent.apply("missing", false)).getMessage());
        verify(store, never()).get(eq("PLAN"), anyString(), eq(EdiAgentService.Plan.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"APPLYING", "REVIEW_REQUIRED"})
    void nonDraftCannotBeApplied(String status) throws Exception {
        save("WORKFLOW", status, List.of());
        assertThrows(IllegalStateException.class, () -> agent.apply("plan", true));
        assertEquals(status, agent.plan("plan").status());
        noWrites();
    }

    @Test void incompleteDraftIsNotClaimed() throws Exception {
        save("PARTNER", "DRAFT", List.of("as2Id"));
        assertThrows(IllegalStateException.class, () -> agent.apply("plan", true));
        assertEquals("DRAFT", agent.plan("plan").status());
        verify(store, never()).replace(eq("PLAN"), anyString(), any(), any());
        noWrites();
    }

    @Test void duplicatePartnerDoesNotOverwriteExistingConfiguration() throws Exception {
        save("PARTNER", "DRAFT", List.of());
        when(partners.list()).thenReturn(List.of(PartnerEntity.builder().partnerCode("P").build()));
        assertEquals("伙伴编码已存在，草稿不会覆盖已有配置",
                assertThrows(IllegalArgumentException.class, () -> agent.apply("plan", true)).getMessage());
        assertEquals("DRAFT", agent.plan("plan").status());
        noWrites();
    }

    @Test void changedWorkflowRevisionRemainsDraft() throws Exception {
        save("WORKFLOW", "DRAFT", List.of());
        when(orders.workflow("P")).thenReturn(new Order850Runtime.Workflow("P", true, 8, List.of()));
        assertEquals("工作流已变化，请重新生成草稿核对",
                assertThrows(IllegalStateException.class, () -> agent.apply("plan", true)).getMessage());
        assertEquals("DRAFT", agent.plan("plan").status());
        noWrites();
    }

    @Test void confirmedPartnerIsCreatedDisabledAndRepeatedApplicationIsIdempotent() throws Exception {
        save("PARTNER", "DRAFT", List.of());
        var done = agent.apply("plan", true);
        assertEquals("APPLIED", done.status());
        assertEquals(done, agent.apply("plan", true));
        var entity = ArgumentCaptor.forClass(PartnerEntity.class);
        verify(partners).create(entity.capture());
        assertEquals(EdiEnum.PartnerStatus.DISABLED, entity.getValue().getStatus());
        verify(orders).configureWorkflow("P", false, 7);
        var audit = store.list("TOOL", "conversation", Map.class);
        assertEquals(1, audit.size());
        assertEquals("apply_plan", audit.get(0).get("tool"));
        assertEquals("APPLIED", audit.get(0).get("status"));
    }

    @Test void competingApplicationsExecuteConfigurationOnce() throws Exception {
        save("WORKFLOW", "DRAFT", List.of());
        var barrier = new CyclicBarrier(2);
        var reads = new AtomicInteger();
        doAnswer(invocation -> {
            Object plan = invocation.callRealMethod();
            if (reads.incrementAndGet() <= 2) barrier.await(5, TimeUnit.SECONDS);
            return plan;
        }).when(store).get("PLAN", "plan", EdiAgentService.Plan.class);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var tasks = new ArrayList<Future<String>>();
            for (int n = 0; n < 2; n++) tasks.add(pool.submit(() -> {
                try { return agent.apply("plan", true).status(); }
                catch (IllegalStateException ex) { return ex.getMessage(); }
            }));
            var outcomes = new ArrayList<String>();
            for (var task : tasks) outcomes.add(task.get(10, TimeUnit.SECONDS));
            assertEquals(1, Collections.frequency(outcomes, "APPLIED"));
            assertEquals(1, Collections.frequency(outcomes, "草稿已被其他请求处理，请刷新"));
            verify(orders).configureWorkflow("P", false, 7);
            assertEquals("APPLIED", agent.plan("plan").status());
            assertEquals(1, store.list("TOOL", "conversation", Map.class).size());
        } finally { pool.shutdownNow(); }
    }

    @Test void partnerCreationFailureRequiresReviewWithoutAutomaticRetry() throws Exception {
        save("PARTNER", "DRAFT", List.of());
        var failure = new IllegalStateException("creation interrupted");
        when(partners.create(any())).thenThrow(failure);
        assertSame(failure, assertThrows(IllegalStateException.class, () -> agent.apply("plan", true)));
        assertEquals("REVIEW_REQUIRED", agent.plan("plan").status());
        assertThrows(IllegalStateException.class, () -> agent.apply("plan", true));
        verify(partners).create(any());
        verify(orders, never()).configureWorkflow(anyString(), anyBoolean(), anyInt());
        assertTrue(store.list("TOOL", "conversation", Map.class).isEmpty());
    }

    @Test void workflowFailureAfterPartnerCreationRetainsPartialSaveWarning() throws Exception {
        save("PARTNER", "DRAFT", List.of());
        var failure = new IllegalStateException("workflow interrupted");
        when(orders.configureWorkflow("P", false, 7)).thenThrow(failure);
        assertSame(failure, assertThrows(IllegalStateException.class, () -> agent.apply("plan", true)));
        var plan = agent.plan("plan");
        assertEquals("REVIEW_REQUIRED", plan.status());
        assertEquals("保存中断，可能已创建部分配置，请核对伙伴档案后处理，未自动重试。", plan.detail());
        assertThrows(IllegalStateException.class, () -> agent.apply("plan", true));
        verify(partners).create(any());
        verify(orders).configureWorkflow("P", false, 7);
        assertTrue(store.list("TOOL", "conversation", Map.class).isEmpty());
    }

    @Test void lostCompletionClaimRequiresReviewAfterConfigurationWrite() throws Exception {
        save("WORKFLOW", "DRAFT", List.of());
        doAnswer(invocation -> {
            var next = (EdiAgentService.Plan) invocation.getArgument(3);
            return next.status().equals("APPLIED") ? false : invocation.callRealMethod();
        }).when(store).replace(eq("PLAN"), eq("plan"), any(), any());
        assertEquals("保存任务已超时，请核对已有配置",
                assertThrows(IllegalStateException.class, () -> agent.apply("plan", true)).getMessage());
        verify(orders).configureWorkflow("P", false, 7);
        assertEquals("REVIEW_REQUIRED", agent.plan("plan").status());
        assertTrue(store.list("TOOL", "conversation", Map.class).isEmpty());
    }

    @Test void failedAuditAfterSavingConfigurationStillRequiresReview() throws Exception {
        save("WORKFLOW", "DRAFT", List.of());
        var failure = new IllegalStateException("audit unavailable");
        doThrow(failure).when(store).put(eq("TOOL"), anyString(), anyString(), any());
        assertSame(failure, assertThrows(IllegalStateException.class, () -> agent.apply("plan", true)));
        assertEquals("REVIEW_REQUIRED", agent.plan("plan").status());
        verify(orders).configureWorkflow("P", false, 7);
    }
}
