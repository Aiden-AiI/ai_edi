package com.yt.ai.webhook;

import com.yt.ai.order855.Order855Service;
import com.yt.ai.order855.Order855WebhookController;
import com.yt.ai.order856.Order856Service;
import com.yt.ai.order856.Order856WebhookController;
import java.util.List;
import org.junit.jupiter.api.*;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
class WebhookNodeControllerTest {
    WebhookNodeService service; MockMvc mvc;
    static final String PATH="/api/webhooks/partners/TEST/workflows/856/nodes/entry-1";
    @BeforeEach void setup() { service=mock(WebhookNodeService.class);mvc=MockMvcBuilders.standaloneSetup(new WebhookNodeController(service)).build(); }
    @Test void accessCheckPrecedesBodyParsingAndPersistence() throws Exception {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN,"IP不允许")).when(service).authenticate(eq("TEST"),eq("856"),eq("entry-1"),any(),anyString(),any());
        mvc.perform(post(PATH).contentType("application/json").content("not json")).andExpect(status().isForbidden());
        verify(service,never()).receive(anyString(),anyString(),anyString());
    }
    @Test void boundedPayloadAndAcceptedReceiptDoNotExposeCredentialsOrWireData() throws Exception {
        mvc.perform(post(PATH).contentType("application/json").content("x".repeat(262145))).andExpect(status().isPayloadTooLarge());
        verify(service,never()).receive(anyString(),anyString(),anyString());
        when(service.receive("TEST","856","{}")).thenReturn(new WebhookNodeService.Receipt("JOB","ASN1","PO1","READY"));
        mvc.perform(post(PATH).contentType("application/json").header("Authorization","Bearer TOKEN").content("{}"))
            .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.businessId").value("ASN1"))
            .andExpect(jsonPath("$.data.tokenHash").doesNotExist()).andExpect(jsonPath("$.data.x12").doesNotExist());
    }
    @Test void old855And856AliasesUseSameNodeSecurity() throws Exception {
        var confirmations=mock(Order855Service.class);
        var shipments=mock(Order856Service.class);
        var aliases=MockMvcBuilders.standaloneSetup(new Order855WebhookController(confirmations,service),new Order856WebhookController(shipments,service)).build();
        for(String type:List.of("855","856")) {
            doThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED,"令牌错误")).when(service).authenticateAlias(eq("TEST"),eq(type),any(),anyString(),any());
            aliases.perform(post("/api/webhooks/partners/TEST/order"+type).contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(confirmations,shipments);
    }
}
