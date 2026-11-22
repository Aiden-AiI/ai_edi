package com.yt.ai.domain.inventory846.model;

import java.util.List;

/** 846 发送前质量闸门域模型（配置、基线、违例与批次评估记录）。 */
public final class Inventory846GateModels {

    private Inventory846GateModels() {}

    public enum GateMode {
        WARN_ONLY,
        BLOCK
    }

    public enum GateStatus {
        PASSED,
        WARNED,
        BLOCKED,
        APPROVED,
        REJECTED
    }

    public record GatePolicyConfig(
            String orgId,
            String partnerCode,
            GateMode mode,
            double skuDropPct,
            double qtyChangePct,
            double zeroRatioPct,
            String updatedBy,
            long updatedAt) {

        public static GatePolicyConfig defaults(String orgId, String partnerCode) {
            return new GatePolicyConfig(
                    orgId == null || orgId.isBlank() ? "default" : orgId,
                    partnerCode,
                    GateMode.BLOCK,
                    30.0,
                    50.0,
                    80.0,
                    "system",
                    0L);
        }
    }

    public record GateViolation(
            String errorCode,
            String metric,
            String actualValue,
            String baselineValue,
            double thresholdPct,
            double observedPct,
            String message) {}

    public record GateBaseline(
            String batchId, long skuCount, long totalQty, double zeroSkuRatio, long createdAt) {}

    public record GateRecord(
            String id,
            String orgId,
            String partnerCode,
            String batchId,
            GateMode mode,
            GateStatus status,
            int skuCount,
            Integer prevSkuCount,
            long totalQty,
            Long prevTotalQty,
            int zeroSkuCount,
            double zeroSkuRatio,
            List<GateViolation> violations,
            String decidedBy,
            String decisionNote,
            long createdAt,
            Long decidedAt) {

        public GateRecord {
            violations = violations == null ? List.of() : List.copyOf(violations);
            decidedBy = decidedBy == null ? "" : decidedBy;
            decisionNote = decisionNote == null ? "" : decisionNote;
        }
    }
}
