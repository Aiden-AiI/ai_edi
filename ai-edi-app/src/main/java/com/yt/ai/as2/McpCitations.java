package com.yt.ai.as2;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Links a model may cite, taken from an MCP tool result. */
public final class McpCitations {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern MARKDOWN = Pattern.compile("\\[([^\\]\\n]{1,160})\\]\\((https?://[^\\s)]{1,500})\\)");
    private static final int LIMIT = 8;

    private McpCitations() {}

    public static List<Map<String, String>> from(String text) {
        var found = new LinkedHashMap<String, String>();
        if (text != null && text.stripLeading().startsWith("{") || text != null && text.stripLeading().startsWith("[")) {
            try { collect(JSON.readTree(text), found); }
            catch (Exception ignored) { /* Plain text still contributes Markdown links. */ }
        }
        if (text != null) {
            Matcher matcher = MARKDOWN.matcher(text);
            while (matcher.find() && found.size() < LIMIT) add(found, matcher.group(2), matcher.group(1));
        }
        return found.entrySet().stream().limit(LIMIT).map(e -> Map.of("label", e.getValue(), "url", e.getKey())).toList();
    }

    private static void collect(JsonNode node, Map<String, String> found) {
        if (node == null || found.size() >= LIMIT) return;
        if (node.isObject()) {
            add(found, node.path("url").asText(""), node.path("title").asText(""));
            node.forEach(child -> collect(child, found));
        } else if (node.isArray()) node.forEach(child -> collect(child, found));
    }

    private static void add(Map<String, String> found, String url, String title) {
        if (found.size() >= LIMIT || url == null) return;
        String link = url.strip();
        if (!link.startsWith("https://") && !link.startsWith("http://")) return;
        if (link.indexOf(' ') >= 0 || link.indexOf('\n') >= 0) return;
        String label = title == null || title.isBlank() ? link : title.strip();
        if (label.length() > 160) label = label.substring(0, 160);
        found.putIfAbsent(link, label);
    }
}
