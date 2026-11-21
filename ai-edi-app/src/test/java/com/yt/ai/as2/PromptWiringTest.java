package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import com.yt.ai.prompt.PromptCatalog;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PromptWiringTest {
    @Test void mappingEditUsesFileTemplatesAndPreservesLiteralUserData() throws Exception {
        var json = new ObjectMapper();
        var orders = mock(Order850Runtime.class);
        var models = mock(AiModelService.class);
        var config = new OrderMappingEngine.Config(3,
                List.of(new OrderMappingEngine.Rule("ORDER", "Id", "id", "COPY", "", true)),
                json.readTree("{\"id\":\"\"}"), null);
        String instruction = "保留{{draft}}、$1与\\路径，不修改其他规则";
        when(models.complete(anyString(), anyString())).thenReturn(json.writeValueAsString(config));
        var response = new MappingAiController(orders, json, models)
                .draft("B", new MappingAiController.Request(instruction, config));
        verify(models).complete(PromptCatalog.MAPPING_SYSTEM.text(),
                PromptCatalog.MAPPING_EDIT.render(Map.of("draft", json.writeValueAsString(config), "instruction", instruction)));
        assertEquals(3, response.getData().revision());
        assertEquals(config.rules(), response.getData().rules());
        verify(orders).mapConfiguration("B");
        verifyNoMoreInteractions(orders); // A generated draft is not applied.
    }
}
