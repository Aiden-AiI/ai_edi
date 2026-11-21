package com.yt.ai.as2.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository;
import com.yt.ai.domain.ai.model.AgentTaskEvent;
import com.yt.ai.domain.ai.model.AgentStepState;
import com.yt.ai.domain.ai.model.AgentAttemptState;
import java.time.Instant;
import java.util.*;

/** Append-only metadata, committed under the message row lock with its state change. */
public final class AgentTaskEventJournal {
    public static final String KIND="AGENT_TASK_EVENT";
    public static final String STEP_KIND="AGENT_STEP";
    public static final String ATTEMPT_KIND="AGENT_ATTEMPT";
    private static final String HEAD_KIND="AGENT_EVENT_HEAD";
    private record Head(long sequence) {}
    public record Page(List<AgentTaskEvent> events,long nextSequence,boolean hasMore) {
        public Page { events=List.copyOf(events); }
    }
    public record StatePage(List<AgentStepState> steps,List<AgentAttemptState> attempts,int nextSequence,boolean hasMore) {
        public StatePage { steps=List.copyOf(steps);attempts=List.copyOf(attempts); }
    }
    private final IAiRecordRepository records;
    private final ObjectMapper json;
    public AgentTaskEventJournal(IAiRecordRepository records,ObjectMapper json) { this.records=records;this.json=json; }
    public static String key(String taskId,long sequence) { return "evt:"+taskId+":"+String.format(Locale.ROOT,"%08d",sequence); }

    /** Caller owns the message lock and transaction. Invalid legacy message shapes are not synthesized. */
    public void record(Object previous,Object next) {
        record(previous,next,false);
    }
    public void record(Object previous,Object next,boolean interrupted) {
        JsonNode before=previous==null?json.createObjectNode():json.valueToTree(previous), after=json.valueToTree(next);
        String taskId=after.path("id").asText(), conversation=after.path("conversationId").asText();
        if(!taskId.matches("[A-Za-z0-9_-]{1,40}") || conversation.isBlank() || !after.path("role").asText().equals("assistant")) return;
        var pending=new ArrayList<AgentTaskEvent>();
        AgentTaskEvent terminal=null;
        String oldStatus=before.path("status").asText(), status=after.path("status").asText();
        if(!oldStatus.equals(status)) {
            String type=status.equals("QUEUED")?"TASK_SUBMITTED":status.equals("RUNNING")?"TASK_STARTED":status.equals("CANCELLED")?"TASK_CANCELLED":
                    (interrupted || after.path("execution").path("stopReason").asText().matches("RESTARTED|TIMEOUT")) && status.equals("ERROR")?"TASK_INTERRUPTED":"TASK_FINISHED";
            var changed=event(taskId,conversation,type,null,0,oldStatus,status,"");
            if(Set.of("QUEUED","RUNNING").contains(status)) pending.add(changed); else terminal=changed;
        }
        if(!after.path("intent").isNull() && !after.path("intent").isMissingNode() && !after.path("intent").equals(before.path("intent")))
            pending.add(event(taskId,conversation,"INTENT_ACCEPTED",null,0,"",after.path("intent").path("route").asText(),""));
        var resume=after.path("execution").path("telemetry").path("resume");
        if(!resume.isMissingNode() && !resume.isNull() && !resume.equals(before.path("execution").path("telemetry").path("resume")))
            pending.add(event(taskId,conversation,"TASK_RESUME_BOUND",null,0,"","",resume.path("sourceTaskId").asText()));
        var oldSteps=new HashMap<Integer,JsonNode>();
        for(var step:before.path("execution").path("steps")) oldSteps.put(step.path("sequence").asInt(),step);
        var attempts=new HashMap<String,Integer>();
        for(var step:after.path("execution").path("steps")) {
            String kind=step.path("kind").asText(), state=step.path("status").asText();
            if(!Set.of("TOOL","DECISION").contains(kind)) continue;
            int attempt=kind.equals("TOOL") && !state.equals("REUSED")
                    ? attempts.merge(step.path("goalId").asText("")+":"+step.path("tool").asText(),1,Integer::sum):0;
            var old=oldSteps.get(step.path("sequence").asInt());
            String prior=old==null?"":old.path("status").asText();
            if(prior.equals(state)) continue;
            String type=kind.equals("DECISION")?(state.equals("RUNNING")?"MODEL_DECISION_STARTED":"MODEL_DECISION_FINISHED"):
                    state.equals("REUSED")?"TOOL_EVIDENCE_REUSED":state.equals("RUNNING")?"TOOL_ATTEMPT_STARTED":"TOOL_ATTEMPT_FINISHED";
            pending.add(event(taskId,conversation,type,step,attempt,prior,state,""));
        }
        var oldGoals=new HashMap<String,JsonNode>();
        for(var goal:before.path("execution").path("telemetry").path("plan")) oldGoals.put(goal.path("goalId").asText(),goal);
        for(var goal:after.path("execution").path("telemetry").path("plan")) {
            var old=oldGoals.get(goal.path("goalId").asText());
            if(old!=null && old.path("status").equals(goal.path("status")) && old.path("attempts").equals(goal.path("attempts"))) continue;
            pending.add(event(taskId,conversation,"GOAL_STATUS_CHANGED",goal,goal.path("attempts").asInt(),old==null?"":old.path("status").asText(),goal.path("status").asText(),""));
        }
        var oldRevisions=new HashSet<Integer>();
        for(var revision:before.path("execution").path("telemetry").path("replans")) oldRevisions.add(revision.path("revision").asInt());
        for(var revision:after.path("execution").path("telemetry").path("replans")) if(!oldRevisions.contains(revision.path("revision").asInt()))
            pending.add(event(taskId,conversation,"PLAN_REVISED",revision,0,"","REPLANNED",""));
        if(terminal!=null) pending.add(terminal);
        if(pending.isEmpty()) return;
        try {
            String headId="events:"+taskId, saved=records.get(HEAD_KIND,headId);
            long sequence=saved==null?0:json.readValue(saved,Head.class).sequence();
            for(var event:pending) {
                sequence=Math.addExact(sequence,1);
                if(sequence>99_999_999) throw new IllegalStateException("Task event sequence exhausted");
                var numbered=new AgentTaskEvent(1,sequence,event.taskId(),event.conversationId(),event.type(),event.timestamp(),event.stepSequence(),event.iteration(),event.goalId(),event.tool(),event.attempt(),event.previousStatus(),event.status(),event.observationId(),event.sourceTaskId(),event.outcomeStatus(),event.retryable());
                if(!records.createIfAbsent(KIND,key(taskId,sequence),taskId,json.writeValueAsString(numbered))) throw new IllegalStateException("Task event collision");
                project(numbered);
            }
            records.put(HEAD_KIND,headId,taskId,json.writeValueAsString(new Head(sequence)));
        } catch(RuntimeException failure) { throw failure; }
        catch(Exception failure) { throw new IllegalStateException("Task event persistence failed",failure); }
    }
    private AgentTaskEvent event(String task,String conversation,String type,JsonNode step,int attempt,String previous,String status,String source) {
        return new AgentTaskEvent(1,0,task,conversation,type,Instant.now().toString(),step==null?0:step.path("sequence").asInt(),step==null?0:step.path("iteration").asInt(),
                step==null?"":step.path("goalId").asText(""),step==null?"":step.path("tool").asText(),attempt,previous,status,step==null?"":step.path("observationId").asText(""),source,
                step==null?"":step.path("outcome").path("status").asText(""),step!=null && step.path("outcome").path("retryable").asBoolean());
    }
    public static String stateKey(String kind,String taskId,int sequence) {
        String prefix=kind.equals(STEP_KIND)?"step:":kind.equals(ATTEMPT_KIND)?"attempt:":null;
        if(prefix==null || sequence<1 || sequence>99_999_999) throw new IllegalArgumentException("Task state key invalid");
        return prefix+taskId+":"+String.format(Locale.ROOT,"%08d",sequence);
    }
    private void project(AgentTaskEvent event) throws Exception {
        boolean decision=event.type().startsWith("MODEL_DECISION_");
        boolean tool=event.type().startsWith("TOOL_ATTEMPT_") || event.type().equals("TOOL_EVIDENCE_REUSED");
        if(!decision && !tool) return;
        int sequence=event.stepSequence();
        String stepId=stateKey(STEP_KIND,event.taskId(),sequence);
        String previousJson=records.get(STEP_KIND,stepId);
        AgentStepState previous=previousJson==null?null:json.readValue(previousJson,AgentStepState.class);
        String kind=decision?"DECISION":"TOOL";
        if(previous!=null && (!previous.taskId().equals(event.taskId()) || !previous.conversationId().equals(event.conversationId())
                || previous.sequence()!=sequence || !previous.kind().equals(kind))) throw new IllegalStateException("Task step identity changed");
        var step=new AgentStepState(1,event.taskId(),event.conversationId(),sequence,event.iteration(),kind,
                event.goalId(),event.tool(),event.status(),event.attempt(),event.observationId(),
                previous==null?event.timestamp():previous.startedAt(),event.timestamp());
        records.put(STEP_KIND,stepId,event.taskId(),json.writeValueAsString(step));
        if(!event.type().startsWith("TOOL_ATTEMPT_")) return;
        String attemptId=stateKey(ATTEMPT_KIND,event.taskId(),sequence);
        String oldAttemptJson=records.get(ATTEMPT_KIND,attemptId);
        AgentAttemptState oldAttempt=oldAttemptJson==null?null:json.readValue(oldAttemptJson,AgentAttemptState.class);
        if(oldAttempt!=null && (!oldAttempt.taskId().equals(event.taskId()) || oldAttempt.stepSequence()!=sequence
                || !oldAttempt.conversationId().equals(event.conversationId()) || !oldAttempt.tool().equals(event.tool())))
            throw new IllegalStateException("Task attempt identity changed");
        var attempt=new AgentAttemptState(1,event.taskId(),event.conversationId(),sequence,event.iteration(),event.goalId(),
                event.tool(),event.attempt(),event.status(),event.outcomeStatus(),event.retryable(),event.observationId(),
                oldAttempt==null?event.timestamp():oldAttempt.startedAt(),event.timestamp());
        records.put(ATTEMPT_KIND,attemptId,event.taskId(),json.writeValueAsString(attempt));
    }
    public StatePage states(String taskId,String kind,int afterSequence,int limit) {
        if(!taskId.matches("[A-Za-z0-9_-]{1,40}") || !Set.of(STEP_KIND,ATTEMPT_KIND).contains(kind)
                || afterSequence<0 || afterSequence>99_999_999 || limit<1 || limit>100)
            throw new IllegalArgumentException("任务状态游标、类别或数量无效");
        String after=afterSequence==0?"":stateKey(kind,taskId,afterSequence);
        var rows=records.taskStateRows(kind,taskId,after,limit+1);
        boolean more=rows.size()>limit;
        var steps=new ArrayList<AgentStepState>();
        var attempts=new ArrayList<AgentAttemptState>();
        int next=afterSequence;
        for(var row:rows.stream().limit(limit).toList()) {
            try {
                if(kind.equals(STEP_KIND)) {
                    var item=json.readValue(row.documentJson(),AgentStepState.class);
                    if(!row.id().equals(stateKey(kind,taskId,item.sequence())) || !taskId.equals(item.taskId())) throw new IllegalStateException("Task step identity invalid");
                    steps.add(item);next=item.sequence();
                } else {
                    var item=json.readValue(row.documentJson(),AgentAttemptState.class);
                    if(!row.id().equals(stateKey(kind,taskId,item.stepSequence())) || !taskId.equals(item.taskId())) throw new IllegalStateException("Task attempt identity invalid");
                    attempts.add(item);next=item.stepSequence();
                }
            } catch(Exception invalid) { throw new IllegalStateException("Task state format invalid",invalid); }
        }
        return new StatePage(steps,attempts,next,more);
    }
    public Page page(String taskId,long afterSequence,int limit) {
        if(!taskId.matches("[A-Za-z0-9_-]{1,40}") || afterSequence<0 || afterSequence>99_999_999 || limit<1 || limit>100) throw new IllegalArgumentException("事件游标或数量无效");
        var events=new ArrayList<AgentTaskEvent>();
        for(var record:records.taskEvents(taskId,key(taskId,afterSequence),limit+1)) {
            try { events.add(json.readValue(record.documentJson(),AgentTaskEvent.class)); }
            catch(Exception failure) { throw new IllegalStateException("Task event format invalid",failure); }
        }
        boolean more=events.size()>limit;
        if(more) events.remove(events.size()-1);
        return new Page(events,events.isEmpty()?afterSequence:events.get(events.size()-1).sequence(),more);
    }
}
