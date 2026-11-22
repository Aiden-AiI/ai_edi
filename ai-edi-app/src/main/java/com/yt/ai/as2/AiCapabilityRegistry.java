package com.yt.ai.as2;

import com.yt.ai.config.AiGovernanceSettings;
import com.yt.ai.domain.ai.model.AiCapabilitySpec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * AI 能力注册表。
 *
 * <p>工程硬约束：任何接入系统的 AI 能力必须明确声明确定性兜底与校验闸门，
 * 缺失任意一项将在应用启动期 fail-closed 抛出异常。
 */
@Component
public class AiCapabilityRegistry {

    public static final String CAP_INCIDENT_ANALYSIS = "ai.incident.analysis";
    public static final String CAP_ACTIVITY_ANALYSIS = "ai.workbench.activity";
    public static final String CAP_AGENT_CHAT = "ai.agent.chat";
    public static final String CAP_AGENT_INTENT = "ai.agent.intent";
    public static final String CAP_MAPPING_DRAFT = "ai.mapping.draft";

    private final AiGovernanceSettings settings;
    private final Map<String, AiCapabilitySpec> specs = new LinkedHashMap<>();

    @Autowired
    public AiCapabilityRegistry(AiGovernanceSettings settings) {
        this.settings = settings;
        registerDefaults();
    }

    public AiCapabilityRegistry() {
        this(new AiGovernanceSettings());
    }

    private void registerDefaults() {
        register(new AiCapabilitySpec(
                CAP_INCIDENT_ANALYSIS,
                "异常摘要分析",
                "incidentAnalysis",
                "规则分类与本地错误码处置手册（Order850/AS2/X12 状态核对）",
                "白名单脱敏模板，只读输出，不触发业务重发",
                true));
        register(new AiCapabilitySpec(
                CAP_ACTIVITY_ANALYSIS,
                "近期收发与重复分析",
                "activityAnalysis",
                "全量数据库时间窗聚合、三层重复分组统计与证据链接",
                "数字由 SQL 聚合产生，AI 报告标注抽样边界与证据 ID",
                true));
        register(new AiCapabilitySpec(
                CAP_AGENT_CHAT,
                "AI 对话助手",
                "agentChat",
                "运行概览、订单同步、报文记录、交易伙伴手工管理台",
                "受控 JSON 工具契约，伙伴/工作流均生成草稿由人确认应用",
                false));
        register(new AiCapabilitySpec(
                CAP_AGENT_INTENT,
                "对话意图识别",
                "intentRecognition",
                "规则分类器与开放只读问答回落（fail-open）",
                "槽位证据引用核验，模型不可用自动跳过",
                true));
        register(new AiCapabilitySpec(
                CAP_MAPPING_DRAFT,
                "映射草案生成",
                "mappingDraft",
                "可视化 MAP 编辑器与手工字段映射规则维护",
                "OrderMappingEngine 规则校验 + 样例预览与目标 JSON 逐字段比对",
                false));
    }

    public final synchronized void register(AiCapabilitySpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("AI能力契约不能为空");
        }
        specs.put(spec.id(), spec);
    }

    public synchronized Optional<AiCapabilitySpec> find(String id) {
        return Optional.ofNullable(specs.get(id));
    }

    public synchronized List<AiCapabilitySpec> all() {
        return List.copyOf(specs.values());
    }

    public boolean isEnabled(String capabilityId) {
        AiCapabilitySpec spec = find(capabilityId).orElse(null);
        return spec != null && settings.capabilityEnabled(spec.featureFlag());
    }
}
