package com.yt.ai.domain.ops.model;

import java.util.List;
import java.util.Objects;

/** P2-3 AI 受控业务闭环领域模型：850 风控闸门、SKU 智能匹配推荐与指南差异。 */
public final class P2AiModels {

    private P2AiModels() {}

    public enum SkuMappingStatus {
        SUGGESTED,
        CONFIRMED
    }

    public enum RiskStatus {
        PASSED,
        WARNED,
        BLOCKED,
        APPROVED,
        REJECTED
    }

    public record SkuMapping(
            String orgId,
            String partnerCode,
            String externalSku,
            String upc,
            String internalSku,
            String itemName,
            SkuMappingStatus status,
            double confidence,
            String confirmedBy,
            long updatedAt) {}

    public record SkuSuggestion(
            String externalSku,
            String upc,
            String internalSku,
            String itemName,
            double confidence,
            String reason) {}

    public record RiskViolation(
            String errorCode,
            String severity,
            String message,
            String lineRef) {}

    public record RiskGateRecord(
            String id,
            String orgId,
            String jobId,
            String partnerCode,
            String orderId,
            RiskStatus status,
            List<RiskViolation> violations,
            String aiExplanation,
            String decidedBy,
            String decidedNote,
            long createdAt,
            Long decidedAt) {
        public RiskGateRecord {
            violations = violations == null ? List.of() : List.copyOf(violations);
            aiExplanation = Objects.toString(aiExplanation, "");
            decidedBy = Objects.toString(decidedBy, "");
            decidedNote = Objects.toString(decidedNote, "");
        }
    }

    public record OrderLineMetric(
            String sku,
            String upc,
            String itemName,
            double quantity,
            double unitPrice) {}

    public record HistoricalSkuBaseline(
            int sampleCount,
            double avgUnitPrice,
            double avgQuantity) {}
}
