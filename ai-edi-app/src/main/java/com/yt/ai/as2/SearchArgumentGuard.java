package com.yt.ai.as2;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.regex.Pattern;

/** Stops partner identifiers and this system's address from leaving in a web search. */
public final class SearchArgumentGuard {
    public static final String MESSAGE = "搜索词包含本系统的伙伴或地址，请改写成不含业务数据的公开问题";

    private SearchArgumentGuard() {}

    public static void check(JsonNode args, Collection<String> sensitive) {
        var texts = new ArrayList<String>();
        collect(args, texts);
        String blob = String.join("\n", texts);
        for (String raw : sensitive) {
            if (raw == null) continue;
            String term = raw.strip();
            if (term.length() < 2) continue;
            boolean hit = term.matches("[A-Za-z0-9_-]{2,3}")
                    ? Pattern.compile("(?i)(?<![A-Za-z0-9])" + Pattern.quote(term) + "(?![A-Za-z0-9])").matcher(blob).find()
                    : blob.toLowerCase(Locale.ROOT).contains(term.toLowerCase(Locale.ROOT));
            if (hit) throw new IllegalArgumentException(MESSAGE);
        }
    }

    private static void collect(JsonNode node, List<String> texts) {
        if (node == null || node.isNull()) return;
        if (node.isTextual()) texts.add(node.asText());
        else if (node.isArray() || node.isObject()) node.forEach(child -> collect(child, texts));
    }
}
