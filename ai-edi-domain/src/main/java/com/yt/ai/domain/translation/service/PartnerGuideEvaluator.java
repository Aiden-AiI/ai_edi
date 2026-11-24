package com.yt.ai.domain.translation.service;

import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec.ElementRule;
import com.yt.ai.domain.translation.model.valobj.X12ValidationError;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 伙伴级 X12 实施指南流式校验器（无状态工厂 + 增量事务集状态机）。
 * 按单个 ST..SE 事务流式评估元素规则，在 SE 结束时校验必填段是否齐全，支持 O(1) 内存处理大文件。
 */
public final class PartnerGuideEvaluator {

    public static final int DEFAULT_MAX_ERRORS = 500;

    private PartnerGuideEvaluator() {}

    public static Session newSession(PartnerGuideSpec guide) {
        return new Session(guide, DEFAULT_MAX_ERRORS);
    }

    public static Session newSession(PartnerGuideSpec guide, int maxErrors) {
        return new Session(guide, maxErrors);
    }

    public static final class Session {

        private final PartnerGuideSpec guide;
        private final int maxErrors;
        private final List<X12ValidationError> errors = new ArrayList<>();
        private final Set<String> seenTags = new LinkedHashSet<>();

        private boolean inMatchingTx;
        private String currentDocType = "";
        private String currentTxControl = "";
        private int txStartPosition;

        private Session(PartnerGuideSpec guide, int maxErrors) {
            this.guide = guide;
            this.maxErrors = Math.max(1, maxErrors);
        }

        public boolean isGuideActive() {
            return guide != null;
        }

        public void onStartTransaction(String docType, String controlNumber, int segmentPosition) {
            this.currentDocType = Objects.toString(docType, "").trim().toUpperCase();
            this.currentTxControl = Objects.toString(controlNumber, "").trim();
            this.txStartPosition = Math.max(1, segmentPosition);
            this.seenTags.clear();
            this.inMatchingTx =
                    guide != null
                            && !"997".equals(this.currentDocType)
                            && ("ALL".equalsIgnoreCase(guide.docType())
                                    || guide.docType().equalsIgnoreCase(this.currentDocType));
        }

        public List<X12ValidationError> onSegment(
                int segmentPosition, String tag, List<String> elements) {
            if (!inMatchingTx || guide == null || tag == null) {
                return List.of();
            }
            String cleanTag = tag.trim().toUpperCase();
            seenTags.add(cleanTag);
            if ("ST".equals(cleanTag) || "SE".equals(cleanTag)) {
                return List.of();
            }
            List<X12ValidationError> segErrors = new ArrayList<>();
            for (ElementRule rule : guide.elementRules()) {
                if (!cleanTag.equals(rule.segmentTag())) {
                    continue;
                }
                int pos = rule.position();
                String rawVal =
                        (elements != null && pos >= 1 && pos <= elements.size())
                                ? Objects.toString(elements.get(pos - 1), "")
                                : "";
                String val = rawVal.trim();
                String elemCode = cleanTag + String.format("%02d", pos);

                if (rule.required() && val.isEmpty()) {
                    var err = new X12ValidationError(
                            segmentPosition,
                            cleanTag,
                            String.valueOf(pos),
                            "X12_GUIDE_MISSING_SEG",
                            "违反实施指南：必填段元素缺失（missing segment/element " + elemCode + " 不能为空）");
                    recordError(segErrors, err);
                    continue;
                }
                if (val.isEmpty()) {
                    continue;
                }
                boolean badMin = rule.minLength() != null && val.length() < rule.minLength();
                boolean badMax = rule.maxLength() != null && val.length() > rule.maxLength();
                if (badMin || badMax) {
                    var err = new X12ValidationError(
                            segmentPosition,
                            cleanTag,
                            String.valueOf(pos),
                            "X12_GUIDE_CODE_INVALID",
                            "违反实施指南：码表/元素长度不合规（code value "
                                    + elemCode
                                    + "=\""
                                    + clip(val, 24)
                                    + "\"，要求长度 "
                                    + lengthRange(rule.minLength(), rule.maxLength())
                                    + "）");
                    recordError(segErrors, err);
                    continue;
                }
                if (!rule.allowedValues().isEmpty() && !rule.allowedValues().contains(val)) {
                    var err = new X12ValidationError(
                            segmentPosition,
                            cleanTag,
                            String.valueOf(pos),
                            "X12_GUIDE_CODE_INVALID",
                            "违反实施指南：码表值不合规（code value "
                                    + elemCode
                                    + "=\""
                                    + clip(val, 24)
                                    + "\"，允许值: "
                                    + String.join("/", rule.allowedValues())
                                    + "）");
                    recordError(segErrors, err);
                }
            }
            return List.copyOf(segErrors);
        }

        public List<X12ValidationError> onEndTransaction(int endSegmentPosition) {
            if (!inMatchingTx || guide == null) {
                resetTx();
                return List.of();
            }
            List<X12ValidationError> missing = new ArrayList<>();
            for (String reqTag : guide.requiredSegments()) {
                if (!seenTags.contains(reqTag)) {
                    var err = new X12ValidationError(
                            endSegmentPosition > 0 ? endSegmentPosition : txStartPosition,
                            reqTag,
                            "",
                            "X12_GUIDE_MISSING_SEG",
                            "违反实施指南：事务集 "
                                    + currentDocType
                                    + "(ST02="
                                    + currentTxControl
                                    + ") 缺少必填段 "
                                    + reqTag
                                    + "（missing segment）");
                    recordError(missing, err);
                }
            }
            resetTx();
            return List.copyOf(missing);
        }

        public List<X12ValidationError> errors() {
            return List.copyOf(errors);
        }

        private void recordError(List<X12ValidationError> local, X12ValidationError err) {
            local.add(err);
            if (errors.size() < maxErrors) {
                errors.add(err);
            }
        }

        private void resetTx() {
            inMatchingTx = false;
            currentDocType = "";
            currentTxControl = "";
            seenTags.clear();
        }
    }

    private static String lengthRange(Integer min, Integer max) {
        if (min != null && max != null) {
            return min + ".." + max;
        }
        return min != null ? ">=" + min : "<=" + max;
    }

    private static String clip(String val, int max) {
        return val.length() <= max ? val : val.substring(0, max) + "...";
    }
}
