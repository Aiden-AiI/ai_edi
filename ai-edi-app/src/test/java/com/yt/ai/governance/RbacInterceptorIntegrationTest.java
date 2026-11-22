package com.yt.ai.governance;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.api.dto.PartnerConfigurationRequest;
import com.yt.ai.auth.AdminAuthController;
import com.yt.ai.auth.AdminSessionStore;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:rbac_integ_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "spring.sql.init.schema-locations=file:../docs/dev-ops/mysql/sql/ai_edi.sql,file:../docs/dev-ops/mysql/sql/governance.sql",
        "edi.auth.enabled=true",
        "edi.auth.oa-base-url=http://127.0.0.1:18999",
        "edi.rbac.bootstrap-admins=E_ADMIN",
        "edi.as2.data-dir=target/test-rbac-data"
})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class RbacInterceptorIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AdminSessionStore sessions;

    @Autowired
    private ObjectMapper json;

    private static PartnerConfigurationRequest partnerPayload(String code) {
        var req = new PartnerConfigurationRequest();
        req.setPartnerCode(code);
        req.setPartnerName("伙伴 " + code);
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
        req.setX12Version("00401");
        req.setGsVersion("004010");
        req.setUsageIndicator("T");
        req.setElementSeparator('*');
        req.setSegmentTerminator('~');
        req.setComponentSeparator('>');
        return req;
    }

    @Test
    void enforcesRolesPartnerScopesAuditLogsAndSelfDemotionGuard() throws Exception {
        String adminToken = sessions.create("E_ADMIN", "系统管理员");
        String newOaToken = sessions.create("E_NEW_OA", "默认只读");
        String operatorToken = sessions.create("E_OP", "运营P1");
        String implToken = sessions.create("E_IMPL", "实施P1");

        Cookie adminCookie = new Cookie(AdminAuthController.COOKIE_NAME, adminToken);
        Cookie newOaCookie = new Cookie(AdminAuthController.COOKIE_NAME, newOaToken);
        Cookie opCookie = new Cookie(AdminAuthController.COOKIE_NAME, operatorToken);
        Cookie implCookie = new Cookie(AdminAuthController.COOKIE_NAME, implToken);

        // Bootstrap admin & default VIEWER principal check
        mockMvc.perform(get("/api/admin/governance/principal").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("ADMIN"))
                .andExpect(jsonPath("$.data.permissions", hasItem("SYSTEM_ADMIN")));

        mockMvc.perform(get("/api/admin/governance/principal").cookie(newOaCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("VIEWER"))
                .andExpect(jsonPath("$.data.permissions", contains("VIEW")));

        // Admin creates partners P1 and P2, assigns scoped OPERATOR & IMPLEMENTER
        for (String code : List.of("P1", "P2")) {
            mockMvc.perform(post("/api/admin/partners")
                            .cookie(adminCookie)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(partnerPayload(code))))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.code").value("0000"));
        }

        mockMvc.perform(put("/api/admin/governance/roles/E_OP")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("role", "OPERATOR", "partnerScopes", List.of("P1")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("OPERATOR"));

        mockMvc.perform(put("/api/admin/governance/roles/E_IMPL")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("role", "IMPLEMENTER", "partnerScopes", List.of("P1")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("IMPLEMENTER"));

        // Self-demotion protection rejects downgrading current ADMIN
        mockMvc.perform(put("/api/admin/governance/roles/E_ADMIN")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("role", "VIEWER", "partnerScopes", List.of("*")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0001"))
                .andExpect(jsonPath("$.info", containsString("不能将当前登录的管理员自身降级")));

        // VIEWER denied writes & partner config
        mockMvc.perform(post("/api/admin/partners")
                        .cookie(newOaCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(partnerPayload("P3"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("8005"));

        mockMvc.perform(get("/api/admin/governance/roles").cookie(newOaCookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("8005"));

        // OPERATOR partner list filtering & partner scope isolation
        mockMvc.perform(get("/api/admin/partners").cookie(opCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].partnerCode", contains("P1")));

        mockMvc.perform(get("/api/admin/partners/P1").cookie(opCookie))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/admin/partners/P2").cookie(opCookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("8005"));

        mockMvc.perform(post("/api/admin/as2/partners/P2/order850/jobs/push-batch")
                        .cookie(opCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ids\":[]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("8005"));

        mockMvc.perform(put("/api/admin/partners/P1")
                        .cookie(opCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(partnerPayload("P1"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("8005"));

        // IMPLEMENTER can update P1, denied on P2 & governance
        var updatedP1 = partnerPayload("P1");
        updatedP1.setPartnerName("伙伴 P1-已更新");
        mockMvc.perform(put("/api/admin/partners/P1")
                        .cookie(implCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(updatedP1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0000"));

        mockMvc.perform(put("/api/admin/partners/P2")
                        .cookie(implCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(partnerPayload("P2"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("8005"));

        mockMvc.perform(get("/api/admin/governance/roles").cookie(implCookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("8005"));

        // Audit log records SUCCESS & DENIED entries
        mockMvc.perform(get("/api/admin/governance/audit-logs?page=1&size=50").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total", greaterThanOrEqualTo(5)))
                .andExpect(jsonPath("$.data.items[*].result", hasItems("SUCCESS", "DENIED")))
                .andExpect(jsonPath("$.data.items[*].action", hasItem("RBAC_UPSERT")));
    }
}
