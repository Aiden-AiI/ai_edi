package com.yt.ai.as2.intent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.domain.ai.model.IntentDecision;
import com.yt.ai.domain.ai.model.IntentType;
import com.yt.ai.domain.ai.model.AgentInputBinding;
import com.yt.ai.domain.ai.model.ToolOutcome;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.*;
import java.util.stream.Collectors;

/** Server-built goals and locked arguments. Model output cannot widen this contract. */
public final class IntentExecutionContract {
    public record Call(String goalId, String tool, JsonNode arguments,@JsonInclude(JsonInclude.Include.NON_EMPTY) List<AgentInputBinding> bindings) {
        public Call(String goalId,String tool,JsonNode arguments) { this(goalId,tool,arguments,List.of()); }
        public Call { arguments = arguments.deepCopy(); bindings=bindings==null?List.of():List.copyOf(bindings); }
        @Override public JsonNode arguments() { return arguments.deepCopy(); }
    }
    private final IntentDecision decision;
    private final List<Call> calls;
    private final String response;
    public IntentExecutionContract(IntentDecision decision, List<Call> calls, String response) {
        this.decision = decision; this.calls = List.copyOf(calls); this.response = response;
    }
    /** Goals answered as an open conversation: the model may chat, explain or use read-only tools on its own. */
    public static final Set<IntentType> CONVERSATIONAL = Set.of(IntentType.SOCIAL_CHAT, IntentType.GENERAL_EXPLAIN, IntentType.EXTERNAL_RESEARCH, IntentType.UNKNOWN);
    public boolean conversational() {
        return calls.isEmpty() && response.isBlank() && !decision.goals().isEmpty() && decision.route() == IntentDecision.Route.DIRECT
                && decision.goals().stream().allMatch(g -> CONVERSATIONAL.contains(g.type()));
    }
    public IntentDecision decision() { return decision; }
    public String response() { return response; }
    public List<Call> calls() { return calls; }
    public record Resolved(String goalId,JsonNode arguments) {}
    public static final class NotReady extends IllegalArgumentException {
        public NotReady() { super("必须先完成依赖目标，再执行当前步骤"); }
    }
    public static final class AlreadyCompleted extends IllegalArgumentException {
        public AlreadyCompleted() { super("目标已有成功证据，不能重复执行"); }
    }
    public static final class BindingUnavailable extends IllegalArgumentException {
        public BindingUnavailable() { super("前序查询未提供范围一致的唯一订单，请提供完整订单号后重新发起诊断。"); }
    }
    public static final class PlanBlocked extends IllegalArgumentException {
        public PlanBlocked() { super("该目标已失败或依赖已被阻断，不能在本轮再次执行"); }
    }
    public JsonNode validate(String name, JsonNode supplied) { return resolve(name,supplied,Set.of()).arguments(); }
    public Resolved resolve(String name,JsonNode supplied,Set<String> completed) {
        return resolve(name,supplied,completed,Map.of());
    }
    public Resolved resolve(String name,JsonNode supplied,Set<String> completed,Map<String,ToolOutcome> outcomes) {
        return resolve(name,supplied,completed,outcomes,Set.of());
    }
    public Resolved resolve(String name,JsonNode supplied,Set<String> completed,Map<String,ToolOutcome> outcomes,Set<String> disabledGoals) {
        if (!supplied.isObject()) throw new IllegalArgumentException("工具参数必须是对象");
        boolean blocked=false,alreadyCompleted=false,planBlocked=false;
        for (var call : calls) {
            if (!call.tool().equals(name)) continue;
            if(disabledGoals.contains(call.goalId())) {
                if(!call.bindings().isEmpty() || subset(supplied,call.arguments())) planBlocked=true;
                continue;
            }
            var goal=decision.goals().stream().filter(g->g.goalId().equals(call.goalId())).findFirst().orElseThrow();
            if(!call.bindings().isEmpty() && !completed.containsAll(goal.dependsOn())) { blocked=true;continue; }
            var locked = argumentsFor(call,outcomes);
            boolean matches = subset(supplied, locked);
            if (matches) {
                if(completed.contains(call.goalId())) { alreadyCompleted=true; continue; }
                if(!completed.containsAll(goal.dependsOn())) { blocked=true; continue; }
                // Omitted fields receive the accepted goal's exact values, never conversation fallbacks.
                ObjectNode args = ((ObjectNode) locked).deepCopy();
                return new Resolved(call.goalId(),args);
            }
        }
        if(planBlocked) throw new PlanBlocked();
        if(blocked) throw new NotReady();
        if(alreadyCompleted) throw new AlreadyCompleted();
        throw new IllegalArgumentException("工具或参数不符合已识别目标，不能改写伙伴、时间、单号或草稿字段");
    }
    public JsonNode argumentsFor(Call call,Map<String,ToolOutcome> outcomes) {
        ObjectNode locked=(ObjectNode)call.arguments();
        if(!call.bindings().isEmpty()) {
            var goal=decision.goals().stream().filter(g->g.goalId().equals(call.goalId())).findFirst().orElseThrow();
            if(locked.has("orderId") || call.bindings().size()!=2 || !call.bindings().stream().map(AgentInputBinding::targetField).collect(Collectors.toSet()).equals(Set.of("orderId","partner"))
                    || call.bindings().stream().anyMatch(b->!b.sourceGoalId().equals(goal.slots().path("orderFrom").asText()))) throw new BindingUnavailable();
        }
        for(var binding:call.bindings()) {
            var target=decision.goals().stream().filter(g->g.goalId().equals(call.goalId())).findFirst().orElseThrow();
            var source=calls.stream().filter(c->c.goalId().equals(binding.sourceGoalId())).findFirst().orElseThrow(BindingUnavailable::new);
            if(!call.tool().equals("search_order") || !source.tool().equals("search_orders") || !binding.sourceTool().equals(source.tool())
                    || !target.dependsOn().contains(binding.sourceGoalId()) || !binding.valueType().equals("STRING")
                    || !Map.of("orderId","/order/orderId","partner","/order/partner").getOrDefault(binding.targetField(),"").equals(binding.sourcePointer())) throw new BindingUnavailable();
            var result=outcomes.get(binding.sourceGoalId());
            if(result==null || result.status()!=ToolOutcome.Status.SUCCESS || result.data()==null) throw new BindingUnavailable();
            var data=result.data();
            if(!data.path("total").isIntegralNumber() || !data.path("total").canConvertToLong() || data.path("total").asLong()!=1
                    || !data.path("count").isIntegralNumber() || !data.path("count").canConvertToLong() || data.path("count").asLong()!=1
                    || !data.path("hasMore").isBoolean() || data.path("hasMore").asBoolean() || !data.path("window").path("page").isIntegralNumber()
                    || !data.path("window").path("page").canConvertToInt() || data.path("window").path("page").asInt(-1)!=1 || source.arguments().path("page").asInt(1)!=1) throw new BindingUnavailable();
            var window=data.path("window");
            if(!window.path("partner").isTextual() || !window.path("partner").asText().equals(source.arguments().path("partner").asText(""))
                    || !window.path("status").isTextual() || !window.path("status").asText().equals(source.arguments().path("status").asText(""))
                    || (source.arguments().has("queryStart") && (!window.path("start").isIntegralNumber() || window.path("start").asLong()!=source.arguments().path("queryStart").asLong()))
                    || (source.arguments().has("queryEnd") && (!window.path("end").isIntegralNumber() || window.path("end").asLong()!=source.arguments().path("queryEnd").asLong()))) throw new BindingUnavailable();
            var value=data.at(binding.sourcePointer());
            if(!value.isTextual() || value.asText().isBlank() || value.asText().length()>128 || value.asText().contains("REDACTED]")) throw new BindingUnavailable();
            if(binding.targetField().equals("partner")) {
                String accepted=call.arguments().path("partner").asText("");
                String sourceScope=source.arguments().path("partner").asText("");
                if((!accepted.isBlank() && !accepted.equals(value.asText())) || (!sourceScope.isBlank() && !sourceScope.equals(value.asText()))) throw new BindingUnavailable();
            }
            locked.set(binding.targetField(),value.deepCopy());
        }
        return locked;
    }
    private static boolean subset(JsonNode supplied, JsonNode locked) {
        if (!supplied.isObject() || !locked.isObject()) return supplied.equals(locked);
        var fields = supplied.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            if (!locked.has(field.getKey()) || !subset(field.getValue(),locked.get(field.getKey()))) return false;
        }
        return true;
    }
    public Set<String> completedGoals(String tool, JsonNode args) {
        var ids = new HashSet<String>();
        for (var call : calls) if (call.tool().equals(tool) && call.arguments().equals(args)) ids.add(call.goalId());
        return ids;
    }
    public Set<String> requiredGoals() {
        var ids = new HashSet<String>();
        calls.forEach(call -> ids.add(call.goalId()));
        return ids;
    }
}
