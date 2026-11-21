package com.yt.ai.domain.ai.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.LinkedHashMap;

/** Provider usage is distinct from a conservative context-size estimate and a priced estimate. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AgentTelemetry(List<ModelCall> modelCalls, Context context, List<PlanStep> plan, List<Evidence> evidence, ResumeInfo resume,
                             @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Replan> replans) {
    public AgentTelemetry(List<ModelCall> modelCalls,Context context,List<PlanStep> plan,List<Evidence> evidence,ResumeInfo resume) {
        this(modelCalls,context,plan,evidence,resume,List.of());
    }
    public AgentTelemetry(List<ModelCall> modelCalls,Context context,List<PlanStep> plan,List<Evidence> evidence) {
        this(modelCalls,context,plan,evidence,null);
    }
    public AgentTelemetry { modelCalls=List.copyOf(modelCalls); plan=List.copyOf(plan); evidence=List.copyOf(evidence); replans=replans==null?List.of():List.copyOf(replans); }
    public AgentTelemetry interrupted() {
        return new AgentTelemetry(modelCalls,context,plan.stream().map(step->step.status().equals("RUNNING")
                ? new PlanStep(step.goalId(),step.intent(),step.tool(),step.dependsOn(),"INTERRUPTED",step.attempts()) : step).toList(),evidence,resume,replans);
    }
    public record Replan(int revision,int iteration,String goalId,String reason,List<String> retainedGoals,List<String> disabledGoals,List<String> eligibleGoals) {
        public Replan { retainedGoals=List.copyOf(retainedGoals);disabledGoals=List.copyOf(disabledGoals);eligibleGoals=List.copyOf(eligibleGoals); }
    }
    public record ResumeInfo(String sourceTaskId,String rootTaskId,int resumeDepth,int retainedGoals) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Usage(Long inputTokens, Long outputTokens, Long cachedInputTokens, Long cacheWriteTokens,
                        Long reasoningTokens, String source) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ModelCall(String requestId, String phase, String requestedModel, String reportedModel,
                            String status, long elapsedMs, long inputBytes, int outputLimit, Usage usage,
                            BigDecimal estimatedCost, String currency, String priceVersion,
                            Long firstTokenMs, String provider, Boolean streamed) {
        public ModelCall(String requestId,String phase,String requestedModel,String reportedModel,String status,long elapsedMs,
                         long inputBytes,int outputLimit,Usage usage,BigDecimal estimatedCost,String currency,String priceVersion) {
            this(requestId,phase,requestedModel,reportedModel,status,elapsedMs,inputBytes,outputLimit,usage,estimatedCost,currency,priceVersion,null,null,null);
        }
    }
    public record Context(int configuredWindow, int outputReserve, long inputByteUpperBound, long inputLimit,
                          long compressionTrigger, long compressionTarget, int compactedResults, String countingMethod) {}
    public record PlanStep(String goalId, String intent, String tool, List<String> dependsOn, String status, int attempts) {
        public PlanStep { dependsOn=List.copyOf(dependsOn); }
    }
    public record Evidence(String id, String tool, String arguments, String status, String text, boolean truncated,
                           @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Map<String,String>> references) {
        public Evidence {
            references = references == null ? List.of() : references.stream().map(reference->Collections.unmodifiableMap(new LinkedHashMap<>(reference))).toList();
        }
        public Evidence(String id,String tool,String arguments,String status,String text,boolean truncated) {
            this(id,tool,arguments,status,text,truncated,List.of());
        }
    }
}
