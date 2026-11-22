package com.yt.ai.domain.alert.service;

import com.yt.ai.domain.alert.model.AlertModels.AlertDelivery;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;
import com.yt.ai.domain.alert.model.AlertModels.AlertRule;
import java.util.Objects;

/** 纯领域告警匹配、10分钟合并防轰炸及证书到期档位判定规则。 */
public final class AlertDedupPolicy {

    private AlertDedupPolicy() {}

    public static boolean matches(AlertRule rule, AlertMessage message) {
        if (rule == null || message == null || !rule.enabled()) {
            return false;
        }
        if (rule.eventCategory() != message.category()) {
            return false;
        }
        if (message.severity().rank() < rule.minSeverity().rank()) {
            return false;
        }
        if (!wildcardMatches(rule.partnerCode(), message.partnerCode())) {
            return false;
        }
        return wildcardMatches(rule.docType(), message.docType());
    }

    public static String dedupKey(String ruleId, AlertMessage message) {
        if (message.dedupKey() != null && !message.dedupKey().isBlank()) {
            return trimMax(ruleId + ":" + message.dedupKey().trim(), 256);
        }
        String partner = safe(message.partnerCode(), "*");
        String errorCode = safe(message.errorCode(), "UNKNOWN");
        return trimMax(ruleId + ":" + partner + ":" + errorCode, 256);
    }

    public static boolean shouldSuppress(AlertDelivery lastSent, int dedupWindowSeconds, long nowMillis) {
        if (lastSent == null || dedupWindowSeconds <= 0) {
            return false;
        }
        long elapsed = nowMillis - lastSent.createdAt();
        return elapsed >= 0 && elapsed < dedupWindowSeconds * 1000L;
    }

    public static String certBucket(long daysRemaining) {
        if (daysRemaining < 0) return "EXPIRED";
        if (daysRemaining <= 1) return "1D";
        if (daysRemaining <= 7) return "7D";
        if (daysRemaining <= 30) return "30D";
        return "OK";
    }

    private static boolean wildcardMatches(String rulePattern, String actual) {
        String p = safe(rulePattern, "*");
        if ("*".equals(p)) {
            return true;
        }
        return p.equalsIgnoreCase(Objects.toString(actual, "").trim());
    }

    private static String safe(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static String trimMax(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
