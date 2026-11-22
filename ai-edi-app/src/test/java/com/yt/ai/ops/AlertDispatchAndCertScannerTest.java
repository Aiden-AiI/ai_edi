package com.yt.ai.ops;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.yt.ai.auth.AdminAuthController;
import com.yt.ai.auth.AdminSessionStore;
import com.yt.ai.domain.alert.model.AlertModels.AlertCategory;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;
import com.yt.ai.domain.alert.model.AlertModels.AlertSeverity;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.types.enums.EdiEnum;
import jakarta.servlet.http.Cookie;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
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

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ops_alert_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "spring.sql.init.schema-locations=file:../docs/dev-ops/mysql/sql/ai_edi.sql,file:../docs/dev-ops/mysql/sql/governance.sql,file:../docs/dev-ops/mysql/sql/ops-foundation.sql",
        "edi.auth.enabled=true",
        "edi.rbac.bootstrap-admins=E_ADMIN",
        "edi.as2.keystore-password=test-ops-keystore-password-16ch"
})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class AlertDispatchAndCertScannerTest {

    private static HttpServer dingTalkMock;
    private static int mockPort;
    private static final String DING_SECRET = "SEC_TEST_SECRET_2026";
    private static final List<RecordedCall> CALLS = new CopyOnWriteArrayList<>();

    record RecordedCall(String query, String body, boolean signatureValid) {}

    @DynamicPropertySource
    static void tempDataDir(DynamicPropertyRegistry registry) {
        registry.add("edi.as2.data-dir", () -> {
            try {
                return Files.createTempDirectory("ops-alert-data").toString();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    @BeforeAll
    static void startMockDingTalk() throws Exception {
        dingTalkMock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockPort = dingTalkMock.getAddress().getPort();
        dingTalkMock.createContext("/robot/send", exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            boolean sigValid = verifyDingSignature(query, DING_SECRET);
            CALLS.add(new RecordedCall(query, body, sigValid));
            byte[] resp = "{\"errcode\":0,\"errmsg\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        dingTalkMock.start();
    }

    @AfterAll
    static void stopMockDingTalk() {
        if (dingTalkMock != null) {
            dingTalkMock.stop(0);
        }
    }

    @Autowired MockMvc mockMvc;
    @Autowired AdminSessionStore sessions;
    @Autowired ObjectMapper json;
    @Autowired AlertDispatchService alertDispatchService;
    @Autowired PartnerConfigurationService partners;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    void supportsSignedDingTalkDeliverySuppressionMaskingAndCertExpiryBuckets() throws Exception {
        CALLS.clear();
        Cookie adminCookie = new Cookie(AdminAuthController.COOKIE_NAME, sessions.create("E_ADMIN", "运维管理员"));
        Cookie viewerCookie = new Cookie(AdminAuthController.COOKIE_NAME, sessions.create("E_VIEWER", "只读用户"));

        // 1. RBAC: VIEWER 无权配置告警或触发证书扫描
        mockMvc.perform(post("/api/admin/ops/alert-channels")
                        .cookie(viewerCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("8005"));
        mockMvc.perform(post("/api/admin/ops/certificates/scan").cookie(viewerCookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("8005"));

        // 2. 非法 HTTP 外网 Webhook 必须被拒绝
        mockMvc.perform(post("/api/admin/ops/alert-channels")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "非法通道",
                                "channelType", "DINGTALK_ROBOT",
                                "enabled", true,
                                "webhookUrl", "http://evil.example.com/hook",
                                "secret", "abc"))))
                .andExpect(status().isBadRequest());

        // 3. 创建钉钉机器人通道并校验响应与列表脱敏，不泄露密钥或 access_token
        String webhook = "http://127.0.0.1:" + mockPort + "/robot/send?access_token=SUPER_SECRET_TOKEN_9999";
        String createBody = mockMvc.perform(post("/api/admin/ops/alert-channels")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "核心运维群",
                                "channelType", "DINGTALK_ROBOT",
                                "enabled", true,
                                "webhookUrl", webhook,
                                "secret", DING_SECRET))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.webhookConfigured").value(true))
                .andExpect(jsonPath("$.data.secretConfigured").value(true))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertFalse(createBody.contains("SUPER_SECRET_TOKEN_9999"));
        assertFalse(createBody.contains(DING_SECRET));

        JsonNode createdChannel = json.readTree(createBody).path("data");
        String channelId = createdChannel.path("id").asText();
        assertFalse(channelId.isBlank());

        String listBody = mockMvc.perform(get("/api/admin/ops/alert-channels").cookie(adminCookie))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertFalse(listBody.contains("SUPER_SECRET_TOKEN_9999"));
        assertFalse(listBody.contains(DING_SECRET));

        // 4. 测试发送：验证 HmacSHA256 加签参数与 Markdown 卡片结构
        mockMvc.perform(post("/api/admin/ops/alert-channels/{id}/test", channelId).cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(true));
        assertEquals(1, CALLS.size());
        assertTrue(CALLS.get(0).signatureValid(), "DingTalk HmacSHA256 signature must be valid");
        JsonNode sentJson = json.readTree(CALLS.get(0).body());
        assertEquals("markdown", sentJson.path("msgtype").asText());

        // 5. 配置 10 分钟（600秒）合并规则并连续发送 3 条同 dedupKey 告警
        mockMvc.perform(post("/api/admin/ops/alert-rules")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "所有异常推送群",
                                "partnerCode", "*",
                                "docType", "*",
                                "eventCategory", "EXCEPTION",
                                "minSeverity", "WARN",
                                "channelId", channelId,
                                "dedupWindowSeconds", 600,
                                "enabled", true))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dedupWindowSeconds").value(600));

        CALLS.clear();
        AlertMessage stormMsg = new AlertMessage(
                AlertCategory.EXCEPTION,
                AlertSeverity.CRITICAL,
                "WALMART",
                "850",
                "HTTP_5XX_UPSTREAM",
                "WALMART 850 下游超时",
                "OMS 返回 HTTP 503",
                "EXC:WALMART:HTTP_5XX_UPSTREAM",
                "#/exceptions?id=case-1");
        alertDispatchService.dispatch(stormMsg);
        alertDispatchService.dispatch(stormMsg);
        alertDispatchService.dispatch(stormMsg);

        // 600 秒窗口内 3 次相同告警只真正发送 1 次，抑制计数应累计为 2
        assertEquals(1, CALLS.size());
        assertTrue(CALLS.get(0).signatureValid());
        mockMvc.perform(get("/api/admin/ops/alert-deliveries?page=1&size=20").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].status").value("SENT"))
                .andExpect(jsonPath("$.data.items[0].suppressedCount").value(2));

        // 6. 证书到期扫描：注入 30天/7天/1天/已过期 与 远期正常(90天) 证书并开启 CERT_EXPIRY 告警
        String partnerCode = "P_CERT_TEST";
        PartnerEntity partner = new PartnerEntity();
        partner.setPartnerCode(partnerCode);
        partner.setPartnerName("证书测试伙伴");
        partner.setStatus(EdiEnum.PartnerStatus.ENABLED);
        partner.setMode(EdiEnum.PartnerMode.LIVE);
        partner.setAs2Id("AS2_PCERT");
        partner.setSelfAs2Id("AS2_SELF");
        partner.setAs2Url("https://partner.example.com/as2");
        partner.setSignAlgorithm("SHA-256");
        partner.setEncryptAlgorithm("AES128_CBC");
        partner.setCompress(false);
        partner.setMdnMode(EdiEnum.MdnMode.SYNC);
        partner.setMdnSigned(true);
        partner.setConnectTimeoutMs(5000);
        partner.setReadTimeoutMs(10000);
        partner.setIsaQualifier("ZZ");
        partner.setIsaId("PCERT");
        partner.setSelfIsaQualifier("ZZ");
        partner.setSelfIsaId("SELF");
        partner.setGsId("PCERT");
        partner.setSelfGsId("SELF");
        partner.setX12Version("00401");
        partner.setGsVersion("004010");
        partner.setUsageIndicator("T");
        partner.setElementSeparator('*');
        partner.setSegmentTerminator('~');
        partner.setComponentSeparator('>');
        partners.create(partner);

        Instant now = Instant.now();
        var expiredUploaded = partners.uploadCertificate(partnerCode, certExpiring(now.plus(30, ChronoUnit.DAYS), "CN=expired-cert"), EdiEnum.CertStatus.ACTIVE);
        jdbc.update(
                "UPDATE edi_certificate SET not_after=? WHERE id=?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.ofInstant(now.minus(3, ChronoUnit.DAYS), java.time.ZoneOffset.UTC)),
                expiredUploaded.getId());
        partners.uploadCertificate(partnerCode, certExpiring(now.plus(12, ChronoUnit.HOURS), "CN=d1-cert"), EdiEnum.CertStatus.PARALLEL);
        partners.uploadCertificate(partnerCode, certExpiring(now.plus(5, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS), "CN=d7-cert"), EdiEnum.CertStatus.PARALLEL);
        partners.uploadCertificate(partnerCode, certExpiring(now.plus(20, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS), "CN=d30-cert"), EdiEnum.CertStatus.PARALLEL);
        partners.uploadCertificate(partnerCode, certExpiring(now.plus(90, ChronoUnit.DAYS), "CN=healthy-cert"), EdiEnum.CertStatus.PARALLEL);

        mockMvc.perform(post("/api/admin/ops/alert-rules")
                        .cookie(adminCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "证书到期预警",
                                "partnerCode", "*",
                                "docType", "CERT",
                                "eventCategory", "CERT_EXPIRY",
                                "minSeverity", "WARN",
                                "channelId", channelId,
                                "dedupWindowSeconds", 600,
                                "enabled", true))))
                .andExpect(status().isOk());

        CALLS.clear();
        mockMvc.perform(post("/api/admin/ops/certificates/scan").cookie(adminCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.expiredCount", greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.data.within1dCount", greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.data.within7dCount", greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.data.within30dCount", greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.data.alertsTriggered", greaterThanOrEqualTo(4)))
                .andExpect(jsonPath("$.data.items[?(@.alertBucket=='OK')].daysRemaining", not(empty())));

        // 4 个即将到期/过期档位均已发送钉钉告警，90天健康证书未误报
        assertEquals(4, CALLS.size());
    }

    private static byte[] certExpiring(Instant notAfter, String dn) throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        Instant start = notAfter.minus(365, ChronoUnit.DAYS);
        X500Name owner = new X500Name(dn);
        var builder = new JcaX509v3CertificateBuilder(
                owner,
                BigInteger.valueOf(Math.abs(dn.hashCode()) + notAfter.getEpochSecond()),
                Date.from(start),
                Date.from(notAfter),
                owner,
                kp.getPublic());
        var signer = new JcaContentSignerBuilder("SHA256WithRSAEncryption").build(kp.getPrivate());
        X509Certificate cert = new JcaX509CertificateConverter().getCertificate(builder.build(signer));
        return cert.getEncoded();
    }

    private static boolean verifyDingSignature(String rawQuery, String secret) {
        if (rawQuery == null) return false;
        String ts = null;
        String sign = null;
        for (String pair : rawQuery.split("&")) {
            int idx = pair.indexOf('=');
            if (idx <= 0) continue;
            String k = pair.substring(0, idx);
            String v = pair.substring(idx + 1);
            if ("timestamp".equals(k)) ts = URLDecoder.decode(v, StandardCharsets.UTF_8);
            if ("sign".equals(k)) sign = URLDecoder.decode(v, StandardCharsets.UTF_8);
        }
        if (ts == null || sign == null) return false;
        try {
            String stringToSign = ts + "\n" + secret;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] signData = mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8));
            String expected = Base64.getEncoder().encodeToString(signData);
            String urlSafe = URLEncoder.encode(expected, StandardCharsets.UTF_8);
            return expected.equals(sign) || urlSafe.equals(sign);
        } catch (Exception e) {
            return false;
        }
    }
}
