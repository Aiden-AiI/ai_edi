package com.yt.ai.as2.intent;

/** Models often wrap the requested JSON in a Markdown fence or a sentence; only the outermost object is protocol. */
public final class ModelJson {
    private ModelJson() {}

    public static String object(String reply) {
        if (reply == null) return null;
        String text = reply.strip().replaceFirst("^```[A-Za-z]*\\s*", "").replaceFirst("\\s*```$", "").strip();
        if (text.startsWith("{")) return text;
        int start = text.indexOf('{'), end = text.lastIndexOf('}');
        return start >= 0 && end > start ? text.substring(start, end + 1) : text;
    }
}
