package com.yt.ai.outbound;

import java.util.concurrent.TimeUnit;

/** Stateless lifecycle decisions shared by 855 and 856; transport and persistence remain in their services. */
public final class OutboundSendPolicy {
    // Supported AS2 connect (10m) + response (60m) + preparation/MDN persistence (5m).
    // This is a lease/slot budget, not a hard deadline for every external request.
    public static final long LEASE_MS = TimeUnit.MINUTES.toMillis(75);

    private OutboundSendPolicy() { }

    public record Result(String state, String detail) { }

    /** Classifies the existing transport result; it does not perform or relax MDN verification. */
    public static Result completed(String as2Status, String detail) {
        String state = ("MDN_VERIFIED".equals(as2Status) || "SENT_NO_MDN".equals(as2Status)) ? "SENT"
                : "WAITING_MDN".equals(as2Status) ? "WAITING_MDN"
                : "SEND_FAILED".equals(as2Status) ? "ERROR" : "UNCONFIRMED";
        return new Result(state, detail);
    }

    public static Result failed(boolean transportStarted) {
        if (transportStarted)
            return new Result("UNCONFIRMED", "发送异常，送达情况待核对；禁止自动重发");
        return new Result("ERROR", "发送准备失败，请核对伙伴配置");
    }
}
