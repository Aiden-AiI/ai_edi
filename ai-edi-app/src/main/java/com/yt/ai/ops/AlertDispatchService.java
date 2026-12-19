package com.yt.ai.ops;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.AiSecretVault;
import com.yt.ai.config.OpsSettings;
import com.yt.ai.domain.alert.adapter.repository.IAlertRepository;
import com.yt.ai.domain.alert.model.AlertModels.AlertCategory;
import com.yt.ai.domain.alert.model.AlertModels.AlertChannel;
import com.yt.ai.domain.alert.model.AlertModels.AlertChannelType;
import com.yt.ai.domain.alert.model.AlertModels.AlertDelivery;
import com.yt.ai.domain.alert.model.AlertModels.AlertDeliveryPage;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;
import com.yt.ai.domain.alert.model.AlertModels.AlertRule;
import com.yt.ai.domain.alert.model.AlertModels.AlertSeverity;
import com.yt.ai.domain.alert.model.AlertModels.DeliveryStatus;
import com.yt.ai.domain.alert.port.AlertChannelSender;
import com.yt.ai.domain.alert.service.AlertDedupPolicy;
import com.yt.ai.domain.governance.model.RbacModels;
import java.net.URI;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** 告警通道管理（加密落库/脱敏返回）、规则匹配、10 分钟合并防轰炸与多通道分发服务。 */
@Slf4j
@Service
public class AlertDispatchService {

    public record AlertChannelView(
            String id,
            String name,
            String channelType,
            boolean enabled,
            String webhookMasked,
            boolean webhookConfigured,
            boolean secretConfigured,
            String updatedBy,
            long updatedAt) {}

    public record AlertChannelRequest(
            String id,
            String name,
            AlertChannelType channelType,
            boolean enabled,
            String webhookUrl,
            String secret,
            Boolean clearSecret) {}

    public record AlertRuleRequest(
            String id,
            String name,
            String partnerCode,
            String docType,
            AlertCategory eventCategory,
            AlertSeverity minSeverity,
            String channelId,
            Integer dedupWindowSeconds,
            boolean enabled) {}

    public record AlertTestResult(boolean success, String detail) {}

    private final IAlertRepository repository;
    private final Map<String, AlertChannelSender> senders;
    private final AiSecretVault vault;
    private final ObjectMapper json;
    private final OpsSettings settings;
    private final Clock clock;

    @Autowired
    public AlertDispatchService(
            IAlertRepository repository,
            List<AlertChannelSender> senderList,
            AiSecretVault vault,
            ObjectMapper json,
            OpsSettings settings) {
        this(repository, senderList, vault, json, settings, Clock.systemUTC());
    }

    public AlertDispatchService(
            IAlertRepository repository,
            List<AlertChannelSender> senderList,
            AiSecretVault vault,
            ObjectMapper json,
            OpsSettings settings,
            Clock clock) {
        this.repository = repository;
        var map = new LinkedHashMap<String, AlertChannelSender>();
        if (senderList != null) {
            for (AlertChannelSender sender : senderList) {
                map.put(sender.type().toUpperCase(Locale.ROOT), sender);
            }
        }
        this.senders = Map.copyOf(map);
        this.vault = vault;
        this.json = json;
        this.settings = settings;
        this.clock = clock;
    }

    public List<AlertChannelView> listChannels() {
        return repository.listChannels(RbacModels.DEFAULT_ORG_ID).stream()
                .map(this::toView)
                .toList();
    }

    public AlertChannelView upsertChannel(AlertChannelRequest req, String operator) {
        if (req == null) {
            throw new IllegalArgumentException("通道配置不能为空");
        }
        String name = safeTrim(req.name());
        if (name.isEmpty() || name.length() > 128) {
            throw new IllegalArgumentException("通道名称须为 1 至 128 个字符");
        }
        AlertChannelType type = req.channelType() == null ? AlertChannelType.DINGTALK_ROBOT : req.channelType();
        String id = safeTrim(req.id());
        Optional<AlertChannel> existing = id.isEmpty()
                ? Optional.empty()
                : repository.findChannel(RbacModels.DEFAULT_ORG_ID, id);
        DecryptedConfig prev = existing.map(this::decryptSafely).orElse(new DecryptedConfig("", ""));

        String incomingUrl = safeTrim(req.webhookUrl());
        String webhookUrl = incomingUrl.isEmpty() ? prev.webhookUrl() : incomingUrl;
        validateWebhookUrl(webhookUrl);

        String secret;
        if (Boolean.TRUE.equals(req.clearSecret())) {
            secret = "";
        } else if (req.secret() != null && !req.secret().isBlank()) {
            secret = req.secret().trim();
        } else {
            secret = prev.secret();
        }

        String rawConfig;
        try {
            rawConfig = json.writeValueAsString(Map.of("webhookUrl", webhookUrl, "secret", secret));
        } catch (Exception ex) {
            throw new IllegalStateException("序列化通道配置失败", ex);
        }
        String encrypted = vault.seal(rawConfig);
        String finalId = id.isEmpty() ? UUID.randomUUID().toString() : id;
        AlertChannel saved = repository.upsertChannel(new AlertChannel(
                finalId,
                RbacModels.DEFAULT_ORG_ID,
                name,
                type,
                req.enabled(),
                encrypted,
                safeTrim(operator).isEmpty() ? "system" : safeTrim(operator),
                clock.millis()));
        return toView(saved);
    }

    public void deleteChannel(String id) {
        String cleanId = safeTrim(id);
        repository.findChannel(RbacModels.DEFAULT_ORG_ID, cleanId)
                .orElseThrow(() -> new NoSuchElementException("告警通道不存在: " + cleanId));
        repository.deleteChannel(RbacModels.DEFAULT_ORG_ID, cleanId);
    }

    public AlertTestResult testChannel(String id, String operator) {
        String cleanId = safeTrim(id);
        AlertChannel channel = repository.findChannel(RbacModels.DEFAULT_ORG_ID, cleanId)
                .orElseThrow(() -> new NoSuchElementException("告警通道不存在: " + cleanId));
        AlertChannelSender sender = senders.get(channel.channelType().name());
        if (sender == null) {
            throw new IllegalStateException("未找到告警发送器: " + channel.channelType());
        }
        String decrypted = vault.open(channel.configEncrypted());
        String actor = safeTrim(operator).isEmpty() ? "system" : safeTrim(operator);
        AlertMessage message = new AlertMessage(
                AlertCategory.EXCEPTION,
                AlertSeverity.INFO,
                "*",
                "*",
                "ALERT_TEST",
                "AI-EDI 告警通道连通性测试",
                "通道：" + channel.name() + "\n触发人：" + actor + "\n来自统一运维中心测试消息。",
                "TEST:" + cleanId + ":" + clock.millis(),
                "#/alerts");
        AlertChannelSender.SendResult result = sender.send(channel, decrypted, message);
        repository.insertDelivery(new AlertDelivery(
                null,
                RbacModels.DEFAULT_ORG_ID,
                "TEST_" + cleanId,
                channel.id(),
                message.dedupKey(),
                AlertSeverity.INFO,
                truncate(message.title(), 256),
                truncate(message.body(), 2000),
                0,
                result.success() ? DeliveryStatus.SENT : DeliveryStatus.FAILED,
                truncate(result.detail(), 512),
                clock.millis()));
        return new AlertTestResult(result.success(), result.detail());
    }

    public List<AlertRule> listRules() {
        return repository.listRules(RbacModels.DEFAULT_ORG_ID);
    }

    public AlertRule upsertRule(AlertRuleRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("告警规则不能为空");
        }
        String name = safeTrim(req.name());
        if (name.isEmpty() || name.length() > 128) {
            throw new IllegalArgumentException("规则名称须为 1 至 128 个字符");
        }
        if (req.eventCategory() == null) {
            throw new IllegalArgumentException("请选择事件类别");
        }
        if (req.minSeverity() == null) {
            throw new IllegalArgumentException("请选择最低告警级别");
        }
        String channelId = safeTrim(req.channelId());
        if (channelId.isEmpty()) {
            throw new IllegalArgumentException("请选择关联告警通道");
        }
        repository.findChannel(RbacModels.DEFAULT_ORG_ID, channelId)
                .orElseThrow(() -> new IllegalArgumentException("关联告警通道不存在: " + channelId));
        int window = req.dedupWindowSeconds() == null
                ? settings.getDefaultDedupWindowSeconds()
                : Math.max(0, Math.min(86400, req.dedupWindowSeconds()));
        String partner = safeTrim(req.partnerCode());
        String docType = safeTrim(req.docType());
        String id = safeTrim(req.id()).isEmpty() ? UUID.randomUUID().toString() : safeTrim(req.id());
        return repository.upsertRule(new AlertRule(
                id,
                RbacModels.DEFAULT_ORG_ID,
                name,
                partner.isEmpty() ? "*" : partner,
                docType.isEmpty() ? "*" : docType.toUpperCase(Locale.ROOT),
                req.eventCategory(),
                req.minSeverity(),
                channelId,
                window,
                req.enabled(),
                clock.millis()));
    }

    public void deleteRule(String id) {
        String cleanId = safeTrim(id);
        repository.findRule(RbacModels.DEFAULT_ORG_ID, cleanId)
                .orElseThrow(() -> new NoSuchElementException("告警规则不存在: " + cleanId));
        repository.deleteRule(RbacModels.DEFAULT_ORG_ID, cleanId);
    }

    public AlertDeliveryPage pageDeliveries(int page, int size) {
        return repository.pageDeliveries(RbacModels.DEFAULT_ORG_ID, page, size);
    }

    /** 根据启用规则与 10 分钟去重策略分发告警；外部发送失败仅记审计，绝不阻塞主业务流程。 */
    public void dispatch(AlertMessage message) {
        if (message == null) {
            return;
        }
        List<AlertRule> rules = repository.listRules(RbacModels.DEFAULT_ORG_ID);
        long now = clock.millis();
        for (AlertRule rule : rules) {
            if (!AlertDedupPolicy.matches(rule, message)) {
                continue;
            }
            try {
                AlertChannel channel = repository.findChannel(RbacModels.DEFAULT_ORG_ID, rule.channelId())
                        .orElse(null);
                if (channel == null || !channel.enabled()) {
                    continue;
                }
                String dedupKey = AlertDedupPolicy.dedupKey(rule.id(), message);
                Optional<AlertDelivery> latestSent = repository.findLatestSent(
                        RbacModels.DEFAULT_ORG_ID, rule.id(), dedupKey);
                if (latestSent.isPresent()
                        && AlertDedupPolicy.shouldSuppress(latestSent.get(), rule.dedupWindowSeconds(), now)) {
                    repository.incrementSuppressed(latestSent.get().id());
                    continue;
                }
                AlertChannelSender sender = senders.get(channel.channelType().name());
                if (sender == null) {
                    repository.insertDelivery(new AlertDelivery(
                            null,
                            RbacModels.DEFAULT_ORG_ID,
                            rule.id(),
                            channel.id(),
                            dedupKey,
                            message.severity(),
                            truncate(message.title(), 256),
                            truncate(message.body(), 2000),
                            0,
                            DeliveryStatus.FAILED,
                            "未注册通道发送器: " + channel.channelType(),
                            now));
                    continue;
                }
                String decrypted = vault.open(channel.configEncrypted());
                AlertChannelSender.SendResult result = sender.send(channel, decrypted, message);
                repository.insertDelivery(new AlertDelivery(
                        null,
                        RbacModels.DEFAULT_ORG_ID,
                        rule.id(),
                        channel.id(),
                        dedupKey,
                        message.severity(),
                        truncate(message.title(), 256),
                        truncate(message.body(), 2000),
                        0,
                        result.success() ? DeliveryStatus.SENT : DeliveryStatus.FAILED,
                        truncate(result.detail(), 512),
                        now));
            } catch (Exception ex) {
                log.warn("分发运维告警失败 rule={} errorCode={}: {}", rule.id(), message.errorCode(), ex.getMessage());
            }
        }
    }

    private AlertChannelView toView(AlertChannel channel) {
        DecryptedConfig dec = decryptSafely(channel);
        return new AlertChannelView(
                channel.id(),
                channel.name(),
                channel.channelType().name(),
                channel.enabled(),
                maskWebhookUrl(dec.webhookUrl()),
                !dec.webhookUrl().isBlank(),
                !dec.secret().isBlank(),
                channel.updatedBy(),
                channel.updatedAt());
    }

    private DecryptedConfig decryptSafely(AlertChannel channel) {
        if (channel.configEncrypted() == null || channel.configEncrypted().isBlank()) {
            return new DecryptedConfig("", "");
        }
        try {
            String raw = vault.open(channel.configEncrypted());
            JsonNode node = json.readTree(Objects.toString(raw, "{}"));
            return new DecryptedConfig(
                    safeTrim(node.path("webhookUrl").asText("")),
                    safeTrim(node.path("secret").asText("")));
        } catch (Exception ex) {
            log.warn("读取告警通道密钥配置失败 channelId={}: {}", channel.id(), ex.getMessage());
            return new DecryptedConfig("", "");
        }
    }

    private record DecryptedConfig(String webhookUrl, String secret) {}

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
            throw new IllegalArgumentException("告警 Webhook 必须使用 HTTPS 地址（本地测试仅限 127.0.0.1）");
        }
        com.yt.ai.domain.security.OutboundUrlGuard.validateAtSave(webhookUrl.trim(), loopbackHttp);
    }

    public static String maskWebhookUrl(String url) {
        String clean = safeTrim(url);
        if (clean.isEmpty()) {
            return "";
        }
        try {
            URI uri = URI.create(clean);
            String host = Objects.toString(uri.getHost(), "");
            String tail = clean.length() > 4 ? clean.substring(clean.length() - 4) : "****";
            String prefix = Objects.toString(uri.getScheme(), "https")
                    + "://"
                    + host
                    + (uri.getPort() > 0 ? ":" + uri.getPort() : "")
                    + Objects.toString(uri.getPath(), "");
            return prefix + (uri.getRawQuery() != null ? "?****" + tail : "****" + tail);
        } catch (Exception ex) {
            return clean.length() > 8 ? clean.substring(0, 8) + "****" : "****";
        }
    }

    private static String safeTrim(String value) {
        return value == null ? "" : value.trim();
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }
}
