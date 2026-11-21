package com.yt.ai.inventory846;

import com.yt.ai.as2.FunctionalAckQueryService;
import com.yt.ai.infrastructure.storage.Inventory846Files;
import com.yt.ai.webhook.WebhookNodeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class Inventory846WebhookAuthTest {
    WebhookNodeService webhook;
    Inventory846Service service;
    MockMvc mvc;

    @BeforeEach
    void setup() {
        webhook = mock(WebhookNodeService.class);
        service = mock(Inventory846Service.class);
        mvc = MockMvcBuilders.standaloneSetup(new Inventory846Controller(
            service, webhook, mock(FunctionalAckQueryService.class), mock(Inventory846Files.class), new InventoryFileDownloads())).build();
    }

    @Test
    void webhookReceiveAndStatusRequireTokenBeforeBusinessWork() throws Exception {
        doThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Webhook令牌缺失或错误"))
            .when(webhook).authenticate(eq("P"), eq("846"), eq("WEBHOOK"), isNull(), any(), any());
        mvc.perform(post("/api/webhooks/partners/P/workflows/846/nodes/WEBHOOK")
                .contentType("text/csv").content("sku,qty\n"))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/webhooks/partners/P/workflows/846/nodes/WEBHOOK/jobs/job-1"))
            .andExpect(status().isUnauthorized());
        verify(service, never()).receive(anyString(), any(), any(), any(), anyLong(), any());
        verify(service, never()).get(anyString(), anyString());
    }
}
