package com.yt.ai.domain.mapping.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Editor-only source scaffold. It never replaces saved templates or changes runtime rules. */
public final class Order850MappingPreset {
    private Order850MappingPreset() { }
    public static OrderMappingEngine.Config forEditor(OrderMappingEngine.Config c) {
        if (c.sourceTemplate() != null && !c.sourceTemplate().isBlank()) return c;
        try (var input = Order850MappingPreset.class.getResourceAsStream("/mapping/order850-source.xml")) {
            if (input == null) throw new IllegalStateException("Missing 850 source preset");
            return new OrderMappingEngine.Config(c.revision(), c.rules(), c.template(), c.detailPath(),
                new String(input.readAllBytes(), StandardCharsets.UTF_8), "内置850示例.xml",
                c.targetName() == null && c.template() == null ? "内置850订单JSON" : c.targetName(),
                c.sourceLoop(), c.outputFormat(), c.targetXmlTemplate());
        } catch (IOException e) { throw new IllegalStateException("850模板加载失败", e); }
    }
}
