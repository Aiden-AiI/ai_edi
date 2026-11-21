package com.yt.ai.as2.runtime;

import java.util.function.Consumer;

/**
 * Incrementally reads a streamed agent decision and forwards only the top-level "text" of a
 * {"action":"final"} object. Tool decisions, nested arguments and summaries are never forwarded.
 */
public final class FinalTextStream implements Consumer<String> {
    private final Consumer<String> sink;
    private int depth;
    private boolean inString, escape, readingKey, expectingValue, streamingText;
    private int unicodeDigits = -1;
    private final StringBuilder unicode = new StringBuilder(4);
    private final StringBuilder key = new StringBuilder();
    private final StringBuilder value = new StringBuilder();
    private String lastKey = "", action = "", pendingText;
    private final StringBuilder out = new StringBuilder();

    public FinalTextStream(Consumer<String> sink) { this.sink = sink; }

    @Override public void accept(String chunk) {
        if (chunk == null || chunk.isEmpty()) return;
        for (int i = 0; i < chunk.length(); i++) step(chunk.charAt(i));
        if (!out.isEmpty()) { sink.accept(out.toString()); out.setLength(0); }
    }

    private void step(char c) {
        if (inString) { stringChar(c); return; }
        switch (c) {
            case '"' -> {
                inString = true;
                if (depth != 1) return;
                readingKey = !expectingValue;
                if (readingKey) key.setLength(0);
                else { value.setLength(0); streamingText = lastKey.equals("text") && action.equals("final"); }
            }
            case ':' -> { if (depth == 1) expectingValue = true; }
            case ',' -> { if (depth == 1) expectingValue = false; }
            case '{', '[' -> depth++;
            case '}', ']' -> depth--;
            default -> { }
        }
    }

    private void stringChar(char c) {
        if (unicodeDigits >= 0) {
            unicode.append(c);
            if (unicode.length() == 4) {
                unicodeDigits = -1;
                try { append((char) Integer.parseInt(unicode.toString(), 16)); } catch (NumberFormatException ignored) { }
                unicode.setLength(0);
            }
            return;
        }
        if (escape) {
            escape = false;
            switch (c) {
                case 'n' -> append('\n');
                case 't' -> append('\t');
                case 'r' -> append('\r');
                case 'b' -> append('\b');
                case 'f' -> append('\f');
                case 'u' -> unicodeDigits = 0;
                default -> append(c);
            }
            return;
        }
        if (c == '\\') { escape = true; return; }
        if (c == '"') { inString = false; endString(); return; }
        append(c);
    }

    private void append(char c) {
        if (depth != 1) return;
        if (readingKey) key.append(c);
        else {
            value.append(c);
            if (streamingText) out.append(c);
        }
    }

    private void endString() {
        if (depth != 1) return;
        if (readingKey) { lastKey = key.toString(); readingKey = false; return; }
        if (lastKey.equals("action")) {
            action = value.toString();
            if (action.equals("final") && pendingText != null) { out.append(pendingText); pendingText = null; }
        } else if (lastKey.equals("text") && !streamingText) pendingText = value.toString();
        streamingText = false;
    }
}
