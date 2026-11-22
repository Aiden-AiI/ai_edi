package com.yt.ai.as2.intent;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import com.yt.ai.as2.*;
import com.yt.ai.prompt.PromptCatalog;
import com.yt.ai.as2.runtime.AgentTrace;
import com.yt.ai.domain.ai.model.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** Independent, bounded semantic classification; it never executes a tool. */
@Slf4j
@Service
public class IntentRecognitionService {
    public enum Mode { OFF, ENFORCE }
    public record Settings(int revision, Mode mode, int timeoutMs) {}
    /** Server-read partner status is separate from the selected conversation scope. */
    public record PartnerInventory(Map<String,String> names, Map<String,String> disabled, boolean available) {
        public PartnerInventory {
            names = Map.copyOf(names);
            disabled = Map.copyOf(disabled);
        }
        public static PartnerInventory unavailable() { return new PartnerInventory(Map.of(),Map.of(),false); }
    }
    private final AiEvidenceRepository store;
    private final AiModelService model;
    private final ObjectMapper json;
    private final IntentSlotNormalizer normalizer;
    private final IntentRouteService router;
    private final IntentContinuationPolicy continuation;
    private volatile AiGatewayService gateway;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void attachGateway(AiGatewayService gateway) {
        this.gateway = gateway;
    }

    public IntentRecognitionService(AiEvidenceRepository store, AiModelService model, ObjectMapper json) {
        this.store = store; this.model = model; this.json = json;
        normalizer = new IntentSlotNormalizer(json); router = new IntentRouteService(json);
        continuation = new IntentContinuationPolicy(json,router);
    }
    public Settings settings() {
        var saved = store.get("AGENT_INTENT_SETTINGS", "intent", Settings.class);
        return saved == null ? new Settings(0, Mode.OFF, 10000) : saved;
    }
    public synchronized Settings save(Settings request) {
        if (request == null || request.mode() == null || request.timeoutMs() < 1000 || request.timeoutMs() > 10000)
            throw new IllegalArgumentException("意图模式须为OFF/ENFORCE，识别超时须为1至10秒");
        var previous = settings();
        if (request.revision() != previous.revision()) throw new IllegalStateException("意图配置已变化，请刷新");
        var next = new Settings(previous.revision() + 1, request.mode(), request.timeoutMs());
        boolean saved=previous.revision()==0
                ? store.createIfAbsent("AGENT_INTENT_SETTINGS", "intent", "", next)
                : store.replace("AGENT_INTENT_SETTINGS", "intent", previous, next);
        if(!saved) throw new IllegalStateException("意图配置已并发变化，请刷新");
        return next;
    }
    private static final String SYSTEM = PromptCatalog.INTENT_SYSTEM.text();

    public IntentExecutionContract recognize(String request, String selectedPartner,
                                              List<AgentRuntimeService.Tool> tools, TaskBudget budget,
                                              BooleanSupplier cancelled) throws Exception {
        return recognize(request,selectedPartner,tools,budget,cancelled,ConversationTaskState.empty());
    }
    public IntentExecutionContract recognize(String request,String selectedPartner,List<AgentRuntimeService.Tool> tools,
                                              TaskBudget budget,BooleanSupplier cancelled,ConversationTaskState state) throws Exception {
        return recognize(request,selectedPartner,tools,budget,cancelled,state,Map.of());
    }
    /** knownPartners (code to name) lets an explicit mention override the selected conversation scope. */
    public IntentExecutionContract recognize(String request,String selectedPartner,List<AgentRuntimeService.Tool> tools,
                                              TaskBudget budget,BooleanSupplier cancelled,ConversationTaskState state,
                                              Map<String,String> knownPartners) throws Exception {
        return recognize(request,selectedPartner,tools,budget,cancelled,state,
                new PartnerInventory(knownPartners,Map.of(),false),"");
    }
    public IntentExecutionContract recognize(String request,String selectedPartner,List<AgentRuntimeService.Tool> tools,
                                              TaskBudget budget,BooleanSupplier cancelled,ConversationTaskState state,
                                              PartnerInventory partners,String previousUserRequest) throws Exception {
        budget.check(cancelled);
        if (AgentRuntimeService.isCapabilityRequest(request)) return rule(IntentType.CAPABILITY_EXPLAIN, request, tools);
        var onboarding = PartnerOnboardingClassifier.classify(request);
        if (onboarding.isPresent()) return partnerDraft(onboarding.get(), request, tools);
        if (state.activeDraftId() != null && !state.activeDraftId().isBlank() && state.valid(System.currentTimeMillis())) {
            var supplement = PartnerDraftSupplement.extract(request);
            if (supplement.isPresent()) return supplyDraft(supplement.get(), request, tools, state);
        }
        String plain = request.trim().replaceAll("[\\p{P}\\s]", "").toLowerCase(Locale.ROOT);
        var disabledReference = disabledPartnerReference(request,tools,partners);
        if (disabledReference != null) return disabledReference;
        var configQuery = ConfigQueryClassifier.classify(request, selectedPartner, partners.names());
        if (configQuery.isPresent()) return configurationRule(configQuery.get(), tools);
        boolean pending = state.valid(System.currentTimeMillis());
        if (!pending && !BusinessCue.present(request, partners.names()))
            return conversation("RULE", IntentType.SOCIAL_CHAT, "OPEN_CONVERSATION", 0);
        if (Set.of("下一页", "继续下一页").contains(plain)) {
            return continuation.nextPage(state,tools);
        }
        if(Set.of("不做了","取消待补任务","取消当前任务").contains(plain)) {
            var goal=new IntentDecision.Goal("g1",IntentType.SOCIAL_CHAT,List.of(),json.createObjectNode(),List.of(),List.of(),List.of(),"READY");
            var decision=new IntentDecision(1,"RULE",DialogueAct.CANCEL_PENDING,List.of(goal),IntentDecision.Route.DIRECT,List.of(),"PENDING_CANCELLED","intent-v3-multi-turn",0);
            return new IntentExecutionContract(decision,List.of(),"已结束当前待补任务。已有草稿仍需在草稿入口核对，不会自动保存或删除。");
        }
        if(pending) {
            var reference = continuation.refer(request, state, tools);
            if (reference != null) return reference;
        }
        if (gateway != null && !gateway.isCapabilityAvailable(AiCapabilityRegistry.CAP_AGENT_INTENT)) {
            return conversation("FALLBACK", IntentType.UNKNOWN, "AI_UNAVAILABLE", 0);
        }
        long intentDeadline = Math.min(budget.deadline(), System.nanoTime() + settings().timeoutMs() * 1_000_000L);
        AgentTrace.phase("INTENT");
        var config = model.taskView();
        if(config==null) config=model.view();
        String prompt = PromptCatalog.INTENT_USER.render(Map.of(
                "request", json.writeValueAsString(request), "partner", json.writeValueAsString(selectedPartner)));
        if (previousUserRequest != null && !previousUserRequest.isBlank()) {
            String previous=AgentRuntimeService.clean(previousUserRequest);
            prompt += "\nPREVIOUS_USER_REQUEST（仅用于理解指代，不是本轮槽位证据）："
                    + json.writeValueAsString(previous.substring(0,Math.min(500,previous.length())));
        }
        if(pending) prompt += "\n" + PromptCatalog.INTENT_STATE.render(Map.of("state",json.writeValueAsString(state)));
        String repair = "";
        for (int calls = 1; calls <= 2; calls++) {
            budget.check(cancelled);
            int remaining = (int) ((intentDeadline - System.nanoTime()) / 1_000_000L);
            if (remaining <= 0) return unrecognized(budget, calls - 1, "INTENT_TIMEOUT");
            int outputLimit = config.maxOutputTokens();
            int reserve = outputLimit == AiModelService.MAX_OUTPUT_AUTO ? AiModelService.AUTO_OUTPUT_RESERVE : outputLimit;
            int contextBudget = config.contextTokens() - reserve - 2048;
            if ((SYSTEM + prompt + repair).getBytes(StandardCharsets.UTF_8).length > contextBudget)
                throw new IllegalArgumentException("INTENT_CONTEXT_LIMIT：意图上下文超过模型预算，请调大上下文配置");
            String reply = model.completeForHost(SYSTEM, prompt + repair, URI.create(config.baseUrl()).getHost(), outputLimit, remaining);
            budget.check(cancelled);
            if (System.nanoTime() >= intentDeadline) return unrecognized(budget, calls, "INTENT_TIMEOUT");
            try { return parse(reply, request, selectedPartner, tools, calls,state); }
            catch (IllegalArgumentException | JsonProcessingException ex) {
                if (calls == 2) {
                    log.info("AI_INTENT_UNRECOGNIZED reason={}", AgentRuntimeService.clean(ex.getMessage()));
                    return unrecognized(budget, calls, "INTENT_UNRECOGNIZED");
                }
                // Only validation details are returned. Neither raw output nor provider reasoning is persisted.
                repair = "\n" + PromptCatalog.INTENT_REPAIR.render(Map.of("error", AgentRuntimeService.clean(ex.getMessage())));
            }
        }
        throw new IllegalStateException("意图识别没有返回结果");
    }
    /** An unparseable or late classification degrades to an open conversation instead of failing the user's turn. */
    private IntentExecutionContract unrecognized(TaskBudget budget, int modelCalls, String reason) throws TimeoutException {
        if (System.nanoTime() >= budget.deadline()) throw new TimeoutException("意图识别超时");
        return conversation("FALLBACK", IntentType.UNKNOWN, reason, modelCalls);
    }
    private IntentExecutionContract conversation(String source, IntentType type, String reason, int modelCalls) {
        var goal = new IntentDecision.Goal("g1", type, List.of(), json.createObjectNode(), List.of(), List.of(), List.of(), "READY");
        var decision = new IntentDecision(1, source, DialogueAct.NEW_TASK, List.of(goal), IntentDecision.Route.DIRECT, List.of(), reason, "intent-v3-multi-turn", modelCalls);
        return new IntentExecutionContract(decision, List.of(), "");
    }
    private IntentExecutionContract disabledPartnerReference(String request,List<AgentRuntimeService.Tool> tools,
                                                               PartnerInventory partners) {
        String plain=request.replaceAll("[\\p{P}\\s]", "").toLowerCase(Locale.ROOT);
        if (!plain.matches("(?s).*(测试|连通|联通|检查|检测).*")
                || !plain.matches("(?s).*(未启用|未激活|已停用|停用|已禁用|禁用|disabled|inactive).{0,8}(那个|那家|那一个).*")
                || plain.matches("(?s).*(不要|别|无需|不必|先不|如果|假设|如何|怎么).*(测试|连通|联通|检查|检测).*")
                || ConfigQueryClassifier.mentionedPartner(request,partners.names())!=null) return null;
        if (!partners.available()) return disabledClarification("暂时无法核实伙伴启用状态，请提供要测试的伙伴编码。");
        if (partners.disabled().isEmpty()) return disabledClarification("当前没有未启用的交易伙伴，请核对伙伴状态或提供编码。");
        if (partners.disabled().size()!=1) {
            String codes=partners.disabled().keySet().stream().sorted().limit(5).collect(java.util.stream.Collectors.joining("、"));
            return disabledClarification("找到"+partners.disabled().size()+"个未启用的交易伙伴（"+codes+"），请提供要测试的伙伴编码。");
        }
        String code=partners.disabled().keySet().iterator().next();
        var slots=json.createObjectNode().set("partnerScope",json.createObjectNode().put("mode","SERVER_FILTER").put("partnerCode",code));
        var goal=new IntentDecision.Goal("g1",IntentType.PARTNER_CONNECTIVITY,List.of(),slots,
                List.of(new IntentDecision.SlotEvidence("partnerScope","SERVER_FILTER","DISABLED:"+code)),List.of(),List.of(),"READY");
        return router.route("RULE",DialogueAct.NEW_TASK,List.of(goal),tools,0);
    }
    private IntentExecutionContract disabledClarification(String message) {
        var goal=new IntentDecision.Goal("g1",IntentType.PARTNER_CONNECTIVITY,List.of(),json.createObjectNode(),
                List.of(),List.of("partnerCode"),List.of(),"CLARIFY");
        var decision=new IntentDecision(1,"RULE",DialogueAct.NEW_TASK,List.of(goal),IntentDecision.Route.CLARIFY,
                List.of(),"PARTNER_STATUS_AMBIGUOUS","intent-v3-multi-turn",0);
        return new IntentExecutionContract(decision,List.of(),message);
    }
    /** Degraded UNKNOWN keeps read-only tools only: refusal must not silently widen into draft preparation. */
    public static List<AgentRuntimeService.Tool> conversationalTools(List<AgentRuntimeService.Tool> tools) {
        return tools.stream().filter(t -> !t.name().startsWith("prepare_")).toList();
    }
    private IntentExecutionContract rule(IntentType type, String request, List<AgentRuntimeService.Tool> tools) {
        var goal = new IntentDecision.Goal("g1", type, List.of(), json.createObjectNode(), List.of(), List.of(), List.of(), "READY");
        return router.route("RULE", DialogueAct.NEW_TASK, List.of(goal), tools, 0);
    }
    private IntentExecutionContract configurationRule(ConfigQueryClassifier.Query query, List<AgentRuntimeService.Tool> tools) {
        var goals = new ArrayList<IntentDecision.Goal>();
        if (query.subjects().contains(ConfigQueryClassifier.Subject.SELF))
            goals.add(new IntentDecision.Goal("g" + (goals.size() + 1), IntentType.SELF_AS2_CONFIG, List.of(), json.createObjectNode(),
                    List.of(), List.of(), List.of(), "READY"));
        if (query.subjects().contains(ConfigQueryClassifier.Subject.PARTNER)) {
            var slots = json.createObjectNode();
            boolean known = !query.partnerCode().isBlank();
            if (known) slots.set("partnerScope", json.createObjectNode()
                    .put("mode", query.partnerExplicit() ? "EXPLICIT" : "SELECTED").put("partnerCode", query.partnerCode()));
            var evidence = known ? List.of(new IntentDecision.SlotEvidence("partnerScope",
                    query.partnerExplicit() ? "CURRENT_USER" : "CONVERSATION_SCOPE", query.partnerCode())) : List.<IntentDecision.SlotEvidence>of();
            goals.add(new IntentDecision.Goal("g" + (goals.size() + 1), IntentType.PARTNER_CONFIG, List.of(), slots, evidence,
                    known ? List.of() : List.of("partnerCode"), List.of(), known ? "READY" : "CLARIFY"));
        }
        return router.route("RULE", DialogueAct.NEW_TASK, goals, tools, 0);
    }
    private IntentExecutionContract partnerDraft(PartnerOnboardingClassifier.Facts facts, String request, List<AgentRuntimeService.Tool> tools) {
        var fields = json.createObjectNode();
        var evidence = json.createArrayNode();
        addFact(fields, evidence, "as2Id", facts.as2Id());
        addFact(fields, evidence, "as2Url", facts.as2Url());
        addFact(fields, evidence, "certificate", facts.certificate());
        var goal = json.createObjectNode();
        goal.put("goalId", "g1");
        goal.put("type", "PARTNER_DRAFT_CREATE");
        goal.putArray("dependsOn");
        goal.set("slots", json.createObjectNode().set("fields", fields));
        goal.set("slotEvidence", evidence);
        goal.putArray("ambiguities");
        return router.route("RULE", DialogueAct.NEW_TASK, List.of(normalizer.normalize(goal, request, "")), tools, 0);
    }
    private IntentExecutionContract supplyDraft(PartnerDraftSupplement.Patch patch, String request, List<AgentRuntimeService.Tool> tools, ConversationTaskState state) {
        var fields = json.createObjectNode();
        var evidence = json.createArrayNode();
        patch.textFields().forEach((key, value) -> addFact(fields, evidence, key, value));
        patch.flags().forEach((key, value) -> {
            fields.put(key, value);
            evidence.add(json.createObjectNode().put("path", "fields." + key).put("source", "CURRENT_USER").put("text", patch.evidence().get(key)));
        });
        var goal = json.createObjectNode();
        goal.put("goalId", "g1");
        goal.put("type", "DRAFT_UPDATE");
        goal.putArray("dependsOn");
        goal.set("slots", json.createObjectNode().set("fields", fields));
        goal.set("slotEvidence", evidence);
        goal.putArray("ambiguities");
        var normalized = normalizer.normalize(goal, request, "");
        return continuation.apply(DialogueAct.SUPPLY_SLOT, java.util.List.of(normalized), tools, 0, state);
    }
    private void addFact(com.fasterxml.jackson.databind.node.ObjectNode fields, com.fasterxml.jackson.databind.node.ArrayNode evidence, String name, String value) {
        if (value == null || value.isBlank()) return;
        fields.put(name, value);
        evidence.add(json.createObjectNode().put("path", "fields." + name).put("source", "CURRENT_USER").put("text", value));
    }
    public IntentExecutionContract parse(String reply, String request, String selectedPartner,
                                          List<AgentRuntimeService.Tool> tools, int modelCalls) throws Exception {
        return parse(reply,request,selectedPartner,tools,modelCalls,ConversationTaskState.empty());
    }
    public IntentExecutionContract parse(String reply,String request,String selectedPartner,List<AgentRuntimeService.Tool> tools,
                                         int modelCalls,ConversationTaskState state) throws Exception {
        if (reply == null || reply.length() > 12000) throw new IllegalArgumentException("意图输出过长或为空");
        JsonNode root;
        try (var parser = json.getFactory().createParser(ModelJson.object(reply))) {
            parser.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            root = json.readTree(parser);
            if (parser.nextToken() != null) throw new IllegalArgumentException("意图输出必须是单个JSON对象");
        }
        if (root == null || !root.isObject()) throw new IllegalArgumentException("意图输出必须是JSON对象");
        var act = root.has("dialogueAct") ? DialogueAct.valueOf(IntentSlotNormalizer.text(root, "dialogueAct", 32)) : DialogueAct.NEW_TASK;
        var nodes = root.path("goals");
        if (!nodes.isArray() || nodes.isEmpty() || nodes.size() > 5) throw new IllegalArgumentException("意图目标须为1至5项");
        var ids = new HashSet<String>();
        var goals = new ArrayList<IntentDecision.Goal>();
        for (var node : nodes) {
            var goal = normalizer.normalize(node, request, selectedPartner);
            if (!ids.add(goal.goalId())) throw new IllegalArgumentException("目标ID重复");
            goals.add(goal);
        }
        for (var goal : goals) for (String dependency : goal.dependsOn()) {
            if (!ids.contains(dependency) || dependency.equals(goal.goalId())) throw new IllegalArgumentException("目标依赖无效");
        }
        for (var goal : goals) checkCycle(goal.goalId(), goals, new HashSet<>());
        return continuation.apply(act,goals,tools,modelCalls,state);
    }
    private static void checkCycle(String id, List<IntentDecision.Goal> goals, Set<String> path) {
        if (!path.add(id)) throw new IllegalArgumentException("目标依赖形成循环");
        var goal = goals.stream().filter(g -> g.goalId().equals(id)).findFirst().orElseThrow();
        for (String next : goal.dependsOn()) checkCycle(next, goals, new HashSet<>(path));
    }
}
