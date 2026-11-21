package com.yt.ai.domain.mapping.service;

import com.yt.ai.domain.translation.model.valobj.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class MappingFormatsTest {
    private final X12Delimiters d = new X12Delimiters('*', '^', '>', null);
    @Test void jsonSourceAndX12TemplateUseTheSameRulesForEveryItem() throws Exception {
        var target = MappingFormats.x12Template("BAK*00*AC*~PO1*1*2~DTM*017*20261007~CTT*1~");
        var config = new OrderMappingEngine.Config(0, List.of(
            new OrderMappingEngine.Rule("ORDER", "order/id", "BAK.BAK03", "COPY", "", true),
            new OrderMappingEngine.Rule("DETAIL", "line", "PO1.PO101", "COPY", "", true),
            new OrderMappingEngine.Rule("DETAIL", "qty", "PO1.PO102", "NUMBER", "", true),
            new OrderMappingEngine.Rule("DETAIL", "order/date", "DTM.DTM02", "COPY", "", true, "ROOT")),
            target.template(), "PO1Loop", null, null, null, "order/items", "X12", null);
        var result = GenericXmlMappingEngine.apply("{\"order\":{\"id\":\"PO\",\"date\":\"20261008\",\"items\":[{\"line\":\"1\",\"qty\":2},{\"line\":\"2\",\"qty\":3}]}}", config);
        assertTrue(result.output().contains("PO1*2*3~"));
        assertEquals(2, result.json().path("PO1Loop").size());
        assertTrue(MappingFormats.x12(result.json(), d).contains("DTM*017*20261008^"));
    }
    @Test void businessTargetsCannotOverrideSharedEnvelopeOrInjectDelimiters() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> MappingFormats.segments(MappingFormats.json("{\"ISA\":{\"ISA01\":\"00\"}}"), d));
        assertThrows(IllegalArgumentException.class, () -> MappingFormats.segments(MappingFormats.json("{\"BAK\":{\"BAK03\":\"BAD*ID\"}}"), d));
        assertThrows(Exception.class, () -> MappingFormats.json("{\"x\":1,\"x\":2}"));
        assertThrows(Exception.class, () -> MappingFormats.json("{} {}"));
        assertThrows(Exception.class, () -> MappingFormats.source("<!DOCTYPE a [<!ENTITY e SYSTEM 'file:///etc/passwd'>]><a>&e;</a>"));
    }
}
