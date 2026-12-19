package com.yt.ai.as2;
import com.yt.ai.as2.runtime.AgentTrace;
import com.yt.ai.prompt.PromptCatalog;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.yt.ai.api.response.Response;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import com.yt.ai.domain.translation.service.Order850Translator;
import com.yt.ai.governance.DataGovernanceService;
import com.yt.ai.ops.OpsForbiddenException;
import java.net.URI;
import java.util.*;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/admin/as2/partners/{code}/order850/workflow/mapping")
public class MappingAiController {

    private final Order850Runtime orders;

    private final ObjectMapper json;

    private final AiModelService models;

    public MappingAiController(Order850Runtime orders, ObjectMapper json, AiModelService models) {
        this.orders = orders;
        this.json = json;
        this.models = models;
    }

    static String resolveUrl(String explicit, String base, String path) {
        if (explicit != null && !explicit.isBlank())
            return checkedUrl(explicit);
        String b = Objects.toString(base, "").strip().replaceAll("/+$", "");
        String p = Objects.toString(path, "/v1/chat/completions").strip();
        if (!p.startsWith("/") || p.contains("?") || p.contains("#") || p.contains(".."))
            throw new IllegalArgumentException("AI completions-path无效");
        if (b.endsWith("/v1") && p.startsWith("/v1/"))
            p = p.substring(3);
        return checkedUrl(b + p);
    }

    private static String checkedUrl(String url) {
        var u = URI.create(url);
        String host = u.getHost();
        boolean loopbackHttp = "http".equalsIgnoreCase(u.getScheme())
                && ("127.0.0.1".equals(host) || "[::1]".equals(host) || "::1".equals(host));
        if (!("https".equalsIgnoreCase(u.getScheme()) || loopbackHttp)
                || host == null || u.getUserInfo() != null || u.getQuery() != null || u.getFragment() != null)
            throw new IllegalArgumentException("AI服务地址须为不含账号、查询参数或片段的HTTPS地址；仅本机回环地址可使用HTTP");
        return url;
    }

    private volatile AiGatewayService gateway;
    private volatile DataGovernanceService dataGovernance;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void attachGateway(AiGatewayService gateway) {
        this.gateway = gateway;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void attachDataGovernance(DataGovernanceService dataGovernance) {
        this.dataGovernance = dataGovernance;
    }

    @GetMapping("/ai-status")
    public Response<Map<String, Object>> status(@PathVariable String code) throws Exception {
        orders.mapConfiguration(code);
        var c = models.view();
        boolean configured = c.enabled() && (c.keyConfigured() || AiModelService.isLoopbackHttpUrl(c.baseUrl()));
        boolean available = gateway == null ? configured : gateway.isCapabilityAvailable(AiCapabilityRegistry.CAP_MAPPING_DRAFT);
        return new Response<>("0000", "成功", Map.of("configured", configured, "available", available, "model", c.model()));
    }

    public record Request(String instruction, OrderMappingEngine.Config draft) {
    }

    private static final String SYSTEM = PromptCatalog.MAPPING_SYSTEM.text();

    private OrderMappingEngine.Config readDraft(String content, int revision) throws Exception {
        try {
            content = content.strip();
            if (content.startsWith("```"))
                content = content.replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "");
            var result = json.readValue(content, OrderMappingEngine.Config.class);
            result = new OrderMappingEngine.Config(revision, result.rules(), result.template(), result.detailPath(), null, null, null, result.sourceLoop(), result.outputFormat(), null);
            OrderMappingEngine.validate(result);
            return result;
        } catch (Exception e) {
            throw new IllegalArgumentException("AI生成的映射未通过规则校验，请补充字段来源或目标JSON说明后重试");
        }
    }

    @PostMapping("/ai-draft")
    public Response<OrderMappingEngine.Config> draft(@PathVariable String code, @RequestBody Request request) throws Exception {
        orders.mapConfiguration(code);
        OrderMappingEngine.validate(request.draft());
        instruction(request.instruction());
        String prompt = PromptCatalog.MAPPING_EDIT.render(Map.of(
                "draft", json.writeValueAsString(request.draft()), "instruction", request.instruction()));
        String answer;
        if (gateway != null) {
            if (!gateway.isCapabilityAvailable(AiCapabilityRegistry.CAP_MAPPING_DRAFT)) {
                throw new IllegalStateException("AI 映射生成当前不可用（已切换规则模式），请在可视化 MAP 编辑器手工修改映射规则");
            }
            answer = gateway.invoke(new AiGatewayService.GatewayRequest(
                            AiCapabilityRegistry.CAP_MAPPING_DRAFT, "MAPPING", SYSTEM, prompt))
                    .map(AiGatewayService.GatewayReply::content)
                    .orElseThrow(() -> new IllegalStateException("AI 服务暂不可用，请使用可视化 MAP 编辑器手工配置或稍后重试"));
        } else {
            try (var role = AgentTrace.scopedPhase("MAPPING")) {
                answer = models.complete(SYSTEM, prompt);
            }
        }
        return new Response<>("0000", "草稿已生成", keepTemplates(readDraft(answer, request.draft().revision()), request.draft()));
    }

    private static OrderMappingEngine.Config keepTemplates(OrderMappingEngine.Config c, OrderMappingEngine.Config old) {
        return new OrderMappingEngine.Config(c.revision(), c.rules(), c.template(), c.detailPath(), old.sourceTemplate(), old.sourceName(), old.targetName(), c.sourceLoop() == null ? old.sourceLoop() : c.sourceLoop(), old.outputFormat(), old.targetXmlTemplate());
    }

    public record SampleResult(OrderMappingEngine.Config draft, Order850Runtime.MappingPreview preview, List<String> differences, List<String> notes, boolean matchesTarget) {
    }

    @PostMapping(value = "/ai-from-sample", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Response<SampleResult> fromSample(@PathVariable String code, @RequestParam MultipartFile file, @RequestParam String targetJson, @RequestParam(defaultValue = "") String instruction, @RequestParam int revision) throws Exception {
        if (file.getSize() < 1 || file.getSize() > 256 * 1024)
            throw new IllegalArgumentException("AI样本需为完整XML或850 X12文本，最大256KiB");
        if (targetJson.length() > 65536)
            throw new IllegalArgumentException("目标JSON最大64KiB");
        instruction(instruction);
        var old = orders.mapConfiguration(code);
        if (old.revision() != revision)
            throw new IllegalStateException("映射版本已更新，请刷新再生成");
        JsonNode target;
        try {
            target = json.readTree(targetJson);
        } catch (Exception e) {
            throw new IllegalArgumentException("目标JSON格式无效");
        }
        JsonNode prototype = target != null && target.isArray() ? target.path(0) : target;
        if (prototype == null || !prototype.isObject())
            throw new IllegalArgumentException("目标JSON须为单张订单对象或非空订单数组");
        var sample = orders.aiMappingSample(code, file.getBytes());
        String sourceXml = Objects.toString(sample.sourceXml(), "");
        String currentJson = Objects.toString(sample.currentJson(), "");
        String effectiveTargetJson = targetJson;
        String prototypeText = prototype.toString();
        String safeInstruction = instruction;
        if (dataGovernance != null) {
            if (!dataGovernance.currentPolicy().allowRawPayloadToAi()) {
                throw new OpsForbiddenException("当前数据治理策略禁止向 AI 发送原始报文样本，请先脱敏或在系统治理 → 数据治理策略中开启允许原文外发");
            }
            sourceXml = dataGovernance.sanitizeText(sourceXml);
            currentJson = dataGovernance.sanitizeText(currentJson);
            effectiveTargetJson = dataGovernance.sanitizeText(targetJson);
            prototypeText = dataGovernance.sanitizeText(prototypeText);
            safeInstruction = dataGovernance.sanitizeText(safeInstruction);
        }
        String prompt = PromptCatalog.MAPPING_SAMPLE.render(Map.of(
                "sourceXml", sourceXml, "currentJson", currentJson,
                "targetJson", effectiveTargetJson, "prototype", prototypeText, "instruction", safeInstruction));
        String answer;
        if (gateway != null) {
            if (!gateway.isCapabilityAvailable(AiCapabilityRegistry.CAP_MAPPING_DRAFT)) {
                throw new IllegalStateException("AI 样本生成映射当前不可用（已切换规则模式），请使用可视化 MAP 编辑器手工配置");
            }
            answer = gateway.invoke(new AiGatewayService.GatewayRequest(
                            AiCapabilityRegistry.CAP_MAPPING_DRAFT, "MAPPING", SYSTEM, prompt))
                    .map(AiGatewayService.GatewayReply::content)
                    .orElseThrow(() -> new IllegalStateException("AI 服务暂不可用，请使用可视化 MAP 编辑器手工配置或稍后重试"));
        } else {
            try (var role = AgentTrace.scopedPhase("MAPPING")) {
                answer = models.complete(SYSTEM, prompt);
            }
        }
        var generated = readDraft(answer, old.revision());
        // The user's template, rather than the model's rewritten schema, defines the output contract.
        var config = new OrderMappingEngine.Config(old.revision(), generated.rules(), neutral(prototype), generated.detailPath(), null, file.getOriginalFilename(), "AI目标.json", generated.sourceLoop(), "JSON", null);
        OrderMappingEngine.validate(config);
        validateCoverage(prototype, "", config);
        var preview = orders.previewMap(code, file.getBytes(), config);
        JsonNode actual = json.valueToTree(preview.orders().stream().map(Order850Translator.Order::json).toList());
        var differences = new ArrayList<String>();
        compare(target.isArray() ? target : json.createArrayNode().add(target), actual, "$", differences);
        var notes = new ArrayList<String>();
        notes.add("订单号、SKU、日期和地址等动态字段需用更多样本核对，单份样本不能证明所有业务分支。");
        for (var rule : config.rules()) if (Set.of("CONSTANT", "LITERAL").contains(rule.transform()))
            notes.add("固定值：" + rule.scope() + "." + rule.target() + " ← " + Objects.toString(rule.value(), ""));
        return new Response<>("0000", "已生成并执行校验，尚未保存", new SampleResult(new OrderMappingEngine.Config(config.revision(), config.rules(), config.template(), config.detailPath(), preview.sourceXml(), config.sourceName(), config.targetName(), config.sourceLoop(), config.outputFormat(), config.targetXmlTemplate()), preview, List.copyOf(differences), List.copyOf(notes), differences.isEmpty()));
    }

    // Sample values define shape/types, never implicit production constants.
    static JsonNode neutral(JsonNode n) {
        if (n.isObject()) {
            var out = new ObjectMapper().createObjectNode();
            n.fields().forEachRemaining(e -> out.set(e.getKey(), neutral(e.getValue())));
            return out;
        }
        if (n.isArray()) {
            var out = new ObjectMapper().createArrayNode();
            n.forEach(v -> out.add(neutral(v)));
            return out;
        }
        if (n.isNumber())
            return IntNode.valueOf(0);
        if (n.isBoolean())
            return BooleanNode.FALSE;
        return n.isNull() ? n : TextNode.valueOf("");
    }

    static void validateCoverage(JsonNode n, String path, OrderMappingEngine.Config c) {
        if (path.equals(c.detailPath())) {
            var item = n.isArray() ? n.path(0) : n;
            coverageLeaves(item, "", c, "DETAIL");
        } else if (n.isObject()) {
            var fields = n.fields();
            while (fields.hasNext()) {
                var e = fields.next();
                validateCoverage(e.getValue(), path.isEmpty() ? e.getKey() : path + "." + e.getKey(), c);
            }
        } else
            coverageLeaves(n, path, c, "ORDER");
    }

    private static void coverageLeaves(JsonNode n, String path, OrderMappingEngine.Config c, String scope) {
        if (n.isObject()) {
            var fields = n.fields();
            while (fields.hasNext()) {
                var e = fields.next();
                coverageLeaves(e.getValue(), path.isEmpty() ? e.getKey() : path + "." + e.getKey(), c, scope);
            }
            return;
        }
        if (n.isArray() && !n.isEmpty())
            throw new IllegalArgumentException("该目标数组需要配置商品循环路径：" + path);
        if (n.isValueNode() && c.rules().stream().noneMatch(rule -> scope.equals(rule.scope()) && path.equals(rule.target())))
            throw new IllegalArgumentException("AI遗漏目标字段规则：" + scope + "." + path + "，请补充来源或固定值说明后重试");
    }

    static void compare(JsonNode expected, JsonNode actual, String path, List<String> out) {
        if (out.size() >= 100)
            return;
        if (expected.isObject() && actual.isObject()) {
            expected.fields().forEachRemaining(e -> {
                if (!actual.has(e.getKey()))
                    out.add(path + "." + e.getKey() + "：输出缺少字段");
                else
                    compare(e.getValue(), actual.get(e.getKey()), path + "." + e.getKey(), out);
            });
            actual.fieldNames().forEachRemaining(k -> {
                if (!expected.has(k) && out.size() < 100)
                    out.add(path + "." + k + "：输出存在额外字段");
            });
        } else if (expected.isArray() && actual.isArray()) {
            if (expected.size() != actual.size())
                out.add(path + "：数组数量不一致，目标" + expected.size() + "、实际" + actual.size());
            for (int i = 0; i < Math.min(expected.size(), actual.size()); i++) compare(expected.get(i), actual.get(i), path + "[" + i + "]", out);
        } else if (expected.isNumber() && actual.isNumber()) {
            if (expected.decimalValue().compareTo(actual.decimalValue()) != 0)
                out.add(path + "：数值不一致");
        } else if (!expected.equals(actual))
            out.add(path + "：值或类型不一致（目标" + expected.getNodeType() + "，实际" + actual.getNodeType() + "）");
    }

    private static void instruction(String text) {
        if (text == null || text.length() > 4000)
            throw new IllegalArgumentException("修改要求最多4000字");
    }
}
