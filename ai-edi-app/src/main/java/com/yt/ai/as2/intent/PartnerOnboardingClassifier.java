package com.yt.ai.as2.intent;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Explicit new-partner facts are classified locally. Ambiguous requests stay with the intent model. */
public final class PartnerOnboardingClassifier {
    public record Facts(String as2Id, String as2Url, String certificate) {}

    private static final Pattern AS2_ID = Pattern.compile("(?i)as2\\s*id\\s*[:：]\\s*([A-Za-z0-9_.:-]{2,128})");
    private static final Pattern URL = Pattern.compile("https?://[^\\s，,；;。]+");
    private static final Pattern CERTIFICATE = Pattern.compile("-----BEGIN CERTIFICATE-----[A-Za-z0-9+/=\\r\\n ]+-----END CERTIFICATE-----");
    private static final List<String> CREATE = List.of("对接", "新增", "新建", "添加", "创建", "接入");
    private static final List<String> SUBJECT = List.of("伙伴", "分销商", "供应商", "客户");
    private static final List<String> EXPLAIN = List.of("如何", "怎么", "怎样", "为什么", "什么是", "是什么意思");
    private static final List<String> OTHER = List.of("订单", "工作流", "映射");

    private PartnerOnboardingClassifier() {}

    public static Optional<Facts> classify(String request) {
        String text = Objects.toString(request, "");
        String plain = text.replaceAll("[\\p{P}\\p{Z}\\s]", "").toLowerCase(Locale.ROOT);
        if (plain.isEmpty() || contains(plain, EXPLAIN) || contains(plain, OTHER)) return Optional.empty();
        if (!contains(plain, CREATE) || !contains(plain, SUBJECT)) return Optional.empty();
        String as2Id = group(AS2_ID, text);
        String url = group(URL, text);
        String certificate = group(CERTIFICATE, text);
        if (certificate != null && (certificate.contains("PRIVATE KEY") || certificate.length() > 8192)) return Optional.empty();
        if (as2Id == null && url == null && certificate == null) return Optional.empty();
        return Optional.of(new Facts(as2Id, url, certificate));
    }

    private static String group(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(matcher.groupCount() == 0 ? 0 : 1) : null;
    }

    private static boolean contains(String text, List<String> words) {
        for (String word : words) if (text.contains(word)) return true;
        return false;
    }
}
