package com.yt.ai.infrastructure.adapter.port;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.alert.model.AlertModels.AlertChannel;
import com.yt.ai.domain.alert.model.AlertModels.AlertChannelType;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;
import com.yt.ai.domain.alert.port.AlertChannelSender;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 钉钉自定义机器人告警发送器：支持 HmacSHA256 加签与 Markdown 消息卡片。 */
@Component
public class DingTalkRobotSender implements AlertChannelSender {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final ObjectMapper json;
    private final HttpClient http;
    private final Clock clock;

    @Autowired
    public DingTalkRobotSender(ObjectMapper json) {
        this(json, HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build(), Clock.systemUTC());
    }

    public DingTalkRobotSender(ObjectMapper json, HttpClient http, Clock clock) {
        this.json = json;
        this.http = http;
        this.clock = clock;
    }

    @Override
    public String type() {
        return AlertChannelType.DINGTALK_ROBOT.name();
    }

    @Override
    public SendResult send(AlertChannel channel, String decryptedConfigJson, AlertMessage message) {
        try {
            JsonNode cfg = json.readTree(Objects.toString(decryptedConfigJson, "{}"));
            String webhookUrl = cfg.path("webhookUrl").asText("").trim();
            String secret = cfg.path("secret").asText("").trim();
            validateWebhookUrl(webhookUrl);
            com.yt.ai.domain.security.OutboundUrlGuard.validateBeforeConnect(URI.create(webhookUrl), true);
            String target = signUrl(webhookUrl, secret, clock.millis());

            String markdownText = formatMarkdown(message);
            String payload = json.writeValueAsString(Map.of(
                    "msgtype", "markdown",
                    "markdown", Map.of("title", "[" + message.severity().name() + "] " + message.title(), "text", markdownText)));

            HttpRequest request = HttpRequest.newBuilder(URI.create(target))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return new SendResult(false, "HTTP " + response.statusCode() + ": " + truncate(response.body()));
            }
            JsonNode reply = json.readTree(Objects.toString(response.body(), "{}"));
            int errcode = reply.path("errcode").asInt(-1);
            if (errcode != 0) {
                return new SendResult(false, "钉钉返回 errcode=" + errcode + " " + truncate(reply.path("errmsg").asText("")));
            }
            return new SendResult(true, "已发送钉钉告警");
        } catch (Exception ex) {
            return new SendResult(false, truncate(Objects.toString(ex.getMessage(), ex.getClass().getSimpleName())));
        }
    }

    public static void validateWebhookUrl(String webhookUrl) {
        if (webhookUrl == null || webhookUrl.isBlank()) {
            throw new IllegalArgumentException("Webhook 地址不能为空");
        }
        URI uri;
        try {
            uri = URI.create(webhookUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Webhook 地址格式无效");
        }
        String scheme = Objects.toString(uri.getScheme(), "");
        String host = Objects.toString(uri.getHost(), "");
        boolean loopbackHttp = "http".equalsIgnoreCase(scheme)
                && ("127.0.0.1".equals(host) || "[::1]".equals(host) || "::1".equals(host));
        if (!("https".equalsIgnoreCase(scheme) || loopbackHttp) || host.isBlank() || uri.getUserInfo() != null) {
            throw new IllegalArgumentException("钉钉 Webhook 必须使用 HTTPS 地址（本地测试仅限 127.0.0.1）");
        }
        com.yt.ai.domain.security.OutboundUrlGuard.validateAtSave(webhookUrl.trim(), loopbackHttp);
    }

    static String signUrl(String webhookUrl, String secret, long timestamp) throws Exception {
        if (secret == null || secret.isBlank()) {
            return webhookUrl;
        }
        String stringToSign = timestamp + "\n" + secret;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] signData = mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8));
        String sign = URLEncoder.encode(Base64.getEncoder().encodeToString(signData), StandardCharsets.UTF_8);
        String sep = webhookUrl.contains("?") ? "&" : "?";
        return webhookUrl + sep + "timestamp=" + timestamp + "&sign=" + sign;
    }

    private static String formatMarkdown(AlertMessage m) {
        StringBuilder sb = new StringBuilder();
        sb.append("### [").append(m.severity().name()).append("] ").append(m.title()).append("\n\n");
        if (m.partnerCode() != null && !m.partnerCode().isBlank()) {
            sb.append("- **交易伙伴**：").append(m.partnerCode()).append("\n");
        }
        if (m.docType() != null && !m.docType().isBlank()) {
            sb.append("- **单据/协议**：").append(m.docType()).append("\n");
        }
        if (m.errorCode() != null && !m.errorCode().isBlank()) {
            sb.append("- **错误码**：`").append(m.errorCode()).append("`\n");
        }
        sb.append("\n").append(Objects.toString(m.body(), ""));
        if (m.linkHash() != null && !m.linkHash().isBlank()) {
            sb.append("\n\n> 处置入口：").append(m.linkHash());
        }
        return sb.toString();
    }

    private static String truncate(String s) {
        if (s == null) return "";
        return s.length() <= 400 ? s : s.substring(0, 400);
    }
}
