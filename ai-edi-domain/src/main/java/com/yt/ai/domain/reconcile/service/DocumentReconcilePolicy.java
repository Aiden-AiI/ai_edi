package com.yt.ai.domain.reconcile.service;

import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository;
import com.yt.ai.domain.invoice810.model.Invoice810Models.OrderPriceItem;
import com.yt.ai.domain.invoice810.service.Invoice810Validator;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository.ConfirmationState;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository.ShipmentReceiptState;
import com.yt.ai.domain.order856.service.ShipmentProgressPolicy;
import com.yt.ai.domain.reconcile.model.ReconcileModels.Expected997Anomaly;
import com.yt.ai.domain.reconcile.model.ReconcileModels.IssueStatus;
import com.yt.ai.domain.reconcile.model.ReconcileModels.OrderBadge;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssue;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileRuleCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 跨单据对账纯确定性规则引擎（850 ↔ 855 ↔ 856 ↔ 810 ↔ 997）。
 * 金额与数量核算全程使用 {@link BigDecimal}，绝不使用浮点类型。
 */
public final class DocumentReconcilePolicy {

    private static final Set<String> SENT_STATUSES = Set.of("SENT", "ACKNOWLEDGED", "COMPLETED");

    private DocumentReconcilePolicy() {}

    public record PartnerThresholds(int ack855DeadlineHours, int asn856DeadlineHours, BigDecimal amountTolerance) {
        public static PartnerThresholds defaults() {
            return new PartnerThresholds(24, 72, new BigDecimal("0.01"));
        }
    }

    public static String issueCompositeKey(
            String orgId, String partnerCode, String environment, ReconcileRuleCode ruleCode, String sourceRefId) {
        return Objects.toString(orgId, "default")
                + "|" + Objects.toString(partnerCode, "")
                + "|" + normalizeEnv(environment)
                + "|" + ruleCode.name()
                + "|" + Objects.toString(sourceRefId, "");
    }

    public static List<ReconcileIssue> evaluateOrder(
            String orgId,
            Order850Models.Job order,
            String sourceXml,
            List<ConfirmationState> confirmations,
            List<ShipmentReceiptState> shipments,
            List<IInvoice810Repository.Job> invoices,
            PartnerThresholds thresholds,
            long nowMs) {
        if (order == null || order.orderId() == null || order.orderId().isBlank()) {
            return List.of();
        }
        String env = normalizeEnv(order.usageIndicator());
        PartnerThresholds th = thresholds == null ? PartnerThresholds.defaults() : thresholds;
        long orderTime = parseTimestampMs(order.timestamp(), nowMs);
        List<ReconcileIssue> issues = new ArrayList<>();

        // 1. ACK855_OVERDUE
        long ackDeadlineMs = orderTime + th.ack855DeadlineHours() * 3_600_000L;
        boolean hasSent855 = confirmations != null && confirmations.stream()
                .anyMatch(c -> isSentStatus(c.status()) && sameEnv(env, c.usageIndicator()));
        if (!hasSent855 && nowMs > ackDeadlineMs) {
            long overdueHours = Math.max(1L, (nowMs - ackDeadlineMs) / 3_600_000L);
            issues.add(buildIssue(
                    orgId,
                    order.partnerCode(),
                    order.orderId(),
                    env,
                    ReconcileRuleCode.ACK855_OVERDUE,
                    "850",
                    order.id(),
                    "",
                    "需在 " + th.ack855DeadlineHours() + " 小时内回传 855",
                    confirmations == null || confirmations.isEmpty() ? "未生成 855" : "855 状态未完成发送",
                    "订单 " + order.orderId() + " 已超过 855 回传时限 " + overdueHours + " 小时",
                    nowMs));
        }

        // 2. ASN856_OVERDUE & 3. ASN856_QTY_MISMATCH
        List<ShipmentReceiptState> sentShipments = shipments == null ? List.of() : shipments.stream()
                .filter(s -> isSentStatus(s.status()) && sameEnv(env, s.usageIndicator()))
                .toList();
        long asnDeadlineMs = orderTime + th.asn856DeadlineHours() * 3_600_000L;
        if (sentShipments.isEmpty() && nowMs > asnDeadlineMs) {
            long overdueHours = Math.max(1L, (nowMs - asnDeadlineMs) / 3_600_000L);
            issues.add(buildIssue(
                    orgId,
                    order.partnerCode(),
                    order.orderId(),
                    env,
                    ReconcileRuleCode.ASN856_OVERDUE,
                    "850",
                    order.id(),
                    "",
                    "需在 " + th.asn856DeadlineHours() + " 小时内发送 856 ASN",
                    shipments == null || shipments.isEmpty() ? "未生成 856" : "856 状态未完成发送",
                    "订单 " + order.orderId() + " 已超过 856 发货通知时限 " + overdueHours + " 小时",
                    nowMs));
        }

        List<ShipmentProgressPolicy.Notice> notices = new ArrayList<>();
        if (!sentShipments.isEmpty() && sourceXml != null && !sourceXml.isBlank()) {
            for (ShipmentReceiptState s : sentShipments) {
                if (s.x12() != null && !s.x12().isBlank()) {
                    notices.add(ShipmentProgressPolicy.notice(s.x12()));
                }
            }
            if (!notices.isEmpty()) {
                List<ShipmentProgressPolicy.Item> orderedItems = ShipmentProgressPolicy.ordered(sourceXml, order.orderId());
                if (!orderedItems.isEmpty()) {
                    ShipmentProgressPolicy.Progress progress = ShipmentProgressPolicy.progress(orderedItems, notices, "");
                    BigDecimal orderedTotal = orderedItems.stream()
                            .map(ShipmentProgressPolicy.Item::quantity)
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
                    BigDecimal shippedTotal = progress.lines().stream()
                            .map(ShipmentProgressPolicy.Line::shipped)
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
                    boolean overShipped = progress.lines().stream()
                            .anyMatch(l -> l.overShipped().signum() > 0);
                    boolean shortAfterDeadline = nowMs > asnDeadlineMs
                            && progress.lines().stream().anyMatch(l -> l.remaining().signum() > 0);
                    if (overShipped || shortAfterDeadline || !progress.issues().isEmpty()) {
                        String reason = overShipped
                                ? "存在超发商品行"
                                : (!progress.issues().isEmpty()
                                        ? String.join("；", progress.issues())
                                        : "超期后仍有未发完数量");
                        String relatedAsn = sentShipments.stream()
                                .map(ShipmentReceiptState::asnNumber)
                                .filter(a -> a != null && !a.isBlank())
                                .findFirst()
                                .orElse("");
                        issues.add(buildIssue(
                                orgId,
                                order.partnerCode(),
                                order.orderId(),
                                env,
                                ReconcileRuleCode.ASN856_QTY_MISMATCH,
                                "856",
                                order.id(),
                                relatedAsn,
                                "850 订购总量 " + strip(orderedTotal),
                                "856 累计实发 " + strip(shippedTotal),
                                "订单 " + order.orderId() + " 发货数量差异：" + reason,
                                nowMs));
                    }
                }
            }
        }

        // 4. INV810_AMOUNT_MISMATCH
        List<IInvoice810Repository.Job> sentInvoices = invoices == null ? List.of() : invoices.stream()
                .filter(inv -> isSentStatus(inv.status()) && sameEnv(env, inv.environment()))
                .toList();
        if (!sentInvoices.isEmpty() && sourceXml != null && !sourceXml.isBlank()) {
            List<OrderPriceItem> priceItems = Invoice810Validator.parseOrderPriceItems(sourceXml, order.orderId());
            if (!priceItems.isEmpty() && priceItems.stream().allMatch(p -> p.unitPrice() != null)) {
                BigDecimal expectedAmount = expectedInvoiceAmount(priceItems, notices);
                BigDecimal invoicedTotal = BigDecimal.ZERO;
                for (IInvoice810Repository.Job inv : sentInvoices) {
                    BigDecimal linesAmt = parseMerchandiseSubtotalFromX12(inv.x12());
                    BigDecimal amt = linesAmt != null
                            ? linesAmt
                            : (inv.totalAmount() != null
                                    ? inv.totalAmount()
                                    : Invoice810Validator.parseTotalFromX12(inv.x12()));
                    invoicedTotal = invoicedTotal.add(amt);
                }
                invoicedTotal = invoicedTotal.setScale(2, RoundingMode.HALF_UP);
                BigDecimal diff = invoicedTotal.subtract(expectedAmount).abs();
                BigDecimal tol = th.amountTolerance() == null ? new BigDecimal("0.01") : th.amountTolerance().abs();
                if (diff.compareTo(tol) > 0) {
                    String invNo = sentInvoices.get(0).invoiceNo();
                    issues.add(buildIssue(
                            orgId,
                            order.partnerCode(),
                            order.orderId(),
                            env,
                            ReconcileRuleCode.INV810_AMOUNT_MISMATCH,
                            "810",
                            order.id(),
                            invNo,
                            "核算基准金额 " + expectedAmount.toPlainString() + "（容差 " + tol.toPlainString() + "）",
                            "810 累计开票金额 " + invoicedTotal.toPlainString(),
                            "订单 " + order.orderId() + " 开票金额偏差 " + diff.toPlainString() + " 超出允许容差",
                            nowMs));
                }
            }
        }

        return issues;
    }

    public static ReconcileIssue evaluate997Anomaly(String orgId, Expected997Anomaly anomaly, long nowMs) {
        String env = normalizeEnv(anomaly.usageIndicator());
        String status = Objects.toString(anomaly.status(), "").toUpperCase();
        boolean rejected = "ACK_REJECTED".equals(status)
                || "ACK_PARTIAL".equals(status)
                || "ACK_ACCEPTED_WITH_ERRORS".equals(status)
                || "REJECTED".equals(status)
                || "ACCEPTED_WITH_ERRORS".equals(status);
        String actual = rejected
                ? "997 状态 " + anomaly.status() + (anomaly.detail() == null || anomaly.detail().isBlank() ? "" : "：" + anomaly.detail())
                : "已超过 997 截止时间仍为 " + anomaly.status();
        return buildIssue(
                orgId,
                anomaly.partnerCode(),
                "",
                env,
                ReconcileRuleCode.X12_997_OVERDUE_OR_REJECTED,
                "997",
                anomaly.id(),
                Objects.toString(anomaly.eventId(), ""),
                "功能组 " + anomaly.functionalId() + "/" + anomaly.groupControl() + " 需按期返回 997 ACCEPTED",
                actual,
                "功能组 " + anomaly.functionalId() + " 控制号 " + anomaly.groupControl() + " 997 异常：" + actual,
                nowMs);
    }

    public static OrderBadge badgeForIssues(List<ReconcileIssue> openIssues) {
        if (openIssues == null || openIssues.isEmpty()) {
            return OrderBadge.aligned();
        }
        Set<String> codes = new LinkedHashSet<>();
        boolean hasMismatch = false;
        for (ReconcileIssue issue : openIssues) {
            if (issue.status() != IssueStatus.OPEN) continue;
            codes.add(issue.ruleCode().name());
            if (issue.ruleCode() == ReconcileRuleCode.ASN856_QTY_MISMATCH
                    || issue.ruleCode() == ReconcileRuleCode.INV810_AMOUNT_MISMATCH
                    || issue.ruleCode() == ReconcileRuleCode.X12_997_OVERDUE_OR_REJECTED) {
                hasMismatch = true;
            }
        }
        if (codes.isEmpty()) {
            return OrderBadge.aligned();
        }
        if (hasMismatch) {
            return new OrderBadge("MISMATCH", "存在差异", codes.size(), List.copyOf(codes));
        }
        return new OrderBadge("OVERDUE", "超时未回", codes.size(), List.copyOf(codes));
    }

    private static BigDecimal parseMerchandiseSubtotalFromX12(String x12) {
        if (x12 == null || !x12.startsWith("ISA") || x12.length() < 106) {
            return null;
        }
        char elem = x12.charAt(3);
        char segTerm = x12.charAt(105);
        BigDecimal subtotal = BigDecimal.ZERO;
        boolean foundIt1 = false;
        for (String seg : x12.split(java.util.regex.Pattern.quote(String.valueOf(segTerm)))) {
            String trimmed = seg.strip();
            if (trimmed.startsWith("IT1" + elem)) {
                String[] parts = trimmed.split(java.util.regex.Pattern.quote(String.valueOf(elem)), -1);
                if (parts.length >= 5 && !parts[2].isBlank() && !parts[4].isBlank()) {
                    try {
                        subtotal = subtotal.add(new BigDecimal(parts[2].trim()).multiply(new BigDecimal(parts[4].trim())));
                        foundIt1 = true;
                    } catch (NumberFormatException ignored) {
                        return null;
                    }
                }
            }
        }
        return foundIt1 ? subtotal.setScale(2, RoundingMode.HALF_UP) : null;
    }

    private static BigDecimal expectedInvoiceAmount(
            List<OrderPriceItem> orderItems, List<ShipmentProgressPolicy.Notice> notices) {
        if (notices != null && !notices.isEmpty()) {
            Map<String, BigDecimal> shippedByKey = new LinkedHashMap<>();
            for (var notice : notices) {
                if (!notice.error().isBlank()) continue;
                for (var pkg : notice.packages()) {
                    for (var item : pkg.items()) {
                        String key = key(item.sku(), item.part());
                        shippedByKey.merge(key, item.quantity(), BigDecimal::add);
                    }
                }
            }
            if (!shippedByKey.isEmpty()) {
                BigDecimal total = BigDecimal.ZERO;
                for (OrderPriceItem p : orderItems) {
                    BigDecimal shipped = shippedByKey.getOrDefault(key(p.buyerSku(), p.vendorPart()), BigDecimal.ZERO);
                    if (shipped.signum() == 0) {
                        for (var entry : shippedByKey.entrySet()) {
                            String[] parts = entry.getKey().split("\u0000", -1);
                            String sSku = parts.length > 0 ? parts[0] : "";
                            String sPart = parts.length > 1 ? parts[1] : "";
                            if ((!p.buyerSku().isBlank() && p.buyerSku().equals(sSku))
                                    || (!p.vendorPart().isBlank() && p.vendorPart().equals(sPart))) {
                                shipped = shipped.add(entry.getValue());
                            }
                        }
                    }
                    total = total.add(shipped.multiply(p.unitPrice()));
                }
                return total.setScale(2, RoundingMode.HALF_UP);
            }
        }
        BigDecimal orderedTotal = BigDecimal.ZERO;
        for (OrderPriceItem p : orderItems) {
            orderedTotal = orderedTotal.add(p.orderedQty().multiply(p.unitPrice()));
        }
        return orderedTotal.setScale(2, RoundingMode.HALF_UP);
    }

    private static ReconcileIssue buildIssue(
            String orgId,
            String partnerCode,
            String poNumber,
            String env,
            ReconcileRuleCode ruleCode,
            String sourceDocType,
            String sourceRefId,
            String relatedRefId,
            String expectedSummary,
            String actualSummary,
            String detail,
            long nowMs) {
        return new ReconcileIssue(
                UUID.randomUUID().toString(),
                orgId,
                Objects.toString(partnerCode, ""),
                Objects.toString(poNumber, ""),
                env,
                ruleCode,
                ruleCode.defaultSeverity(),
                IssueStatus.OPEN,
                sourceDocType,
                sourceRefId,
                Objects.toString(relatedRefId, ""),
                expectedSummary,
                actualSummary,
                detail,
                "",
                nowMs,
                nowMs,
                null);
    }

    private static boolean isSentStatus(String status) {
        return status != null && SENT_STATUSES.contains(status.toUpperCase());
    }

    private static boolean sameEnv(String a, String b) {
        return normalizeEnv(a).equals(normalizeEnv(b));
    }

    private static String normalizeEnv(String env) {
        return "T".equalsIgnoreCase(Objects.toString(env, "").trim()) ? "T" : "P";
    }

    private static long parseTimestampMs(String timestamp, long fallback) {
        if (timestamp == null || timestamp.isBlank()) {
            return fallback;
        }
        try {
            return Instant.parse(timestamp).toEpochMilli();
        } catch (Exception e) {
            try {
                return Long.parseLong(timestamp.trim());
            } catch (Exception ignored) {
                return fallback;
            }
        }
    }

    private static String key(String sku, String part) {
        return Objects.toString(sku, "") + "\u0000" + Objects.toString(part, "");
    }

    private static String strip(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0).toPlainString() : stripped.toPlainString();
    }
}
