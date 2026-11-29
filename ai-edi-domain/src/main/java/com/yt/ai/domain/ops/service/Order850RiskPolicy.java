package com.yt.ai.domain.ops.service;

import com.yt.ai.domain.ops.model.P2AiModels.HistoricalSkuBaseline;
import com.yt.ai.domain.ops.model.P2AiModels.OrderLineMetric;
import com.yt.ai.domain.ops.model.P2AiModels.RiskStatus;
import com.yt.ai.domain.ops.model.P2AiModels.RiskViolation;
import java.util.*;

/** P2-3 850 入单前确定性风控规则引擎（不依赖 AI，AI_OFF 下仍严格拦截）。 */
public final class Order850RiskPolicy {

    public static final double DEFAULT_PRICE_DEVIATION_RATIO = 0.50;
    public static final double DEFAULT_QTY_SPIKE_MULTIPLIER = 5.0;
    public static final int MIN_BASELINE_SAMPLES = 3;

    private Order850RiskPolicy() {}

    public record Evaluation(RiskStatus status, List<RiskViolation> violations) {}

    public static Evaluation evaluate(
            List<OrderLineMetric> lines,
            boolean shipAddressPresent,
            boolean shipPostalOrCountryMissing,
            boolean partnerHasSkuCatalog,
            Set<String> confirmedExternalSkus,
            Map<String, HistoricalSkuBaseline> historyBySku,
            HistoricalSkuBaseline partnerOverallBaseline) {
        List<RiskViolation> violations = new ArrayList<>();
        if (shipAddressPresent && shipPostalOrCountryMissing) {
            violations.add(new RiskViolation(
                    "RISK850_ADDRESS_MISSING",
                    "BLOCK",
                    "收货地址缺少邮编（postal_code）或国家编码（country）",
                    "HEADER"));
        }
        Set<String> knownSkus = confirmedExternalSkus == null ? Set.of() : confirmedExternalSkus;
        Map<String, HistoricalSkuBaseline> skuHist = historyBySku == null ? Map.of() : historyBySku;
        List<OrderLineMetric> items = lines == null ? List.of() : lines;
        for (int i = 0; i < items.size(); i++) {
            OrderLineMetric line = items.get(i);
            String lineRef = "LINE#" + (i + 1) + (line.sku() == null || line.sku().isBlank() ? "" : "(" + line.sku() + ")");
            if (line.quantity() <= 0 || line.unitPrice() < 0) {
                violations.add(new RiskViolation(
                        "RISK850_INVALID_VALUE",
                        "BLOCK",
                        String.format(Locale.ROOT, "行数量（%.2f）或单价（%.4f）非法", line.quantity(), line.unitPrice()),
                        lineRef));
            }
            String sku = Objects.toString(line.sku(), "").trim();
            if (partnerHasSkuCatalog && !sku.isEmpty() && !knownSkus.contains(sku)) {
                violations.add(new RiskViolation(
                        "RISK850_SKU_UNKNOWN",
                        "BLOCK",
                        "未知伙伴 SKU（未在 edi_sku_mapping 确认映射）：" + sku,
                        lineRef));
            }
            HistoricalSkuBaseline base = !sku.isEmpty() && skuHist.containsKey(sku)
                    ? skuHist.get(sku)
                    : partnerOverallBaseline;
            if (base != null && base.sampleCount() >= MIN_BASELINE_SAMPLES) {
                if (base.avgUnitPrice() > 0 && line.unitPrice() > 0) {
                    double ratio = Math.abs(line.unitPrice() - base.avgUnitPrice()) / base.avgUnitPrice();
                    if (ratio > DEFAULT_PRICE_DEVIATION_RATIO) {
                        violations.add(new RiskViolation(
                                "RISK850_PRICE_DEVIATION",
                                "WARN",
                                String.format(
                                        Locale.ROOT,
                                        "单价 %.2f 偏离历史均值 %.2f 达 %.0f%%（阈值 %.0f%%）",
                                        line.unitPrice(),
                                        base.avgUnitPrice(),
                                        ratio * 100,
                                        DEFAULT_PRICE_DEVIATION_RATIO * 100),
                                lineRef));
                    }
                }
                if (base.avgQuantity() > 0 && line.quantity() > base.avgQuantity() * DEFAULT_QTY_SPIKE_MULTIPLIER) {
                    violations.add(new RiskViolation(
                            "RISK850_QTY_SPIKE",
                            "WARN",
                            String.format(
                                    Locale.ROOT,
                                    "数量 %.0f 超过历史均值 %.1f 的 %.1f 倍",
                                    line.quantity(),
                                    base.avgQuantity(),
                                    DEFAULT_QTY_SPIKE_MULTIPLIER),
                            lineRef));
                }
            }
        }
        boolean hasBlock = violations.stream().anyMatch(v -> "BLOCK".equals(v.severity()));
        boolean hasWarn = violations.stream().anyMatch(v -> "WARN".equals(v.severity()));
        RiskStatus status = hasBlock ? RiskStatus.BLOCKED : hasWarn ? RiskStatus.WARNED : RiskStatus.PASSED;
        return new Evaluation(status, List.copyOf(violations));
    }
}
