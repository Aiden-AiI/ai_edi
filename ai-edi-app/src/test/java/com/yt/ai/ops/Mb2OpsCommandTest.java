package com.yt.ai.ops;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionCase;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.shared.contract.OpsWorkItemContracts.WorkItemStatus;
import com.yt.ai.governance.AuditLogService;
import com.yt.ai.governance.RbacInterceptor;
import com.yt.ai.governance.RbacService;
import com.yt.ai.infrastructure.adapter.repository.ExceptionHubRepository;
import com.yt.ai.infrastructure.adapter.repository.Order850Repository;
import com.yt.ai.infrastructure.dao.ExceptionHubMapper;
import com.yt.ai.infrastructure.dao.Ma1FoundationMapper;
import com.yt.ai.infrastructure.dao.OpsCommandMapper;
import com.yt.ai.infrastructure.dao.OpsWorkItemMapper;
import com.yt.ai.infrastructure.dao.OpsWorkItemMapper.WorkItemRow;
import com.yt.ai.infrastructure.dao.Order850Mapper;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.ops.OpsWorkItemService.AllowedCommand;
import com.yt.ai.ops.OpsWorkItemService.EvidenceLayer;
import com.yt.ai.ops.OpsWorkItemService.EvidenceLayerState;
import com.yt.ai.ops.OpsWorkItemService.WorkItemDetail;
import com.yt.ai.types.enums.RbacRole;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class Mb2OpsCommandTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-20T03:00:00Z");
    private static final long NOW_MS = FIXED_NOW.toEpochMilli();
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    private static final AdminPrincipal OP_P1 = new AdminPrincipal(
            RbacModels.DEFAULT_ORG_ID, "E_OP_P1", "P1运营", RbacRole.OPERATOR, Set.of("P1"), "SESSION");
    private static final AdminPrincipal OP_P2 = new AdminPrincipal(
            RbacModels.DEFAULT_ORG_ID, "E_OP_P2", "P2运营", RbacRole.OPERATOR, Set.of("P2"), "SESSION");
    private static final AdminPrincipal VIEWER_P1 = new AdminPrincipal(
            RbacModels.DEFAULT_ORG_ID, "E_VIEW_P1", "P1只读", RbacRole.VIEWER, Set.of("P1"), "SESSION");

    private final ObjectMapper json = new ObjectMapper();
    private OpsWorkItemMapper workItemMapper;
    private OpsCommandMapper commandMapper;
    private ExceptionHubRepository excRepo;
    private Order850Repository orderRepo;
    private OpsWorkItemService workItems;
    private OpsCommandService commands;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var ds = new DriverManagerDataSource(
                "jdbc:h2:mem:mb2_cmd_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        new Ma1FoundationMapper(ds, true);
        var excMapper = new ExceptionHubMapper(ds, true);
        var orderMapper = new Order850Mapper(ds, json, true);

        this.excRepo = new ExceptionHubRepository(excMapper);
        this.orderRepo = new Order850Repository(orderMapper);
        this.workItemMapper = new OpsWorkItemMapper(ds);
        this.commandMapper = new OpsCommandMapper(ds);

        this.workItems = new OpsWorkItemService(workItemMapper, FIXED_CLOCK);
        this.workItems.attachExceptionHubRepository(excRepo);
        this.workItems.attachOrder850Repository(orderRepo);
        this.workItems.attachObjectMapper(json);

        this.commands = new OpsCommandService(commandMapper, workItemMapper, json, FIXED_CLOCK);
        this.commands.attachExceptionHubRepository(excRepo);
        this.commands.attachOrder850Repository(orderRepo);

        RbacService rbac = mock(RbacService.class);
        when(rbac.localDevPrincipal()).thenReturn(OP_P1);
        OpsWorkItemController controller = new OpsWorkItemController(workItems, rbac);
        controller.attachCommandService(commands);

        this.mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new OpsControllerAdvice())
                .addInterceptors(new RbacInterceptor(mock(AuditLogService.class)))
                .build();
    }

    @Test
    void unconfirmed850DeliveredResolvesAuthoritativelyAndFlipsOmsPersistenceVerified() throws Exception {
        String srcId = sha("src-deliv-1");
        String jobId = sha("job-deliv-1");
        WorkItemRow wi = seedUnconfirmed850("P1", srcId, jobId, "PO-DELIV-1", "exc-deliv-1");

        WorkItemDetail before = workItems.detail(OP_P1, wi.workItemId(), null);
        assertEquals(2, before.allowedCommands().size());
        assertEquals("DELIVERED", before.allowedCommands().get(0).outcome());
        assertTrue(before.allowedCommands().stream().allMatch(c -> c.enabled() && !c.externalSend()));

        WorkItemDetail viewerDetail = workItems.detail(VIEWER_P1, wi.workItemId(), null);
        assertTrue(viewerDetail.allowedCommands().stream().allMatch(AllowedCommand::requiresNote));
        assertTrue(viewerDetail.allowedCommands().stream().noneMatch(AllowedCommand::enabled));

        withPrincipal(OP_P1, () -> mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", wi.workItemId())
                        .header("Idempotency-Key", "k-deliv-1")
                        .header("If-Match", "\"" + wi.sourceVersion() + "\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"DELIVERED\",\"note\":\"OMS已查单SO-7788\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0000"))
                .andExpect(jsonPath("$.data.outcome").value("DELIVERED"))
                .andExpect(jsonPath("$.data.idempotentReplay").value(false))
                .andExpect(jsonPath("$.data.externalSend").value(false))
                .andExpect(jsonPath("$.data.previousStatus").value("OPEN"))
                .andExpect(jsonPath("$.data.newStatus").value("RESOLVED"))
                .andExpect(jsonPath("$.data.sourceVersion").value(wi.sourceVersion() + 1L)));

        Order850Models.Job updatedJob = orderRepo.job(jobId);
        assertEquals("SYNCED", updatedJob.status());
        assertTrue(updatedJob.detail().startsWith("人工核对："));
        assertTrue(orderRepo.attempts("P1", jobId).stream()
                .anyMatch(a -> "RECONCILED_DELIVERED".equals(a.status())));
        assertEquals(ExceptionStatus.RESOLVED, excRepo.find(RbacModels.DEFAULT_ORG_ID, "exc-deliv-1").orElseThrow().status());

        WorkItemDetail after = workItems.detail(OP_P1, wi.workItemId(), null);
        Map<String, EvidenceLayer> layers = after.evidenceLayers().stream()
                .collect(Collectors.toMap(EvidenceLayer::layer, Function.identity()));
        assertEquals(EvidenceLayerState.VERIFIED, layers.get("OMS_DELIVERY").state());
        assertEquals(EvidenceLayerState.VERIFIED, layers.get("OMS_PERSISTENCE").state());
        assertTrue(after.allowedCommands().isEmpty());
    }

    @Test
    void unconfirmed850NotDeliveredMarksErrorAndSupportsWeakEtag() throws Exception {
        WorkItemRow wi = seedUnconfirmed850("P1", sha("src-nd-1"), sha("job-nd-1"), "PO-ND-1", "exc-nd-1");

        withPrincipal(OP_P1, () -> mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", wi.workItemId())
                        .header("Idempotency-Key", "k-nd-1")
                        .header("If-Match", "W/\"" + wi.sourceVersion() + "\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"NOT_DELIVERED\",\"note\":\"OMS确认查无此单\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.externalSend").value(false))
                .andExpect(jsonPath("$.data.newStatus").value("RESOLVED"))
                .andExpect(jsonPath("$.data.sourceVersion").value(wi.sourceVersion() + 1L)));

        Order850Models.Job updatedJob = orderRepo.job(sha("job-nd-1"));
        assertEquals("ERROR", updatedJob.status());
        assertTrue(orderRepo.attempts("P1", sha("job-nd-1")).stream()
                .anyMatch(a -> "RECONCILED_NOT_DELIVERED".equals(a.status())));
    }

    @Test
    void exceptionResolveAndIgnoreWorkAndBlockBypassOnUnconfirmed850() throws Exception {
        WorkItemRow excResolve = seedGeneralException("P1", "exc-res-1", "AS2_TX", "ev-1");
        WorkItemRow excIgnore = seedGeneralException("P1", "exc-ign-1", "AS2_TX", "ev-2");
        WorkItemRow unc850 = seedUnconfirmed850("P1", sha("src-blk-1"), sha("job-blk-1"), "PO-BLK-1", "exc-blk-1");

        withPrincipal(OP_P1, () -> {
            mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", excResolve.workItemId())
                            .header("Idempotency-Key", "k-res-1")
                            .header("If-Match", String.valueOf(excResolve.sourceVersion()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"RESOLVE_EXCEPTION\",\"note\":\"已联系伙伴恢复\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.newStatus").value("RESOLVED"))
                    .andExpect(jsonPath("$.data.externalSend").value(false));

            mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", excIgnore.workItemId())
                            .header("Idempotency-Key", "k-ign-1")
                            .header("If-Match", String.valueOf(excIgnore.sourceVersion()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"IGNORE_EXCEPTION\",\"note\":\"重复测试报文\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.newStatus").value("IGNORED"));

            // UNCONFIRMED 850 不允许跳过 DELIVERED/NOT_DELIVERED 直接关闭异常
            mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", unc850.workItemId())
                            .header("Idempotency-Key", "k-bypass-1")
                            .header("If-Match", String.valueOf(unc850.sourceVersion()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"RESOLVE_EXCEPTION\",\"note\":\"试图直接关闭\"}"))
                    .andExpect(status().isConflict());
        });

        assertEquals(ExceptionStatus.RESOLVED, excRepo.find(RbacModels.DEFAULT_ORG_ID, "exc-res-1").orElseThrow().status());
        assertEquals(ExceptionStatus.IGNORED, excRepo.find(RbacModels.DEFAULT_ORG_ID, "exc-ign-1").orElseThrow().status());
        assertEquals(WorkItemStatus.IGNORED.name(), workItemMapper.findById(RbacModels.DEFAULT_ORG_ID, excIgnore.workItemId()).orElseThrow().status());
        assertEquals("UNCONFIRMED", orderRepo.job(sha("job-blk-1")).status());
        assertTrue(commandMapper.findByIdempotency(RbacModels.DEFAULT_ORG_ID, OpsCommandService.COMMAND_TYPE_RESOLUTION, "k-bypass-1").isEmpty());
    }

    @Test
    void idempotentReplayDigestConflictAndStaleIfMatchSemantics() throws Exception {
        WorkItemRow wi = seedGeneralException("P1", "exc-idem-1", "AS2_TX", "ev-idem-1");
        long initialVersion = wi.sourceVersion();

        String[] firstCommandId = new String[1];
        withPrincipal(OP_P1, () -> {
            MvcResult first = mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", wi.workItemId())
                            .header("Idempotency-Key", "k-idem-1")
                            .header("If-Match", "\"" + initialVersion + "\"")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"RESOLVE_EXCEPTION\",\"note\":\"首单处置\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.idempotentReplay").value(false))
                    .andExpect(jsonPath("$.data.sourceVersion").value(initialVersion + 1L))
                    .andReturn();
            JsonNode firstBody = json.readTree(first.getResponse().getContentAsString());
            firstCommandId[0] = firstBody.path("data").path("commandId").asText();

            // 同幂等键 + 同摘要 + 旧 If-Match -> 幂等重放 200，不重复变更
            mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", wi.workItemId())
                            .header("Idempotency-Key", "k-idem-1")
                            .header("If-Match", "\"" + initialVersion + "\"")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"RESOLVE_EXCEPTION\",\"note\":\"首单处置\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.idempotentReplay").value(true))
                    .andExpect(jsonPath("$.data.commandId").value(firstCommandId[0]))
                    .andExpect(jsonPath("$.data.sourceVersion").value(initialVersion + 1L));

            // 同幂等键 + 不同请求摘要 -> 409 Conflict
            mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", wi.workItemId())
                            .header("Idempotency-Key", "k-idem-1")
                            .header("If-Match", "\"" + (initialVersion + 1L) + "\"")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"IGNORE_EXCEPTION\",\"note\":\"篡改动作\"}"))
                    .andExpect(status().isConflict());

            // 新幂等键 + 过期 If-Match -> 412 Precondition Failed，且不污染新幂等键
            mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", wi.workItemId())
                            .header("Idempotency-Key", "k-stale-2")
                            .header("If-Match", "\"" + initialVersion + "\"")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"RESOLVE_EXCEPTION\",\"note\":\"过期重试\"}"))
                    .andExpect(status().isPreconditionFailed());
        });

        assertTrue(commandMapper.findByIdempotency(
                RbacModels.DEFAULT_ORG_ID, OpsCommandService.COMMAND_TYPE_RESOLUTION, "k-stale-2").isEmpty());
        assertEquals(initialVersion + 1L,
                workItemMapper.findById(RbacModels.DEFAULT_ORG_ID, wi.workItemId()).orElseThrow().sourceVersion());
    }

    @Test
    void crossPartnerAndMissingReturn404AndNeverLeakIdempotencyKey() throws Exception {
        WorkItemRow p1Wi = seedGeneralException("P1", "exc-p1-iso", "AS2_TX", "ev-p1");
        WorkItemRow p2Wi = seedGeneralException("P2", "exc-p2-iso", "AS2_TX", "ev-p2");

        withPrincipal(OP_P2, () -> mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", p2Wi.workItemId())
                        .header("Idempotency-Key", "k-p2-secret")
                        .header("If-Match", String.valueOf(p2Wi.sourceVersion()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"RESOLVE_EXCEPTION\",\"note\":\"P2内部处置\"}"))
                .andExpect(status().isOk()));

        withPrincipal(OP_P1, () -> {
            MvcResult missing = mvc.perform(post("/api/admin/ops/work-items/wi_missing/resolutions")
                            .header("Idempotency-Key", "k-probe-1")
                            .header("If-Match", "1")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"RESOLVE_EXCEPTION\",\"note\":\"probe\"}"))
                    .andExpect(status().isNotFound())
                    .andReturn();
            MvcResult cross = mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", p2Wi.workItemId())
                            .header("Idempotency-Key", "k-p2-secret")
                            .header("If-Match", String.valueOf(p2Wi.sourceVersion()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"RESOLVE_EXCEPTION\",\"note\":\"P2内部处置\"}"))
                    .andExpect(status().isNotFound())
                    .andReturn();
            assertEquals(
                    json.readTree(missing.getResponse().getContentAsString()).path("info").asText(),
                    json.readTree(cross.getResponse().getContentAsString()).path("info").asText());

            // 碰撞他方幂等键仅返回 409，绝不泄漏他方 commandId / workItemId
            MvcResult clash = mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", p1Wi.workItemId())
                            .header("Idempotency-Key", "k-p2-secret")
                            .header("If-Match", String.valueOf(p1Wi.sourceVersion()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"RESOLVE_EXCEPTION\",\"note\":\"P1\"}"))
                    .andExpect(status().isConflict())
                    .andReturn();
            String clashText = clash.getResponse().getContentAsString();
            assertFalse(clashText.contains(p2Wi.workItemId()));
            assertFalse(clashText.contains("P2内部处置"));
        });
    }

    @Test
    void unsupportedOutcomesInvalidHeadersBlankNoteAndViewerRejected() throws Exception {
        WorkItemRow wi = seedGeneralException("P1", "exc-val-1", "AS2_TX", "ev-val-1");
        String longNote = "x".repeat(501);

        withPrincipal(OP_P1, () -> {
            for (String badOutcome : new String[]{"AUTHORIZE_RESEND", "APPROVE_GATE", "ACCEPT_LATE_MDN"}) {
                mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", wi.workItemId())
                                .header("Idempotency-Key", "k-bad-" + badOutcome)
                                .header("If-Match", String.valueOf(wi.sourceVersion()))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"outcome\":\"" + badOutcome + "\",\"note\":\"test\"}"))
                        .andExpect(status().isBadRequest());
            }

            mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", wi.workItemId())
                            .header("If-Match", String.valueOf(wi.sourceVersion()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"RESOLVE_EXCEPTION\",\"note\":\"missing key\"}"))
                    .andExpect(status().isBadRequest());

            mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", wi.workItemId())
                            .header("Idempotency-Key", "bad key with spaces")
                            .header("If-Match", String.valueOf(wi.sourceVersion()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"RESOLVE_EXCEPTION\",\"note\":\"bad key\"}"))
                    .andExpect(status().isBadRequest());

            mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", wi.workItemId())
                            .header("Idempotency-Key", "k-bad-etag")
                            .header("If-Match", "\"3")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"RESOLVE_EXCEPTION\",\"note\":\"bad etag\"}"))
                    .andExpect(status().isBadRequest());

            mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", wi.workItemId())
                            .header("Idempotency-Key", "k-blank-note")
                            .header("If-Match", String.valueOf(wi.sourceVersion()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"RESOLVE_EXCEPTION\",\"note\":\"   \"}"))
                    .andExpect(status().isBadRequest());

            mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", wi.workItemId())
                            .header("Idempotency-Key", "k-long-note")
                            .header("If-Match", String.valueOf(wi.sourceVersion()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"outcome\":\"RESOLVE_EXCEPTION\",\"note\":\"" + longNote + "\"}"))
                    .andExpect(status().isBadRequest());
        });

        withPrincipal(VIEWER_P1, () -> mvc.perform(post("/api/admin/ops/work-items/{id}/resolutions", wi.workItemId())
                        .header("Idempotency-Key", "k-viewer-1")
                        .header("If-Match", String.valueOf(wi.sourceVersion()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"RESOLVE_EXCEPTION\",\"note\":\"只读用户尝试\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("8005")));
    }

    private WorkItemRow seedUnconfirmed850(
            String partner, String srcId, String jobId, String po, String excId) {
        orderRepo.source(new Order850Models.Source(
                srcId, partner, "<msg-" + po + ">", "PARSED", "OK", "<Order/>", FIXED_NOW.toString()));
        orderRepo.insertJob(new Order850Models.Job(
                jobId, srcId, partner, po, "P", sha("hash-" + po), json.createObjectNode(),
                "UNCONFIRMED", "读取超时，结果未确认", FIXED_NOW.toString()));
        ExceptionCase exc = new ExceptionCase(
                excId, RbacModels.DEFAULT_ORG_ID, partner, "850", "ORDER_850", jobId, po,
                "OMS_UNCONFIRMED", "CRITICAL", "OMS 请求超时待核对", ExceptionStatus.OPEN, "", "",
                NOW_MS - 5000L, NOW_MS);
        excRepo.upsertOpen(exc);
        return workItems.projectException(exc);
    }

    private WorkItemRow seedGeneralException(String partner, String excId, String stage, String refId) {
        ExceptionCase exc = new ExceptionCase(
                excId, RbacModels.DEFAULT_ORG_ID, partner, "850", stage, refId, "",
                "AS2_SEND_ERROR", "ERROR", "通信故障待处理", ExceptionStatus.OPEN, "", "",
                NOW_MS - 5000L, NOW_MS);
        excRepo.upsertOpen(exc);
        return workItems.projectException(exc);
    }

    private static String sha(String input) {
        return As2FileStore.hash(input.getBytes(StandardCharsets.UTF_8));
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static void withPrincipal(AdminPrincipal principal, ThrowingRunnable action) throws Exception {
        AdminPrincipalContext.set(principal);
        try {
            action.run();
        } finally {
            AdminPrincipalContext.clear();
        }
    }
}
