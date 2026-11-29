package com.yt.ai.ops;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.as2.AiCapabilityRegistry;
import com.yt.ai.as2.AiGatewayService;
import com.yt.ai.as2.EdiAgentToolCatalogTestsHelper;
import com.yt.ai.as2.Order850Database;
import com.yt.ai.as2.PartnerGuideService;
import com.yt.ai.domain.ai.model.AgentActionCard;
import com.yt.ai.domain.ai.service.AgentActionCardPolicy;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.ops.model.P2AiModels.RiskStatus;
import com.yt.ai.domain.ops.model.P2AiModels.SkuMappingStatus;
import com.yt.ai.domain.order.model.Order850Models.Job;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.adapter.repository.IControlNumberRepository;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec.ElementRule;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec.ViolationAction;
import com.yt.ai.governance.AuditLogService;
import com.yt.ai.infrastructure.adapter.repository.AlertRepository;
import com.yt.ai.infrastructure.adapter.repository.AuditLogRepository;
import com.yt.ai.infrastructure.adapter.repository.ExceptionHubRepository;
import com.yt.ai.infrastructure.adapter.repository.Order850Repository;
import com.yt.ai.infrastructure.adapter.repository.P2AiRepository;
import com.yt.ai.infrastructure.adapter.repository.PartnerGuideRepository;
import com.yt.ai.infrastructure.dao.AlertMapper;
import com.yt.ai.infrastructure.dao.ExceptionHubMapper;
import com.yt.ai.infrastructure.dao.GovernanceMapper;
import com.yt.ai.infrastructure.dao.Order850Mapper;
import com.yt.ai.infrastructure.dao.P2AiMapper;
import com.yt.ai.infrastructure.dao.PartnerGuideMapper;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import com.yt.ai.types.enums.RbacRole;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class P2AiClosedLoopTest {

    @Test
    void p2AiClosedLoopCoversRiskGateSkuMatchingContextDiagnosisGuideDiffAndAgentTools()
            throws Exception {
        var ds =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:p2ai_"
                                + UUID.randomUUID()
                                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                        "sa",
                        "");
        var json = new ObjectMapper();
        var orderDb = new Order850Database(new Order850Repository(new Order850Mapper(ds, json, true)));
        var p2AiRepo = new P2AiRepository(new P2AiMapper(ds, json, true));
        var govMapper = new GovernanceMapper(ds, true);
        var audit = new AuditLogService(new AuditLogRepository(govMapper));
        var alertService = mock(AlertDispatchService.class);
        var excHub =
                new ExceptionHubService(
                        new ExceptionHubRepository(new ExceptionHubMapper(ds, true)),
                        alertService);
        var guideRepo = new PartnerGuideRepository(new PartnerGuideMapper(ds, json, true));
        var partners = mock(PartnerConfigurationService.class);
        PartnerEntity tgt = new PartnerEntity();
        tgt.setPartnerCode("TGT");
        tgt.setPartnerName("Target");
        when(partners.get("TGT")).thenReturn(tgt);
        var guideService =
                new PartnerGuideService(
                        guideRepo, partners, new StaediTranslationService(mock(IControlNumberRepository.class)), audit, json);
        excHub.attachPartnerGuides(guideService);

        var riskService = new Order850RiskService(p2AiRepo, orderDb);
        riskService.attachExceptionHub(excHub);

        AdminPrincipal op =
                new AdminPrincipal(
                        "DEFAULT", "op1", "Op1", RbacRole.OPERATOR, Set.of("TGT"), "LOCAL");

        // 1. SKU matching catalog & Top-3 suggestion
        riskService.confirmSku(op, "TGT", "EXT-BRAKE-01", "012345678901", "INT-BRK-01", "Ceramic Brake Pad");
        riskService.confirmSku(op, "TGT", "EXT-FILTER-02", "099999999999", "INT-FLT-02", "Oil Filter Kit");
        var suggestions =
                riskService.suggestSku(op, "TGT", "EXT-BRAKE-1", "012345678901", "Brake Pad");
        assertFalse(suggestions.isEmpty());
        assertEquals("INT-BRK-01", suggestions.get(0).internalSku());
        assertEquals(1, riskService.listSkuMappings(op, "TGT", SkuMappingStatus.CONFIRMED, 50).size() - 1);

        // 2. Historical baseline (3 normal orders) + price/qty spike WARN + unknown SKU BLOCK
        for (int i = 1; i <= 3; i++) {
            ObjectNode body = json.createObjectNode();
            ObjectNode order = body.putObject("yt_order");
            order.put("order_id", "PO-HIST-" + i);
            order.putObject("yt_shipping_info")
                    .put("postal_code", "10001")
                    .put("country", "US");
            order.putObject("yt_order_detail")
                    .put("distributor_sku", "EXT-BRAKE-01")
                    .put("quantity", "10")
                    .put("unit_price", "20.00");
            orderDb.insertJob(new Job(
                    sha("hist-" + i), "src-" + i, "TGT", "PO-HIST-" + i, "T", "h" + i, body, "SYNCED", "ok", Instant.now().toString()),
                    json.writeValueAsString(body));
        }

        // Unknown SKU + high price/qty anomaly -> BLOCKED
        ObjectNode badBody = json.createObjectNode();
        ObjectNode badOrder = badBody.putObject("yt_order");
        badOrder.put("order_id", "PO-BAD-1");
        badOrder.putObject("yt_shipping_info").put("postal_code", "10001").put("country", "US");
        badOrder.putObject("yt_order_detail")
                .put("distributor_sku", "EXT-UNKNOWN-99")
                .put("quantity", "100")
                .put("unit_price", "90.00");
        Job badJob = new Job(
                sha("bad-1"), "src-bad", "TGT", "PO-BAD-1", "T", "hbad", badBody, "READY", "ok", Instant.now().toString());
        var riskRecord = riskService.evaluateAndPersist(badJob);
        assertEquals(RiskStatus.BLOCKED, riskRecord.status());
        assertTrue(riskService.isBlocked(badJob.id()));
        assertThrows(IllegalStateException.class, () -> riskService.assertDispatchAllowed(badJob));

        // Approve releases gate cleanly & closes RISK_850 exception
        var approved = riskService.decideRisk(op, badJob.id(), true, "核对新品测试订单无误");
        assertEquals(RiskStatus.APPROVED, approved.status());
        assertFalse(riskService.isBlocked(badJob.id()));
        assertDoesNotThrow(() -> riskService.assertDispatchAllowed(badJob));

        // 3. Contextual exception diagnosis (IG + AK3/AK4 extraction + redaction + AI_OFF deterministic fallback)
        guideService.save(
                new AdminPrincipal("DEFAULT", "impl", "Impl", RbacRole.IMPLEMENTER, Set.of("*"), "LOCAL"),
                "TGT",
                "850",
                new PartnerGuideService.SavePartnerGuideRequest(
                        0,
                        false,
                        ViolationAction.REJECT,
                        List.of("BEG", "N1", "PO1", "CTT"),
                        List.of(new ElementRule("PO1", 4, true, List.of(), 1, 12, "单价")),
                        "INBOUND"));
        var excOutcome =
                excHub.recordFailure(
                        "TGT",
                        "850",
                        "X12_PARSE",
                        "ev-1",
                        "PO-997",
                        "ACK997_REJECTED_AK5_R",
                        "997 AK3*PO1*5*8 AK4*4*1 联系人 test@example.com 电话 13800138000");
        var diagOff = excHub.diagnose(op, excOutcome.item().id());
        assertFalse(diagOff.aiUsed());
        assertTrue(diagOff.extractedHints().contains("AK3"));
        assertTrue(diagOff.extractedHints().contains("PO1"));
        assertTrue(diagOff.partnerGuideSummary().contains("BEG,N1,PO1,CTT"));
        assertFalse(diagOff.actionCards().isEmpty());

        // With mocked AI gateway enabled, returns AI enhanced diagnosis and calls gateway cleanly
        AiGatewayService mockGw = mock(AiGatewayService.class);
        when(mockGw.isCapabilityAvailable(AiCapabilityRegistry.CAP_INCIDENT_ANALYSIS)).thenReturn(true);
        when(mockGw.isCapabilityAvailable(AiCapabilityRegistry.CAP_MAPPING_DRAFT)).thenReturn(true);
        when(mockGw.invoke(any()))
                .thenReturn(
                        Optional.of(
                                new AiGatewayService.GatewayReply(
                                        "依据 AK3*PO1 提示，第5段 PO104 单价规则不符合伙伴指南。",
                                        "gpt-4o",
                                        false,
                                        10L,
                                        20L)));
        excHub.attachAiGateway(mockGw);
        var diagOn = excHub.diagnose(op, excOutcome.item().id());
        assertTrue(diagOn.aiUsed());
        assertTrue(diagOn.diagnosisText().contains("PO104"));

        // 4. IG Version & Sample Diff
        String sample850 =
                "ISA*00*          *00*          *ZZ*PARTNERA       *ZZ*SELF           *261128*1200*U*00401*000000001*0*T*>~"
                        + "GS*PO*PARTNERA*SELF*20261128*1200*1*X*004010~"
                        + "ST*850*0001~"
                        + "BEG*00*SA*PO-DIFF-1**20261128~"
                        + "N9*DP*DEPT1~"
                        + "PO1*1*5*EA*12.50**BP*SKU1~"
                        + "SE*5*0001~GE*1*1~IEA*1*000000001~";
        var diffView =
                guideService.diffAndAssist(
                        op,
                        "TGT",
                        "850",
                        "INBOUND",
                        new PartnerGuideService.SavePartnerGuideRequest(
                                1,
                                false,
                                ViolationAction.REJECT,
                                List.of("BEG", "N1", "N9", "PO1", "CTT"),
                                List.of(new ElementRule("PO1", 4, true, List.of(), 1, 12, "单价")),
                                "INBOUND"),
                        sample850);
        assertEquals(List.of("N9"), diffView.diff().addedRequiredSegments());
        assertTrue(diffView.diff().observedNewSegmentsInSample().contains("N9"));
        assertTrue(diffView.diff().missingRequiredInSample().contains("CTT"));

        // 5. Expanded Agent Tool Catalog + ActionCards
        List<String> toolNames = EdiAgentToolCatalogTestsHelper.toolNames(json);
        assertTrue(toolNames.containsAll(List.of(
                "list_exceptions",
                "list_cert_expiry",
                "search_confirmations",
                "search_shipments",
                "get_inventory_batch",
                "get_reconcile_issues",
                "prepare_846_gate_decision",
                "prepare_workflow")));
        List<AgentActionCard> cards =
                AgentActionCardPolicy.deriveFromContext(
                        "TGT",
                        "检查异常和证书到期",
                        "发现待处理异常与对账差异",
                        List.of(),
                        List.of("list_exceptions", "list_cert_expiry", "get_reconcile_issues"));
        assertTrue(cards.stream().anyMatch(c -> c.targetHash().equals("#/alerts")));
        assertTrue(cards.stream().anyMatch(c -> c.targetHash().equals("#/exceptions?tab=reconcile")));
    }

    private static String sha(String seed) throws Exception {
        var md = java.security.MessageDigest.getInstance("SHA-256");
        byte[] bytes = md.digest(seed.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
