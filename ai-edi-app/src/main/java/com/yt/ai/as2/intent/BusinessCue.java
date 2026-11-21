package com.yt.ai.as2.intent;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Cheap pre-check before semantic intent recognition. A miss only skips the intent model: the open conversation
 * still has every read-only tool, so a business request without these words is answered rather than refused.
 */
public final class BusinessCue {
    private BusinessCue() {}

    private static final Pattern WORDS = Pattern.compile(
            "订单|单号|采购单|\\bpo\\b|\\b(810|820|832|846|850|855|856|860|865|940|943|944|945|997|999)\\b|edi|x12|edifact|as2|isa|gs\\b|"
            + "mdn|ack|回执|确认|发货|出货|发运|物流|asn|运单|明细|伙伴|partner|客户|供应商|证书|配置|身份|工作流|workflow|流程|映射|mapping|\\bmap\\b|"
            + "报文|日志|log|openobserve|推送|同步|重推|失败|报错|异常|错误|状态|连通|联通|测试|创建|添加|新增|接入|对接|上线|草稿|"
            + "查询|查一下|查查|帮我查|列出|有哪些|多少|下一页|继续|取消");
    private static final Pattern ORDER_TOKEN = Pattern.compile("(?<![A-Za-z0-9])[A-Za-z]{0,8}[-_]?\\d{4,}[A-Za-z0-9-]*");

    public static boolean present(String request, Map<String, String> knownPartners) {
        if (request == null || request.isBlank()) return false;
        String text = request.toLowerCase(Locale.ROOT);
        if (WORDS.matcher(text).find() || ORDER_TOKEN.matcher(request).find()) return true;
        for (var partner : knownPartners.entrySet()) {
            if (mentions(text, partner.getKey()) || mentions(text, partner.getValue())) return true;
        }
        return false;
    }

    private static boolean mentions(String text, String name) {
        return name != null && name.strip().length() >= 2 && text.contains(name.strip().toLowerCase(Locale.ROOT));
    }
}
