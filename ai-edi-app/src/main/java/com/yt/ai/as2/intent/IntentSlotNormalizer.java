package com.yt.ai.as2.intent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.as2.AgentRuntimeService;
import com.yt.ai.domain.ai.model.*;
import java.net.URI;
import java.util.*;
import java.util.regex.Pattern;

/** Validates provenance before converting a model hypothesis into executable slots. */
public final class IntentSlotNormalizer {
    static final Set<String> PARTNER_FIELDS = Set.of("partnerCode", "partnerName", "as2Id", "as2Url", "signAlgorithm", "encryptAlgorithm", "compress", "mdnMode", "mdnSigned", "isaId", "selfIsaId", "gsId", "selfGsId", "certificate");
    private static final Set<String> STATUSES = Set.of("SYNCED", "ERROR", "UNCONFIRMED", "READY", "PAUSED", "DISPATCHING", "PENDING");
    private final ObjectMapper json;
    public IntentSlotNormalizer(ObjectMapper json) { this.json = json; }

    public IntentDecision.Goal normalize(JsonNode goal, String request, String selectedPartner) {
        if (!goal.isObject()) throw new IllegalArgumentException("意图字段必须是对象");
        String id = text(goal, "goalId", 32);
        if (!id.matches("[A-Za-z0-9_-]{1,32}")) throw new IllegalArgumentException("目标ID格式不正确");
        var type = IntentType.valueOf(text(goal, "type", 64));
        // Conversational goals never become tool arguments, so stray slots or evidence are dropped instead of rejected.
        if (IntentExecutionContract.CONVERSATIONAL.contains(type))
            return new IntentDecision.Goal(id, type, List.of(), json.createObjectNode(), List.of(), List.of(), List.of(), "READY");
        JsonNode raw = goal.path("slots");
        keys(raw, switch (type) {
            case ORDER_QUERY, ORDER_DIAGNOSE -> Set.of("partnerScope", "orderId", "orderFrom", "timeWindow", "status", "page", "docType");
            case PARTNER_CONFIG, PARTNER_CONNECTIVITY -> Set.of("partnerScope");
            case PARTNER_DRAFT_CREATE, DRAFT_UPDATE -> Set.of("fields");
            case WORKFLOW_DRAFT_CREATE -> Set.of("partnerScope", "docType", "template");
            default -> Set.of();
        });
        var evidence = evidence(goal.path("slotEvidence"), request);
        for(var item:evidence) {
            String pointer="/"+item.path().replace('.','/');
            if(raw.at(pointer).isMissingNode()) throw new IllegalArgumentException("槽位证据没有对应的本轮字段："+item.path());
            if(item.path().equals("partnerScope") && raw.path("partnerScope").path("mode").asText().equals("UNSPECIFIED"))
                throw new IllegalArgumentException("未指定伙伴不能伪造明确槽位证据");
        }
        var slots = json.createObjectNode();
        var missing = new ArrayList<String>();
        var ambiguities = strings(goal.path("ambiguities"), 5);
        var dependencies = strings(goal.path("dependsOn"), 5);
        String status = "READY";
        if (type == IntentType.ORDER_QUERY || type == IntentType.ORDER_DIAGNOSE || type == IntentType.PARTNER_CONFIG
                || type == IntentType.PARTNER_CONNECTIVITY || type == IntentType.WORKFLOW_DRAFT_CREATE) {
            JsonNode scope = raw.path("partnerScope");
            String mode = scope.isMissingNode() ? "UNSPECIFIED" : scope.path("mode").asText();
            String code = "";
            if (!scope.isMissingNode()) {
                keys(scope, Set.of("mode", "partnerCode"));
                if (!scope.path("mode").isTextual() || (scope.has("partnerCode") && !scope.path("partnerCode").isTextual()))
                    throw new IllegalArgumentException("伙伴范围字段类型无效");
                if (mode.equals("ALL") && !scope.path("partnerCode").asText("").isBlank())
                    throw new IllegalArgumentException("全部范围不能同时指定一个伙伴");
            }
            switch (mode) {
                case "ALL" -> {
                    String quote = quote(evidence, "partnerScope");
                    if (!quote.toLowerCase(Locale.ROOT).matches("(?s).*(所有|全部|all).*"))
                        throw new IllegalArgumentException("全部伙伴缺少明确用户依据");
                }
                case "EXPLICIT" -> {
                    code = text(scope, "partnerCode", 128);
                    exact(evidence, "partnerScope", code);
                }
                case "UNSPECIFIED" -> {
                    code = Objects.toString(selectedPartner, "");
                    if (!code.isBlank()) {
                        mode = "SELECTED";
                        evidence.add(new IntentDecision.SlotEvidence("partnerScope", "CONVERSATION_SCOPE", code));
                    }
                }
                default -> throw new IllegalArgumentException("伙伴范围模式无效");
            }
            slots.set("partnerScope", json.createObjectNode().put("mode", mode).put("partnerCode", code));
        }
        if (raw.has("orderId")) {
            String idValue = text(raw, "orderId", 128);
            exact(evidence, "orderId", idValue);
            slots.put("orderId", idValue);
        }
        if(raw.has("orderFrom")) {
            String sourceGoal=text(raw,"orderFrom",32), basis=quote(evidence,"orderFrom");
            if(type!=IntentType.ORDER_DIAGNOSE || raw.has("orderId") || dependencies.size()!=1 || !dependencies.contains(sourceGoal)
                    || !sourceGoal.matches("[A-Za-z0-9_-]{1,32}")
                    || !basis.matches("(?s).*(诊断|排查).*(唯一订单|唯一的订单|唯一一条订单|唯一一个订单).*")
                    // Sentence-boundary sequencing ("查一下订单。诊断它") is an explicit two-step request, same as "然后".
                    || !request.matches("(?s).*(查询|查找|查一下).*(然后|再|并|接着|，|,|。|；|;).*.*(诊断|排查).*")
                    || request.matches("(?s).*(不要|无需|不必|别).{0,4}(查询|查找|查一下).*")
                    || request.matches("(?s).*(不要|无需|不必|别).{0,12}(诊断|排查).{0,12}(唯一订单|唯一的订单|唯一一条订单|唯一一个订单).*")
                    || basis.matches("(?s).*(不要|无需|不必|别).*")) throw new IllegalArgumentException("订单结果绑定须明确要求诊断唯一订单，并依赖其查询目标");
            if(raw.has("timeWindow") || raw.has("status") || raw.has("page")) throw new IllegalArgumentException("结果诊断不能再覆盖来源查询筛选条件");
            slots.put("orderFrom",sourceGoal);
        }
        // A known order's 855/856/997 follow-ups belong to its lifecycle, not to another document query.
        boolean lifecycle = Set.of(IntentType.ORDER_QUERY, IntentType.ORDER_DIAGNOSE).contains(type) && raw.has("orderId");
        if (raw.has("docType") && !lifecycle) {
            String doc = text(raw, "docType", 16);
            exact(evidence, "docType", doc);
            slots.put("docType", doc);
            if (!doc.equals("850")) status = "UNSUPPORTED";
        } else if (Set.of(IntentType.ORDER_QUERY, IntentType.ORDER_DIAGNOSE, IntentType.WORKFLOW_DRAFT_CREATE).contains(type)) {
            slots.put("docType", "850");
            evidence.add(new IntentDecision.SlotEvidence("docType", "CAPABILITY_DEFAULT", "当前工具仅支持850订单/草稿"));
        }
        if (Set.of(IntentType.ORDER_QUERY, IntentType.ORDER_DIAGNOSE).contains(type)) {
            slots.put("timeBasis", "RECEIVED_AT");
            int page = raw.has("page") ? integer(raw, "page", 1, 1000000) : 1;
            if (page != 1) ambiguities.add("首期尚未接入查询续接，请明确重新查询条件。");
            slots.put("page", 1);
            var window = json.createObjectNode().put("timezone", "Asia/Shanghai");
            if (raw.has("timeWindow")) {
                keys(raw.get("timeWindow"), Set.of("mode", "lastMinutes"));
                if (!Set.of("RELATIVE", "TODAY", "ABSOLUTE").contains(text(raw.path("timeWindow"),"mode",16)))
                    throw new IllegalArgumentException("时间范围模式无效");
                if (raw.path("timeWindow").has("lastMinutes")) integer(raw.path("timeWindow"),"lastMinutes",1,44640);
                String quote = quote(evidence, "timeWindow");
                if (raw.path("timeWindow").path("mode").asText().equals("ABSOLUTE")
                        // "今天上午/下午/晚上" narrows TODAY; the tool only supports whole days, so refuse instead of widening.
                        || quote.matches("(?s).*(今天|今日|today)\\s*(上午|早上|中午|下午|晚上).*")
                        || quote.matches("(?s).*(\\d+点|\\d+:\\d+|到|至|昨天|昨日).*")) {
                    window.put("mode", "UNSUPPORTED"); status = "UNSUPPORTED";
                } else if (quote.toLowerCase(Locale.ROOT).matches("(?s).*(今天|今日|today).*")) window.put("mode", "TODAY");
                else {
                    Integer minutes = minutes(quote);
                    if (minutes == null) {
                        window.put("mode", "UNSUPPORTED"); status = "UNSUPPORTED";
                    } else {
                        if (minutes < 1 || minutes > 44640) throw new IllegalArgumentException("订单查询范围须为1分钟至31天");
                        window.put("mode", "RELATIVE").put("lastMinutes", minutes);
                    }
                }
                if (raw.has("orderId")) ambiguities.add("单号查询不能同时验证时间筛选，请确认要按单号还是时间范围查询。");
            } else {
                window.put("mode", "RELATIVE").put("lastMinutes", 60);
                evidence.add(new IntentDecision.SlotEvidence("timeWindow", "SAFE_DEFAULT", "最近60分钟"));
            }
            slots.set("timeWindow", window);
            var statuses = json.createArrayNode();
            if (raw.has("status")) {
                var values = strings(raw.get("status"), 7);
                String quote = quote(evidence, "status");
                if(values.isEmpty() && !quote.matches("(?is).*(全部状态|所有状态|不限状态|不筛选状态|取消状态筛选|all statuses).*$"))
                    throw new IllegalArgumentException("清除状态筛选缺少明确依据");
                for (String value : values) {
                    if (!STATUSES.contains(value) || !statusSupported(value, quote))
                        throw new IllegalArgumentException("订单状态缺少可核验的用户依据");
                    if (!statuses.toString().contains("\"" + value + "\"")) statuses.add(value);
                }
                if (statuses.size() > 1) status = "UNSUPPORTED";
                if (raw.has("orderId") && !statuses.isEmpty()) ambiguities.add("单号查询不能同时应用状态筛选，请确认查询方式。");
            }
            slots.set("status", statuses);
            if (type == IntentType.ORDER_DIAGNOSE && !slots.has("orderId") && !slots.has("orderFrom")) missing.add("orderId");
        }
        if (type == IntentType.PARTNER_DRAFT_CREATE || type == IntentType.DRAFT_UPDATE) {
            var fields = json.createObjectNode();
            if (raw.has("fields")) {
                keys(raw.get("fields"), PARTNER_FIELDS);
                var iterator = raw.get("fields").fields();
                while (iterator.hasNext()) {
                    var entry = iterator.next();
                    String path = "fields." + entry.getKey();
                    if (Set.of("compress", "mdnSigned").contains(entry.getKey())) {
                        if (!entry.getValue().isBoolean()) throw new IllegalArgumentException("伙伴布尔字段类型无效");
                        String quote = quote(evidence, path).toLowerCase(Locale.ROOT);
                        boolean negative = quote.matches("(?s).*(false|关闭|不需要|不要|否|不启用|不压缩|不签名).*");
                        boolean positive = quote.matches("(?s).*(true|启用|开启|是|需要|压缩|签名).*") && !negative;
                        if (entry.getValue().asBoolean() ? !positive : !negative || quote.contains("true"))
                            throw new IllegalArgumentException("伙伴布尔字段缺少明确依据");
                    } else {
                        if (!entry.getValue().isTextual() || entry.getValue().asText().isBlank() || entry.getValue().asText().length() > (entry.getKey().equals("certificate") ? 8192 : 2048))
                            throw new IllegalArgumentException("伙伴字段必须为非空字符串");
                        exact(evidence, path, entry.getValue().asText());
                    }
                    fields.set(entry.getKey(), entry.getValue());
                }
            }
            slots.set("fields", fields);
        }
        if (type == IntentType.WORKFLOW_DRAFT_CREATE) {
            String partner = slots.path("partnerScope").path("partnerCode").asText();
            if (partner.isBlank()) missing.add("partnerCode");
            if (raw.has("template") && !raw.path("template").asText().equals("inbound_850_to_http")) status = "UNSUPPORTED";
            slots.put("template", "inbound_850_to_http");
        }
        if ((type == IntentType.PARTNER_CONFIG || type == IntentType.PARTNER_CONNECTIVITY) && slots.path("partnerScope").path("partnerCode").asText().isBlank()) missing.add("partnerCode");
        if (type == IntentType.BUSINESS_WRITE_REQUEST) status = "UNSUPPORTED";
        if (type == IntentType.DRAFT_UPDATE) {
            missing.add("activeDraft");
        }
        if (status.equals("READY") && (!missing.isEmpty() || !ambiguities.isEmpty())) status = "CLARIFY";
        checkSecrets(slots);
        var safeEvidence = evidence.stream().map(e -> new IntentDecision.SlotEvidence(e.path(),e.source(),AgentRuntimeService.clean(e.text()))).toList();
        ambiguities.replaceAll(AgentRuntimeService::clean);
        return new IntentDecision.Goal(id, type, dependencies, slots, safeEvidence, missing, ambiguities, status);
    }

    private static void checkSecrets(JsonNode slots) {
        if (slots.isTextual() && slots.asText().contains("-----BEGIN CERTIFICATE-----") && !slots.asText().contains("PRIVATE KEY")) return;
        if (slots.isTextual() && !slots.asText().isBlank() && !AgentRuntimeService.clean(slots.asText()).equals(slots.asText()))
            throw new IllegalArgumentException("配置槽位不能包含凭据，请使用配置页填写");
        if(slots.isTextual() && (slots.asText().startsWith("https://") || slots.asText().startsWith("http://")))
            if(URI.create(slots.asText()).getRawUserInfo()!=null) throw new IllegalArgumentException("配置槽位不能含带凭据的URL");
        if (slots.isContainerNode()) slots.forEach(IntentSlotNormalizer::checkSecrets);
    }
    private static boolean statusSupported(String value, String quote) {
        if (quote.toUpperCase(Locale.ROOT).contains(value)) return true;
        return switch (value) {
            case "ERROR" -> quote.contains("失败") || quote.contains("错误");
            case "UNCONFIRMED" -> quote.contains("未确认") || quote.contains("待确认");
            case "SYNCED" -> quote.contains("已同步") || quote.contains("同步成功");
            case "PAUSED" -> quote.contains("暂停");
            case "DISPATCHING" -> quote.contains("推送中") || quote.contains("发送中") || quote.contains("推送");
            case "PENDING" -> quote.contains("待推送") || quote.contains("等待推送") || quote.contains("待发送");
            default -> false;
        };
    }
    private static Integer minutes(String quote) {
        var match = Pattern.compile("(?:最近|过去|近)\\s*([0-9]+|一|二|两|三|四|五|六|七|八|九|十|半)\\s*(分钟|小时|天)").matcher(quote);
        if (!match.find()) return null;
        if (quote.substring(match.end()).matches("(?s).*[0-9一二两三四五六七八九十半]+\\s*(分钟|小时|天).*")) return null;
        String number = match.group(1);
        double n = switch (number) {
            case "一" -> 1; case "二", "两" -> 2; case "三" -> 3; case "四" -> 4; case "五" -> 5;
            case "六" -> 6; case "七" -> 7; case "八" -> 8; case "九" -> 9; case "十" -> 10; case "半" -> 0.5;
            default -> { try { yield Double.parseDouble(number); } catch (NumberFormatException e) { yield -1; } }
        };
        double value = n * (match.group(2).equals("小时") ? 60 : match.group(2).equals("天") ? 1440 : 1);
        return value < 1 || value > 44640 || value != Math.rint(value) ? -1 : (int) value;
    }
    private static ArrayList<IntentDecision.SlotEvidence> evidence(JsonNode items, String request) {
        if (!items.isArray() || items.size() > 24) throw new IllegalArgumentException("槽位证据须为最多24项的数组");
        var result = new ArrayList<IntentDecision.SlotEvidence>();
        var paths = new HashSet<String>();
        for (var item : items) {
            keys(item, Set.of("path", "source", "text"));
            String path = text(item, "path", 128), source = text(item, "source", 32);
            String quote = text(item, "text", path.equals("fields.certificate") ? 8192 : 2048);
            boolean validPath = Set.of("partnerScope", "orderId", "orderFrom", "timeWindow", "status", "docType", "template").contains(path)
                    || (path.startsWith("fields.") && PARTNER_FIELDS.contains(path.substring(7)));
            if (!validPath || !source.equals("CURRENT_USER") || !request.contains(quote) || !paths.add(path))
                throw new IllegalArgumentException("槽位证据必须来自当前用户原文，且路径唯一");
            result.add(new IntentDecision.SlotEvidence(path, source, quote));
        }
        return result;
    }
    private static String quote(List<IntentDecision.SlotEvidence> evidence, String path) {
        return evidence.stream().filter(e -> e.path().equals(path)).map(IntentDecision.SlotEvidence::text).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("缺少槽位依据：" + path));
    }
    private static void exact(List<IntentDecision.SlotEvidence> evidence, String path, String value) {
        if (!quote(evidence, path).contains(value)) throw new IllegalArgumentException("槽位值不在用户原文中：" + path);
    }
    static void keys(JsonNode node, Set<String> allowed) {
        if (!node.isObject()) throw new IllegalArgumentException("意图字段必须是对象");
        node.fieldNames().forEachRemaining(key -> { if (!allowed.contains(key)) throw new IllegalArgumentException("未知意图字段：" + key); });
    }
    static String text(JsonNode node, String field, int max) {
        var value = node.path(field);
        if (!value.isTextual() || value.asText().isBlank() || value.asText().length() > max) throw new IllegalArgumentException("意图字符串字段无效：" + field);
        return value.asText();
    }
    static int integer(JsonNode node, String field, int min, int max) {
        var value = node.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < min || value.intValue() > max) throw new IllegalArgumentException("意图整数范围无效：" + field);
        return value.intValue();
    }
    static ArrayList<String> strings(JsonNode node, int max) {
        if (!node.isArray() || node.size() > max) throw new IllegalArgumentException("意图列表格式无效");
        var result = new ArrayList<String>();
        for (var item : node) {
            if (!item.isTextual() || item.asText().isBlank() || item.asText().length() > 240) throw new IllegalArgumentException("意图列表项无效");
            result.add(item.asText());
        }
        return result;
    }
}
