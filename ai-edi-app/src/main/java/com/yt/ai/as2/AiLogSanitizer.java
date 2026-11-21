package com.yt.ai.as2;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * User-authorized log text; credentials are masked before display, persistence and model export.
 */
final class AiLogSanitizer {

    private AiLogSanitizer() {
    }

    static final int MAX_LOG_CHARS = 4096;

    private static final Pattern PRIVATE_KEY = Pattern.compile("(?s)-----BEGIN [A-Z ]*PRIVATE KEY-----.*?(?:-----END [A-Z ]*PRIVATE KEY-----|$)");

    private static final Pattern AUTH = Pattern.compile("(?i)\\b(Bearer|Basic)\\s+[A-Za-z0-9+/._=~-]+");

    private static final Pattern SECRET = Pattern.compile("(?i)([\\\"']?(?:api[-_]?key|access[-_]?token|refresh[-_]?token|token|password|passwd|client[-_]?secret|secret|authorization|密码|密钥)[\\\"']?\\s*[:=]\\s*)(?:\\\"[^\\\"]*\\\"|'[^']*'|[^\\s,;&}]+)");

    private static final Pattern API_KEY = Pattern.compile("\\bsk-[A-Za-z0-9_-]{12,}");

    private static final Pattern URL_CREDENTIALS = Pattern.compile("(?i)(https?://)[^\\s/\\\"'<>]*@");

    static String diagnostic(String raw) { return redact(raw,MAX_LOG_CHARS); }

    static String redact(String raw,int limit) {
        if(limit<1 || limit>32768) throw new IllegalArgumentException("脱敏长度无效");
        String text = Objects.toString(raw, "");
        // Bound local processing, then redact before truncation so secrets crossing the output boundary cannot leak.
        boolean truncated = text.length() > limit;
        text = text.substring(0, Math.min(text.length(), 32768));
        text = PRIVATE_KEY.matcher(text).replaceAll("[PRIVATE_KEY_REDACTED]");
        text = AUTH.matcher(text).replaceAll("$1 [REDACTED]");
        text = URL_CREDENTIALS.matcher(text).replaceAll("$1[CREDENTIALS_REDACTED]@");
        text = SECRET.matcher(text).replaceAll("$1[REDACTED]");
        text = API_KEY.matcher(text).replaceAll("[API_KEY_REDACTED]");
        if (text.length() > limit)
            text = text.substring(0, limit);
        if (text.isBlank())
            return "日志正文为空。";
        return text + (truncated && !text.endsWith("\n[日志已截断]") ? "\n[日志已截断]" : "");
    }
}
