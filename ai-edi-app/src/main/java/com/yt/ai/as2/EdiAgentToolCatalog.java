package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The fixed set of EDI tools exposed to the business Agent. */
final class EdiAgentToolCatalog {
    enum Effect { READ_ONLY, DRAFT }

    record Entry(AgentRuntimeService.Tool tool, Effect effect) {}

    private final Map<String, Entry> entries;

    EdiAgentToolCatalog(ObjectMapper json) {
        var registered = new LinkedHashMap<String, Entry>();
        register(registered, json, "list_partners", "列出已配置交易伙伴", "{}", Effect.READ_ONLY);
        register(registered, json, "get_self_as2_config", "读取本方AS2 ID、接收URL和公钥证书元数据；不返回私钥", "{}", Effect.READ_ONLY);
        register(registered, json, "get_partner_config", "读取指定交易伙伴的AS2详细配置和证书元数据", "{\"partner\":{\"type\":\"string\"}}", Effect.READ_ONLY);
        register(registered, json, "search_orders", "按接收时间查询订单；最近范围1分钟至31天，最多50条一页。下一页需沿用条件", "{\"partner\":{\"type\":\"string\"},\"lastMinutes\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":44640},\"period\":{\"type\":\"string\",\"enum\":[\"\",\"today\"]},\"page\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":1000000},\"status\":{\"type\":\"string\"}}", Effect.READ_ONLY);
        register(registered, json, "get_order_status", "按完整订单号查询订单全链路：850订单头与明细、855确认、856发货与箱/行明细、每次发送的MDN与997回执", "{\"orderId\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":128},\"partner\":{\"type\":\"string\"}}", Effect.READ_ONLY);
        register(registered, json, "search_order", "按完整订单号排查推送问题：HTTP状态、推送记录和OpenObserve日志证据", "{\"orderId\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":128},\"partner\":{\"type\":\"string\"}}", Effect.READ_ONLY);
        register(registered, json, "check_partner_connectivity", "检查交易伙伴AS2连通准备：本地配置与证书就绪度、最近一次发送的MDN结果和最近一次接收；不发送报文", "{\"partner\":{\"type\":\"string\"}}", Effect.READ_ONLY);
        register(registered, json, "list_exceptions", "查询统一异常中心待办异常单；受当前账号伙伴范围隔离", "{\"partner\":{\"type\":\"string\"},\"status\":{\"type\":\"string\"},\"errorCode\":{\"type\":\"string\"},\"limit\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":50}}", Effect.READ_ONLY);
        register(registered, json, "list_cert_expiry", "扫描本方及交易伙伴AS2证书到期状态（已过期/1天/7天/30天预警）", "{\"partner\":{\"type\":\"string\"}}", Effect.READ_ONLY);
        register(registered, json, "search_confirmations", "按伙伴、采购订单号或投递状态查询855订单确认记录", "{\"partner\":{\"type\":\"string\"},\"purchaseOrder\":{\"type\":\"string\"},\"status\":{\"type\":\"string\"},\"page\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":1000}}", Effect.READ_ONLY);
        register(registered, json, "search_shipments", "按伙伴、采购订单号或发货状态查询856预先发货通知记录", "{\"partner\":{\"type\":\"string\"},\"purchaseOrder\":{\"type\":\"string\"},\"status\":{\"type\":\"string\"},\"page\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":1000}}", Effect.READ_ONLY);
        register(registered, json, "get_inventory_batch", "查询846库存同步批次与质量闸门拦截明细", "{\"partner\":{\"type\":\"string\"},\"batchId\":{\"type\":\"string\"},\"limit\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":50}}", Effect.READ_ONLY);
        register(registered, json, "get_reconcile_issues", "查询跨单据自动对账发现的超时未回或量价差异问题", "{\"partner\":{\"type\":\"string\"},\"status\":{\"type\":\"string\"},\"limit\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":50}}", Effect.READ_ONLY);
        register(registered, json, "prepare_connectivity_test", "为交易伙伴准备一次AS2测试发送（自动生成测试X12）；只生成待确认任务，用户在对话中确认后才真正发送", "{\"partner\":{\"type\":\"string\"}}", Effect.DRAFT);
        register(registered, json, "prepare_partner", "生成交易伙伴草稿，仅填写用户明确字段，不应用配置。fields可含partnerCode,partnerName,as2Id,as2Url,certificate(公钥PEM),signAlgorithm(SHA-256/SHA-384/SHA-512),encryptAlgorithm(AES256_CBC/AES128_CBC),compress(bool),mdnMode(SYNC/ASYNC/NONE),mdnSigned(bool),isaId,selfIsaId,gsId,selfGsId", "{\"fields\":{\"type\":\"object\"}}", Effect.DRAFT);
        register(registered, json, "prepare_workflow", "生成工作流草稿，支持 inbound_850_to_http / outbound_855 / outbound_856 / outbound_846 / outbound_810，需已有伙伴且不自动激活", "{\"partner\":{\"type\":\"string\"},\"template\":{\"type\":\"string\",\"enum\":[\"inbound_850_to_http\",\"outbound_855\",\"outbound_856\",\"outbound_846\",\"outbound_810\"]}}", Effect.DRAFT);
        register(registered, json, "prepare_846_gate_decision", "生成846质量闸门放行或驳回待确认动作卡；仅生成草稿，须有EXCEPTION_HANDLE权限且覆盖对应伙伴范围的用户在界面确认后生效", "{\"partner\":{\"type\":\"string\"},\"batchId\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":128},\"decision\":{\"type\":\"string\",\"enum\":[\"APPROVE\",\"REJECT\"]},\"reason\":{\"type\":\"string\",\"minLength\":3,\"maxLength\":400}}", Effect.DRAFT);
        entries = Collections.unmodifiableMap(registered);
    }

    List<AgentRuntimeService.Tool> tools() {
        var tools = new ArrayList<AgentRuntimeService.Tool>(entries.size());
        for (var entry : entries.values()) {
            var tool = entry.tool();
            tools.add(new AgentRuntimeService.Tool(tool.name(), tool.description(), tool.inputSchema().deepCopy(), tool.source()));
        }
        return List.copyOf(tools);
    }

    Entry require(String name) {
        var entry = entries.get(name);
        if (entry == null) throw new IllegalArgumentException("未开放的工具");
        return entry;
    }

    private static void register(Map<String, Entry> entries, ObjectMapper json, String name, String description,
                                 String fields, Effect effect) {
        try {
            var schema = json.createObjectNode().put("type", "object").put("additionalProperties", false);
            schema.set("properties", json.readTree(fields));
            if (name.equals("search_orders")) {
                schema.withObject("properties").set("queryStart", json.createObjectNode().put("type", "integer").put("minimum", 0));
                schema.withObject("properties").set("queryEnd", json.createObjectNode().put("type", "integer").put("minimum", 0));
            }
            if (name.equals("prepare_partner")) schema.withObject("properties").set("parentDraftId", json.createObjectNode().put("type", "string").put("maxLength", 40));
            if (name.equals("search_order")) schema.putArray("required").add("orderId");
            if (name.equals("prepare_partner")) schema.putArray("required").add("fields");
            if (name.equals("prepare_846_gate_decision")) {
                var req = schema.putArray("required");
                req.add("batchId").add("decision").add("reason");
            }
            var tool = new AgentRuntimeService.Tool(name, description, schema, "EDI");
            if (entries.putIfAbsent(name, new Entry(tool, effect)) != null) throw new IllegalStateException("重复的内置工具：" + name);
        } catch (Exception e) {
            throw new IllegalStateException("无法注册内置工具：" + name, e);
        }
    }
}
