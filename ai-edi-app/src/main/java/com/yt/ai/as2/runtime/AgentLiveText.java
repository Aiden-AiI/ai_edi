package com.yt.ai.as2.runtime;

import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * Instance-local preview of an answer while the model is still generating it. The persisted message
 * stays authoritative; a stream served by another instance simply falls back to message snapshots.
 */
@Service
public class AgentLiveText {
    public static final int MAX_CHARS = 65536;
    public record Snapshot(long generation, String text) {}
    private static final class Live {
        long generation;
        final StringBuilder text = new StringBuilder();
    }
    private final ConcurrentHashMap<String, Live> live = new ConcurrentHashMap<>();

    /** Starts a new answer attempt; clients discard text from earlier generations. */
    public void reset(String taskId) {
        if (taskId == null) return;
        live.compute(taskId, (id, old) -> {
            var next = old == null ? new Live() : old;
            synchronized (next) { next.generation++; next.text.setLength(0); }
            return next;
        });
    }

    public void append(String taskId, String delta) {
        if (taskId == null || delta == null || delta.isEmpty()) return;
        var entry = live.get(taskId);
        if (entry == null) return;
        synchronized (entry) {
            int room = MAX_CHARS - entry.text.length();
            if (room > 0) entry.text.append(delta, 0, Math.min(room, delta.length()));
        }
    }

    public Snapshot snapshot(String taskId) {
        var entry = taskId == null ? null : live.get(taskId);
        if (entry == null) return null;
        synchronized (entry) { return new Snapshot(entry.generation, entry.text.toString()); }
    }

    public void clear(String taskId) { if (taskId != null) live.remove(taskId); }
}
