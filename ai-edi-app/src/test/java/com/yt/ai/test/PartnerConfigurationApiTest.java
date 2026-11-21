package com.yt.ai.test;

import com.yt.ai.Application;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.junit.jupiter.api.Assertions.*;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(classes=Application.class, properties={
    "spring.datasource.url=jdbc:h2:mem:partner_api;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
    "spring.sql.init.mode=always", "spring.sql.init.schema-locations=file:../docs/dev-ops/mysql/sql/ai_edi.sql",
    "logging.config=classpath:logback-test.xml"
})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class PartnerConfigurationApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    private ObjectNode config(String code) {
        return json.createObjectNode().put("partnerCode",code).put("partnerName","测试分销商")
          .put("status","DISABLED").put("mode","SHADOW").put("as2Id",code+"-PARTNER").put("selfAs2Id","SELF-TEST")
          .put("as2Url","https://partner.example.invalid/as2").put("signAlgorithm","SHA-256").put("encryptAlgorithm","AES256_CBC")
          .put("compress",false).put("mdnMode","SYNC").put("mdnSigned",true).put("connectTimeoutMs",30000).put("readTimeoutMs",120000)
          .put("isaQualifier","ZZ").put("isaId",code).put("selfIsaQualifier","ZZ").put("selfIsaId","SELF")
          .put("gsId",code).put("selfGsId","SELF").put("x12Version","00401").put("gsVersion","004010")
          .put("usageIndicator","T").put("elementSeparator","*").put("segmentTerminator","~").put("componentSeparator",">");
    }
    @Test void createUpdateReloadAndDuplicateProtection() throws Exception {
        ObjectNode p=config("CRUD");
        mvc.perform(post("/api/admin/partners").contentType(MediaType.APPLICATION_JSON).content(p.toString())).andExpect(status().isCreated()).andExpect(jsonPath("$.data.status").value("DISABLED")).andExpect(jsonPath("$.data.compress").value(false));
        mvc.perform(post("/api/admin/partners").contentType(MediaType.APPLICATION_JSON).content(p.toString())).andExpect(status().isConflict());
        p.put("partnerName","更新后的名称").put("compress",true).put("status","ENABLED");
        mvc.perform(put("/api/admin/partners/CRUD").contentType(MediaType.APPLICATION_JSON).content(p.toString())).andExpect(status().isOk());
        mvc.perform(get("/api/admin/partners/CRUD")).andExpect(status().isOk()).andExpect(jsonPath("$.data.partnerName").value("更新后的名称")).andExpect(jsonPath("$.data.compress").value(true)).andExpect(jsonPath("$.data.status").value("ENABLED"));
        p.put("partnerCode","OTHER");
        mvc.perform(put("/api/admin/partners/CRUD").contentType(MediaType.APPLICATION_JSON).content(p.toString())).andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/partners").contentType(MediaType.APPLICATION_JSON).content(p.toString())).andExpect(status().isConflict());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM edi_partner WHERE partner_code='CRUD'",Integer.class));
        mvc.perform(get("/api/admin/partners/MISSING")).andExpect(status().isNotFound());
    }
    @Test void invalidConfigAndMissingExplicitChoicesAreRejected() throws Exception {
        ObjectNode p=config("INVALID").put("as2Url","javascript:alert(1)");
        mvc.perform(post("/api/admin/partners").contentType(MediaType.APPLICATION_JSON).content(p.toString())).andExpect(status().isBadRequest());
        p=config("INVALID");p.remove("compress");
        mvc.perform(post("/api/admin/partners").contentType(MediaType.APPLICATION_JSON).content(p.toString())).andExpect(status().isBadRequest());
        p=config("INVALID").put("componentSeparator","*");
        mvc.perform(post("/api/admin/partners").contentType(MediaType.APPLICATION_JSON).content(p.toString())).andExpect(status().isBadRequest());
        p=config("INVALID");p.remove("signAlgorithm");
        mvc.perform(post("/api/admin/partners").contentType(MediaType.APPLICATION_JSON).content(p.toString())).andExpect(status().isBadRequest());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM edi_partner WHERE partner_code='INVALID'",Integer.class));
    }
    @Test void ruleUpsertAndCertificateRejection() throws Exception {
        mvc.perform(post("/api/admin/partners").contentType(MediaType.APPLICATION_JSON).content(config("RULE").toString())).andExpect(status().isCreated());
        for(String value:new String[]{"24","48"})
            mvc.perform(put("/api/admin/partners/RULE/rules").contentType(MediaType.APPLICATION_JSON).content("{\"docType\":\"855\",\"ruleKey\":\"ACK_DEADLINE_HOURS\",\"ruleValue\":\""+value+"\"}")).andExpect(status().isOk());
        mvc.perform(get("/api/admin/partners/RULE/rules")).andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].ruleValue").value("48"));
        MockMultipartFile file=new MockMultipartFile("file","private.pem","application/octet-stream","-----BEGIN PRIVATE KEY-----\nnot a certificate".getBytes());
        mvc.perform(multipart("/api/admin/partners/RULE/certificates").file(file)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.info").value("此入口仅接受公钥证书，不能上传私钥"));
        file=new MockMultipartFile("file","bad.cer","application/octet-stream","invalid".getBytes());
        mvc.perform(multipart("/api/admin/partners/RULE/certificates").file(file)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/partners/RULE/certificates")).andExpect(jsonPath("$.data.length()").value(0));
    }
    @Test void validPublicCertificateRoundTripsAndDuplicatesAreRejected() throws Exception {
        mvc.perform(post("/api/admin/partners").contentType(MediaType.APPLICATION_JSON).content(config("CERT").toString())).andExpect(status().isCreated());
        byte[] bytes;
        try (var stream=getClass().getResourceAsStream("/partner-test-public.pem")) { bytes=stream.readAllBytes(); }
        var file=new MockMultipartFile("file","public.pem","application/octet-stream",bytes);
        mvc.perform(multipart("/api/admin/partners/CERT/certificates").file(file)).andExpect(status().isCreated()).andExpect(jsonPath("$.data.usage").value("PARTNER_PUBLIC")).andExpect(jsonPath("$.data.fingerprintSha256").isNotEmpty());
        mvc.perform(multipart("/api/admin/partners/CERT/certificates").file(file)).andExpect(status().isConflict());
        mvc.perform(get("/api/admin/partners/CERT/certificates")).andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].keystoreAlias").doesNotExist());
    }
    @Test void as2OnlyPartnerDoesNotRequireInventedX12Ids() throws Exception {
        ObjectNode p=config("AS2ONLY");
        for(String field:new String[]{"isaQualifier","selfIsaQualifier","isaId","selfIsaId","gsId","selfGsId"})p.remove(field);
        mvc.perform(post("/api/admin/partners").contentType(MediaType.APPLICATION_JSON).content(p.toString())).andExpect(status().isCreated()).andExpect(jsonPath("$.data.isaId").value(""));
        p.put("isaId","PARTIAL");
        mvc.perform(put("/api/admin/partners/AS2ONLY").contentType(MediaType.APPLICATION_JSON).content(p.toString())).andExpect(status().isBadRequest());
    }
    @Test void frontendIsServedWithApplication() throws Exception {
        mvc.perform(get("/index.html")).andExpect(status().isOk());
        mvc.perform(get("/js/partner-config.js")).andExpect(status().isOk());
    }
}
