package com.yt.ai.as2.intent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.as2.AgentRuntimeService;
import com.yt.ai.domain.ai.model.*;
import java.util.*;

/** Converts business goals to a closed execution contract using server-owned capabilities. */
public final class IntentRouteService {
    private final ObjectMapper json;
    public IntentRouteService(ObjectMapper json) { this.json = json; }

    public IntentExecutionContract route(String source, DialogueAct act, List<IntentDecision.Goal> goals,
                                         List<AgentRuntimeService.Tool> tools, int modelCalls) {
        return route(source,act,goals,tools,modelCalls,false);
    }
    public IntentExecutionContract route(String source, DialogueAct act, List<IntentDecision.Goal> goals,
                                         List<AgentRuntimeService.Tool> tools, int modelCalls, boolean trustedContinuation) {
        var names = new HashSet<String>(); tools.forEach(t -> names.add(t.name()));
        var calls = new ArrayList<IntentExecutionContract.Call>();
        var direct = new ArrayList<String>();
        var questions = new ArrayList<String>();
        var restrictions = new ArrayList<String>();
        for (var goal : goals) {
            if (goal.status().equals("CLARIFY")) {
                String question = goal.missingSlots().contains("partnerCode") && goal.type() == IntentType.PARTNER_CONFIG ? "请选择要查看的交易伙伴，或提供伙伴编码。"
                        : goal.missingSlots().contains("partnerCode") && goal.type() == IntentType.PARTNER_CONNECTIVITY ? "请选择要测试连通性的交易伙伴，或提供伙伴编码。"
                        : goal.missingSlots().contains("partnerCode") ? "请提供要生成850工作流草稿的已有伙伴编码。"
                        : goal.missingSlots().contains("orderId") ? "请提供要诊断的完整订单号。"
                        : goal.missingSlots().contains("newDraftIdentity") ? "伙伴编码已变化，请提供完整字段创建独立草稿，避免混合两个伙伴的配置。"
                        : goal.missingSlots().contains("previousQuery") ? "没有可续接的成功查询，或查询已过期，请提供完整查询条件。"
                        : goal.missingSlots().contains("currentUserSlot") ? "请补充本轮明确的订单号、伙伴编码或草稿字段。"
                        : goal.missingSlots().contains("activeDraft") ? "没有可修改的活跃草稿，请先创建伙伴草稿或在草稿入口核对。"
                        : goal.missingSlots().contains("newOrderQuery") ? "当前是新的订单查询，请提供完整查询条件，不能沿用已结束查询的筛选。"
                        : "请说明完整的查询或配置目标。";
                if (!goal.ambiguities().isEmpty() && goal.missingSlots().isEmpty()) question = "请明确目标或筛选条件，当前条件无法直接执行。";
                questions.add(question);
                continue;
            }
            if (goal.status().equals("UNSUPPORTED")) {
                restrictions.add(unsupported(goal)); continue;
            }
            ObjectNode slots = (ObjectNode) goal.slots();
            ObjectNode args = json.createObjectNode();
            String tool = null;
            switch (goal.type()) {
                case CAPABILITY_EXPLAIN -> direct.add(AgentRuntimeService.capabilities(tools.stream().filter(t -> !t.name().startsWith("mcp__")).toList())
                        + "\n\n支持补充待确认的伙伴编码或订单号、订单查询下一页与条件修改、伙伴草稿补充。查询续接保留15分钟，待补任务与草稿保留30分钟；外部MCP意图路由尚未开放。");
                case SOCIAL_CHAT, GENERAL_EXPLAIN, EXTERNAL_RESEARCH, UNKNOWN -> { /* Answered as an open conversation. */ }
                case PARTNER_LIST -> tool = "list_partners";
                case SELF_AS2_CONFIG -> tool = "get_self_as2_config";
                case PARTNER_CONFIG -> {
                    tool = "get_partner_config";
                    args.put("partner", slots.path("partnerScope").path("partnerCode").asText());
                }
                case ORDER_QUERY, ORDER_DIAGNOSE -> {
                    args.put("partner", slots.path("partnerScope").path("partnerCode").asText(""));
                    if (goal.type() == IntentType.ORDER_QUERY && slots.has("orderId") && names.contains("get_order_status")) {
                        tool = "get_order_status";
                        args.set("orderId", slots.get("orderId"));
                    } else if (slots.has("orderId") || slots.has("orderFrom")) {
                        tool = "search_order";
                        if(slots.has("orderId")) args.set("orderId", slots.get("orderId"));
                    } else {
                        tool = "search_orders";
                        var window = slots.path("timeWindow");
                        if (window.path("mode").asText().equals("TODAY")) args.put("period", "today");
                        else args.put("lastMinutes", window.path("lastMinutes").asInt(60));
                        args.put("page", slots.path("page").asInt(1));
                        args.put("status", slots.path("status").isEmpty() ? "" : slots.path("status").get(0).asText());
                    }
                }
                case PARTNER_DRAFT_CREATE -> { tool = "prepare_partner"; args.set("fields", slots.get("fields")); }
                case PARTNER_CONNECTIVITY -> {
                    tool = "prepare_connectivity_test";
                    args.put("partner", slots.path("partnerScope").path("partnerCode").asText());
                }
                case WORKFLOW_DRAFT_CREATE -> {
                    tool = "prepare_workflow";
                    args.put("partner", slots.path("partnerScope").path("partnerCode").asText());
                    args.put("template", "inbound_850_to_http");
                }
                default -> questions.add("请说明希望查询或准备配置的具体目标。");
            }
            if (tool != null) {
                if (!names.contains(tool)) restrictions.add("当前未开放所需工具：" + tool + "。");
                else if(slots.has("orderFrom")) {
                    String from=slots.path("orderFrom").asText();
                    var parent=goals.stream().filter(g->g.goalId().equals(from)).findFirst().orElse(null);
                    if(goals.size()!=2 || goal.type()!=IntentType.ORDER_DIAGNOSE || goal.dependsOn().size()!=1 || !goal.dependsOn().contains(from)
                            || parent==null || parent.type()!=IntentType.ORDER_QUERY || parent.slots().has("orderId") || !parent.status().equals("READY")) {
                        questions.add("唯一订单诊断必须依赖完整的订单列表查询，请明确查询目标。");
                    } else calls.add(new IntentExecutionContract.Call(goal.goalId(),tool,args,List.of(
                            new AgentInputBinding(from,"search_orders","/order/orderId","orderId","STRING"),
                            new AgentInputBinding(from,"search_orders","/order/partner","partner","STRING"))));
                } else calls.add(new IntentExecutionContract.Call(goal.goalId(), tool, args));
            }
        }
        var executableIds=new HashSet<String>(); calls.forEach(call->executableIds.add(call.goalId()));
        for(var goal:goals) if(!goal.dependsOn().isEmpty() && (!executableIds.contains(goal.goalId()) || !executableIds.containsAll(goal.dependsOn())))
            questions.add("当前只支持已开放只读工具之间的执行依赖，请拆开知识解释、配置草稿或未开放的目标。");
        if (act != DialogueAct.NEW_TASK && !trustedContinuation) questions.add("没有可续接的任务，请提供完整查询条件或配置字段。");
        long drafts = calls.stream().filter(c -> c.tool().startsWith("prepare_")).count();
        if (drafts > 0 && goals.size() > 1) questions.add("请先单独生成并核对一个配置草稿，再继续其他目标。");
        IntentDecision.Route route;
        String reason, response;
        if (!restrictions.isEmpty()) {
            route = IntentDecision.Route.UNSUPPORTED; reason = "UNSUPPORTED_CAPABILITY"; response = String.join("\n", restrictions); calls.clear();
        } else if (!questions.isEmpty()) {
            // Multi-intent clarification must surface every gap, not just the first one.
            route = IntentDecision.Route.CLARIFY; reason = "CLARIFICATION_REQUIRED";
            response = questions.size() == 1 ? questions.get(0)
                    : java.util.stream.IntStream.range(0, questions.size())
                            .mapToObj(i -> (i + 1) + ". " + questions.get(i)).collect(java.util.stream.Collectors.joining("\n"));
            calls.clear();
        } else {
            route = calls.isEmpty() ? IntentDecision.Route.DIRECT : IntentDecision.Route.EXECUTE;
            reason = route == IntentDecision.Route.EXECUTE ? "ACCEPTED_GOALS"
                    : goals.stream().allMatch(g -> IntentExecutionContract.CONVERSATIONAL.contains(g.type())) ? "OPEN_CONVERSATION" : "DIRECT_ANSWER";
            response = String.join("\n\n", direct);
        }
        var allowed = calls.stream().map(IntentExecutionContract.Call::tool).distinct().toList();
        var decision = new IntentDecision(1, source, act, goals, route, allowed, reason, goals.stream().anyMatch(g->g.slots().has("orderFrom")) ? "intent-v4-input-binding" : "intent-v3-multi-turn", modelCalls);
        return new IntentExecutionContract(decision, calls, response);
    }

    private static String workflowGuide(IntentDecision.Goal goal) {
        String doc = goal.slots().path("docType").asText("").replaceAll("\\D", "");
        String partner = goal.slots().path("partnerScope").path("partnerCode").asText("");
        String label = doc.isBlank() ? "该报文" : doc;
        String link = "#/flows" + (partner.isBlank() ? "" : "?partner=" + java.net.URLEncoder.encode(partner, java.nio.charset.StandardCharsets.UTF_8)
                + (doc.isBlank() ? "" : "&workflow=" + doc));
        return "对话Agent目前只能自动生成850接收工作流草稿；" + label + "工作流请按以下步骤在工作流页面完成：\n"
                + "1. 打开工作流页面：" + link + "\n"
                + "2. 为" + (partner.isBlank() ? "目标伙伴" : partner) + "新增" + label + "工作流，确认收发方向与节点顺序。\n"
                + "3. 在MAP节点上传源报文样例和目标结构，使用AI生成映射草稿。\n"
                + "4. 逐字段核对映射并预览转换结果，确认后保存；新工作流保持停用，核对无误再启用。";
    }

    private static String unsupported(IntentDecision.Goal goal) {
        return switch (goal.type()) {
            case BUSINESS_WRITE_REQUEST -> "当前对话Agent没有发送、重推、启用、删除或自动保存配置的权限。草稿请通过确认保存入口处理。";
            case WORKFLOW_DRAFT_CREATE -> workflowGuide(goal);
            default -> "当前Agent仅支持850订单按接收时间查询，最近1分钟至31天或今天，单个状态筛选；尚未开放指定历史区间、多状态或其他报文查询。";
        };
    }
}
