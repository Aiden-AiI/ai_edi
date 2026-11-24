package com.yt.ai.domain.translation.model.valobj;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 伙伴级 X12 实施指南规范（Implementation Guide）。
 * 支持按交易集与方向配置必填段集合、元素码表/长度约束及违规处置动作（REJECT / WARN）。
 */
public record PartnerGuideSpec(
        String orgId,
        String partnerCode,
        String docType,
        String direction,
        int version,
        boolean locked,
        ViolationAction onViolation,
        List<String> requiredSegments,
        List<ElementRule> elementRules,
        String updatedBy,
        long updatedAt) {

    public static final String DEFAULT_ORG_ID = "DEFAULT";
    public static final Set<String> VALID_DIRECTIONS = Set.of("INBOUND", "OUTBOUND");

    public enum ViolationAction {
        REJECT,
        WARN
    }

    public record ElementRule(
            String segmentTag,
            int position,
            boolean required,
            List<String> allowedValues,
            Integer minLength,
            Integer maxLength,
            String description) {

        public ElementRule {
            segmentTag = normalizeTag(segmentTag);
            allowedValues = normalizeAllowed(allowedValues);
            description = Objects.toString(description, "").trim();
        }
    }

    public PartnerGuideSpec {
        orgId = (orgId == null || orgId.isBlank()) ? DEFAULT_ORG_ID : orgId.trim();
        partnerCode = Objects.toString(partnerCode, "").trim();
        docType = normalizeDocType(docType);
        direction = normalizeDirection(direction);
        onViolation = onViolation == null ? ViolationAction.REJECT : onViolation;
        requiredSegments = normalizeRequiredSegments(requiredSegments);
        elementRules = elementRules == null ? List.of() : List.copyOf(elementRules);
        updatedBy = (updatedBy == null || updatedBy.isBlank()) ? "system" : updatedBy.trim();
    }

    public static String normalizeDocType(String raw) {
        String s = Objects.toString(raw, "").trim().toUpperCase(Locale.ROOT);
        return s.isEmpty() ? "850" : s;
    }

    public static String normalizeDirection(String raw) {
        String s = Objects.toString(raw, "").trim().toUpperCase(Locale.ROOT);
        return s.isEmpty() ? "INBOUND" : s;
    }

    private static String normalizeTag(String raw) {
        return Objects.toString(raw, "").trim().toUpperCase(Locale.ROOT);
    }

    private static List<String> normalizeRequiredSegments(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        var unique = new LinkedHashSet<String>();
        for (String item : raw) {
            String clean = normalizeTag(item);
            if (!clean.isEmpty()) {
                unique.add(clean);
            }
        }
        return List.copyOf(unique);
    }

    private static List<String> normalizeAllowed(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        var unique = new LinkedHashSet<String>();
        for (String item : raw) {
            if (item != null) {
                String clean = item.trim();
                if (!clean.isEmpty()) {
                    unique.add(clean);
                }
            }
        }
        return List.copyOf(unique);
    }

    public static PartnerGuideSpec defaults(String partnerCode, String docType, String direction) {
        String dt = normalizeDocType(docType);
        String dir = normalizeDirection(direction);
        List<String> reqSegs = switch (dt) {
            case "850" -> List.of("BEG", "N1", "PO1", "CTT");
            case "855" -> List.of("BAK", "PO1");
            case "856" -> List.of("BSN", "HL");
            case "846" -> List.of("BIA", "LIN", "QTY");
            case "810" -> List.of("BIG", "IT1", "TDS");
            case "997" -> List.of("AK1", "AK9");
            default -> List.of();
        };
        List<ElementRule> rules = switch (dt) {
            case "850" -> List.of(
                    new ElementRule("BEG", 1, true, List.of("00", "05", "07"), 2, 2, "BEG01 交易目的代码"),
                    new ElementRule("BEG", 3, true, List.of(), 1, 22, "BEG03 采购订单号"),
                    new ElementRule("N1", 1, true, List.of("BY", "ST", "BT", "VN", "SE", "SF"), 2, 3, "N101 参与方限定符"),
                    new ElementRule("PO1", 3, true, List.of("EA", "CA", "CS", "PC", "BX"), 2, 2, "PO103 计量单位"));
            case "855" -> List.of(
                    new ElementRule("BAK", 2, true, List.of("AD", "AC", "RD", "RJ"), 2, 2, "BAK02 确认类型代码"));
            case "856" -> List.of(
                    new ElementRule("HL", 3, true, List.of("S", "O", "P", "T", "I"), 1, 2, "HL03 层次级别代码"));
            case "846" -> List.of(
                    new ElementRule("QTY", 1, true, List.of("33", "17", "02", "QH"), 2, 2, "QTY01 库存数量限定符"));
            default -> List.of();
        };
        return new PartnerGuideSpec(
                DEFAULT_ORG_ID,
                partnerCode,
                dt,
                dir,
                0,
                false,
                ViolationAction.REJECT,
                reqSegs,
                rules,
                "system",
                0L);
    }

    public static void validateSpec(PartnerGuideSpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("实施指南配置不能为空");
        }
        if (spec.partnerCode().isEmpty() || !spec.partnerCode().matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("交易伙伴编码不合法");
        }
        if (!spec.docType().matches("ALL|[0-9]{3}")) {
            throw new IllegalArgumentException("单据类型必须为 3 位 X12 事务集编码（如 850/855/856/846）或 ALL");
        }
        if (!VALID_DIRECTIONS.contains(spec.direction())) {
            throw new IllegalArgumentException("方向仅支持 INBOUND 或 OUTBOUND");
        }
        if (spec.requiredSegments().size() > 64) {
            throw new IllegalArgumentException("必填段数量不能超过 64");
        }
        for (String tag : spec.requiredSegments()) {
            if (!tag.matches("[A-Z0-9]{2,4}")) {
                throw new IllegalArgumentException("必填段编码不合法: " + tag);
            }
        }
        if (spec.elementRules().size() > 200) {
            throw new IllegalArgumentException("元素规则数量不能超过 200");
        }
        for (ElementRule r : spec.elementRules()) {
            if (r.segmentTag().isEmpty() || !r.segmentTag().matches("[A-Z0-9]{2,4}")) {
                throw new IllegalArgumentException("规则段标识不合法: " + r.segmentTag());
            }
            if (r.position() < 1 || r.position() > 99) {
                throw new IllegalArgumentException("规则元素序号必须在 1～99 之间: " + r.segmentTag() + r.position());
            }
            if (r.minLength() != null && r.minLength() < 0) {
                throw new IllegalArgumentException("最小长度不能为负数");
            }
            if (r.maxLength() != null && r.maxLength() < 1) {
                throw new IllegalArgumentException("最大长度必须大于 0");
            }
            if (r.minLength() != null && r.maxLength() != null && r.minLength() > r.maxLength()) {
                throw new IllegalArgumentException("元素最小长度不能大于最大长度: " + r.segmentTag() + String.format("%02d", r.position()));
            }
            if (r.allowedValues().size() > 100) {
                throw new IllegalArgumentException("单条规则码表枚举数量不能超过 100");
            }
        }
    }
}
