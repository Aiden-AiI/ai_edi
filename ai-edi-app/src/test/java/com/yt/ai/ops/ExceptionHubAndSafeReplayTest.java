package com.yt.ai.ops;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.yt.ai.auth.AdminAuthController;
import com.yt.ai.auth.AdminSessionStore;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.domain.inventory846.service.Inventory846Profile;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.model.valobj.X12Delimiters;
import com.yt.ai.domain.translation.model.valobj.X12FunctionalGroup;
import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import com.yt.ai.domain.workflow.model.WorkflowGraph;
import com.yt.ai.governance.RbacService;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.inventory846.Inventory846Service;
import com.yt.ai.as2.Order850Database;
import com.yt.ai.as2.Order850Runtime;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.enums.RbacRole;
import com.yt.ai.workflow.WorkflowPortArchive;
import jakarta.servlet.http.Cookie;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ops_exc_replay_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "spring.sql.init.schema-locations=file:../docs/dev-ops/mysql/sql/ai_edi.sql,file:../docs/dev-ops/mysql/sql/governance.sql,file:../docs/dev-ops/mysql/sql/ops-foundation.sql",
        "edi.auth.enabled=true",
        "edi.ai.enabled=false",
        "edi.rbac.bootstrap-admins=E_ADMIN",
        "edi.as2.keystore-password=test-ops-keystore-password-16ch"
})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class ExceptionHubAndSafeReplayTest {

    private static HttpServer omsMock;
    private static int omsPort;
    private static final AtomicInteger OMS_STATUS = new AtomicInteger(503);
    private static final AtomicInteger OMS_CALLS = new AtomicInteger(0);

    @DynamicPropertySource
    static void tempDataDir(DynamicPropertyRegistry registry) {
        registry.add("edi.as2.data-dir", () -> {
            try {
                return Files.createTempDirectory("ops-exc-data").toString();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    @BeforeAll
    static void startMockOms() throws Exception {
        omsMock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        omsPort = omsMock.getAddress().getPort();
        omsMock.createContext("/oms/order", exchange -> {
            OMS_CALLS.incrementAndGet();
            int status = OMS_STATUS.get();
            byte[] resp;
            if (status == 200) {
                resp = "{\"success\":true,\"errCode\":\"0\"}".getBytes(StandardCharsets.UTF_8);
            } else if (status == 500200) {
                // 明确业务失败（非 UNCONFIRMED）：HTTP 200 + success=false + errCode=503
                status = 200;
                resp = "{\"success\":false,\"errCode\":\"503\",\"errMsg\":\"downstream busy\"}".getBytes(StandardCharsets.UTF_8);
            } else {
                resp = "{\"code\":\"503\",\"message\":\"downstream busy\"}".getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        omsMock.start();
    }

    @AfterAll
    static void stopMockOms() {
        if (omsMock != null) {
            omsMock.stop(0);
        }
    }

    @Autowired MockMvc mockMvc;
    @Autowired AdminSessionStore sessions;
    @Autowired RbacService rbac;
    @Autowired ObjectMapper json;
    @Autowired PartnerConfigurationService partners;
    @Autowired Order850Database orderDb;
    @Autowired Order850Runtime orderRuntime;
    @Autowired Inventory846Service inventory846Service;
    @Autowired IInventory846Repository inventory846Repo;
    @Autowired IWorkflowRepository workflows;
    @Autowired ExceptionHubService exceptionHub;

    @Test
    void capturesFailuresDeterministicPlaybooksRbacScopesAndIdempotentSafeReplay() throws Exception {
        createPartner("P1", "伙伴一");
        createPartner("P2", "伙伴二");

        rbac.saveBinding("E_VIEWER", RbacRole.VIEWER, List.of("*"), "E_ADMIN");
        rbac.saveBinding("E_OP_P1", RbacRole.OPERATOR, List.of("P1"), "E_ADMIN");
        rbac.saveBinding("E_OP_P2", RbacRole.OPERATOR, List.of("P2"), "E_ADMIN");

        Cookie adminCookie = new Cookie(AdminAuthController.COOKIE_NAME, sessions.create("E_ADMIN", "系统管理员"));
        Cookie viewerCookie = new Cookie(AdminAuthController.COOKIE_NAME, sessions.create("E_VIEWER", "只读访客"));
        Cookie opP1Cookie = new Cookie(AdminAuthController.COOKIE_NAME, sessions.create("E_OP_P1", "P1运营"));
        Cookie opP2Cookie = new Cookie(AdminAuthController.COOKIE_NAME, sessions.create("E_OP_P2", "P2运营"));

        // 1. 准备真实 850 任务并触发 Order850Runtime.push 明确业务失败 -> 自动聚拢为可重放异常单
        String omsUrl = "http://127.0.0.1:" + omsPort + "/oms/order";
        int wfRev = orderRuntime.workflow("P1").revision();
        orderRuntime.configureWorkflow("P1", true, wfRev);
        orderRuntime.configure("P1", new Order850Models.Configuration(
                true, "https://oms.example.com/order", "D1", "S1", "US", "STANDARD", "STORE1", false, "test-legacy-token", false, false));
        orderRuntime.configureHttp("P1", new Order850Models.HttpNode(
                true, false, omsUrl, "POST", "OBJECT", "NONE", "", "", "", Map.of(), 5000, "JSON_FIELDS"));

        String sourceId = As2FileStore.hash("src-p1-001".getBytes(StandardCharsets.UTF_8));
        String jobId = As2FileStore.hash("job-p1-001".getBytes(StandardCharsets.UTF_8));
        orderDb.source(new Order850Models.Source(
                sourceId, "P1", "<msg-p1-001>", "PARSED", "OK", "<Order/>", Instant.now().toString()));
        orderDb.run(new Order850Models.Run(
                sourceId, "P1", "<msg-p1-001>", 0, List.of(), Instant.now().toString()));
        orderDb.insertJob(new Order850Models.Job(
                jobId,
                sourceId,
                "P1",
                "PO-P1-1001",
                "T",
                As2FileStore.hash("body-1".getBytes(StandardCharsets.UTF_8)),
                valid850Json("PO-P1-1001"),
                "READY",
                "等待推送",
                Instant.now().toString()));

        OMS_STATUS.set(500200);
        OMS_CALLS.set(0);
        Order850Models.Job failedJob = orderRuntime.push("P1", jobId, true);
        assertEquals("ERROR", failedJob.status());
        assertEquals(1, OMS_CALLS.get());

        // 通过列表接口查到自动捕获的 P1 异常单，并验证确定性处置手册（AI=false 也能工作）
        String listP1 = mockMvc.perform(get("/api/admin/ops/exceptions")
                        .param("partner", "P1")
                        .cookie(opP1Cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[?(@.sourceRefId=='" + jobId + "')]").exists())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String p1ExcId = json.readTree(listP1).path("data").path("items").get(0).path("id").asText();

        mockMvc.perform(get("/api/admin/ops/exceptions/{id}", p1ExcId).cookie(opP1Cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.playbook.errorCode").value("HTTP_5XX_UPSTREAM"))
                .andExpect(jsonPath("$.data.playbook.replayable").value(true))
                .andExpect(jsonPath("$.data.playbook.checkSteps", not(empty())))
                .andExpect(jsonPath("$.data.aiDiagnosisAvailable").value(false));

        // 2. 创建不可重放 UNCONFIRMED 异常与伙伴 P2 异常
        String unconfRef = As2FileStore.hash("job-p1-unconf".getBytes(StandardCharsets.UTF_8));
        String unconfExcId = exceptionHub
                .recordFailure("P1", "850", "REST_PUSH", unconfRef, "PO-P1-9999", "UNCONFIRMED", "未收到HTTP响应：HttpTimeoutException")
                .item()
                .id();
        exceptionHub.recordFailure("P2", "850", "REST_PUSH", As2FileStore.hash("job-p2-001".getBytes(StandardCharsets.UTF_8)), "PO-P2-2001", "ERROR", "HTTP 503 busy");

        // 3. RBAC 权限校验：VIEWER 不可改状态或重放（403 / 8005）
        mockMvc.perform(put("/api/admin/ops/exceptions/{id}", p1ExcId)
                        .cookie(viewerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IN_PROGRESS\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("8005"));
        mockMvc.perform(post("/api/admin/ops/exceptions/{id}/replay", p1ExcId)
                        .cookie(viewerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idempotencyKey\":\"viewer-try-1\",\"reason\":\"try\",\"confirmed\":true}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("8005"));

        // 4. 伙伴隔离：P2 运营不可查列表过滤 P1，不可看/改/重放 P1 详情（403 / 8005）
        mockMvc.perform(get("/api/admin/ops/exceptions").cookie(opP2Cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[?(@.partnerCode=='P1')]").isEmpty())
                .andExpect(jsonPath("$.data.items[?(@.partnerCode=='P2')]").isNotEmpty());
        mockMvc.perform(get("/api/admin/ops/exceptions/{id}", p1ExcId).cookie(opP2Cookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("8005"));
        mockMvc.perform(post("/api/admin/ops/exceptions/{id}/replay", p1ExcId)
                        .cookie(opP2Cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idempotencyKey\":\"cross-partner-1\",\"reason\":\"cross test\",\"confirmed\":true}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("8005"));

        // 5. 不可重放（UNCONFIRMED）禁止重放 -> 409，不发起 OMS 调用
        OMS_CALLS.set(0);
        mockMvc.perform(post("/api/admin/ops/exceptions/{id}/replay", unconfExcId)
                        .cookie(opP1Cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idempotencyKey\":\"unconf-block-01\",\"reason\":\"force try\",\"confirmed\":true}"))
                .andExpect(status().isConflict());
        assertEquals(0, OMS_CALLS.get());

        // 6. 并发双击同一 idempotencyKey 安全重放 850：OMS 仅被调用 1 次，且状态转为 RESOLVED
        OMS_STATUS.set(200);
        OMS_CALLS.set(0);
        String replayBody = json.writeValueAsString(Map.of(
                "idempotencyKey", "replay-850-idem-001",
                "reason", "OMS 已恢复，人工核对未入单",
                "confirmed", true));

        var pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            Callable<MvcResult> task = () -> {
                ready.countDown();
                go.await();
                return mockMvc.perform(post("/api/admin/ops/exceptions/{id}/replay", p1ExcId)
                                .cookie(opP1Cookie)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(replayBody))
                        .andReturn();
            };
            Future<MvcResult> f1 = pool.submit(task);
            Future<MvcResult> f2 = pool.submit(task);
            ready.await();
            go.countDown();
            MvcResult r1 = f1.get();
            MvcResult r2 = f2.get();
            assertEquals(200, r1.getResponse().getStatus());
            assertEquals(200, r2.getResponse().getStatus());

            JsonNode n1 = json.readTree(r1.getResponse().getContentAsString()).path("data");
            JsonNode n2 = json.readTree(r2.getResponse().getContentAsString()).path("data");
            assertNotEquals(n1.path("deduplicated").asBoolean(), n2.path("deduplicated").asBoolean());
            assertEquals(1, OMS_CALLS.get(), "Idempotent replay must invoke downstream OMS exactly ONCE");
        } finally {
            pool.shutdownNow();
        }

        mockMvc.perform(get("/api/admin/ops/exceptions/{id}", p1ExcId).cookie(opP1Cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.item.status").value("RESOLVED"))
                .andExpect(jsonPath("$.data.replays", hasSize(1)))
                .andExpect(jsonPath("$.data.replays[0].status").value("SUCCEEDED"));

        // 7. 验证 846 SEND_FAILED 安全重放路由
        var graph846 = new WorkflowGraph(
                "Inventory",
                "846",
                List.of(new WorkflowGraph.Node("WEBHOOK", "WEBHOOK", "Webhook", 0, 0)),
                List.of());
        workflows.save("P1", "846", 0, graph846);
        workflows.publish("P1", "846", 1, () -> {
            inventory846Service.attach("P1");
            return null;
        });
        var cfg846 = inventory846Service.configuration("P1");
        inventory846Service.configure("P1", cfg846.revision(), true, true, false, cfg846.profile());

        String invJobId = UUID.randomUUID().toString();
        X12Interchange env846 = new X12Interchange(
                X12Delimiters.DEFAULT,
                "ZZ",
                "SELF",
                "ZZ",
                "PEER_P1",
                "261121",
                "0800",
                "00401",
                "000000001",
                false,
                "T",
                List.of(new X12FunctionalGroup(
                        "IB", "SELF", "PEER_P1", "20261121", "0800", "1", "004010", List.of())));
        var snap846 = new Inventory846Service.Snapshot(
                Inventory846Profile.sample(),
                env846,
                new WorkflowPortArchive.Context("P1", "846", invJobId, "inv.csv", 1, Map.of()),
                LocalDate.now().toString(),
                false);
        inventory846Repo.createOrGet(new IInventory846Repository.Job(
                invJobId,
                "P1",
                "inv.csv",
                "key-" + invJobId,
                As2FileStore.hash("csv".getBytes(StandardCharsets.UTF_8)),
                100L,
                "SEND_FAILED",
                10L,
                "846 前置配置失败",
                null,
                System.currentTimeMillis(),
                System.currentTimeMillis(),
                json.writeValueAsString(snap846)));

        String invExcId = exceptionHub
                .recordFailure("P1", "846", "INVENTORY_846", invJobId, "", "SEND_FAILED", "846 发送前置检查失败")
                .item()
                .id();

        mockMvc.perform(post("/api/admin/ops/exceptions/{id}/replay", invExcId)
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "idempotencyKey", "replay-846-idem-001",
                                "reason", "配置已恢复，重新入队发送 846",
                                "confirmed", true))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.audit.status").value("DISPATCHED"))
                .andExpect(jsonPath("$.data.exceptionCase.status").value("IN_PROGRESS"));
        assertEquals("QUEUED", inventory846Service.get("P1", invJobId).status());
        // 模拟后台 846 真实发送成功回调，验证审计与异常单闭环推进至 SUCCEEDED / RESOLVED
        exceptionHub.recordReplayDeliveryOutcome("P1", "INVENTORY_846", invJobId, true, "MDN_VERIFIED");
        mockMvc.perform(get("/api/admin/ops/exceptions/{id}", invExcId).cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.item.status").value("RESOLVED"))
                .andExpect(jsonPath("$.data.replays[0].status").value("SUCCEEDED"));

        // 8. 审计日志验证写操作完整留痕
        mockMvc.perform(get("/api/admin/governance/audit-logs")
                        .param("action", "EXCEPTION_REPLAY")
                        .cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", not(empty())));
    }

    private void createPartner(String code, String name) {
        PartnerEntity p = new PartnerEntity();
        p.setPartnerCode(code);
        p.setPartnerName(name);
        p.setStatus(EdiEnum.PartnerStatus.ENABLED);
        p.setMode(EdiEnum.PartnerMode.LIVE);
        p.setAs2Id("AS2_" + code);
        p.setSelfAs2Id("SELF");
        p.setAs2Url("https://partner.example.com/as2/" + code);
        p.setSignAlgorithm("SHA-256");
        p.setEncryptAlgorithm("AES128_CBC");
        p.setCompress(false);
        p.setMdnMode(EdiEnum.MdnMode.SYNC);
        p.setMdnSigned(true);
        p.setConnectTimeoutMs(5000);
        p.setReadTimeoutMs(10000);
        p.setIsaQualifier("ZZ");
        p.setIsaId("PEER_" + code);
        p.setSelfIsaQualifier("ZZ");
        p.setSelfIsaId("SELF");
        p.setGsId("PEER_" + code);
        p.setSelfGsId("SELF");
        p.setX12Version("00401");
        p.setGsVersion("004010");
        p.setUsageIndicator("T");
        p.setElementSeparator('*');
        p.setSegmentTerminator('~');
        p.setComponentSeparator('>');
        partners.create(p);
    }

    private ObjectNode valid850Json(String orderId) {
        ObjectNode root = json.createObjectNode();
        ObjectNode order = root.putObject("yt_order");
        order.put("order_id", orderId);
        order.put("distributor_id", "D1");
        order.put("order_date", "2026-11-21");
        ObjectNode dist = order.putObject("yt_distributor_info");
        dist.put("supplier_id", "S1");
        ObjectNode line = order.putArray("yt_order_detail").addObject();
        line.put("sku", "SKU-1");
        line.put("quantity", "2");
        line.put("unit_price", "19.90");
        return root;
    }
}
