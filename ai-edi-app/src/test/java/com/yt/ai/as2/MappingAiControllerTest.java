package com.yt.ai.as2;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class MappingAiControllerTest {
    @Test void baseUrlMatchesGatewayAndDoesNotDuplicateV1(){assertEquals("https://apihub.agnes-ai.com/v1/chat/completions",MappingAiController.resolveUrl("","https://apihub.agnes-ai.com","/v1/chat/completions"));assertEquals("https://example.com/v1/chat/completions",MappingAiController.resolveUrl("","https://example.com/v1/","/v1/chat/completions"));}
    @Test void oldFullUrlOverridesBaseAndUnsafeEndpointsAreRejected(){assertEquals("https://example.com/custom",MappingAiController.resolveUrl("https://example.com/custom","https://base.com","/v1/chat/completions"));for(String url:new String[]{"http://example.com","https://key@example.com","https://example.com?q=secret","https://example.com#key"})assertThrows(IllegalArgumentException.class,()->MappingAiController.resolveUrl(url,"",""));}
    @Test void localModelGatewayMayUseHttpButOtherHttpDestinationsRemainBlocked() {
        assertEquals("http://127.0.0.1:18326/v1/chat/completions",
                MappingAiController.resolveUrl("", "http://127.0.0.1:18326", "/v1/chat/completions"));
        assertEquals("http://[::1]:18326/v1/chat/completions",
                MappingAiController.resolveUrl("", "http://[::1]:18326", "/v1/chat/completions"));
        for (String url : new String[]{"http://localhost:18326", "http://127.0.0.2:18326",
                "http://127.0.0.1.evil.example", "http://127.0.0.1:18326?q=key",
                "http://user@127.0.0.1:18326", "http://[::1]:18326#fragment"})
            assertThrows(IllegalArgumentException.class, () -> MappingAiController.resolveUrl(url, "", ""));
    }
    @Test void statusUsesSharedModelSettingsWithoutExposingKey()throws Exception{var orders=mock(Order850Runtime.class);var models=mock(AiModelService.class);when(models.view()).thenReturn(new AiModelService.View(1,true,"Custom","https://example.com","/v1/chat/completions","deepseek-chat",65536,8192,0,1,60000,true,"SAVED"));var controller=new MappingAiController(orders,new ObjectMapper(),models);var status=controller.status("TEST").getData();assertEquals(true,status.get("configured"));assertEquals("deepseek-chat",status.get("model"));assertFalse(status.containsKey("apiKey"));}
    @Test void comparisonSeparatesTypeAndValueDifferences()throws Exception{var json=new ObjectMapper();var out=new ArrayList<String>();MappingAiController.compare(json.readTree("{\"qty\":1}"),json.readTree("{\"qty\":\"1\"}"),"$",out);assertFalse(out.isEmpty());out.clear();MappingAiController.compare(json.readTree("{\"qty\":1.0}"),json.readTree("{\"qty\":1}"),"$",out);assertTrue(out.isEmpty());}
}
