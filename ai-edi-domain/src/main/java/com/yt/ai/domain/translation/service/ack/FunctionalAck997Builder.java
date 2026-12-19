package com.yt.ai.domain.translation.service.ack;

import com.yt.ai.domain.translation.model.valobj.X12Delimiters;
import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.model.valobj.X12Transaction;
import com.yt.ai.domain.translation.model.valobj.X12ValidationError;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.types.enums.EdiEnum;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 根据入站事务集校验结果生成 ANSI X12 合标 997 业务段（不含信封）。
 * 按单个 ST 独立判定 AK5（A/R）并按组汇总 AK9（A/P/R）；AK304/AK403 仅输出标准数字错误码，
 * AK404 仅保留去分隔符的可打印 ASCII 错误值片段，严禁向标准元素写入中文或内部异常码。
 */
public final class FunctionalAck997Builder {

    private static final Pattern QUOTED_VALUE = Pattern.compile("=\"([^\"]*)\"");
    private static final Pattern TRAILING_POS = Pattern.compile("([0-9]{1,2})(?:-[0-9]{1,2})?$");

    private FunctionalAck997Builder() {
    }

    public static List<X12Segment> build(X12Interchange inbound, List<X12ValidationError> errors) {
        List<X12ValidationError> safeErrors = errors == null ? List.of() : errors;
        if (safeErrors.isEmpty()) {
            return build(inbound, Map.of());
        }
        Map<String, List<X12ValidationError>> byTx = new LinkedHashMap<>();
        inbound.groups().forEach(group ->
                group.transactions().forEach(tx ->
                        byTx.put(ITranslationService.txKey(group.controlNumber(), tx.controlNumber()), safeErrors)));
        return build(inbound, byTx);
    }

    public static List<X12Segment> build(
            X12Interchange inbound,
            Map<String, List<X12ValidationError>> errorsByTxKey) {
        return build(inbound, errorsByTxKey, inbound == null ? X12Delimiters.DEFAULT : inbound.delimiters());
    }

    public static List<X12Segment> build(
            X12Interchange inbound,
            Map<String, List<X12ValidationError>> errorsByTxKey,
            X12Delimiters outboundDelimiters) {
        Map<String, List<X12ValidationError>> safeMap = errorsByTxKey == null ? Map.of() : errorsByTxKey;
        X12Delimiters outDelims = outboundDelimiters == null ? X12Delimiters.DEFAULT : outboundDelimiters;
        X12Delimiters inDelims = inbound == null || inbound.delimiters() == null
                ? X12Delimiters.DEFAULT
                : inbound.delimiters();
        List<X12Segment> segments = new ArrayList<>();
        inbound.groups().forEach(group -> {
            segments.add(X12Segment.of(
                    "AK1",
                    sanitizeToken(group.functionalId(), inDelims, outDelims, 2),
                    sanitizeToken(group.controlNumber(), inDelims, outDelims, 9)));
            int total = group.transactions().size();
            int accepted = 0;
            for (X12Transaction tx : group.transactions()) {
                String txKey = ITranslationService.txKey(group.controlNumber(), tx.controlNumber());
                List<X12ValidationError> txErrors = safeMap.getOrDefault(txKey, List.of());
                if (txErrors.isEmpty()) {
                    accepted++;
                }
                appendTransactionAck(segments, tx, txErrors, inDelims, outDelims);
            }
            String ak9Status;
            if (total == 0 || accepted == total) {
                ak9Status = "A";
            } else if (accepted > 0) {
                ak9Status = "P";
            } else {
                ak9Status = "R";
            }
            segments.add(X12Segment.of("AK9",
                    ak9Status,
                    String.valueOf(total),
                    String.valueOf(total),
                    String.valueOf(accepted)));
        });
        return segments;
    }

    public static EdiEnum.AckStatus overallStatus(List<X12ValidationError> errors) {
        return errors == null || errors.isEmpty() ? EdiEnum.AckStatus.A : EdiEnum.AckStatus.R;
    }

    private static void appendTransactionAck(
            List<X12Segment> segments,
            X12Transaction tx,
            List<X12ValidationError> errors,
            X12Delimiters inDelims,
            X12Delimiters outDelims) {
        segments.add(X12Segment.of(
                "AK2",
                sanitizeToken(tx.transactionSetCode(), inDelims, outDelims, 3),
                sanitizeToken(tx.controlNumber(), inDelims, outDelims, 9)));
        List<X12ValidationError> txErrors = errors == null ? List.of() : errors;
        for (X12ValidationError error : txErrors) {
            String segTag = sanitizeSegmentTag(error.segmentTag());
            String segPos = String.valueOf(Math.max(1, error.position()));
            String elemPos = extractElementPosition(error.location());
            boolean hasElementError = !elemPos.isEmpty();
            String ak304 = mapAk304(error, hasElementError);
            segments.add(X12Segment.of("AK3", segTag, segPos, "", ak304));
            if (hasElementError) {
                String ak403 = mapAk403(error);
                String ak404 = extractBadAsciiValue(error.message(), inDelims, outDelims);
                if (ak404.isEmpty()) {
                    segments.add(X12Segment.of("AK4", elemPos, "", ak403));
                } else {
                    segments.add(X12Segment.of("AK4", elemPos, "", ak403, ak404));
                }
            }
        }
        segments.add(X12Segment.of("AK5", txErrors.isEmpty() ? "A" : "R"));
    }

    /** ANSI X12 997 AK304（Segment Syntax Error Code，纯数字 1-8）。 */
    private static String mapAk304(X12ValidationError error, boolean hasElementError) {
        if (hasElementError) {
            return "8";
        }
        String code = error.code() == null ? "" : error.code().trim().toUpperCase(Locale.ROOT);
        if (code.matches("[1-8]")) {
            return code;
        }
        if ("X12_GUIDE_MISSING_SEG".equals(code) || code.contains("MANDATORY_SEGMENT_MISSING")) {
            return "3";
        }
        if (code.contains("UNRECOGNIZED")) {
            return "1";
        }
        if (code.contains("LOOP") && code.contains("MAX")) {
            return "4";
        }
        if (code.contains("EXCEEDS_MAX")) {
            return "5";
        }
        if (code.contains("UNEXPECTED")) {
            return "2";
        }
        return "2";
    }

    /** ANSI X12 997 AK403（Data Element Syntax Error Code，纯数字 1-10）。 */
    private static String mapAk403(X12ValidationError error) {
        String code = error.code() == null ? "" : error.code().trim().toUpperCase(Locale.ROOT);
        String msg = error.message() == null ? "" : error.message().toLowerCase(Locale.ROOT);
        if (code.matches("([1-9]|10)")) {
            return code;
        }
        if ("X12_GUIDE_MISSING_SEG".equals(code) || code.contains("REQUIRED_DATA_ELEMENT_MISSING") || code.contains("MISSING")) {
            return "1";
        }
        if (code.contains("TOO_SHORT") || msg.contains("too short")) {
            return "4";
        }
        if (code.contains("TOO_LONG") || msg.contains("too long")) {
            return "5";
        }
        if (code.contains("INVALID_CHARACTER")) {
            return "6";
        }
        if (code.contains("INVALID_DATE")) {
            return "8";
        }
        if (code.contains("INVALID_TIME")) {
            return "9";
        }
        if (code.contains("EXCLUSION")) {
            return "10";
        }
        if ("X12_GUIDE_CODE_INVALID".equals(code)) {
            if (msg.contains("长度") || msg.contains("length")) {
                if (msg.contains(">=")) {
                    return "4";
                }
                if (msg.contains("<=")) {
                    return "5";
                }
                String bad = extractBadAsciiValue(error.message(), X12Delimiters.DEFAULT, X12Delimiters.DEFAULT);
                int idx = msg.indexOf("..");
                if (!bad.isEmpty() && idx > 0) {
                    int minLen = parseLeadingIntReverse(msg, idx);
                    if (minLen > 0 && bad.length() < minLen) {
                        return "4";
                    }
                    return "5";
                }
                return "5";
            }
            return "7";
        }
        return "7";
    }

    private static int parseLeadingIntReverse(String text, int endExclusive) {
        int i = endExclusive - 1;
        while (i >= 0 && Character.isDigit(text.charAt(i))) {
            i--;
        }
        if (i + 1 >= endExclusive) {
            return -1;
        }
        try {
            return Integer.parseInt(text.substring(i + 1, endExclusive));
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static String extractElementPosition(String location) {
        if (location == null || location.isBlank()) {
            return "";
        }
        String trimmed = location.trim();
        if (trimmed.matches("[0-9]{1,2}")) {
            int pos = Integer.parseInt(trimmed);
            return pos > 0 ? String.valueOf(pos) : "";
        }
        Matcher m = TRAILING_POS.matcher(trimmed);
        if (m.find()) {
            int pos = Integer.parseInt(m.group(1));
            return pos > 0 ? String.valueOf(pos) : "";
        }
        return "";
    }

    /** 仅提取纯可打印 ASCII 错误值片段（去除默认及出/入站伙伴分隔符、截断 <= 99 字符），杜绝中文与分隔符注入。 */
    private static String extractBadAsciiValue(String message, X12Delimiters inDelims, X12Delimiters outDelims) {
        if (message == null || message.isBlank()) {
            return "";
        }
        String candidate = "";
        Matcher m = QUOTED_VALUE.matcher(message);
        if (m.find()) {
            candidate = m.group(1);
        } else if (isPureAsciiToken(message.trim())) {
            candidate = message.trim();
        }
        if (candidate.isEmpty()) {
            return "";
        }
        StringBuilder clean = new StringBuilder(Math.min(candidate.length(), 99));
        for (int i = 0; i < candidate.length() && clean.length() < 99; i++) {
            char ch = candidate.charAt(i);
            if (ch >= 32 && ch <= 126 && !isForbiddenDelimiter(ch, inDelims, outDelims)) {
                clean.append(ch);
            }
        }
        return clean.toString().trim();
    }

    private static String sanitizeToken(String raw, X12Delimiters inDelims, X12Delimiters outDelims, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim();
        StringBuilder clean = new StringBuilder(Math.min(trimmed.length(), maxLen));
        for (int i = 0; i < trimmed.length() && clean.length() < maxLen; i++) {
            char ch = trimmed.charAt(i);
            if (ch >= 33 && ch <= 126 && !isForbiddenDelimiter(ch, inDelims, outDelims)) {
                clean.append(ch);
            }
        }
        return clean.toString();
    }

    private static boolean isForbiddenDelimiter(char ch, X12Delimiters inDelims, X12Delimiters outDelims) {
        if (ch == '*' || ch == '~' || ch == '>' || ch == ':' || ch == '^') {
            return true;
        }
        if (matchesDelimiter(ch, inDelims) || matchesDelimiter(ch, outDelims)) {
            return true;
        }
        return false;
    }

    private static boolean matchesDelimiter(char ch, X12Delimiters d) {
        if (d == null) {
            return false;
        }
        return ch == d.element()
                || ch == d.segment()
                || ch == d.component()
                || (d.repetition() != null && ch == d.repetition());
    }

    private static boolean isPureAsciiToken(String s) {
        if (s.isEmpty() || s.length() > 99) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch < 32 || ch > 126 || ch == ' ') {
                return false;
            }
        }
        return true;
    }

    private static String sanitizeSegmentTag(String tag) {
        if (tag == null) {
            return "ST";
        }
        String cleaned = tag.trim().toUpperCase(Locale.ROOT);
        return cleaned.matches("[A-Z][A-Z0-9]{1,2}") ? cleaned : "ST";
    }
}
