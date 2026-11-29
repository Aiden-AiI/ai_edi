package com.yt.ai.domain.ai.service;

import com.yt.ai.domain.ai.model.AgentActionCard;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI 对话结构化跳转动作卡确定性策略与白名单校验器。
 *
 * <p>安全护栏：仅允许跳转至站内受控 Hash 路由前缀，严禁生成 {@code javascript:}、{@code data:} 或外链重定向目标；
 * 同时在 AI 降级/关闭或仅执行确定性工具时也能生成可执行跳转卡。
 */
public final class AgentActionCardPolicy {

    private AgentActionCardPolicy() {}

    public static final Set<String> ALLOWED_ROUTE_PREFIXES =
            Set.of(
                    "#/dashboard",
                    "#/monitoring",
                    "#/exceptions",
                    "#/alerts",
                    "#/inventory",
                    "#/order-sync",
                    "#/orders",
                    "#/confirmations",
                    "#/shipments",
                    "#/messages",
                    "#/partners",
                    "#/flows",
                    "#/governance",
                    "#/edi-settings",
                    "#/ai-settings",
                    "#/ai-analysis",
                    "#/ai-chat");

    private static final Pattern ORDER_QUERY_HASH =
            Pattern.compile("#/order-sync\\?partner=([^&\\s]+)&query=([^&\\s]+)");
    private static final Pattern EXCEPTION_ID_HASH =
            Pattern.compile("#/exceptions\\?id=([^&\\s]+)");

    public static boolean isSafeInternalHash(String targetHash) {
        if (targetHash == null || targetHash.isBlank() || targetHash.length() > 512) {
            return false;
        }
        String trimmed = targetHash.trim();
        if (!trimmed.startsWith("#/")
                || trimmed.contains("\r")
                || trimmed.contains("\n")
                || trimmed.contains("..")
                || trimmed.contains("//")
                || trimmed.toLowerCase(Locale.ROOT).contains("javascript:")) {
            return false;
        }
        int q = trimmed.indexOf('?');
        String base = q >= 0 ? trimmed.substring(0, q) : trimmed;
        return ALLOWED_ROUTE_PREFIXES.contains(base);
    }

    public static List<AgentActionCard> sanitize(List<AgentActionCard> cards) {
        if (cards == null || cards.isEmpty()) {
            return List.of();
        }
        Map<String, AgentActionCard> deduped = new LinkedHashMap<>();
        for (AgentActionCard card : cards) {
            if (card == null || !isSafeInternalHash(card.targetHash())) {
                continue;
            }
            deduped.putIfAbsent(card.targetHash().trim(), card);
            if (deduped.size() >= 6) {
                break;
            }
        }
        return List.copyOf(deduped.values());
    }

    public static List<AgentActionCard> deriveFromContext(
            String partnerCode,
            String userText,
            String replyText,
            List<Map<String, String>> references,
            List<String> executedTools) {
        List<AgentActionCard> raw = new ArrayList<>();
        String cleanPartner = Objects.toString(partnerCode, "").trim();
        String combined =
                (Objects.toString(userText, "") + "\n" + Objects.toString(replyText, ""))
                        .toLowerCase(Locale.ROOT);
        boolean hasFailureSignal =
                combined.contains("error")
                        || combined.contains("unconfirmed")
                        || combined.contains("send_failed")
                        || combined.contains("blocked")
                        || combined.contains("失败")
                        || combined.contains("异常")
                        || combined.contains("拦截")
                        || combined.contains("拒收")
                        || combined.contains("超时");

        if (references != null) {
            for (Map<String, String> ref : references) {
                if (ref == null) continue;
                String url = Objects.toString(ref.get("url"), "").trim();
                String label = Objects.toString(ref.get("label"), "").trim();
                if (!isSafeInternalHash(url)) continue;

                Matcher orderMatcher = ORDER_QUERY_HASH.matcher(url);
                if (orderMatcher.find()) {
                    String p = orderMatcher.group(1);
                    String q = orderMatcher.group(2);
                    if (cleanPartner.isEmpty()) cleanPartner = p;
                    raw.add(
                            new AgentActionCard(
                                    "card-order-" + p + "-" + q,
                                    "NAVIGATE_ORDER_SYNC",
                                    "查看订单 " + decodeSafe(q) + " 全链路",
                                    "核对 850 入站接收、OMS 推送及 855/856/997 后续回执状态。",
                                    "打开订单同步 →",
                                    url,
                                    hasFailureSignal ? "WARN" : "ACTION",
                                    decodeSafe(p),
                                    "850",
                                    decodeSafe(q)));
                    continue;
                }
                Matcher excMatcher = EXCEPTION_ID_HASH.matcher(url);
                if (excMatcher.find()) {
                    raw.add(
                            new AgentActionCard(
                                    "card-exc-" + excMatcher.group(1),
                                    "NAVIGATE_EXCEPTIONS",
                                    label.isEmpty() ? "查看异常单并处理" : label,
                                    "使用确定性错误码处置手册核实故障根因并执行安全重放。",
                                    "去异常中心处理 →",
                                    url,
                                    "CRITICAL",
                                    cleanPartner,
                                    "",
                                    excMatcher.group(1)));
                    continue;
                }
                raw.add(
                        new AgentActionCard(
                                "card-ref-" + raw.size(),
                                "NAVIGATE_DETAIL",
                                label.isEmpty() ? "打开关联业务页面" : label,
                                "跳转至对应确定性管理台视图核实原始凭证。",
                                "立即前往 →",
                                url,
                                "INFO",
                                cleanPartner,
                                "",
                                ""));
            }
        }

        if (executedTools != null) {
            for (String tool : executedTools) {
                if (tool == null) continue;
                if (Set.of("get_partner_config", "list_partners", "check_partner_connectivity", "prepare_connectivity_test").contains(tool)) {
                    String hash =
                            cleanPartner.isEmpty()
                                    ? "#/partners"
                                    : "#/partners?partner=" + urlEncode(cleanPartner);
                    raw.add(
                            new AgentActionCard(
                                    "card-partner-" + cleanPartner,
                                    "NAVIGATE_PARTNERS",
                                    cleanPartner.isEmpty() ? "交易伙伴档案与配置" : "伙伴 " + cleanPartner + " 配置与 AS2 档案",
                                    "查看或维护伙伴 AS2/X12 标识、证书与实施指南规则。",
                                    "前往伙伴配置 →",
                                    hash,
                                    "ACTION",
                                    cleanPartner,
                                    "",
                                    cleanPartner));
                } else if ("list_exceptions".equals(tool)) {
                    raw.add(new AgentActionCard(
                            "card-tool-exc-" + cleanPartner,
                            "NAVIGATE_EXCEPTIONS",
                            "查看异常中心待办",
                            "核实错误码手册并执行安全排查。",
                            "打开异常中心 →",
                            cleanPartner.isEmpty() ? "#/exceptions" : "#/exceptions?partner=" + urlEncode(cleanPartner),
                            "ACTION",
                            cleanPartner,
                            "",
                            ""));
                } else if ("list_cert_expiry".equals(tool)) {
                    raw.add(new AgentActionCard(
                            "card-tool-cert",
                            "NAVIGATE_ALERTS",
                            "查看证书到期预警",
                            "检查 30/7/1 天及已过期证书列表。",
                            "打开告警与证书 →",
                            "#/alerts",
                            "WARN",
                            cleanPartner,
                            "CERT",
                            ""));
                } else if ("get_reconcile_issues".equals(tool)) {
                    raw.add(new AgentActionCard(
                            "card-tool-reconcile",
                            "NAVIGATE_RECONCILE",
                            "前往跨单据对账核销",
                            "核实超时未回与量价偏差差异。",
                            "前往对账核销 →",
                            "#/exceptions?tab=reconcile",
                            "ACTION",
                            cleanPartner,
                            "",
                            ""));
                }
            }
        }

        if (combined.contains("846") || combined.contains("库存") || combined.contains("闸门")) {
            String hash =
                    cleanPartner.isEmpty()
                            ? "#/inventory"
                            : "#/inventory?partner=" + urlEncode(cleanPartner);
            raw.add(
                    new AgentActionCard(
                            "card-846-" + cleanPartner,
                            "NAVIGATE_INVENTORY_846",
                            "846 库存同步与质量闸门",
                            "核对 SKU/总库存变化差异；若被闸门拦截可对比基线后审批放行。",
                            "打开库存同步 →",
                            hash,
                            combined.contains("blocked") || combined.contains("拦截") ? "CRITICAL" : "ACTION",
                            cleanPartner,
                            "846",
                            ""));
        }

        if (hasFailureSignal) {
            String excHash =
                    cleanPartner.isEmpty()
                            ? "#/exceptions"
                            : "#/exceptions?partner=" + urlEncode(cleanPartner);
            raw.add(
                    new AgentActionCard(
                            "card-exc-queue-" + cleanPartner,
                            "NAVIGATE_EXCEPTIONS",
                            "异常中心排队与安全重放",
                            "统一查看当前失败工单、确定性错误码处置步骤与幂等重放状态。",
                            "去异常中心 →",
                            excHash,
                            "CRITICAL",
                            cleanPartner,
                            "",
                            ""));
        }

        if (combined.contains("证书") || combined.contains("告警") || combined.contains("钉钉")) {
            raw.add(
                    new AgentActionCard(
                            "card-alerts",
                            "NAVIGATE_ALERTS",
                            "告警通道与证书到期看板",
                            "管理钉钉机器人通知、防轰炸合并规则及 X.509 证书有效期扫描。",
                            "查看告警与证书 →",
                            "#/alerts",
                            "ACTION",
                            cleanPartner,
                            "",
                            ""));
        }

        return sanitize(raw);
    }

    public static List<AgentActionCard> degradedFallbackCards(String partnerCode) {
        String cleanPartner = Objects.toString(partnerCode, "").trim();
        String suffix = cleanPartner.isEmpty() ? "" : "?partner=" + urlEncode(cleanPartner);
        return sanitize(
                List.of(
                        new AgentActionCard(
                                "fallback-exceptions",
                                "NAVIGATE_EXCEPTIONS",
                                "统一异常中心（规则手册 + 安全重放）",
                                "不依赖大模型，直接按确定性错误码手册定位故障并安全重放。",
                                "打开异常中心 →",
                                "#/exceptions" + suffix,
                                "ACTION",
                                cleanPartner,
                                "",
                                ""),
                        new AgentActionCard(
                                "fallback-orders",
                                "NAVIGATE_ORDER_SYNC",
                                "850/855/856 订单全链路追踪",
                                "直接检索 PO 订单号、OMS 推送结果、MDN 与 997 确认状态。",
                                "打开订单同步 →",
                                "#/order-sync" + suffix,
                                "INFO",
                                cleanPartner,
                                "850",
                                ""),
                        new AgentActionCard(
                                "fallback-846",
                                "NAVIGATE_INVENTORY_846",
                                "846 库存质量闸门与审批放行",
                                "核实批量 CSV 转换明细、SKU 波动差异对比及手工放行。",
                                "打开库存同步 →",
                                "#/inventory" + suffix,
                                "INFO",
                                cleanPartner,
                                "846",
                                ""),
                        new AgentActionCard(
                                "fallback-monitoring",
                                "NAVIGATE_MONITORING",
                                "运行概览与监控看板",
                                "查看实时传输吞吐、异常统计与系统健康状态。",
                                "打开运行监控 →",
                                "#/monitoring",
                                "INFO",
                                cleanPartner,
                                "",
                                "")));
    }

    private static String urlEncode(String val) {
        return URLEncoder.encode(val, StandardCharsets.UTF_8);
    }

    private static String decodeSafe(String val) {
        try {
            return java.net.URLDecoder.decode(val, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return val;
        }
    }
}
