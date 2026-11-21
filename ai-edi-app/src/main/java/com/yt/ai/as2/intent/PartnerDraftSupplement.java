package com.yt.ai.as2.intent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Field labels answered while a partner draft is open. Queries without a colon stay with the model. */
public final class PartnerDraftSupplement {
    public record Patch(Map<String, String> textFields, Map<String, Boolean> flags, Map<String, String> evidence) {}

    private PartnerDraftSupplement() {}

    public static Optional<Patch> extract(String request) {
        String text = request == null ? "" : request;
        var values = new LinkedHashMap<String, String>();
        var flags = new LinkedHashMap<String, Boolean>();
        var evidence = new LinkedHashMap<String, String>();
        put(values, evidence, "partnerCode", text, "伙伴编码\\s*[:：]\\s*([A-Za-z0-9_-]{1,40})");
        put(values, evidence, "partnerName", text, "伙伴名称\\s*[:：]\\s*([^\\n]{1,80})");
        put(values, evidence, "signAlgorithm", text, "签名算法\\s*[:：]\\s*(SHA-256|SHA-384|SHA-512)");
        put(values, evidence, "encryptAlgorithm", text, "加密算法\\s*[:：]\\s*(AES256_CBC|AES128_CBC)");
        put(values, evidence, "mdnMode", text, "回执模式\\s*[:：]\\s*(SYNC|ASYNC|NONE)");
        Boolean compress = flag(text, "是否压缩\\s*[:：]\\s*(不压缩|压缩)", "不压缩");
        Boolean signed = flag(text, "是否签名\\s*[:：]\\s*[\"“”']?(不签名|签名)", "不签名");
        if (compress != null) {
            flags.put("compress", compress);
            evidence.put("compress", compress ? "压缩" : "不压缩");
        }
        if (signed != null) {
            flags.put("mdnSigned", signed);
            evidence.put("mdnSigned", signed ? "签名" : "不签名");
        }
        if (values.isEmpty() && flags.isEmpty()) return Optional.empty();
        return Optional.of(new Patch(values, flags, evidence));
    }

    private static void put(Map<String, String> values, Map<String, String> evidence, String key, String text, String expression) {
        Matcher matcher = Pattern.compile(expression, Pattern.CASE_INSENSITIVE).matcher(text);
        if (!matcher.find()) return;
        String value = matcher.group(1).strip();
        if (value.isEmpty() || !text.contains(value)) return;
        values.put(key, value);
        evidence.put(key, value);
    }

    private static Boolean flag(String text, String expression, String negative) {
        Matcher matcher = Pattern.compile(expression).matcher(text);
        if (!matcher.find()) return null;
        return !matcher.group(1).equals(negative);
    }
}
