package com.yt.ai.as2;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.api.dto.PartnerConfigurationRequest;
import com.yt.ai.as2.intent.IntentRecognitionService;
import com.yt.ai.domain.ai.model.AiGatewayState;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ai_off_reg_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "spring.sql.init.schema-locations=file:../docs/dev-ops/mysql/sql/ai_edi.sql,file:../docs/dev-ops/mysql/sql/governance.sql",
        "edi.ai.enabled=false",
        "edi.ai.base-url=http://127.0.0.1:1",
        "edi.as2.data-dir=target/test-aioff-data"
})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class AiOffRegressionTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private AiGatewayService gateway;

    @Autowired
    private AiActivityService activityService;

    @Autowired
    private IntentRecognitionService intentRecognitionService;

    @Autowired
    private IncidentAiService incidentAiService;

    @Test
    void coreEdiAndDeterministicFallbacksWorkWithAiOffAndUnreachableModel() throws Exception {
        // 1. /api/admin/ai/health -> AI_OFF with every capability disabled & deterministic fallback declared
        mockMvc.perform(get("/api/admin/ai/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0000"))
                .andExpect(jsonPath("$.data.state").value(AiGatewayState.AI_OFF.name()))
                .andExpect(jsonPath("$.data.capabilities[*].enabled", everyItem(is(false))))
                .andExpect(jsonPath("$.data.capabilities[*].deterministicFallback", everyItem(not(emptyOrNullString()))));

        // 2. Partner CRUD & mapping AI status endpoint work deterministically
        var partner = new PartnerConfigurationRequest();
        partner.setPartnerCode("AI_OFF_P1");
        partner.setPartnerName("断网伙伴");
        partner.setStatus("ENABLED");
        partner.setMode("LIVE");
        partner.setAs2Id("AS2_OFF_P1");
        partner.setSelfAs2Id("SELF_AS2");
        partner.setAs2Url("https://partner.example.com/as2");
        partner.setSignAlgorithm("SHA-256");
        partner.setEncryptAlgorithm("AES128_CBC");
        partner.setCompress(false);
        partner.setMdnMode("SYNC");
        partner.setMdnSigned(true);
        partner.setConnectTimeoutMs(5000);
        partner.setReadTimeoutMs(10000);
        partner.setX12Version("00401");
        partner.setGsVersion("004010");
        partner.setUsageIndicator("T");
        partner.setElementSeparator('*');
        partner.setSegmentTerminator('~');
        partner.setComponentSeparator('>');

        mockMvc.perform(post("/api/admin/partners")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(partner)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("0000"));

        mockMvc.perform(get("/api/admin/partners"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].partnerCode", hasItem("AI_OFF_P1")));

        mockMvc.perform(get("/api/admin/as2/partners/AI_OFF_P1/order850/workflow/mapping/ai-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.available").value(false));

        // 3. Activity analysis degrades cleanly to deterministic rule summary
        var started = activityService.start(new AiEvidenceRepository.Scope("AI_OFF_P1", 0, 0, "", "", 1, 20));
        AiActivityService.Analysis done = started;
        long deadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < deadline && ("QUEUED".equals(done.status()) || "RUNNING".equals(done.status()))) {
            Thread.sleep(50);
            done = activityService.get(started.id());
        }
        assertEquals("COMPLETED", done.status());
        assertTrue(done.text().contains("规则聚合摘要"));

        // 4. IntentRecognitionService in ENFORCE mode fails open to FALLBACK instead of throwing
        intentRecognitionService.save(new IntentRecognitionService.Settings(
                intentRecognitionService.settings().revision(),
                IntentRecognitionService.Mode.ENFORCE,
                5000));
        var decision = intentRecognitionService.recognize(
                "帮我查一下伙伴 AI_OFF_P1 的订单", "AI_OFF_P1", List.of(), new TaskBudget(5000), () -> false);
        assertEquals("FALLBACK", decision.decision().source());
        assertEquals("AI_UNAVAILABLE", decision.decision().reasonCode());

        // 5. Incident scan poll executes without blocking or failing
        assertDoesNotThrow(() -> incidentAiService.poll());
        assertFalse(gateway.isCapabilityAvailable(AiCapabilityRegistry.CAP_INCIDENT_ANALYSIS));

        // 6. Data governance policy & redaction preview work deterministically without AI
        mockMvc.perform(get("/api/admin/governance/data-policy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0000"))
                .andExpect(jsonPath("$.data.policy.aiOutboundMode").value("REDACTED_ONLY"));

        mockMvc.perform(post("/api/admin/governance/data-policy/preview-redaction")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sampleText\":\"mail bob@example.com phone 13800138000\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.maskedFieldCount").value(2));

        // 7. 846 quality gate default policy is active (BLOCK) without AI
        mockMvc.perform(get("/api/admin/inventory846/partners/AI_OFF_P1/gate-policy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0000"))
                .andExpect(jsonPath("$.data.mode").value("BLOCK"));

        // 8. Partner implementation guide, dry-run readable X12, and AS2 DB index status work deterministically without AI
        mockMvc.perform(get("/api/admin/partners/AI_OFF_P1/guides/850"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0000"))
                .andExpect(jsonPath("$.data.docType").value("850"))
                .andExpect(jsonPath("$.data.onViolation").value("REJECT"));

        String sample850 = """
                ISA*00*          *00*          *ZZ*PARTNER        *ZZ*SELF           *261122*0900*U*00401*000000001*0*T*>~
                GS*PO*PARTNER*SELF*20261122*0900*1*X*004010~
                ST*850*0001~
                BEG*00*SA*PO-2026-001**20261122~
                N1*ST*Northwind*92*0007~
                PO1*1*24*EA*19.50**VP*SKU-1~
                CTT*1~
                SE*6*0001~
                GE*1*1~
                IEA*1*000000001~
                """;
        mockMvc.perform(post("/api/admin/partners/AI_OFF_P1/guides/850/dry-run")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("x12Text", sample850))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0000"))
                .andExpect(jsonPath("$.data.docType").value("850"))
                .andExpect(jsonPath("$.data.segments", hasSize(10)));

        mockMvc.perform(get("/api/admin/as2/index/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0000"))
                .andExpect(jsonPath("$.data.querySource").value("DB_INDEX_ONLY"));
    }
}
