package com.yt.ai.domain.inventory846;

import static org.junit.jupiter.api.Assertions.*;

import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateBaseline;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateMode;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GatePolicyConfig;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateStatus;
import com.yt.ai.domain.inventory846.service.Inventory846Converter;
import com.yt.ai.domain.inventory846.service.Inventory846Converter.ConversionMetrics;
import com.yt.ai.domain.inventory846.service.Inventory846GatePolicy;
import com.yt.ai.domain.inventory846.service.Inventory846Profile;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class Inventory846GatePolicyTest {

    @Test
    void defaultsUseBlockModeWithExpectedThresholds() {
        GatePolicyConfig defaults = GatePolicyConfig.defaults("default", "TARGET");
        assertEquals(GateMode.BLOCK, defaults.mode());
        assertEquals(30.0, defaults.skuDropPct());
        assertEquals(50.0, defaults.qtyChangePct());
        assertEquals(80.0, defaults.zeroRatioPct());
    }

    @Test
    void skuDropAndQtySpikeTriggerBlockedUnderDefaultBlockMode() {
        var baseline = Optional.of(new GateBaseline("b0", 100, 1000L, 0.05, 1000L));
        var current = new ConversionMetrics(60, 400L, 6, 0.10);
        var eval =
                Inventory846GatePolicy.evaluate(
                        current, baseline, GatePolicyConfig.defaults("default", "TARGET"));

        assertEquals(GateStatus.BLOCKED, eval.status());
        assertEquals(2, eval.violations().size());
        assertTrue(eval.violations().stream().anyMatch(v -> "GATE846_SKU_DROP".equals(v.errorCode())));
        assertTrue(eval.violations().stream().anyMatch(v -> "GATE846_QTY_SPIKE".equals(v.errorCode())));
    }

    @Test
    void zeroStockRatioTriggersEvenWithoutBaseline() {
        var current = new ConversionMetrics(10, 20L, 9, 0.90);
        var eval =
                Inventory846GatePolicy.evaluate(
                        current, Optional.empty(), GatePolicyConfig.defaults("default", "TARGET"));

        assertEquals(GateStatus.BLOCKED, eval.status());
        assertEquals(1, eval.violations().size());
        assertEquals("GATE846_ZERO_RATIO_HIGH", eval.violations().get(0).errorCode());
    }

    @Test
    void warnOnlyModeProducesWarnedInsteadOfBlocked() {
        var baseline = Optional.of(new GateBaseline("b0", 100, 1000L, 0.0, 1000L));
        var current = new ConversionMetrics(50, 900L, 0, 0.0);
        var policy =
                new GatePolicyConfig(
                        "default", "TARGET", GateMode.WARN_ONLY, 30.0, 50.0, 80.0, "admin", 10L);
        var eval = Inventory846GatePolicy.evaluate(current, baseline, policy);

        assertEquals(GateStatus.WARNED, eval.status());
        assertEquals(1, eval.violations().size());
        assertEquals("GATE846_SKU_DROP", eval.violations().get(0).errorCode());
    }

    @Test
    void healthyBatchPasses() {
        var baseline = Optional.of(new GateBaseline("b0", 100, 1000L, 0.05, 1000L));
        var current = new ConversionMetrics(92, 1180L, 5, 0.054);
        var eval =
                Inventory846GatePolicy.evaluate(
                        current, baseline, GatePolicyConfig.defaults("default", "TARGET"));

        assertEquals(GateStatus.PASSED, eval.status());
        assertTrue(eval.violations().isEmpty());
    }

    @Test
    void validateConfigRejectsOutOfRangeValues() {
        assertThrows(
                IllegalArgumentException.class,
                () -> Inventory846GatePolicy.validateConfig(null, 30, 50, 80));
        assertThrows(
                IllegalArgumentException.class,
                () -> Inventory846GatePolicy.validateConfig(GateMode.BLOCK, 0, 50, 80));
        assertThrows(
                IllegalArgumentException.class,
                () -> Inventory846GatePolicy.validateConfig(GateMode.BLOCK, 30, 12000, 80));
        assertThrows(
                IllegalArgumentException.class,
                () -> Inventory846GatePolicy.validateConfig(GateMode.BLOCK, 30, 50, 101));
    }

    @Test
    void converterCollectsStreamingMetricsInSinglePass() throws Exception {
        String csv = "sku,desc,qty,price,retail,wh1\n"
                + "SKU-1,Item One,25,10.50,19.99,1\n"
                + "SKU-2,Item Two,0,8.00,15.00,0\n"
                + "SKU-3,Item Three,5,12.00,22.00,1\n";
        var profile =
                new Inventory846Profile(
                        "sku",
                        "desc",
                        "qty",
                        "price",
                        "retail",
                        "VENDOR1",
                        java.util.Map.of("wh1", "WH01"));
        var xmlOut = new ByteArrayOutputStream();
        Inventory846Converter.csvToXml(
                new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), xmlOut, profile);

        var bizOut = new ByteArrayOutputStream();
        ConversionMetrics metrics =
                Inventory846Converter.mapToBusinessXmlWithMetrics(
                        new ByteArrayInputStream(xmlOut.toByteArray()),
                        bizOut,
                        profile,
                        "REF-1",
                        LocalDate.of(2026, 11, 21));

        assertEquals(3L, metrics.skuCount());
        assertEquals(30L, metrics.totalQty());
        assertEquals(1L, metrics.zeroSkuCount());
        assertEquals(1.0 / 3.0, metrics.zeroSkuRatio(), 0.0001);
    }
}
