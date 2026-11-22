package com.yt.ai.domain.governance.service;

import com.yt.ai.domain.governance.model.DataGovernanceModels.AiOutboundMode;
import com.yt.ai.domain.governance.model.DataGovernanceModels.DataGovernancePolicy;
import com.yt.ai.domain.governance.model.DataGovernanceModels.RedactionPreviewResult;
import com.yt.ai.domain.governance.model.RbacModels;
import java.net.InetAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 确定性数据治理校核与 PII/凭据脱敏策略。
 *
 * <p>纯域名规则引擎：无外部依赖，在 AI 开启或关闭时均可 100% 确定性执行数据保留校验、外发脱敏与本地端点合规检查。
 */
public final class DataGovernanceRedactor {

    private DataGovernanceRedactor() {}

    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern PHONE_PATTERN =
            Pattern.compile("(?<!\\d)(?:\\+?86[-\\s]?)?1[3-9]\\d{9}(?!\\d)|(?<!\\d)(?:\\+?1[-.\\s]?)?\\(?\\d{3}\\)?[-.\\s]\\d{3}[-.\\s]\\d{4}(?!\\d)");
    private static final Pattern TAX_ID_PATTERN =
            Pattern.compile("(?i)(?:tax[_-]?id|ein|tin|ssn|税号)\\s*[:=]\\s*['\"]?([A-Za-z0-9-]{6,24})['\"]?|\\b\\d{2}-\\d{7}\\b");
    private static final Pattern BANK_PATTERN =
            Pattern.compile("(?i)(?:bank[_-]?(?:acct|account)|iban|routing|银行账号|卡号)\\s*[:=]\\s*['\"]?([A-Za-z0-9-]{8,34})['\"]?");

    public static void validatePolicy(DataGovernancePolicy policy) {
        if (policy == null) {
            throw new IllegalArgumentException("数据治理策略不能为空");
        }
        if (policy.hotRetentionDays() < 1 || policy.hotRetentionDays() > 3650) {
            throw new IllegalArgumentException("热数据保留天数须为 1 至 3650 天");
        }
        if (policy.coldArchiveDays() <= policy.hotRetentionDays() || policy.coldArchiveDays() > 36500) {
            throw new IllegalArgumentException("冷归档保留天数须大于热数据保留天数且不超过 36500 天");
        }
        if (policy.auditRetentionDays() < 30 || policy.auditRetentionDays() > 36500) {
            throw new IllegalArgumentException("审计日志保留天数须为 30 至 36500 天");
        }
        if (policy.allowedAiFields().isEmpty()) {
            throw new IllegalArgumentException("AI 允许外发字段白名单至少保留 1 个字段");
        }
        for (String field : policy.allowedAiFields()) {
            if (field == null || !field.matches("[A-Za-z0-9_.-]{1,64}")) {
                throw new IllegalArgumentException("无效白名单字段名：" + field);
            }
        }
    }

    public static List<String> normalizeFields(List<String> fields) {
        if (fields == null || fields.isEmpty()) {
            return DataGovernancePolicy.defaultAllowedAiFields();
        }
        LinkedHashSet<String> clean = new LinkedHashSet<>();
        for (String item : fields) {
            if (item == null) continue;
            for (String token : item.split("[,\\s]+")) {
                String trimmed = token.trim();
                if (!trimmed.isEmpty()) {
                    clean.add(trimmed);
                }
            }
        }
        return clean.isEmpty() ? DataGovernancePolicy.defaultAllowedAiFields() : List.copyOf(clean);
    }

    public static RedactionPreviewResult redact(String raw, DataGovernancePolicy policy) {
        DataGovernancePolicy effective =
                policy == null ? DataGovernancePolicy.defaults(RbacModels.DEFAULT_ORG_ID) : policy;
        String text = Objects.toString(raw, "");
        int count = 0;
        List<String> applied = new ArrayList<>();

        if (effective.maskEmail()) {
            Matcher m = EMAIL_PATTERN.matcher(text);
            int hits = 0;
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                hits++;
                m.appendReplacement(sb, Matcher.quoteReplacement(maskEmailValue(m.group())));
            }
            m.appendTail(sb);
            text = sb.toString();
            if (hits > 0) {
                count += hits;
                applied.add("MASK_EMAIL");
            }
        }

        if (effective.maskPhone()) {
            Matcher m = PHONE_PATTERN.matcher(text);
            int hits = 0;
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                hits++;
                m.appendReplacement(sb, "[PHONE_REDACTED]");
            }
            m.appendTail(sb);
            text = sb.toString();
            if (hits > 0) {
                count += hits;
                applied.add("MASK_PHONE");
            }
        }

        if (effective.maskTaxId()) {
            Matcher m = TAX_ID_PATTERN.matcher(text);
            int hits = 0;
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                hits++;
                m.appendReplacement(sb, "[TAX_ID_REDACTED]");
            }
            m.appendTail(sb);
            text = sb.toString();
            if (hits > 0) {
                count += hits;
                applied.add("MASK_TAX_ID");
            }
        }

        if (effective.maskBankAccount()) {
            Matcher m = BANK_PATTERN.matcher(text);
            int hits = 0;
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                hits++;
                m.appendReplacement(sb, "[BANK_ACCOUNT_REDACTED]");
            }
            m.appendTail(sb);
            text = sb.toString();
            if (hits > 0) {
                count += hits;
                applied.add("MASK_BANK_ACCOUNT");
            }
        }

        if (!effective.allowRawPayloadToAi() && containsRawEdiSegment(text)) {
            applied.add("STRIP_RAW_EDI_HINT");
        }

        return new RedactionPreviewResult(
                effective.aiOutboundMode(), count, List.copyOf(applied), text);
    }

    public static boolean isOutboundModelAllowed(String baseUrl, DataGovernancePolicy policy) {
        DataGovernancePolicy effective =
                policy == null ? DataGovernancePolicy.defaults(RbacModels.DEFAULT_ORG_ID) : policy;
        if (effective.aiOutboundMode() != AiOutboundMode.LOCAL_ONLY) {
            return true;
        }
        return isLocalEndpoint(baseUrl);
    }

    public static boolean isLocalEndpoint(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(baseUrl.trim());
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return false;
            }
            String lower = host.toLowerCase(Locale.ROOT);
            if ("localhost".equals(lower) || "ollama".equals(lower) || lower.endsWith(".local")) {
                return true;
            }
            InetAddress addr = InetAddress.getByName(host);
            return addr.isLoopbackAddress() || addr.isSiteLocalAddress() || addr.isLinkLocalAddress();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean containsRawEdiSegment(String text) {
        return text.contains("ISA*") || text.contains("ST*850*") || text.contains("ST*846*");
    }

    private static String maskEmailValue(String email) {
        int at = email.indexOf('@');
        if (at <= 1) {
            return "***" + (at >= 0 ? email.substring(at) : "");
        }
        return email.charAt(0) + "***" + email.substring(at);
    }
}
