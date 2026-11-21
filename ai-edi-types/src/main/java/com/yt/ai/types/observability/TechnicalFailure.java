package com.yt.ai.types.observability;

import java.sql.SQLException;
import java.util.*;

/** Bounded technical evidence, intentionally excluding exception messages and payload contents. */
public final class TechnicalFailure {
    private TechnicalFailure() { }
    public record Cause(String type, String sqlState, Integer vendorCode, List<StackTraceElement> frames) { }
    public record Evidence(List<Cause> causes, boolean truncated) { }

    public static Evidence capture(Throwable failure) {
        List<Cause> causes = new ArrayList<>();
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean truncated = false;
        while (failure != null && causes.size() < 8 && visited.add(failure)) {
            StackTraceElement[] frames = failure.getStackTrace();
            truncated |= frames.length > 12;
            String sqlState = null;
            Integer vendorCode = null;
            if (failure instanceof SQLException sql) {
                String state = sql.getSQLState();
                sqlState = state != null && state.matches("[A-Z0-9]{5}") ? state : null;
                vendorCode = sql.getErrorCode();
            }
            causes.add(new Cause(failure.getClass().getName(), sqlState, vendorCode,
                    List.copyOf(Arrays.asList(Arrays.copyOf(frames, Math.min(frames.length, 12))))));
            failure = failure.getCause();
        }
        return new Evidence(List.copyOf(causes), truncated || failure != null);
    }
}
