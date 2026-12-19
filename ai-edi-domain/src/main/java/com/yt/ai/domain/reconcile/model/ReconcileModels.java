package com.yt.ai.domain.reconcile.model;

import java.util.List;
import java.util.Map;

/** 跨单据全链路对账（850 ↔ 855 ↔ 856 ↔ 810 ↔ 997）领域模型。 */
public final class ReconcileModels {

    private ReconcileModels() {}

    public enum ReconcileRuleCode {
        ACK855_OVERDUE("855", "WARN", "855 订单确认超时未回"),
        ASN856_OVERDUE("856", "WARN", "856 发货通知超时未发"),
        ASN856_QTY_MISMATCH("856", "ERROR", "856 实发数量与 850 订购量不一致"),
        INV810_AMOUNT_MISMATCH("810", "ERROR", "810 发票金额与 850/856 核算存在偏差"),
        X12_997_OVERDUE_OR_REJECTED("997", "CRITICAL", "997 功能回执超时或拒收");

        private final String docType;
        private final String defaultSeverity;
        private final String label;

        ReconcileRuleCode(String docType, String defaultSeverity, String label) {
            this.docType = docType;
            this.defaultSeverity = defaultSeverity;
            this.label = label;
        }

        public String docType() {
            return docType;
        }

        public String defaultSeverity() {
            return defaultSeverity;
        }

        public String label() {
            return label;
        }
    }

    public enum IssueStatus {
        OPEN,
        RESOLVED
    }

    public record ReconcileIssue(
            String id,
            String orgId,
            String partnerCode,
            String poNumber,
            String environment,
            ReconcileRuleCode ruleCode,
            String severity,
            IssueStatus status,
            String sourceDocType,
            String sourceRefId,
            String relatedRefId,
            String expectedSummary,
            String actualSummary,
            String detail,
            String exceptionCaseId,
            long detectedAt,
            long updatedAt,
            Long resolvedAt) {}

    public record ReconcileIssueQuery(
            String orgId,
            String partnerCode,
            String poNumber,
            ReconcileRuleCode ruleCode,
            IssueStatus status,
            List<String> allowedPartners,
            int page,
            int size) {}

    public record ReconcileIssuePage(
            List<ReconcileIssue> items,
            long total,
            int page,
            int size,
            Map<String, Long> ruleCounts) {}

    public record ReconcileReport(
            String id,
            String orgId,
            String reportDate,
            long windowStart,
            long windowEnd,
            int totalOrders,
            int alignedOrders,
            int overdueCount,
            int mismatchCount,
            int openIssueCount,
            String metricsJson,
            String summaryText,
            long createdAt) {}

    public record Expected997Anomaly(
            String id,
            String partnerCode,
            String eventId,
            String functionalId,
            String groupControl,
            String usageIndicator,
            String status,
            String detail,
            long dueAt,
            long updatedAt) {}

    public record OrderBadge(
            String status,
            String label,
            int openIssues,
            List<String> ruleCodes) {
        public static OrderBadge aligned() {
            return new OrderBadge("ALIGNED", "对齐", 0, List.of());
        }
    }

    public record ReconcileSummary(
            long openTotal,
            long overdueCount,
            long mismatchCount,
            Map<String, Long> byRule,
            ReconcileReport latestReport) {}

    public record ReconcileCheckpoint(
            String jobKey,
            String orgId,
            long windowStart,
            long windowEnd,
            Long cursorReceivedAt,
            String cursorId,
            long processedOrders,
            long processed997,
            String status,
            long updatedAt) {}

    public record ScanResult(
            int scannedOrders,
            int scanned997,
            int openedIssues,
            int refreshedIssues,
            int autoResolvedIssues,
            long finishedAt,
            String coverageStatus,
            long legacyNullReceivedAtCount,
            boolean pausedAtBudget) {
        public ScanResult(
                int scannedOrders,
                int scanned997,
                int openedIssues,
                int refreshedIssues,
                int autoResolvedIssues,
                long finishedAt) {
            this(scannedOrders, scanned997, openedIssues, refreshedIssues, autoResolvedIssues, finishedAt, "COMPLETE", 0L, false);
        }
    }
}
