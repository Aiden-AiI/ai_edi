package com.yt.ai.domain.ai.model;

import com.fasterxml.jackson.databind.JsonNode;

/** Tool transport success and business evidence are deliberately separate facts. */
public record ToolOutcome(Status status, String businessStatus, String errorCode, boolean retryable, JsonNode data) {
    public enum Status { SUCCESS, EMPTY, PARTIAL, ERROR, TIMEOUT, UNKNOWN_EFFECT }
    public ToolOutcome {
        if (status == null) throw new IllegalArgumentException("工具结果缺少状态");
        businessStatus = businessStatus == null ? "UNKNOWN" : businessStatus;
        errorCode = errorCode == null ? "" : errorCode;
        data = data == null ? null : data.deepCopy();
    }
    @Override public JsonNode data() { return data == null ? null : data.deepCopy(); }
    public boolean satisfiesGoal() { return status == Status.SUCCESS || status == Status.EMPTY; }
    public static ToolOutcome success() { return new ToolOutcome(Status.SUCCESS, "UNKNOWN", "", false, null); }
}
