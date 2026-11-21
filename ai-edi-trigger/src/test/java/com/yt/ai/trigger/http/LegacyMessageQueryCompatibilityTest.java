package com.yt.ai.trigger.http;

import com.yt.ai.cases.admin.AdminQueryService;
import com.yt.ai.domain.monitor.adapter.repository.IMessageRepository;
import com.yt.ai.domain.monitor.model.entity.MessageEntity;
import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.List;
import java.util.Optional;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LegacyMessageQueryCompatibilityTest {
    @Test void historicalListAndDetailKeepOldIdentifiersAndFileReferences() throws Exception {
        var repository = mock(IMessageRepository.class);
        var message = MessageEntity.builder().id(42L).messageNo("HISTORY-42").partnerCode("TEST")
                .rawPath("x12/in/20250101/history.x12").payloadPath("x12/in/20250101/history.x12").build();
        when(repository.list("TEST", null, null, 50)).thenReturn(List.of(message));
        when(repository.findByMessageNo("HISTORY-42")).thenReturn(Optional.of(message));
        when(repository.listInterchanges(42L)).thenReturn(List.of());
        when(repository.listLogs(42L)).thenReturn(List.of());
        var mvc = MockMvcBuilders.standaloneSetup(new AdminMessageController(new AdminQueryService(mock(IPartnerRepository.class), repository))).build();
        mvc.perform(get("/api/admin/messages").param("partnerCode", "TEST"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].messageNo").value("HISTORY-42"))
                .andExpect(jsonPath("$.data[0].rawPath").value("x12/in/20250101/history.x12"));
        mvc.perform(get("/api/admin/messages/HISTORY-42"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.message.messageNo").value("HISTORY-42"));
        verify(repository).listInterchanges(42L);
        verify(repository).listLogs(42L);
        verify(repository, never()).save(any());
    }
}
