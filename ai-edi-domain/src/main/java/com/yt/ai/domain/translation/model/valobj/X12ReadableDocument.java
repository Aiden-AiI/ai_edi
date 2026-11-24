package com.yt.ai.domain.translation.model.valobj;

import java.util.List;
import java.util.Objects;

/**
 * 面向人类操作员与排障人员的 X12 可读化翻译结果（含段/元素中文语义、码表释义与指南违规定位）。
 * 对 846 等大报文遵循上限分段截断保护，避免撑爆 JVM 与前端。
 */
public record X12ReadableDocument(
        String docType,
        String interchangeControlNumber,
        String senderId,
        String receiverId,
        int totalSegments,
        int displayedSegments,
        boolean truncated,
        boolean guideApplied,
        String guideSummary,
        List<ReadableSegment> segments,
        List<X12ValidationError> errors) {

    public X12ReadableDocument {
        docType = Objects.toString(docType, "");
        interchangeControlNumber = Objects.toString(interchangeControlNumber, "");
        senderId = Objects.toString(senderId, "");
        receiverId = Objects.toString(receiverId, "");
        guideSummary = Objects.toString(guideSummary, "");
        segments = segments == null ? List.of() : List.copyOf(segments);
        errors = errors == null ? List.of() : List.copyOf(errors);
    }

    public record ReadableSegment(
            int segmentPosition,
            String transactionSetCode,
            String transactionControlNumber,
            String tag,
            String tagName,
            List<ReadableElement> elements,
            List<X12ValidationError> errors) {

        public ReadableSegment {
            transactionSetCode = Objects.toString(transactionSetCode, "");
            transactionControlNumber = Objects.toString(transactionControlNumber, "");
            tag = Objects.toString(tag, "");
            tagName = Objects.toString(tagName, "");
            elements = elements == null ? List.of() : List.copyOf(elements);
            errors = errors == null ? List.of() : List.copyOf(errors);
        }
    }

    public record ReadableElement(
            int position,
            String code,
            String name,
            String value,
            String codeMeaning,
            boolean hasError,
            String errorMessage) {

        public ReadableElement {
            code = Objects.toString(code, "");
            name = Objects.toString(name, "");
            value = Objects.toString(value, "");
            codeMeaning = Objects.toString(codeMeaning, "");
            errorMessage = Objects.toString(errorMessage, "");
        }
    }
}
