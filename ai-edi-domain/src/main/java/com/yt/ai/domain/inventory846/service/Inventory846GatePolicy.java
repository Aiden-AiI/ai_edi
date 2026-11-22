package com.yt.ai.domain.inventory846.service;

import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateBaseline;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateMode;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GatePolicyConfig;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateStatus;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateViolation;
import com.yt.ai.domain.inventory846.service.Inventory846Converter.ConversionMetrics;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 846 全量库存发送前质量闸门纯域判定策略。
 *
 * <p>确定性阈值评估：
 * <ul>
 *   <li>{@code GATE846_SKU_DROP}：总 SKU 数相比上次成功发送批次下降比例 ≥ {@code skuDropPct}（默认 30%）</li>
 *   <li>{@code GATE846_QTY_SPIKE}：总库存数量相比上次成功发送批次变化幅度 ≥ {@code qtyChangePct}（默认 50%）</li>
 *   <li>{@code GATE846_ZERO_RATIO_HIGH}：当前批次零库存 SKU 占比 ≥ {@code zeroRatioPct}（默认 80%）</li>
 * </ul>
 * <p>默认以 {@link GateMode#BLOCK} 模式执行：命中即阻断进入 {@code BLOCKED} 状态等待人工核实放行。
 */
public final class Inventory846GatePolicy {

    private Inventory846GatePolicy() {}

    public record Evaluation(GateStatus status, List<GateViolation> violations) {
        public Evaluation {
            violations = violations == null ? List.of() : List.copyOf(violations);
        }
    }

    public static Evaluation evaluate(
            ConversionMetrics metrics, Optional<GateBaseline> baseline, GatePolicyConfig policy) {
        if (metrics == null) {
            throw new IllegalArgumentException("846 转换统计指标缺失");
        }
        GatePolicyConfig effective =
                policy == null ? GatePolicyConfig.defaults("default", "") : policy;
        List<GateViolation> violations = new ArrayList<>();

        double zeroPct = round1(metrics.zeroSkuRatio() * 100.0);
        if (metrics.zeroSkuCount() > 0 && zeroPct >= effective.zeroRatioPct()) {
            violations.add(
                    new GateViolation(
                            "GATE846_ZERO_RATIO_HIGH",
                            "ZERO_RATIO",
                            formatPct(zeroPct) + " (" + metrics.zeroSkuCount() + "/" + metrics.skuCount() + ")",
                            baseline.map(b -> formatPct(round1(b.zeroSkuRatio() * 100.0))).orElse("N/A"),
                            effective.zeroRatioPct(),
                            zeroPct,
                            String.format(
                                    Locale.ROOT,
                                    "零库存 SKU 占比达 %.1f%%（%d/%d），触发阈值 %.1f%%",
                                    zeroPct,
                                    metrics.zeroSkuCount(),
                                    metrics.skuCount(),
                                    effective.zeroRatioPct())));
        }

        if (baseline != null && baseline.isPresent()) {
            GateBaseline prev = baseline.get();
            if (prev.skuCount() > 0 && metrics.skuCount() < prev.skuCount()) {
                double dropPct = round1(((prev.skuCount() - metrics.skuCount()) * 100.0) / prev.skuCount());
                if (dropPct >= effective.skuDropPct()) {
                    violations.add(
                            new GateViolation(
                                    "GATE846_SKU_DROP",
                                    "SKU_COUNT",
                                    String.valueOf(metrics.skuCount()),
                                    String.valueOf(prev.skuCount()),
                                    effective.skuDropPct(),
                                    dropPct,
                                    String.format(
                                            Locale.ROOT,
                                            "SKU 总数由 %d 降至 %d，降幅 %.1f%% 达到阻断阈值 %.1f%%",
                                            prev.skuCount(),
                                            metrics.skuCount(),
                                            dropPct,
                                            effective.skuDropPct())));
                }
            }
            if (prev.totalQty() > 0) {
                double changePct =
                        round1((Math.abs(metrics.totalQty() - prev.totalQty()) * 100.0) / prev.totalQty());
                if (changePct >= effective.qtyChangePct()) {
                    violations.add(
                            new GateViolation(
                                    "GATE846_QTY_SPIKE",
                                    "TOTAL_QTY",
                                    String.valueOf(metrics.totalQty()),
                                    String.valueOf(prev.totalQty()),
                                    effective.qtyChangePct(),
                                    changePct,
                                    String.format(
                                            Locale.ROOT,
                                            "总库存数量由 %d 变为 %d，波动 %.1f%% 达到阈值 %.1f%%",
                                            prev.totalQty(),
                                            metrics.totalQty(),
                                            changePct,
                                            effective.qtyChangePct())));
                }
            }
        }

        if (violations.isEmpty()) {
            return new Evaluation(GateStatus.PASSED, List.of());
        }
        GateMode mode = effective.mode() == null ? GateMode.BLOCK : effective.mode();
        return new Evaluation(
                mode == GateMode.WARN_ONLY ? GateStatus.WARNED : GateStatus.BLOCKED, violations);
    }

    public static void validateConfig(
            GateMode mode, double skuDropPct, double qtyChangePct, double zeroRatioPct) {
        if (mode == null) {
            throw new IllegalArgumentException("请选择闸门动作模式（BLOCK 或 WARN_ONLY）");
        }
        if (!Double.isFinite(skuDropPct) || skuDropPct <= 0 || skuDropPct > 100) {
            throw new IllegalArgumentException("SKU 降幅阈值须在 (0, 100] 之间");
        }
        if (!Double.isFinite(qtyChangePct) || qtyChangePct <= 0 || qtyChangePct > 10000) {
            throw new IllegalArgumentException("总库存波动阈值须在 (0, 10000] 之间");
        }
        if (!Double.isFinite(zeroRatioPct) || zeroRatioPct <= 0 || zeroRatioPct > 100) {
            throw new IllegalArgumentException("零库存占比阈值须在 (0, 100] 之间");
        }
    }

    public static String summarizeViolations(List<GateViolation> violations) {
        if (violations == null || violations.isEmpty()) {
            return "质量闸门校验通过";
        }
        return String.join("；", violations.stream().map(GateViolation::message).toList());
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    private static String formatPct(double pct) {
        return String.format(Locale.ROOT, "%.1f%%", pct);
    }
}
