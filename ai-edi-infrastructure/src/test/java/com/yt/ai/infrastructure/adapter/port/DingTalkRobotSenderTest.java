package com.yt.ai.infrastructure.adapter.port;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.yt.ai.domain.alert.model.AlertModels.AlertCategory;
import com.yt.ai.domain.alert.model.AlertModels.AlertChannel;
import com.yt.ai.domain.alert.model.AlertModels.AlertChannelType;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;
import com.yt.ai.domain.alert.model.AlertModels.AlertSeverity;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class DingTalkRobotSenderTest {

    @Test
    void signsWebhookWithHmacSha256AndDeliversMarkdownPayload() throws Exception {
        long fixedMillis = 1795000000000L;
        Clock clock = Clock.fixed(Instant.ofEpochMilli(fixedMillis), ZoneOffset.UTC);
        var mapper = new ObjectMapper();
        var capturedQuery = new AtomicReference<String>("");
        var capturedBody = new AtomicReference<String>("");

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/robot/send", exchange -> {
            capturedQuery.set(exchange.getRequestURI().getRawQuery());
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] reply = "{\"errcode\":0,\"errmsg\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(reply);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            String secret = "SEC_test_secret_key";
            String webhook = "http://127.0.0.1:" + port + "/robot/send?access_token=tok123";
            var sender = new DingTalkRobotSender(mapper, HttpClient.newHttpClient(), clock);
            var channel = new AlertChannel(
                    "ch1", "default", "值班群", AlertChannelType.DINGTALK_ROBOT, true, "", "admin", fixedMillis);
            var msg = new AlertMessage(
                    AlertCategory.EXCEPTION,
                    AlertSeverity.CRITICAL,
                    "TARGET",
                    "850",
                    "HTTP_5XX_UPSTREAM",
                    "850 推送下游失败",
                    "HTTP 503",
                    "",
                    "#/exceptions?id=exc-1");

            var res = sender.send(channel, mapper.writeValueAsString(java.util.Map.of("webhookUrl", webhook, "secret", secret)), msg);
            assertTrue(res.success(), res.detail());
            assertTrue(capturedQuery.get().contains("timestamp=" + fixedMillis));

            String query = capturedQuery.get();
            String encodedSign = query.substring(query.indexOf("sign=") + 5);
            String actualSign = URLDecoder.decode(encodedSign, StandardCharsets.UTF_8);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expectedSign = Base64.getEncoder().encodeToString(
                    mac.doFinal((fixedMillis + "\n" + secret).getBytes(StandardCharsets.UTF_8)));
            assertEquals(expectedSign, actualSign);

            var bodyNode = mapper.readTree(capturedBody.get());
            assertEquals("markdown", bodyNode.path("msgtype").asText());
            assertTrue(bodyNode.path("markdown").path("text").asText().contains("HTTP_5XX_UPSTREAM"));
            assertTrue(bodyNode.path("markdown").path("text").asText().contains("#/exceptions?id=exc-1"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsNonHttpsPublicWebhookAndReportsDingTalkErrcodeFailures() throws Exception {
        var mapper = new ObjectMapper();
        var sender = new DingTalkRobotSender(mapper);
        var channel = new AlertChannel(
                "ch1", "default", "值班群", AlertChannelType.DINGTALK_ROBOT, true, "", "admin", 0L);
        var msg = new AlertMessage(
                AlertCategory.EXCEPTION, AlertSeverity.WARN, "P1", "850", "X", "title", "body", "", "");

        var badUrl = sender.send(channel, "{\"webhookUrl\":\"http://oapi.dingtalk.com/robot/send\"}", msg);
        assertFalse(badUrl.success());
        assertTrue(badUrl.detail().contains("HTTPS"));

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/fail", exchange -> {
            byte[] reply = "{\"errcode\":310000,\"errmsg\":\"sign not match\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(reply);
            }
        });
        server.start();
        try {
            URI u = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/fail");
            var failRes = sender.send(channel, "{\"webhookUrl\":\"" + u + "\"}", msg);
            assertFalse(failRes.success());
            assertTrue(failRes.detail().contains("310000"));
        } finally {
            server.stop(0);
        }
    }
}
