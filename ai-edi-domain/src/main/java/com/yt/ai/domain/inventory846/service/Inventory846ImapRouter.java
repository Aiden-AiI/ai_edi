package com.yt.ai.domain.inventory846.service;

import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.QuarantineReason;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.SubjectRouteRule;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 846 邮箱附件确定性发件人过滤、主题正则路由与幂等键生成策略。
 *
 * <p>核心安全守则：0 匹配或多重匹配一律进入隔离区（{@code ZERO_MATCH} / {@code MULTI_MATCH}），绝不猜测目标伙伴。
 */
public final class Inventory846ImapRouter {

    private Inventory846ImapRouter() {}

    public record RouteDecision(
            boolean uniqueMatch,
            String partnerCode,
            QuarantineReason quarantineReason,
            List<String> matchedPartners) {}

    public static void validateSubjectRules(List<SubjectRouteRule> rules) {
        if (rules == null || rules.isEmpty()) {
            throw new IllegalArgumentException("请至少配置一条邮件主题伙伴路由规则");
        }
        if (rules.size() > 100) {
            throw new IllegalArgumentException("主题路由规则最多支持100条");
        }
        for (SubjectRouteRule r : rules) {
            if (r == null || r.partnerCode() == null || r.partnerCode().isBlank()) {
                throw new IllegalArgumentException("路由规则必须指定交易伙伴编码");
            }
            if (r.subjectRegex() == null || r.subjectRegex().isBlank() || r.subjectRegex().length() > 256) {
                throw new IllegalArgumentException("主题正则表达式不能为空且长度不超过256字符");
            }
            try {
                Pattern.compile(r.subjectRegex());
            } catch (PatternSyntaxException ex) {
                throw new IllegalArgumentException("无效的主题正则表达式 [" + r.subjectRegex() + "]: " + ex.getDescription());
            }
        }
    }

    public static boolean isSenderAllowed(String senderEmail, List<String> allowedSenders) {
        if (senderEmail == null || senderEmail.isBlank() || allowedSenders == null || allowedSenders.isEmpty()) {
            return false;
        }
        String normalizedSender = extractEmailAddress(senderEmail).toLowerCase(Locale.ROOT);
        if (normalizedSender.isEmpty()) {
            return false;
        }
        for (String allow : allowedSenders) {
            if (allow == null || allow.isBlank()) continue;
            String rule = allow.trim().toLowerCase(Locale.ROOT);
            if ("*".equals(rule)) continue;
            if (normalizedSender.equals(rule)) {
                return true;
            }
            if (rule.startsWith("@") && normalizedSender.endsWith(rule)) {
                return true;
            }
        }
        return false;
    }

    public static String extractEmailAddress(String rawSender) {
        if (rawSender == null) return "";
        String trimmed = rawSender.trim();
        int lt = trimmed.indexOf('<');
        int gt = trimmed.indexOf('>', lt + 1);
        if (lt >= 0 && gt > lt) {
            return trimmed.substring(lt + 1, gt).trim();
        }
        return trimmed;
    }

    public static boolean isExtensionAllowed(String filename, List<String> allowedExtensions) {
        if (filename == null || filename.isBlank()) {
            return false;
        }
        String lower = filename.trim().toLowerCase(Locale.ROOT);
        List<String> exts = (allowedExtensions == null || allowedExtensions.isEmpty())
                ? List.of(".csv")
                : allowedExtensions;
        for (String ext : exts) {
            if (ext == null || ext.isBlank()) continue;
            String normalizedExt = ext.trim().toLowerCase(Locale.ROOT);
            if (!normalizedExt.startsWith(".")) {
                normalizedExt = "." + normalizedExt;
            }
            if (lower.endsWith(normalizedExt)) {
                return true;
            }
        }
        return false;
    }

    public static RouteDecision routeBySubject(String subject, List<SubjectRouteRule> rules) {
        String raw = Objects.toString(subject, "");
        String text = raw.length() > 512 ? raw.substring(0, 512) : raw;
        var matched = new LinkedHashSet<String>();
        if (rules != null) {
            for (SubjectRouteRule rule : rules) {
                if (rule == null || rule.partnerCode() == null || rule.subjectRegex() == null) continue;
                Pattern pattern = Pattern.compile(rule.subjectRegex(), Pattern.CASE_INSENSITIVE);
                if (pattern.matcher(text).find()) {
                    matched.add(rule.partnerCode().trim());
                }
            }
        }
        List<String> list = new ArrayList<>(matched);
        if (list.isEmpty()) {
            return new RouteDecision(false, null, QuarantineReason.ZERO_MATCH, List.of());
        }
        if (list.size() > 1) {
            return new RouteDecision(false, null, QuarantineReason.MULTI_MATCH, List.copyOf(list));
        }
        return new RouteDecision(true, list.get(0), null, List.copyOf(list));
    }

    /** 生成满足 Inventory846Service 幂等规范 [A-Za-z0-9_-]{8,128} 的确定性幂等键。 */
    public static String deterministicIdempotencyKey(
            String channelId, String folder, long uidValidity, long uid, int attachmentIndex) {
        try {
            String raw = channelId + "|" + folder + "|" + uidValidity + "|" + uid + "|" + attachmentIndex;
            String hex = HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
            return "IMAP846_" + hex.substring(0, 48);
        } catch (Exception ex) {
            throw new IllegalStateException("无法计算IMAP附件幂等键", ex);
        }
    }

    /** 生成满足 Inventory846Service ASCII 文件名规范的安全 .csv 文件名。 */
    public static String sanitizeCsvFilename(String originalName, long uid, int attachmentIndex) {
        String base = Objects.toString(originalName, "").trim();
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        String clean = base.replaceAll("[^A-Za-z0-9_-]", "_").replaceAll("_+", "_");
        if (clean.startsWith("-") || clean.startsWith("_")) {
            clean = "inv" + clean;
        }
        if (clean.isEmpty()) {
            clean = "imap_uid" + uid + "_" + attachmentIndex;
        }
        if (clean.length() > 55) {
            clean = clean.substring(0, 55);
        }
        return clean + "_u" + uid + ".csv";
    }
}
