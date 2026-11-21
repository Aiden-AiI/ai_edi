package com.yt.ai.as2.runtime;

import com.yt.ai.as2.AiModelService;
import com.yt.ai.as2.intent.IntentExecutionContract;
import com.yt.ai.domain.ai.model.AgentTelemetry;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/** Task-local accumulator. Only metadata and sanitized evidence are kept; no prompts or reasoning. */
public final class AgentTrace implements AutoCloseable {
    private static final ThreadLocal<AgentTrace> CURRENT=new ThreadLocal<>();
    private final AgentTrace previous;
    private final List<AgentTelemetry.ModelCall> calls=new ArrayList<>();
    private final List<AgentTelemetry.Evidence> evidence=new ArrayList<>();
    private final Map<String,AgentTelemetry.PlanStep> plan=new LinkedHashMap<>();
    private AgentTelemetry.Context context;
    private AgentTelemetry.ResumeInfo resume;
    private final List<AgentTelemetry.Replan> replans=new ArrayList<>();
    public static void replan(AgentTelemetry.Replan report) { if(CURRENT.get()!=null) CURRENT.get().replans.add(report); }
    private String phase="GENERAL";
    private AgentModelPolicyService.Profile modelOverride;
    private final Map<Object,AiModelService.Config> modelConfigs=new IdentityHashMap<>();
    private final Map<Object,AgentModelPolicyService.Settings> modelPolicies=new IdentityHashMap<>();
    public static AiModelService.Config modelConfig(Object owner,Callable<AiModelService.Config> loader) throws Exception {
        var trace=CURRENT.get(); if(trace==null) return loader.call();
        var saved=trace.modelConfigs.get(owner);
        if(saved==null) { saved=loader.call(); trace.modelConfigs.put(owner,saved); }
        return saved;
    }
    public static AgentModelPolicyService.Settings modelPolicy(Object owner,Supplier<AgentModelPolicyService.Settings> loader) {
        var trace=CURRENT.get(); if(trace==null) return loader.get();
        return trace.modelPolicies.computeIfAbsent(owner,key->loader.get());
    }
    private AgentTrace() { previous=CURRENT.get(); CURRENT.set(this); }
    public static AgentTrace open() { return new AgentTrace(); }
    public static String phase() { return CURRENT.get()==null ? "GENERAL" : CURRENT.get().phase; }
    public static AgentModelPolicyService.Profile modelOverride() { return CURRENT.get()==null ? null : CURRENT.get().modelOverride; }
    public static void modelOverride(AgentModelPolicyService.Profile profile) {
        if(CURRENT.get()!=null) CURRENT.get().modelOverride=profile;
    }
    public static void phase(String phase) { if(CURRENT.get()!=null) CURRENT.get().phase=phase; }
    /** Scope a business model role to one synchronous call without leaking it to the next request. */
    public static PhaseScope scopedPhase(String phase) {
        if(phase==null || phase.isBlank()) throw new IllegalArgumentException("模型角色不能为空");
        var existing=CURRENT.get();
        var created=existing==null ? AgentTrace.open() : null;
        var current=CURRENT.get();
        String previousPhase=current.phase;
        current.phase=phase;
        return new PhaseScope(current,created,previousPhase);
    }
    public static final class PhaseScope implements AutoCloseable {
        private final AgentTrace trace;
        private final AgentTrace created;
        private final String previousPhase;
        private boolean closed;
        private PhaseScope(AgentTrace trace,AgentTrace created,String previousPhase) {
            this.trace=trace;this.created=created;this.previousPhase=previousPhase;
        }
        @Override public void close() {
            if(closed) return;
            closed=true;
            trace.phase=previousPhase;
            if(created!=null) created.close();
        }
    }
    private static final ThreadLocal<java.util.function.Consumer<String>> CONTENT=new ThreadLocal<>();
    /** Receives raw content deltas of the next model call on this thread; null means a blocking request. */
    public static java.util.function.Consumer<String> contentSink() { return CONTENT.get(); }
    public static AutoCloseable streamContent(java.util.function.Consumer<String> sink) {
        var previous=CONTENT.get(); CONTENT.set(sink);
        return () -> { if(previous==null) CONTENT.remove(); else CONTENT.set(previous); };
    }
    public static String lastCallId() {
        var trace=CURRENT.get();
        return trace==null || trace.calls.isEmpty() ? null : trace.calls.get(trace.calls.size()-1).requestId();
    }
    public static void record(AgentTelemetry.ModelCall call) { if(CURRENT.get()!=null) CURRENT.get().calls.add(call); }
    public static void context(AgentTelemetry.Context report) { if(CURRENT.get()!=null) CURRENT.get().context=report; }
    public static void evidence(AgentTelemetry.Evidence record) { if(CURRENT.get()!=null) CURRENT.get().evidence.add(record); }
    public static void resume(AgentTelemetry.ResumeInfo info) { if(CURRENT.get()!=null) CURRENT.get().resume=info; }
    public static void plan(IntentExecutionContract contract) {
        if(CURRENT.get()==null || contract==null) return;
        var trace=CURRENT.get();
        for(var goal:contract.decision().goals()) {
            String tool=contract.calls().stream().filter(c->c.goalId().equals(goal.goalId())).map(IntentExecutionContract.Call::tool).findFirst().orElse("");
            trace.plan.put(goal.goalId(),new AgentTelemetry.PlanStep(goal.goalId(),goal.type().name(),tool,goal.dependsOn(),tool.isBlank()?goal.status():"PENDING",0));
        }
    }
    public static void goal(String id,String status,boolean attempt) {
        if(CURRENT.get()==null || id==null) return;
        var trace=CURRENT.get(); var old=trace.plan.get(id); if(old==null) return;
        trace.plan.put(id,new AgentTelemetry.PlanStep(id,old.intent(),old.tool(),old.dependsOn(),status,old.attempts()+(attempt?1:0)));
    }
    public static void finish(String status) {
        if(CURRENT.get()==null || status.equals("RUNNING")) return;
        var trace=CURRENT.get();
        for(var old:new ArrayList<>(trace.plan.values())) if(old.status().equals("RUNNING"))
            goal(old.goalId(),"INTERRUPTED",false);
    }
    public static AgentTelemetry snapshot() {
        var trace=CURRENT.get();
        if(trace==null) return null;
        var steps=new ArrayList<AgentTelemetry.PlanStep>();
        for(var old:trace.plan.values()) {
            boolean blocked=old.status().equals("PENDING") && old.dependsOn().stream().anyMatch(id->{var parent=trace.plan.get(id);return parent!=null && Set.of("FAILED","INTERRUPTED","BLOCKED").contains(parent.status());});
            steps.add(blocked?new AgentTelemetry.PlanStep(old.goalId(),old.intent(),old.tool(),old.dependsOn(),"BLOCKED",old.attempts()):old);
        }
        return new AgentTelemetry(trace.calls,trace.context,steps,trace.evidence,trace.resume,trace.replans);
    }
    @Override public void close() { if(previous==null) CURRENT.remove(); else CURRENT.set(previous); }
}
