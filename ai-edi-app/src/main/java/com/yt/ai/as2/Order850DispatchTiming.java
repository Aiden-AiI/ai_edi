package com.yt.ai.as2;

/** Shared timing budget for an HTTP dispatch and its database ownership. */
final class Order850DispatchTiming {
    static final int DEFAULT_HTTP_TIMEOUT_MS = 60_000;
    private static final long RESPONSE_GRACE_MS = 1_000;
    private static final long COMPLETION_MARGIN_MS = 30_000;

    private Order850DispatchTiming() {
    }

    static long responseWaitMs(int requestTimeoutMs) {
        return requestTimeoutMs + RESPONSE_GRACE_MS;
    }

    static long leaseMs(long configuredLeaseMs, int requestTimeoutMs) {
        // Include snapshot preparation and result persistence, beyond the HTTP response window.
        return Math.max(configuredLeaseMs, responseWaitMs(requestTimeoutMs) + COMPLETION_MARGIN_MS);
    }
}
