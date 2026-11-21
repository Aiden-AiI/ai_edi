package com.yt.ai.order855;

import org.junit.jupiter.api.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository.Job;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class Order855WebhookControllerTest {
    Order855Service service; MockMvc mvc;
    @BeforeEach void setup() {
        service=mock(Order855Service.class);
        mvc=MockMvcBuilders.standaloneSetup(new Order855WebhookController(service)).build();
    }
    @Test void unauthorizedCannotReachParsingOrPersistence() throws Exception {
        doThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED,"令牌错误")).when(service).authenticate("TEST",null);
        mvc.perform(post("/api/webhooks/partners/TEST/order855").contentType("application/json").content("bad json")).andExpect(status().isUnauthorized());
        verify(service,never()).receive(anyString(),anyString());
    }
    @Test void oversizedBodyIsRejectedBeforePersistence() throws Exception {
        mvc.perform(post("/api/webhooks/partners/TEST/order855").contentType("application/json").header("Authorization","Bearer token").content("x".repeat(256*1024+1))).andExpect(status().isPayloadTooLarge());
        verify(service,never()).receive(anyString(),anyString());
    }
    @Test void validNotificationReturnsAcceptedReceiptWithoutPayloadOrToken() throws Exception {
        when(service.receive("TEST","{}")).thenReturn(new Job("job","TEST","SO1","PO1","hash","{}","x12","READY",null,"saved",1,1));
        mvc.perform(post("/api/webhooks/partners/TEST/order855").contentType("application/json").header("Authorization","Bearer token").content("{}"))
            .andExpect(status().isAccepted()).andExpect(jsonPath("$.code").value("0000")).andExpect(jsonPath("$.data.id").value("job"))
            .andExpect(jsonPath("$.data.x12").doesNotExist()).andExpect(jsonPath("$.data.token").doesNotExist());
        var sequence=inOrder(service);sequence.verify(service).authenticate("TEST","Bearer token");sequence.verify(service).receive("TEST","{}");
    }
    @Test void invalidPayloadAndConflictingConfirmationHaveDistinctStatus() throws Exception {
        when(service.receive("TEST","invalid")).thenThrow(new IllegalArgumentException("字段错误"));
        mvc.perform(post("/api/webhooks/partners/TEST/order855").contentType("application/json").content("invalid")).andExpect(status().isBadRequest());
        when(service.receive("TEST","conflict")).thenThrow(new ResponseStatusException(HttpStatus.CONFLICT,"内容冲突"));
        mvc.perform(post("/api/webhooks/partners/TEST/order855").contentType("application/json").content("conflict")).andExpect(status().isConflict());
    }
}
