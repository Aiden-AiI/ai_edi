package com.yt.ai.as2;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.alert.model.AlertModels.AlertCategory;
import com.yt.ai.domain.alert.model.AlertModels.AlertChannel;
import com.yt.ai.domain.alert.model.AlertModels.AlertChannelType;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;
import com.yt.ai.domain.alert.model.AlertModels.AlertSeverity;
import com.yt.ai.domain.order.model.Order850Models.HttpNode;
import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.security.OutboundUrlGuard;
import com.yt.ai.infrastructure.adapter.port.DingTalkRobotSender;
import com.yt.ai.infrastructure.transport.as2.SynchronousAs2Channel;
import com.yt.ai.types.enums.EdiEnum;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;

class Pr2SsrfAndAs2EdgeTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper json = new ObjectMapper();

    @AfterEach
    void resetGuard() {
        OutboundUrlGuard.configure(OutboundUrlGuard.Policy.defaults());
    }

    @Test
    void blocksSsrfTargetsAcrossAllOutboundConfigurationPaths() throws Exception {
        List<String> ssrfUrls = List.of(
                "http://169.254.169.254/latest/meta-data/",
                "https://169.254.169.254/latest/meta-data/",
                "http://100.100.100.200/latest/meta-data/",
                "http://[::ffff:169.254.169.254]/",
                "http://10.0.0.1/api",
                "http://192.168.1.10/api",
                "http://metadata.google.internal/");

        // 1. OrderConfigurationStore.validateHttp (including authType=NONE)
        for (String url : ssrfUrls) {
            var node = new HttpNode(true, false, url, "POST", "OBJECT", "NONE", "", "", null, Map.of(), 5000, "HTTP_STATUS");
            assertThrows(IllegalArgumentException.class, () -> OrderConfigurationStore.validateHttp(node),
                    "OrderConfigurationStore should reject " + url);
        }

        // 1b. Legacy OrderConfigurationStore.configure save-time SSRF
        var cfgStore = new OrderConfigurationStore(
                new com.yt.ai.infrastructure.transport.as2.As2FileStore(tempDir.resolve("cfgstore"), json),
                mock(PartnerConfigurationService.class),
                mock(Order850Database.class),
                "test-keystore-password-123456",
                mock(com.yt.ai.domain.mapping.adapter.repository.IWorkflowMappingRepository.class));
        for (String url : List.of("https://169.254.169.254/api", "https://10.0.0.1/api", "https://metadata.google.internal/")) {
            var legacyCfg = new com.yt.ai.domain.order.model.Order850Models.Configuration(
                    true, url, "DIST1", "SUP1", "US", "STD", "STORE", false, "tok12345");
            assertThrows(IllegalArgumentException.class, () -> cfgStore.configure("P1", legacyCfg),
                    "Legacy OrderConfigurationStore.configure should reject " + url);
        }

        // 2. PartnerConfigurationService AS2 URL
        var partnerSvc = new PartnerConfigurationService(mock(IPartnerRepository.class));
        for (String url : ssrfUrls) {
            var entity = PartnerEntity.builder()
                    .partnerCode("P_SSRF")
                    .partnerName("SSRF")
                    .as2Id("REMOTE")
                    .selfAs2Id("SELF")
                    .as2Url(url)
                    .status(EdiEnum.PartnerStatus.ENABLED)
                    .mode(EdiEnum.PartnerMode.LIVE)
                    .mdnMode(EdiEnum.MdnMode.SYNC)
                    .signAlgorithm("SHA-256")
                    .encryptAlgorithm("AES256_CBC")
                    .connectTimeoutMs(5000)
                    .readTimeoutMs(5000)
                    .build();
            assertThrows(IllegalArgumentException.class, () -> partnerSvc.create(entity),
                    "PartnerConfigurationService should reject " + url);
        }

        // 3. ExternalMcpService & McpReadToolsService & OpenObserveLogService
        for (String url : List.of("https://169.254.169.254", "https://10.0.0.1", "https://192.168.1.2")) {
            assertThrows(IllegalArgumentException.class,
                    () -> ExternalMcpService.validate(new ExternalMcpService.Config(
                            "m1", 0, "M", true, url + "/mcp", "2025-06-18", "NONE", "", List.of())));
            assertThrows(IllegalArgumentException.class,
                    () -> McpReadToolsService.validate(new McpReadToolsService.Config(
                            0, true, url, "gw1", "2025-06-18", "secret")));
            assertThrows(IllegalArgumentException.class,
                    () -> OpenObserveLogService.validate(new OpenObserveLogService.Config(
                            0, true, url, "default", "s", "BEARER", "", "secret", "msg", "svc", "")));
        }

        // 4. DingTalkRobotSender & AlertDispatchService save-time SSRF
        var sender = new DingTalkRobotSender(json);
        var ch = new AlertChannel("c1", "default", "hook", AlertChannelType.DINGTALK_ROBOT, true, "", "admin", 1L);
        var msg = new AlertMessage(AlertCategory.EXCEPTION, AlertSeverity.WARN, "P1", "850", "E1", "t", "b", "", "");
        assertFalse(sender.send(ch, "{\"webhookUrl\":\"https://169.254.169.254/hook\"}", msg).success());
        assertFalse(sender.send(ch, "{\"webhookUrl\":\"https://10.0.0.5/hook\"}", msg).success());
        assertThrows(IllegalArgumentException.class,
                () -> com.yt.ai.ops.AlertDispatchService.validateWebhookUrl("https://169.254.169.254/hook"));
        assertThrows(IllegalArgumentException.class,
                () -> com.yt.ai.ops.AlertDispatchService.validateWebhookUrl("https://10.0.0.5/hook"));

        // 5. HardenedAs2HttpClient refuses HTTP 307 redirect instead of following to metadata/internal target
        var redirectTargetHit = new java.util.concurrent.atomic.AtomicBoolean(false);
        var redirectServer = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        redirectServer.createContext("/as2", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Location", "http://127.0.0.1:" + redirectServer.getAddress().getPort() + "/secret-target");
            exchange.sendResponseHeaders(307, -1);
            exchange.close();
        });
        redirectServer.createContext("/secret-target", exchange -> {
            redirectTargetHit.set(true);
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        redirectServer.start();
        try {
            var hc = new com.yt.ai.infrastructure.transport.as2.HardenedAs2HttpClient(
                    "http://127.0.0.1:" + redirectServer.getAddress().getPort() + "/as2",
                    org.apache.hc.core5.util.Timeout.ofSeconds(2),
                    org.apache.hc.core5.util.Timeout.ofSeconds(2),
                    com.helger.http.EHttpMethod.POST,
                    null,
                    null,
                    null);
            try {
                hc.send(
                        new java.io.ByteArrayInputStream("test".getBytes(StandardCharsets.UTF_8)),
                        null,
                        null,
                        new com.helger.phase2.util.AS2ResourceHelper());
                assertEquals(307, hc.getResponseCode());
                assertFalse(redirectTargetHit.get(), "AS2 outbound client must never follow HTTP 3xx redirects");
            } finally {
                hc.disconnect();
            }
        } finally {
            redirectServer.stop(0);
        }
    }

    @Test
    void as2ControllerHonorsTrustedProxiesOnlyWhenRemoteIsTrustedAndFailsClosedOnUnknownHeaders() throws Exception {
        var runtime = mock(As2Runtime.class);
        when(runtime.isRemoteAddressAllowed(any(), anyString())).thenReturn(true);
        when(runtime.resolveMaxInboundBytes(any())).thenReturn(1024L * 1024L);
        when(runtime.receiveStream(any(), any(), anyString()))
                .thenReturn(new SynchronousAs2Channel.HttpReply(200, Map.of(), new byte[0]));

        var controller = new As2Controller(runtime);
        controller.trustedProxies(List.of("10.0.0.0/8"));

        // Trusted proxy forwards real client IP
        var trustedReq = new MockHttpServletRequest("POST", "/api/as2/receive");
        trustedReq.setRemoteAddr("10.1.2.3");
        trustedReq.addHeader("X-Forwarded-For", "198.51.100.42");
        trustedReq.setContent("payload".getBytes(StandardCharsets.UTF_8));
        assertEquals(200, controller.receive(trustedReq).getStatusCode().value());
        verify(runtime).isRemoteAddressAllowed(any(), eq("198.51.100.42"));

        // Untrusted peer spoofing X-Forwarded-For must be ignored (uses socket remoteAddr)
        var untrustedReq = new MockHttpServletRequest("POST", "/api/as2/receive");
        untrustedReq.setRemoteAddr("203.0.113.99");
        untrustedReq.addHeader("X-Forwarded-For", "198.51.100.42");
        untrustedReq.setContent("payload".getBytes(StandardCharsets.UTF_8));
        assertEquals(200, controller.receive(untrustedReq).getStatusCode().value());
        verify(runtime).isRemoteAddressAllowed(any(), eq("203.0.113.99"));

        // Malformed X-Forwarded-For from trusted proxy returns 400 before reading stream
        var badHeaderReq = new MockHttpServletRequest("POST", "/api/as2/receive");
        badHeaderReq.setRemoteAddr("10.1.2.3");
        badHeaderReq.addHeader("X-Forwarded-For", "not-an-ip");
        badHeaderReq.setContent("payload".getBytes(StandardCharsets.UTF_8));
        assertEquals(400, controller.receive(badHeaderReq).getStatusCode().value());

        // Real As2Runtime.isRemoteAddressAllowed must fail-closed (false) for unknown AS2-From / AS2-To
        var partners = mock(PartnerConfigurationService.class);
        when(partners.list()).thenReturn(List.of());
        var realRuntime = new As2Runtime(
                partners,
                json,
                tempDir.resolve("as2").toString(),
                "test-keystore-password-123456");
        assertFalse(realRuntime.isRemoteAddressAllowed(
                Map.of("AS2-From", List.of("UNKNOWN_SENDER"), "AS2-To", List.of("UNKNOWN_RECEIVER")),
                "198.51.100.42"));
        assertFalse(realRuntime.isRemoteAddressAllowed(Map.of(), "198.51.100.42"));
    }
}
