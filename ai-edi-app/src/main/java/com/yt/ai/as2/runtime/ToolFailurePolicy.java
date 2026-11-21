package com.yt.ai.as2.runtime;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.sql.SQLTransientException;
import java.util.Set;
import java.util.concurrent.TimeoutException;

/** Retry permission is server owned. A draft or external tool is never automatically replayed. */
public final class ToolFailurePolicy {
    private static final Set<String> READ_ONLY=Set.of("list_partners","get_self_as2_config","get_partner_config","search_orders","search_order","get_order_status");
    private ToolFailurePolicy() {}
    public static boolean readOnly(String tool) { return READ_ONLY.contains(tool); }
    public static String failureCode(String tool,Throwable failure) {
        for(Throwable cause=failure;cause!=null;cause=cause.getCause()) {
            if(cause instanceof SecurityException) return "ACCESS_DENIED";
            if(cause instanceof IllegalArgumentException) return "INVALID_TOOL_ARGUMENTS";
        }
        return isTimeout(failure)?"TOOL_TIMEOUT":mayRetry(tool,failure)?"TRANSIENT_FAILURE":"TOOL_ERROR";
    }
    public static boolean isTimeout(Throwable failure) {
        for(Throwable cause=failure;cause!=null;cause=cause.getCause())
            if(cause instanceof TimeoutException || cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) return true;
        return false;
    }
    public static boolean mayRetry(String tool,Throwable failure) {
        if(!READ_ONLY.contains(tool)) return false;
        for(Throwable cause=failure;cause!=null;cause=cause.getCause()) {
            if(cause instanceof SQLTransientException || cause instanceof HttpTimeoutException
                    || cause instanceof SocketTimeoutException || cause instanceof ConnectException
                    || cause instanceof TimeoutException) return true;
        }
        return false;
    }
}
