package com.yt.ai.as2.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.as2.*;
import com.yt.ai.as2.intent.IntentExecutionContract;
import com.yt.ai.as2.intent.IntentRouteService;
import com.yt.ai.domain.ai.model.*;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/** Explicit read-only recovery. A claim and its child records commit together before dispatch. */
public final class AgentResumeService {
    private static final Set<String> READ_ONLY=Set.of("list_partners","get_self_as2_config","get_partner_config","search_orders","search_order","get_order_status");
    private static final Set<String> TERMINAL=Set.of("ERROR","TIMEOUT","LIMIT_REACHED","CANCELLED");
    public record Availability(boolean canResume,String reason,int completedGoals,int pendingGoals,
                               int resumeDepth,String resumedMessageId) {}
    public record RestoredStep(String goalId,String sourceTaskId,AgentTelemetry.Evidence evidence,ToolOutcome outcome) {}
    public record Prepared(EdiAgentService.Message message,AgentTaskCheckpoint checkpoint) {}
    public record Claim(String sourceTaskId,String childTaskId,String timestamp) {}
    private record Validated(AgentTaskCheckpoint checkpoint,IntentExecutionContract contract,List<RestoredStep> restored) {}

    private final AiEvidenceRepository store;
    private final ObjectMapper json;
    public AgentResumeService(AiEvidenceRepository store,ObjectMapper json) { this.store=store; this.json=json; }

    public IntentExecutionContract capture(EdiAgentService.Message task,String request,IntentExecutionContract contract) {
        if(contract.decision().route()!=IntentDecision.Route.EXECUTE) return contract;
        long now=System.currentTimeMillis();
        var calls=new ArrayList<IntentExecutionContract.Call>();
        for(var call:contract.calls()) {
            var args=(ObjectNode)call.arguments();
            if(call.tool().equals("search_orders") && !args.has("queryStart")) {
                long start=args.path("period").asText().equals("today")
                        ? LocalDate.now(ZoneId.of("Asia/Shanghai")).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli()
                        : Math.max(0,now-args.path("lastMinutes").asInt(60)*60000L);
                args.put("queryStart",start).put("queryEnd",now);
            }
            calls.add(new IntentExecutionContract.Call(call.goalId(),call.tool(),args,call.bindings()));
        }
        var frozen=new IntentExecutionContract(contract.decision(),calls,contract.response());
        var checkpoint=new AgentTaskCheckpoint(1,task.id(),task.conversationId(),task.id(),"",AgentRuntimeService.clean(request),
                frozen.decision(),toStored(calls),frozen.response(),0,Instant.parse(task.timestamp()).toEpochMilli()+15*60000L,List.of());
        if(!store.createIfAbsent("AGENT_CHECKPOINT",key(task.id()),task.conversationId(),checkpoint))
            throw new IllegalStateException("任务合同检查点已存在，不能覆盖");
        return frozen;
    }

    public Availability availability(String conversationId,String sourceId,List<AgentRuntimeService.Tool> tools) {
        var source=owned(conversationId,sourceId);
        var claim=store.get("AGENT_RESUME","resume:"+sourceId,Claim.class);
        if(claim!=null) return new Availability(false,"ALREADY_RESUMED",0,0,0,claim.childTaskId());
        try {
            var ready=validate(source,tools);
            return new Availability(true,"READ_ONLY_CHECKPOINT",ready.restored().size(),ready.contract().requiredGoals().size()-ready.restored().size(),ready.checkpoint().resumeDepth(),"");
        } catch(IntentExecutionContract.BindingUnavailable unavailable) {
            return new Availability(false,"INPUT_BINDING_UNAVAILABLE",0,0,0,"");
        } catch(IllegalStateException | IllegalArgumentException unavailable) {
            return new Availability(false,unavailable.getMessage(),0,0,0,"");
        }
    }

    public Prepared prepare(String conversationId,String sourceId,List<AgentRuntimeService.Tool> tools) {
        return prepare(conversationId,sourceId,tools,false);
    }
    /** Background continuation accepts only an interrupted read-only task with no newer conversation turn. */
    public Prepared prepareAutomatic(String conversationId,String sourceId,List<AgentRuntimeService.Tool> tools) {
        return prepare(conversationId,sourceId,tools,true);
    }
    private Prepared prepare(String conversationId,String sourceId,List<AgentRuntimeService.Tool> tools,boolean automatic) {
        return store.admissionTransaction(()-> {
            var source=owned(conversationId,sourceId);
            if(automatic) {
                if(!"ERROR".equals(source.status()) || source.execution()==null
                        || !Set.of("RESTARTED","TIMEOUT").contains(Objects.toString(source.execution().stopReason(),"")))
                    throw new IllegalStateException("AUTO_RESUME_NOT_INTERRUPTED");
                Instant sourceTime=Instant.parse(source.timestamp());
                if(store.list("MESSAGE",conversationId,EdiAgentService.Message.class).stream()
                        .filter(m->!m.id().equals(sourceId)).anyMatch(m->Instant.parse(m.timestamp()).isAfter(sourceTime)))
                    throw new IllegalStateException("CONVERSATION_CHANGED");
            }
            var ready=validate(source,tools);
            String childId=UUID.randomUUID().toString();
            new AgentConversationLease(store).acquire(conversationId,childId);
            // Serialize source retention with creation of its child and claim.
            if(!store.replace("AGENT_CHECKPOINT",key(sourceId),ready.checkpoint(),ready.checkpoint())
                    || System.currentTimeMillis()>=ready.checkpoint().expiresAt())
                throw new IllegalStateException("CHECKPOINT_EXPIRED");
            if(store.list("MESSAGE",conversationId,EdiAgentService.Message.class).stream().anyMatch(m->Set.of("QUEUED","RUNNING").contains(m.status())))
                throw new IllegalStateException("CONVERSATION_BUSY");
            if(!store.createIfAbsent("AGENT_RESUME","resume:"+sourceId,conversationId,new Claim(sourceId,childId,Instant.now().toString())))
                throw new IllegalStateException("ALREADY_RESUMED");
            var saved=ready.checkpoint();
            var child=new AgentTaskCheckpoint(1,childId,conversationId,saved.rootTaskId(),sourceId,saved.request(),saved.decision(),saved.calls(),saved.response(),saved.resumeDepth()+1,saved.expiresAt(),
                    ready.restored().stream().map(s->new AgentTaskCheckpoint.CompletedStep(s.goalId(),s.sourceTaskId(),s.evidence().id(),s.outcome())).toList());
            var user=new EdiAgentService.Message(UUID.randomUUID().toString(),conversationId,"user","继续只读任务，复用已完成步骤。","COMPLETED","",List.of(),Instant.now().toString());
            var pending=new EdiAgentService.Message(childId,conversationId,"assistant","思考中…","QUEUED","",List.of(),Instant.now().toString(),null,saved.decision());
            store.put("MESSAGE",user.id(),conversationId,user);
            store.put("MESSAGE",childId,conversationId,pending);
            if(!store.createIfAbsent("AGENT_CHECKPOINT",key(childId),conversationId,child)) throw new IllegalStateException("CHECKPOINT_CONFLICT");
            var dispatchService = new AgentDispatchService(store);
            var caller = com.yt.ai.domain.governance.service.AdminPrincipalContext.current().orElse(null);
            if (caller == null) {
                var parentDispatch = dispatchService.get(sourceId);
                if (parentDispatch != null && parentDispatch.principal() != null) {
                    caller = parentDispatch.principal().toPrincipal();
                }
            }
            dispatchService.save(pending,user.id(),"RESUME",caller);
            store.recordTaskTransition(null,pending);
            return new Prepared(pending,child);
        });
    }

    public AgentTaskCheckpoint checkpoint(String taskId) { return store.get("AGENT_CHECKPOINT",key(taskId),AgentTaskCheckpoint.class); }
    public IntentExecutionContract contract(AgentTaskCheckpoint saved,List<AgentRuntimeService.Tool> tools) {
        validateContract(saved,tools);
        return new IntentExecutionContract(saved.decision(),saved.calls().stream().map(c->new IntentExecutionContract.Call(c.goalId(),c.tool(),c.arguments(),c.bindings())).toList(),saved.response());
    }
    public List<RestoredStep> restore(AgentTaskCheckpoint child,List<AgentRuntimeService.Tool> tools) {
        if(child.parentTaskId().isBlank()) return List.of();
        var source=owned(child.conversationId(),child.parentTaskId());
        var ready=validate(source,tools);
        var original=ready.checkpoint();
        if(!original.rootTaskId().equals(child.rootTaskId()) || original.resumeDepth()+1!=child.resumeDepth()
                || !original.calls().equals(child.calls()) || !original.decision().equals(child.decision())
                || !original.request().equals(child.request()) || original.expiresAt()!=child.expiresAt())
            throw new IllegalStateException("CHECKPOINT_LINEAGE_MISMATCH");
        var expected=ready.restored().stream().map(s->new AgentTaskCheckpoint.CompletedStep(s.goalId(),s.sourceTaskId(),s.evidence().id(),s.outcome())).toList();
        if(!expected.equals(child.completedSteps())) throw new IllegalStateException("CHECKPOINT_PROOFS_CHANGED");
        return ready.restored();
    }

    private Validated validate(EdiAgentService.Message source,List<AgentRuntimeService.Tool> tools) {
        if(!TERMINAL.contains(source.status())) throw new IllegalStateException("SOURCE_NOT_TERMINAL");
        var saved=checkpoint(source.id());
        if(saved==null) throw new IllegalStateException("NO_TRUSTED_CHECKPOINT");
        if(!saved.taskId().equals(source.id()) || !saved.conversationId().equals(source.conversationId())
                || (source.intent()!=null && !saved.decision().equals(source.intent()))
                || (source.intent()==null && source.execution()!=null)) throw new IllegalStateException("CHECKPOINT_MISMATCH");
        if(System.currentTimeMillis()>=saved.expiresAt()) throw new IllegalStateException("CHECKPOINT_EXPIRED");
        if(saved.resumeDepth()>=3) throw new IllegalStateException("RESUME_LIMIT");
        var contract=contract(saved,tools);
        var restored=new ArrayList<RestoredStep>();
        var completed=new HashSet<String>();
        var outcomes=new HashMap<String,ToolOutcome>();
        for(var savedStep:saved.completedSteps()) {
            var proof=loadProof(saved,savedStep.goalId(),savedStep.sourceTaskId(),savedStep.observationId(),savedStep.outcome(),completed,outcomes,contract);
            restored.add(new RestoredStep(savedStep.goalId(),savedStep.sourceTaskId(),proof,savedStep.outcome()));
            outcomes.put(savedStep.goalId(),savedStep.outcome());
        }
        if(source.execution()!=null) for(var step:source.execution().steps()) {
            if(!Set.of("COMPLETED","REUSED").contains(step.status()) || !READ_ONLY.contains(step.tool())) continue;
            if(step.outcome()==null || !step.outcome().satisfiesGoal()) continue;
            if(step.goalId()==null) throw new IllegalStateException("STEP_GOAL_MISSING");
            var call=contract.calls().stream().filter(c->c.goalId().equals(step.goalId())).findFirst()
                    .orElseThrow(()->new IllegalStateException("STEP_GOAL_MISMATCH"));
            if(!step.tool().equals(call.tool()) || !parseArguments(step.arguments()).equals(contract.argumentsFor(call,outcomes)))
                throw new IllegalStateException("STEP_CONTRACT_MISMATCH");
            if(step.status().equals("REUSED") && completed.contains(step.goalId())) continue;
            var proof=loadProof(saved,step.goalId(),source.id(),step.observationId(),step.outcome(),completed,outcomes,contract);
            restored.add(new RestoredStep(step.goalId(),source.id(),proof,step.outcome()));
            outcomes.put(step.goalId(),step.outcome());
        }
        for(var call:contract.calls()) if(!completed.contains(call.goalId()) && !call.bindings().isEmpty()
                && call.bindings().stream().allMatch(b->completed.contains(b.sourceGoalId()))) contract.argumentsFor(call,outcomes);
        return new Validated(saved,contract,List.copyOf(restored));
    }

    private AgentTelemetry.Evidence loadProof(AgentTaskCheckpoint saved,String goalId,String taskId,String observationId,
                                               ToolOutcome outcome,Set<String> completed,Map<String,ToolOutcome> outcomes,IntentExecutionContract contract) {
        var call=contract.calls().stream().filter(c->c.goalId().equals(goalId)).findFirst().orElseThrow(()->new IllegalStateException("STEP_GOAL_MISMATCH"));
        var goal=saved.decision().goals().stream().filter(g->g.goalId().equals(goalId)).findFirst().orElseThrow();
        if(!completed.containsAll(goal.dependsOn()) || !completed.add(goalId)) throw new IllegalStateException("STEP_DEPENDENCY_MISMATCH");
        owned(saved.conversationId(),taskId);
        if(observationId==null || !observationId.matches("obs-[0-9]{1,2}")) throw new IllegalStateException("EVIDENCE_ID_MISSING");
        var proof=store.get("AGENT_EVIDENCE","evidence:"+taskId+":"+observationId,AgentTelemetry.Evidence.class);
        if(proof==null || !proof.id().equals(observationId) || !proof.tool().equals(call.tool())
                || !proof.status().equals("COMPLETED") || !parseArguments(proof.arguments()).equals(contract.argumentsFor(call,outcomes)))
            throw new IllegalStateException("EVIDENCE_MISMATCH");
        if(outcome==null || !outcome.satisfiesGoal() || proof.text().length()>32768 || proof.truncated()
                || json.valueToTree(outcome).toString().length()>8192) throw new IllegalStateException("EVIDENCE_INCOMPLETE");
        return proof;
    }

    private void validateContract(AgentTaskCheckpoint saved,List<AgentRuntimeService.Tool> tools) {
        if(saved.schemaVersion()!=1 || saved.resumeDepth()<0 || saved.resumeDepth()>3 || saved.calls().isEmpty()
                || saved.calls().size()>5 || saved.decision().route()!=IntentDecision.Route.EXECUTE
                || !Set.of("intent-v3-multi-turn","intent-v4-input-binding").contains(saved.decision().policyVersion())) throw new IllegalStateException("CHECKPOINT_VERSION_UNSUPPORTED");
        if(saved.calls().stream().anyMatch(c->!READ_ONLY.contains(c.tool()))) throw new IllegalStateException("READ_ONLY_RESUME_REQUIRED");
        var routed=new IntentRouteService(json).route(saved.decision().source(),saved.decision().dialogueAct(),saved.decision().goals(),tools,saved.decision().modelCalls(),true);
        if(routed.decision().route()!=IntentDecision.Route.EXECUTE || routed.calls().size()!=saved.calls().size() || !saved.decision().policyVersion().equals(routed.decision().policyVersion())) throw new IllegalStateException("CURRENT_CAPABILITY_CHANGED");
        for(int index=0;index<saved.calls().size();index++) {
            var call=saved.calls().get(index); var expected=routed.calls().get(index);
            var current=tools.stream().filter(t->t.name().equals(call.tool())).findFirst().orElseThrow(()->new IllegalStateException("CURRENT_CAPABILITY_CHANGED"));
            var schemaArgs=(ObjectNode)call.arguments();
            for(var binding:call.bindings()) schemaArgs.put(binding.targetField(),"binding");
            AgentToolSchema.validate(current.inputSchema(),schemaArgs);
            var args=(ObjectNode)call.arguments();
            if(call.tool().equals("search_orders")) {
                long start=args.path("queryStart").asLong(-1),end=args.path("queryEnd").asLong(-1);
                if(start<0 || end<start || end>System.currentTimeMillis() || end-start>44640L*60000)
                    throw new IllegalStateException("QUERY_WINDOW_MISSING");
                args.remove(List.of("queryStart","queryEnd"));
            }
            if(!call.goalId().equals(expected.goalId()) || !call.tool().equals(expected.tool()) || !args.equals(expected.arguments()) || !call.bindings().equals(expected.bindings()))
                throw new IllegalStateException("LOCKED_ARGUMENTS_CHANGED");
        }
    }
    private EdiAgentService.Message owned(String conversationId,String sourceId) {
        if(store.get("CONVERSATION",conversationId,EdiAgentService.Conversation.class)==null) throw new IllegalArgumentException("会话不存在");
        var source=store.get("MESSAGE",sourceId,EdiAgentService.Message.class);
        if(source==null || !source.role().equals("assistant") || !source.conversationId().equals(conversationId)) throw new IllegalArgumentException("任务不属于当前会话");
        return source;
    }
    private ObjectNode parseArguments(String text) {
        try {
            var node=json.readTree(text);
            if(node==null || !node.isObject()) throw new IllegalStateException("STEP_ARGUMENTS_INVALID");
            return (ObjectNode)node;
        } catch(Exception failure) { throw new IllegalStateException("STEP_ARGUMENTS_INVALID",failure); }
    }
    private static List<AgentTaskCheckpoint.Call> toStored(List<IntentExecutionContract.Call> calls) {
        return calls.stream().map(c->new AgentTaskCheckpoint.Call(c.goalId(),c.tool(),c.arguments(),c.bindings())).toList();
    }
    private static String key(String taskId) { return "checkpoint:"+taskId; }
}
