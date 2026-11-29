package com.yt.ai.domain.translation.service;

import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec.ElementRule;
import com.yt.ai.domain.translation.model.valobj.X12ReadableDocument;
import java.util.*;

/** P2-3 伙伴实施指南（IG）确定性版本/样本差异分析器。 */
public final class PartnerGuideDiffPolicy {

    private PartnerGuideDiffPolicy() {}

    public record RuleChange(String target, String changeType, String detail) {}

    public record DiffSummary(
            List<String> addedRequiredSegments,
            List<String> removedRequiredSegments,
            List<String> observedNewSegmentsInSample,
            List<String> missingRequiredInSample,
            List<RuleChange> ruleChanges,
            List<String> mappingActionHints) {}

    public static DiffSummary diff(
            PartnerGuideSpec baseline, PartnerGuideSpec candidate, X12ReadableDocument sampleDoc) {
        PartnerGuideSpec base = Objects.requireNonNull(baseline, "当前基线指南不能为空");
        List<String> addedSegs = new ArrayList<>();
        List<String> removedSegs = new ArrayList<>();
        List<RuleChange> ruleChanges = new ArrayList<>();
        List<String> observedNew = new ArrayList<>();
        List<String> missingRequired = new ArrayList<>();
        List<String> hints = new ArrayList<>();

        if (candidate != null) {
            Set<String> oldSegs = new LinkedHashSet<>(base.requiredSegments());
            Set<String> newSegs = new LinkedHashSet<>(candidate.requiredSegments());
            for (String s : newSegs) if (!oldSegs.contains(s)) addedSegs.add(s);
            for (String s : oldSegs) if (!newSegs.contains(s)) removedSegs.add(s);

            Map<String, ElementRule> oldRules = ruleIndex(base.elementRules());
            Map<String, ElementRule> newRules = ruleIndex(candidate.elementRules());
            for (var entry : newRules.entrySet()) {
                ElementRule prev = oldRules.get(entry.getKey());
                ElementRule next = entry.getValue();
                if (prev == null) {
                    ruleChanges.add(new RuleChange(entry.getKey(), "ADDED", describeRule(next)));
                } else if (!prev.equals(next)) {
                    ruleChanges.add(new RuleChange(
                            entry.getKey(), "MODIFIED", describeRule(prev) + " -> " + describeRule(next)));
                }
            }
            for (var entry : oldRules.entrySet()) {
                if (!newRules.containsKey(entry.getKey())) {
                    ruleChanges.add(new RuleChange(entry.getKey(), "REMOVED", describeRule(entry.getValue())));
                }
            }
        }

        if (sampleDoc != null && sampleDoc.segments() != null) {
            Set<String> baseSegs = new LinkedHashSet<>(base.requiredSegments());
            Set<String> sampleTags = new LinkedHashSet<>();
            for (var seg : sampleDoc.segments()) {
                if (seg.tag() != null && !Set.of("ISA", "GS", "ST", "SE", "GE", "IEA").contains(seg.tag())) {
                    sampleTags.add(seg.tag());
                }
            }
            for (String tag : sampleTags) {
                if (!baseSegs.contains(tag)) observedNew.add(tag);
            }
            for (String req : baseSegs) {
                if (!sampleTags.contains(req)) missingRequired.add(req);
            }
            if (sampleDoc.errors() != null) {
                for (var v : sampleDoc.errors()) {
                    String target = v.location() != null && !v.location().isBlank() ? v.location() : v.segmentTag();
                    ruleChanges.add(new RuleChange(target, "SAMPLE_VIOLATION", v.message()));
                }
            }
        }

        for (String seg : addedSegs) {
            hints.add("新增必填段 " + seg + "：建议在工作流 MAP 补充对应 XPath/字段提取与单元测试用例");
        }
        for (String seg : observedNew) {
            hints.add("样本发现未纳管段 " + seg + "：确认是否需将其纳入必填段或抽取到业务 JSON 字段");
        }
        for (RuleChange ch : ruleChanges) {
            if ("ADDED".equals(ch.changeType()) || "MODIFIED".equals(ch.changeType())) {
                hints.add("字段规则变更 " + ch.target() + "（" + ch.changeType() + "）：需核对 MAP 码表转换逻辑");
            }
        }
        return new DiffSummary(
                List.copyOf(addedSegs),
                List.copyOf(removedSegs),
                List.copyOf(observedNew),
                List.copyOf(missingRequired),
                List.copyOf(ruleChanges),
                List.copyOf(hints));
    }

    private static Map<String, ElementRule> ruleIndex(List<ElementRule> rules) {
        Map<String, ElementRule> map = new LinkedHashMap<>();
        if (rules != null) {
            for (ElementRule r : rules) {
                map.put(r.segmentTag() + String.format(Locale.ROOT, "%02d", r.position()), r);
            }
        }
        return map;
    }

    private static String describeRule(ElementRule r) {
        return "required=" + r.required()
                + (r.allowedValues().isEmpty() ? "" : ", allowed=" + String.join("|", r.allowedValues()))
                + (r.minLength() == null ? "" : ", min=" + r.minLength())
                + (r.maxLength() == null ? "" : ", max=" + r.maxLength());
    }
}
