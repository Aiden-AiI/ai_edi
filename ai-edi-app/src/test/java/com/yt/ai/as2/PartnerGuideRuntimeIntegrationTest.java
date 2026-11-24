package com.yt.ai.as2;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.api.dto.PartnerConfigurationRequest;
import com.yt.ai.auth.AdminAuthController;
import com.yt.ai.auth.AdminSessionStore;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec.ElementRule;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec.ViolationAction;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.ops.ExceptionHubService;
import com.yt.ai.types.enums.RbacRole;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:guide_runtime_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "spring.sql.init.schema-locations=file:../docs/dev-ops/mysql/sql/ai_edi.sql,file:../docs/dev-ops/mysql/sql/governance.sql",
        "edi.auth.enabled=true",
        "edi.auth.oa-base-url=http://127.0.0.1:18999",
        "edi.rbac.bootstrap-admins=G_ADMIN",
        "edi.as2.data-dir=target/test-guide-runtime-data"
})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class PartnerGuideRuntimeIntegrationTest {

    private static final String DATA_DIR = "target/test-guide-runtime-data";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AdminSessionStore sessions;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private X12Runtime x12Runtime;

    @Autowired
    private ExceptionHubService exceptionHub;

    @Autowired
    private PartnerConfigurationService partners;

    @Autowired
    private ITranslationService translation;

    @Autowired
    private Order850Database database;

    @Autowired
    private X12ProtocolStore protocol;

    @Autowired
    private IX12ProtocolRepository x12Repo;

    @Autowired
    private AiEvidenceRepository aiEvidence;

    private static PartnerConfigurationRequest partnerPayload(String code) {
        var req = new PartnerConfigurationRequest();
        req.setPartnerCode(code);
        req.setPartnerName("伙伴-" + code);
        req.setStatus("ENABLED");
        req.setMode("LIVE");
        req.setAs2Id("AS2_" + code);
        req.setSelfAs2Id("SELF_AS2");
        req.setAs2Url("https://partner.example.com/as2/" + code);
        req.setSignAlgorithm("SHA-256");
        req.setEncryptAlgorithm("AES128_CBC");
        req.setCompress(false);
        req.setMdnMode("SYNC");
        req.setMdnSigned(true);
        req.setConnectTimeoutMs(5000);
        req.setReadTimeoutMs(10000);
        req.setIsaQualifier("ZZ");
        req.setIsaId("PARTNER");
        req.setSelfIsaQualifier("ZZ");
        req.setSelfIsaId("YTSUPPLY");
        req.setGsId("PARTNER");
        req.setSelfGsId("YTSUPPLY");
        req.setX12Version("00401");
        req.setGsVersion("004010");
        req.setUsageIndicator("T");
        req.setElementSeparator('*');
        req.setSegmentTerminator('~');
        req.setComponentSeparator('>');
        return req;
    }

    @Test
    void enforcesPartnerGuideCrudLockDryRunRbacRuntimeAndReadableX12Endpoints() throws Exception {
        Cookie adminCookie = new Cookie(AdminAuthController.COOKIE_NAME, sessions.create("G_ADMIN", "管理员"));
        Cookie viewerCookie = new Cookie(AdminAuthController.COOKIE_NAME, sessions.create("G_VIEWER", "只读"));
        Cookie scopedOpCookie = new Cookie(AdminAuthController.COOKIE_NAME, sessions.create("G_SCOPED", "P2实施"));

        for (String code : List.of("G_P1", "G_P2")) {
            mockMvc.perform(post("/api/admin/partners")
                            .cookie(adminCookie)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(partnerPayload(code))))
                    .andExpect(status().isCreated());
        }

        // G_SCOPED only has scope for G_P2 (forbidden on G_P1)
        mockMvc.perform(put("/api/admin/governance/roles/G_SCOPED")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("role", "IMPLEMENTER", "partnerScopes", List.of("G_P2")))))
                .andExpect(status().isOk());

        // 1. Default unsaved guide & RBAC isolation check
        mockMvc.perform(get("/api/admin/partners/G_P1/guides/850").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.persisted").value(false))
                .andExpect(jsonPath("$.data.version").value(0));

        mockMvc.perform(get("/api/admin/partners/G_P1/guides/850").cookie(scopedOpCookie))
                .andExpect(status().isForbidden());

        // 2. Save locked v1 guide, block edit while locked, detect version conflict, then unlock cleanly
        var v1Body = Map.of(
                "version", 0,
                "locked", true,
                "onViolation", "REJECT",
                "direction", "INBOUND",
                "requiredSegments", List.of("BEG", "N1", "PO1"),
                "elementRules", List.of(
                        Map.of(
                                "segmentTag", "BEG",
                                "position", 1,
                                "required", true,
                                "allowedValues", List.of("00", "05"),
                                "minLength", 2,
                                "maxLength", 2,
                                "description", "BEG01")));

        mockMvc.perform(put("/api/admin/partners/G_P1/guides/850")
                        .cookie(viewerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(v1Body)))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/admin/partners/G_P1/guides/850")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(v1Body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(1))
                .andExpect(jsonPath("$.data.locked").value(true))
                .andExpect(jsonPath("$.data.persisted").value(true));

        // Locked guide blocks changes when locked stays true
        mockMvc.perform(put("/api/admin/partners/G_P1/guides/850")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(v1Body)))
                .andExpect(status().isConflict());

        // Unlock with stale version fails with 409
        mockMvc.perform(put("/api/admin/partners/G_P1/guides/850")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "version", 99,
                                "locked", false,
                                "onViolation", "REJECT",
                                "direction", "INBOUND",
                                "requiredSegments", List.of("BEG", "N1", "PO1"),
                                "elementRules", List.of()))))
                .andExpect(status().isConflict());

        // Unlock with matching v1 succeeds -> v2
        mockMvc.perform(put("/api/admin/partners/G_P1/guides/850")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "version", 1,
                                "locked", false,
                                "onViolation", "REJECT",
                                "direction", "INBOUND",
                                "requiredSegments", List.of("BEG", "N1", "PO1"),
                                "elementRules", List.of(Map.of(
                                        "segmentTag", "BEG",
                                        "position", 1,
                                        "required", true,
                                        "allowedValues", List.of("00", "05"),
                                        "minLength", 2,
                                        "maxLength", 2,
                                        "description", "BEG01"))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(2))
                .andExpect(jsonPath("$.data.locked").value(false));

        // 3. Dry-run detects bad code and missing N1 without polluting ExceptionHub
        String bad850MissingN1AndBadCode = """
                ISA*00*          *00*          *ZZ*PARTNER        *ZZ*YTSUPPLY       *261122*0900*U*00401*000000301*0*T*>~
                GS*PO*PARTNER*YTSUPPLY*20261122*0900*301*X*004010~
                ST*850*0001~
                BEG*99*SA*PO-BAD-301**20261122~
                PO1*1*10*EA*5.00**VP*SKU-1~
                SE*4*0001~
                GE*1*301~
                IEA*1*000000301~
                """;
        mockMvc.perform(post("/api/admin/partners/G_P1/guides/850/dry-run")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("x12Text", bad850MissingN1AndBadCode))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.docType").value("850"))
                .andExpect(jsonPath("$.data.guideApplied").value(true))
                .andExpect(jsonPath("$.data.errors[*].code", hasItems("X12_GUIDE_CODE_INVALID", "X12_GUIDE_MISSING_SEG")));

        var admin = new AdminPrincipal(RbacModels.DEFAULT_ORG_ID, "G_ADMIN", "管理员", RbacRole.ADMIN, Set.of("*"), "TEST");
        assertEquals(0, exceptionHub.list(admin, "G_P1", null, null, null, 1, 20).items().size());

        // 4. Runtime inbound enforcement via X12Runtime: autoReply997=false sets GUIDE_REJECTED & records ExceptionHub
        mockMvc.perform(put("/api/admin/x12/partners/G_P1/config")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new X12Runtime.Configuration(false, false, 60))))
                .andExpect(status().isOk());

        String inboundSourceId = "src-guide-err-" + UUID.randomUUID().toString().substring(0, 8);
        As2FileStore store = new As2FileStore(Path.of(DATA_DIR), json);
        store.write(
                "inbox/" + inboundSourceId + ".json",
                new As2Runtime.StoredPayload(
                        "MSG-" + inboundSourceId,
                        As2FileStore.hash(bad850MissingN1AndBadCode.getBytes(StandardCharsets.UTF_8)),
                        bad850MissingN1AndBadCode.getBytes(StandardCharsets.UTF_8),
                        true,
                        true));
        x12Runtime.inbound("G_P1", inboundSourceId, bad850MissingN1AndBadCode.getBytes(StandardCharsets.UTF_8));
        x12Runtime.poll();

        long deadline = System.currentTimeMillis() + 5000L;
        X12Runtime.Record rec = null;
        while (System.currentTimeMillis() < deadline) {
            var rows = x12Runtime.records("G_P1");
            if (!rows.isEmpty() && ("GUIDE_REJECTED".equals(rows.get(0).status()) || "ACK_ERROR".equals(rows.get(0).status()))) {
                rec = rows.get(0);
                break;
            }
            Thread.sleep(50);
        }
        assertNotNull(rec);
        assertEquals("GUIDE_REJECTED", rec.status());

        var exPage = exceptionHub.list(admin, "G_P1", "850", ExceptionStatus.OPEN, null, 1, 20);
        assertFalse(exPage.items().isEmpty());
        assertEquals("GUIDE_VALIDATE", exPage.items().get(0).sourceStage());
        assertTrue(List.of("X12_GUIDE_MISSING_SEG", "X12_GUIDE_CODE_INVALID").contains(exPage.items().get(0).errorCode()));

        // 5. Verify AK5=R rejected 997 emission when autoReply997=true via standalone X12Runtime + mocked As2Runtime
        mockMvc.perform(put("/api/admin/x12/partners/G_P1/config")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new X12Runtime.Configuration(true, false, 60))))
                .andExpect(status().isOk());

        As2Runtime mockAs2 = mock(As2Runtime.class);
        when(mockAs2.sendFunctionalAck(eq("G_P1"), any(byte[].class), any()))
                .thenReturn(new As2Runtime.Event("ack-ev-1", "G_P1", "OUT", "msg-ack", "MDN_VERIFIED", "2026-11-22T09:00:00Z", "ok", "h", 10));
        X12Runtime ackTester = new X12Runtime(partners, x12Repo, json, mockAs2, translation, database, protocol, DATA_DIR);
        PartnerGuideService mockGuideSvc = mock(PartnerGuideService.class);
        when(mockGuideSvc.findActiveGuide("G_P1", "850", "INBOUND"))
                .thenReturn(Optional.of(new PartnerGuideSpec(
                        RbacModels.DEFAULT_ORG_ID, "G_P1", "850", "INBOUND", 2, false, ViolationAction.REJECT,
                        List.of("BEG", "N1", "PO1"),
                        List.of(new ElementRule("BEG", 1, true, List.of("00", "05"), 2, 2, "BEG01")),
                        "G_ADMIN", 1L)));
        ackTester.attachPartnerGuides(mockGuideSvc);

        String ackTaskId = "task-ack-r-" + UUID.randomUUID().toString().substring(0, 8);
        x12Repo.registerInbound(ackTaskId, "G_P1", true, System.currentTimeMillis());
        x12Repo.claim(ackTaskId, System.currentTimeMillis() + 60000L, System.currentTimeMillis());
        ackTester.process(ackTaskId, "G_P1", inboundSourceId, true);

        ArgumentCaptor<byte[]> ackBytesCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(mockAs2).sendFunctionalAck(eq("G_P1"), ackBytesCaptor.capture(), eq(inboundSourceId));
        String ackX12 = new String(ackBytesCaptor.getValue(), StandardCharsets.UTF_8);
        assertTrue(ackX12.contains("AK5*R"), "Rejected guide must emit AK5*R 997, got: " + ackX12);
        assertTrue(ackX12.contains("AK9*R*1*1*0"), "Group AK9 must reject 1/0, got: " + ackX12);

        // 6. Component 7: AS2 DB index status, DB-only /events-page query, & /readable endpoints (partner route + eventId route + RBAC scope)
        aiEvidence.repair();
        mockMvc.perform(get("/api/admin/as2/index/status").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.available").value(true))
                .andExpect(jsonPath("$.data.complete").value(true))
                .andExpect(jsonPath("$.data.querySource").value("DB_INDEX_ONLY"));

        mockMvc.perform(get("/api/admin/as2/partners/G_P1/events-page?page=1&size=10").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0000"));

        String readEvId = "ev-readable-" + UUID.randomUUID().toString().substring(0, 8);
        store.write(
                "events/" + readEvId + ".json",
                new As2Runtime.Event(readEvId, "G_P1", "IN", "MSG-" + readEvId, "RECEIVED", "2026-11-22T09:00:00Z", "ok", "hash1", bad850MissingN1AndBadCode.length()));
        store.write(
                "inbox/" + readEvId + ".json",
                new As2Runtime.StoredPayload("MSG-" + readEvId, "hash1", bad850MissingN1AndBadCode.getBytes(StandardCharsets.UTF_8), true, true));

        mockMvc.perform(get("/api/admin/as2/partners/G_P1/events/" + readEvId + "/readable").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.docType").value("850"))
                .andExpect(jsonPath("$.data.guideApplied").value(true))
                .andExpect(jsonPath("$.data.segments[0].tagName").value("交换控制头 (Interchange Header)"))
                .andExpect(jsonPath("$.data.errors[*].code", hasItems("X12_GUIDE_CODE_INVALID", "X12_GUIDE_MISSING_SEG")));

        mockMvc.perform(get("/api/admin/as2/events/" + readEvId + "/readable").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.docType").value("850"))
                .andExpect(jsonPath("$.data.segments", hasSize(8)));

        mockMvc.perform(get("/api/admin/as2/events/" + readEvId + "/readable").cookie(scopedOpCookie))
                .andExpect(status().isForbidden());
    }
}
