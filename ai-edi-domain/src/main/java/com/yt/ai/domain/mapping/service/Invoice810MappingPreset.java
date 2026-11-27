package com.yt.ai.domain.mapping.service;

import com.fasterxml.jackson.databind.ObjectMapper;

public final class Invoice810MappingPreset {

    private Invoice810MappingPreset() {}

    public static OrderMappingEngine.Config defaults() {
        try (var input = Invoice810MappingPreset.class.getResourceAsStream("/mapping/invoice810-map.json")) {
            if (input == null) {
                throw new IllegalStateException("Missing 810 mapping preset");
            }
            var c = new ObjectMapper().readValue(input, OrderMappingEngine.Config.class);
            return new OrderMappingEngine.Config(
                    c.revision(),
                    c.rules(),
                    c.template(),
                    null,
                    MappingFormats.source(c.sourceTemplate()),
                    c.sourceName(),
                    c.targetName(),
                    null,
                    c.outputFormat(),
                    null,
                    c.loops());
        } catch (Exception e) {
            throw new IllegalStateException("810映射模板加载失败", e);
        }
    }
}
