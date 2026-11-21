package com.yt.ai.as2;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AgentMessageStreamTest {
    @Test void streamsOwnedMessageAndClosesAtTerminalStatus() throws Exception {
        var agent = mock(EdiAgentService.class);
        var message = new EdiAgentService.Message("task", "conversation", "assistant", "完成", "COMPLETED", "", List.of(), Instant.now().toString());
        when(agent.assistantMessage("conversation", "task")).thenReturn(message);
        var streams = new AgentMessageStreamService(agent);
        try {
            var mvc = MockMvcBuilders.standaloneSetup(new EdiAgentController(agent, streams)).build();
            var response = mvc.perform(get("/api/admin/ai/conversations/conversation/messages/task/stream"))
                    .andExpect(request().asyncStarted()).andReturn();
            response.getAsyncResult(3000);
            mvc.perform(asyncDispatch(response)).andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith("text/event-stream"))
                    .andExpect(content().string(org.hamcrest.Matchers.containsString("event:message")))
                    .andExpect(content().string(org.hamcrest.Matchers.containsString("COMPLETED")));
            verify(agent, atLeast(2)).assistantMessage("conversation", "task");
        } finally {
            streams.shutdown();
        }
    }
}
