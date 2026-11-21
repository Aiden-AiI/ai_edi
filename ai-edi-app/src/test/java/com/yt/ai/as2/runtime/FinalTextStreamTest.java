package com.yt.ai.as2.runtime;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class FinalTextStreamTest {
    String feed(String json, int chunk) {
        var out = new StringBuilder();
        var stream = new FinalTextStream(out::append);
        for (int i = 0; i < json.length(); i += chunk) stream.accept(json.substring(i, Math.min(json.length(), i + chunk)));
        return out.toString();
    }

    @Test
    void forwardsFinalTextAcrossArbitraryChunkBoundaries() {
        String json = "{\"action\":\"final\",\"text\":\"## 结果\\n\\n| a | b |\\n|---|---|\\n| \\\"x\\\" | \\u4e2d |\"}";
        String expected = "## 结果\n\n| a | b |\n|---|---|\n| \"x\" | 中 |";
        for (int chunk = 1; chunk <= 7; chunk++) assertEquals(expected, feed(json, chunk), "chunk=" + chunk);
    }

    @Test
    void toolDecisionsAndNestedTextAreNeverForwarded() {
        assertEquals("", feed("{\"action\":\"tool\",\"tool\":\"search\",\"arguments\":{\"text\":\"secret\"},\"summary\":\"查\"}", 3));
        assertEquals("", feed("{\"action\":\"final\",\"arguments\":{\"text\":\"nested\"}}", 2));
    }

    @Test
    void textBeforeActionIsReleasedOnlyWhenActionIsFinal() {
        assertEquals("答复", feed("{\"text\":\"答复\",\"action\":\"final\"}", 4));
        assertEquals("", feed("{\"text\":\"答复\",\"action\":\"tool\"}", 4));
    }

    @Test
    void codeFencePrefixIsIgnored() {
        assertEquals("ok", feed("```json\n{\"action\":\"final\",\"text\":\"ok\"}\n```", 5));
    }
}
