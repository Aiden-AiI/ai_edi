package com.yt.ai.as2;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class AiModelStreamAccumulatorTest {
    final ObjectMapper json = new ObjectMapper();

    @Test
    void foldsDeltasFinishReasonAndTrailingUsage() throws Exception {
        var deltas = new ArrayList<String>();
        var acc = new AiModelService.SseAccumulator(json, deltas::add, System.nanoTime(), 10_000);
        assertFalse(acc.line(": keepalive"));
        assertFalse(acc.line("data: {\"model\":\"deepseek-chat\",\"choices\":[{\"delta\":{\"role\":\"assistant\",\"content\":\"\"}}]}"));
        assertFalse(acc.line("data: {\"choices\":[{\"delta\":{\"content\":\"你\"}}]}"));
        assertFalse(acc.line("data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"hidden\"}}]}"));
        assertFalse(acc.line("data: {\"choices\":[{\"delta\":{\"content\":\"好\"},\"finish_reason\":\"stop\"}]}"));
        assertFalse(acc.line("data: {\"choices\":[],\"usage\":{\"prompt_tokens\":120,\"completion_tokens\":8,\"prompt_tokens_details\":{\"cached_tokens\":100}}}"));
        assertTrue(acc.line("data: [DONE]"));
        var reply = acc.reply();
        assertEquals("你好", reply.content());
        assertEquals(java.util.List.of("你", "好"), deltas);
        assertEquals("stop", reply.finishReason());
        assertEquals("deepseek-chat", reply.model());
        assertEquals(120L, reply.usage().inputTokens());
        assertEquals(100L, reply.usage().cachedInputTokens());
        assertNotNull(reply.firstTokenMs());
    }

    @Test
    void providerIgnoringStreamFlagStillYieldsBlockingReply() throws Exception {
        var acc = new AiModelService.SseAccumulator(json, d -> fail("no deltas"), System.nanoTime(), 10_000);
        acc.line("{\"model\":\"m\",\"choices\":[{\"message\":{\"content\":\"整段\"},\"finish_reason\":\"stop\"}],");
        acc.line("\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":2}}");
        var reply = acc.reply();
        assertEquals("整段", reply.content());
        assertEquals(2L, reply.usage().outputTokens());
    }

    @Test
    void streamedErrorAndOversizeAreRejected() {
        var acc = new AiModelService.SseAccumulator(json, d -> { }, System.nanoTime(), 4);
        assertThrows(IllegalStateException.class, () -> acc.line("data: {\"error\":{\"message\":\"quota\"}}"));
        var small = new AiModelService.SseAccumulator(json, d -> { }, System.nanoTime(), 4);
        assertThrows(IllegalStateException.class, () -> small.line("data: {\"choices\":[{\"delta\":{\"content\":\"12345\"}}]}"));
    }

    @Test
    void failingPreviewSinkDoesNotFailTheCall() throws Exception {
        var acc = new AiModelService.SseAccumulator(json, d -> { throw new IllegalStateException("ui"); }, System.nanoTime(), 100);
        acc.line("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}");
        assertEquals("ok", acc.reply().content());
    }
}
