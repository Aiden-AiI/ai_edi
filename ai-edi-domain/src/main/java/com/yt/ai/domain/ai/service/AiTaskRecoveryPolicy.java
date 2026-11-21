package com.yt.ai.domain.ai.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.Set;

/** Pure state transition. Recovery never replays tools, sends orders, or applies configuration. */
public final class AiTaskRecoveryPolicy {
    private AiTaskRecoveryPolicy() {}
    public static ObjectNode interrupt(String kind, ObjectNode current, boolean restarted, Instant now) {
        if (!Set.of("QUEUED", "RUNNING", "APPLYING").contains(current.path("status").asText())) return null;
        var next = current.deepCopy();
        if (kind.equals("PLAN")) {
            next.put("status", "REVIEW_REQUIRED").put("detail", "保存任务中断，请核对伙伴档案，未自动重试。");
        } else {
            next.put("status", "ERROR");
            String error = restarted ? "执行因服务重启中断，请核对已完成的工具记录后重新发起。" : "AI任务已超时或因服务重启中断，请核对后重新发起。";
            if (kind.equals("MESSAGE")) next.put("text", error);
            else next.put("error", error).put("updatedAt", now.toString());
            if (next.get("execution") instanceof ObjectNode execution) {
                execution.put("status", "ERROR").put("stopReason", restarted ? "RESTARTED" : "TIMEOUT");
                for(var plan : execution.path("telemetry").path("plan"))
                    if(plan instanceof ObjectNode node && node.path("status").asText().equals("RUNNING")) node.put("status","INTERRUPTED");
                for (var step : execution.path("steps"))
                    if (step instanceof ObjectNode node && node.path("status").asText().equals("RUNNING")) node.put("status", "ERROR");
            }
        }
        return next;
    }
}
