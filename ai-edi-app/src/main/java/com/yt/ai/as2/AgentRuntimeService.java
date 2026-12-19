package com.yt.ai.as2;

import com.yt.ai.prompt.PromptCatalog;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.*;
import com.yt.ai.as2.intent.IntentExecutionContract;
import com.yt.ai.as2.runtime.AgentContextAssembler;
import com.yt.ai.as2.runtime.AgentLiveText;
import com.yt.ai.as2.runtime.FinalTextStream;
import com.yt.ai.as2.runtime.AgentSkillCatalog;
import com.yt.ai.as2.runtime.AgentTrace;
import com.yt.ai.as2.runtime.ToolFailurePolicy;
import com.yt.ai.as2.runtime.AgentReplanPolicy;
import com.yt.ai.as2.runtime.AgentResumeService;
import com.yt.ai.domain.ai.model.AgentTelemetry;
import com.yt.ai.domain.ai.model.IntentType;
import com.yt.ai.domain.ai.model.ToolOutcome;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.SQLTransientException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.*;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

/** Bounded ReAct harness. Publishes concise decisions and observations, never provider reasoning_content. */
@Service
public class AgentRuntimeService implements com.yt.ai.config.GracefulExecutors.Participant {
    public record Config(int revision, int maxIterations, int maxToolCalls, int timeoutMs) {}
    public record Step(int sequence, int iteration, String kind, String status, String title, String tool,
                       String summary, String arguments, String result, String startedAt, long elapsedMs,
                       @JsonInclude(JsonInclude.Include.NON_NULL) ToolOutcome outcome,
                       @JsonInclude(JsonInclude.Include.NON_NULL) String goalId,
                       @JsonInclude(JsonInclude.Include.NON_NULL) String observationId,
                       @JsonInclude(JsonInclude.Include.NON_NULL) String modelCallId) {
        public Step(int sequence,int iteration,String kind,String status,String title,String tool,String summary,String arguments,String result,String startedAt,long elapsedMs,ToolOutcome outcome,String goalId,String observationId) {
            this(sequence,iteration,kind,status,title,tool,summary,arguments,result,startedAt,elapsedMs,outcome,goalId,observationId,null);
        }
        public Step(int sequence,int iteration,String kind,String status,String title,String tool,String summary,String arguments,String result,String startedAt,long elapsedMs,ToolOutcome outcome) {
            this(sequence,iteration,kind,status,title,tool,summary,arguments,result,startedAt,elapsedMs,outcome,null,null);
        }
        public Step(int sequence,int iteration,String kind,String status,String title,String tool,String summary,String arguments,String result,String startedAt,long elapsedMs) {
            this(sequence,iteration,kind,status,title,tool,summary,arguments,result,startedAt,elapsedMs,null);
        }
    }
    public record Execution(String status, int iteration, int maxIterations, int toolCalls, int maxToolCalls,
                            String stopReason, String startedAt, long elapsedMs, List<Step> steps,
                            @JsonInclude(JsonInclude.Include.NON_NULL) AgentTelemetry telemetry) {
        public Execution(String status,int iteration,int maxIterations,int toolCalls,int maxToolCalls,String stopReason,String startedAt,long elapsedMs,List<Step> steps) {
            this(status,iteration,maxIterations,toolCalls,maxToolCalls,stopReason,startedAt,elapsedMs,steps,null);
        }
    }
    public record Tool(String name, String description, JsonNode inputSchema, String source) {}
    public record Result(String text, String planId, List<Map<String,String>> references, boolean terminal, ToolOutcome outcome) {
        public Result(String text,String planId,List<Map<String,String>> references,boolean terminal) { this(text,planId,references,terminal,ToolOutcome.success()); }
        public Result(String text) { this(text, "", List.of(), false); }
    }
    public record Outcome(String status, String text, String planId, List<Map<String,String>> references, Execution execution) {}
    @FunctionalInterface public interface Executor { Result execute(String name, JsonNode arguments, long deadline) throws Exception; }
    private final AiEvidenceRepository store;
    private final AiModelService model;
    private final ObjectMapper json;
    private final ExecutorService toolWorker = new ThreadPoolExecutor(2,2,0L,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(8),r->{var t=new Thread(r,"edi-agent-tool");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    @Override public java.util.List<com.yt.ai.config.GracefulExecutors.Pool> managedExecutors() { return java.util.List.of(com.yt.ai.config.GracefulExecutors.primary("agent-tool-worker", toolWorker)); }
    @PreDestroy public void stop() { com.yt.ai.config.GracefulExecutors.shutdown(toolWorker, "agent-tool-worker", 5); }
    public AgentRuntimeService(AiEvidenceRepository store, AiModelService model, ObjectMapper json) {
        this.store=store; this.model=model; this.json=json;
    }
    private volatile AgentLiveText live;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void attachLiveText(AgentLiveText live) { this.live=live; }
    public Config config() {
        var c=store.get("AGENT_SETTINGS", "react", Config.class);
        return c==null ? new Config(0, 8, 8, 180000) : c;
    }
    public synchronized Config save(Config c) {
        if(c==null || c.maxIterations()<1 || c.maxIterations()>20 || c.maxToolCalls()<1 || c.maxToolCalls()>20 || c.timeoutMs()<10000 || c.timeoutMs()>300000)
            throw new IllegalArgumentException("循环和工具上限须为1至20，总超时须为10至300秒");
        var old=config();
        if(c.revision()!=old.revision()) throw new IllegalStateException("Agent配置已变化，请刷新");
        var next=new Config(old.revision()+1,c.maxIterations(),c.maxToolCalls(),c.timeoutMs());
        boolean saved=old.revision()==0
                ? store.createIfAbsent("AGENT_SETTINGS","react","",next)
                : store.replace("AGENT_SETTINGS","react",old,next);
        if(!saved) throw new IllegalStateException("Agent配置已并发变化，请刷新");
        return next;
    }
    static final String SYSTEM = PromptCatalog.AGENT_SYSTEM.text();
    /** Reads whose tool result is already the user-facing answer; no model turn is needed to select or phrase them. */
    private static final Set<String> DIRECT_READS = Set.of("get_self_as2_config","get_partner_config");
    /** Reads whose arguments the intent contract fully locks; choosing them needs no model turn. */
    private static final Set<String> LOCKED_READS = Set.of("get_self_as2_config","get_partner_config","list_partners","search_orders","search_order","get_order_status");

    public Outcome run(String context, List<Tool> tools, Executor executor, Consumer<Execution> publish, BooleanSupplier cancelled) {
        return run(context, context, tools, executor, publish, cancelled);
    }

    public Outcome run(String request, String context, List<Tool> tools, Executor executor, Consumer<Execution> publish, BooleanSupplier cancelled) {
        return run(request, context, tools, executor, publish, cancelled, new TaskBudget(config()), null);
    }

    public Outcome run(String request, String context, List<Tool> tools, Executor executor, Consumer<Execution> publish,
                       BooleanSupplier cancelled, TaskBudget budget, IntentExecutionContract contract) {
        return run(request,context,tools,executor,publish,cancelled,budget,contract,List.of());
    }
    public Outcome run(String request, String context, List<Tool> tools, Executor executor, Consumer<Execution> publish,
                       BooleanSupplier cancelled, TaskBudget budget, boolean requireWebSearch) {
        return run(request,context,tools,executor,publish,cancelled,budget,null,List.of(),requireWebSearch);
    }
    public Outcome run(String request,String context,List<Tool> tools,Executor executor,Consumer<Execution> publish,
                       BooleanSupplier cancelled,TaskBudget budget,IntentExecutionContract recognized,
                       List<AgentResumeService.RestoredStep> restored) {
        return run(request,context,tools,executor,publish,cancelled,budget,recognized,restored,false);
    }
    private Outcome run(String request,String context,List<Tool> tools,Executor executor,Consumer<Execution> publish,
                       BooleanSupplier cancelled,TaskBudget budget,IntentExecutionContract recognized,
                       List<AgentResumeService.RestoredStep> restored,boolean requireWebSearch) {
        // An open conversation keeps its recognition step but is not bound to locked tool calls.
        boolean open=recognized!=null && recognized.conversational();
        IntentExecutionContract contract=open ? null : recognized;
        Config c=budget.config() == null ? config() : budget.config(); long started=budget.started(), deadline=budget.deadline();
        String startTime=budget.startedAt(); var steps=new ArrayList<Step>(); var observations=new ArrayList<Map<String,Object>>();
        var refs=new LinkedHashMap<String,Map<String,String>>(); var repeats=new HashMap<String,Integer>();
        int iteration=0,calls=0; String plan="", lastResult="";
        AgentTrace.plan(recognized);
        var verifiedGoals = new HashSet<String>();
        var verifiedOutcomes = new HashMap<String,ToolOutcome>(); boolean evidenceCorrection = false;
        var archive=new LinkedHashMap<String,AgentTelemetry.Evidence>();
        var transientFailures=new HashMap<String,Boolean>();
        int blockedSelections=0,replanCount=0; boolean webSearchAttempted=false;
        var disabledGoals=new HashSet<String>();
        var failedGoals=new HashSet<String>();
        var available=new ArrayList<>(tools);
        if(available.size()<100) available.add(evidenceTool());
        if (recognized != null) steps.add(new Step(1,0,"INTENT","COMPLETED",open ? "识别为普通对话" : "识别业务目标","",
                recognized.decision().reasonCode(),"","",startTime,budget.elapsedMs()));
        try {
            check(deadline,cancelled);
            for(var saved:restored) {
                check(deadline,cancelled);
                if(contract==null || !contract.requiredGoals().contains(saved.goalId())) throw new IllegalArgumentException("续跑证据不属于原任务目标");
                var resolved=contract.resolve(saved.evidence().tool(),json.readTree(saved.evidence().arguments()),verifiedGoals,verifiedOutcomes);
                var structured=safeOutcome(saved.outcome());
                if(!resolved.goalId().equals(saved.goalId()) || !structured.satisfiesGoal()) throw new IllegalArgumentException("续跑证据未满足目标");
                String id="obs-"+(archive.size()+1);
                var proof=saved.evidence();
                var copied=new AgentTelemetry.Evidence(id,proof.tool(),proof.arguments(),proof.status(),proof.text(),proof.truncated(),proof.references());
                String taskId=MDC.get("aiTaskId");
                if(taskId==null) throw new IllegalStateException("续跑必须绑定当前任务ID");
                store.put("AGENT_EVIDENCE","evidence:"+taskId+":"+id,taskId,copied);
                archive.put(id,copied); verifiedGoals.add(saved.goalId()); verifiedOutcomes.put(saved.goalId(),structured);
                AgentTrace.goal(saved.goalId(),"SUCCEEDED",false);
                AgentTrace.evidence(new AgentTelemetry.Evidence(id,copied.tool(),copied.arguments(),copied.status(),copied.text().substring(0,Math.min(240,copied.text().length())),copied.text().length()>240,copied.references()));
                String observed=clean(copied.text()); lastResult=observed;
                steps.add(new Step(steps.size()+1,0,"TOOL","REUSED","复用已完成步骤",copied.tool(),"复用来源任务已提交的成功证据，没有再次调用工具。",copied.arguments(),observed,startTime,0,structured,saved.goalId(),id));
                observations.add(Map.of("observationId",id,"tool",copied.tool(),"arguments",copied.arguments(),"status","REUSED","result",observed,"outcome",structured));
                for(var ref:copied.references()) refs.put(ref.get("url"),ref);
            }
            if(!restored.isEmpty()) publish.accept(execution("RUNNING",0,c,0,"",startTime,started,steps));
            check(deadline,cancelled);
            if(tools.size()>100) throw new IllegalArgumentException("Agent工具清单超过100项，请减少开放的工具");
            if(!requireWebSearch && isCapabilityRequest(request) && (contract==null || contract.requiredGoals().isEmpty())) {
                iteration=1;
                steps.add(new Step(steps.size()+1,1,"DECISION","COMPLETED","介绍能力","","根据当前开放工具介绍能力，无需查询业务数据。","","",startTime,elapsed(started)));
                return outcome("COMPLETED",capabilities(tools),plan,refs,"FINAL",iteration,c,0,startTime,started,steps);
            }
            String system=SYSTEM+(contract==null?"":AgentSkillCatalog.load(contract.decision()));
            AgentTrace.phase(open ? "ANSWER" : contract!=null && (contract.calls().size()>1 || contract.decision().goals().stream().anyMatch(g->!g.dependsOn().isEmpty() || g.type()==IntentType.ORDER_DIAGNOSE)) ? "EXECUTION_COMPLEX" : contract!=null && contract.calls().isEmpty() ? "ANSWER" : "EXECUTION_SIMPLE");
            String definitions=json.writeValueAsString(available);
            var modelConfig=model.taskView(); if(modelConfig==null) modelConfig=model.view();
            // Multi-goal reads keep model selection so dependency order and replanning stay model-visible.
            boolean rawAnswers=contract!=null && !contract.calls().isEmpty()
                    && contract.calls().stream().allMatch(x->DIRECT_READS.contains(x.tool()));
            boolean directReads=rawAnswers || contract!=null && contract.calls().size()==1
                    && LOCKED_READS.contains(contract.calls().get(0).tool()) && contract.calls().get(0).bindings().isEmpty();
            var directAttempted=new HashSet<String>(); var directAnswers=new ArrayList<String>();
            for(iteration=1;iteration<=c.maxIterations();iteration++) {
                check(deadline,cancelled);
                var running=new Step(steps.size()+1,iteration,"DECISION","RUNNING","选择下一步","","正在根据请求与已有结果选择下一步。","","",Instant.now().toString(),0);
                steps.add(running); publish.accept(execution("RUNNING",iteration,c,calls,"",startTime,started,steps));
                long turn=System.nanoTime();
                String base = PromptCatalog.AGENT_USER.render(Map.of(
                        "request", json.writeValueAsString(request), "context", context, "tools", definitions,
                        "iteration", String.valueOf(iteration), "maxIterations", String.valueOf(c.maxIterations()),
                        "calls", String.valueOf(calls), "maxToolCalls", String.valueOf(c.maxToolCalls()))) + "\n";
                var direct=directReads ? contract.calls().stream().filter(x->!verifiedGoals.contains(x.goalId()) && directAttempted.add(x.goalId())).findFirst().orElse(null) : null;
                String reply, callId=null;
                if(direct!=null) {
                    var call=direct;
                    var choice=json.createObjectNode().put("action","tool").put("tool",call.tool())
                            .put("summary",DIRECT_READS.contains(call.tool()) ? "按已识别目标读取配置" : "按已识别目标直接查询，无需模型选择工具");
                    choice.set("arguments",call.arguments());
                    reply=choice.toString();
                } else {
                    int outputLimit=modelConfig.maxOutputTokens();
                    String prompt=new AgentContextAssembler(json).build(system,base,observations,modelConfig,outputLimit,tools.size()<100).prompt();
                    String taskId=MDC.get("aiTaskId"); var preview=live;
                    if(preview!=null) preview.reset(taskId);
                    try(var ignored=AgentTrace.streamContent(preview==null||taskId==null ? null : new FinalTextStream(delta->preview.append(taskId,delta)))) {
                        reply=model.completeForHost(system,prompt,URI.create(modelConfig.baseUrl()).getHost(),outputLimit,remaining(deadline));
                    }
                    callId=AgentTrace.lastCallId();
                }
                check(deadline,cancelled);
                JsonNode decision=parse(json,reply);
                String action=decision.path("action").asText();
                String summary=brief(decision.path("summary").asText(action.equals("final") ? "已收集足够信息，整理答复。" : "调用工具获取信息。"));
                steps.set(steps.size()-1,new Step(running.sequence(),iteration,"DECISION","COMPLETED",direct!=null ? "按识别结果直接读取" : action.equals("final") ? "整理答复" : "选择工具", "",summary,"","",running.startedAt(),elapsed(turn),null,null,null,callId));
                publish.accept(execution("RUNNING",iteration,c,calls,"",startTime,started,steps));
                if(action.equals("final")) {
                    if (requireWebSearch && !webSearchAttempted) {
                        if (iteration >= c.maxIterations())
                            return outcome("LIMIT_REACHED","本轮已开启网页搜索，但模型没有调用搜索工具；未生成未经验证的网页答复。",plan,refs,"SEARCH_NOT_USED",iteration,c,calls,startTime,started,steps);
                        observations.add(Map.of("status","SEARCH_REQUIRED","result","用户已开启网页搜索；必须先调用开放的 search 工具，再回答。"));
                        continue;
                    }
                    if (contract != null && !verifiedGoals.containsAll(contract.requiredGoals())) {
                        if(!disabledGoals.isEmpty() && contract.calls().stream().noneMatch(call->!disabledGoals.contains(call.goalId()) && !verifiedGoals.contains(call.goalId())))
                            return outcome("LIMIT_REACHED",partial("已完成独立查询；仍有失败或受依赖阻断的目标，请核对执行过程后重新发起。",lastResult),plan,refs,"PARTIAL_PLAN",iteration,c,calls,startTime,started,steps);
                        if (!evidenceCorrection && iteration < c.maxIterations()) {
                            evidenceCorrection = true;
                            observations.add(Map.of("status", "INCOMPLETE", "result", PromptCatalog.AGENT_INCOMPLETE.text()));
                            continue;
                        }
                        return outcome("LIMIT_REACHED",partial("目标尚无成功工具证据",lastResult),plan,refs,"INSUFFICIENT_EVIDENCE",iteration,c,calls,startTime,started,steps);
                    }
                    String text=decision.path("text").asText();
                    if(text.isBlank()) throw new IllegalArgumentException("模型没有返回最终答复");
                    if(recognized!=null) for(var goal:recognized.decision().goals())
                        if(!recognized.requiredGoals().contains(goal.goalId())) AgentTrace.goal(goal.goalId(),"SUCCEEDED",false);
                    return outcome("COMPLETED",clean(contract != null && !contract.response().isBlank() ? contract.response()+"\n\n"+text : text),plan,refs,"FINAL",iteration,c,calls,startTime,started,steps);
                }
                if(calls>=c.maxToolCalls()) return outcome("LIMIT_REACHED",partial("已达到工具调用上限",lastResult),plan,refs,"TOOL_LIMIT",iteration,c,calls,startTime,started,steps);
                String name=decision.path("tool").asText(); JsonNode args=decision.path("arguments");
                var tool=available.stream().filter(t->t.name().equals(name)).findFirst().orElseThrow(()->new IllegalArgumentException("模型请求了未开放的工具"));
                if(!args.isObject() || args.toString().length()>12000) throw new IllegalArgumentException("工具参数须为不超过12000字符的JSON对象");
                String selectedGoal=null;
                if (contract != null && !name.equals("read_task_evidence")) {
                    try { var selected=contract.resolve(name,args,verifiedGoals,verifiedOutcomes,disabledGoals); args=selected.arguments(); selectedGoal=selected.goalId(); }
                    catch(IntentExecutionContract.NotReady e) {
                        if(++blockedSelections>2) throw e;
                        observations.add(Map.of("status","BLOCKED","result",PromptCatalog.AGENT_DEPENDENCY.text()));
                        continue;
                    }
                    catch(IntentExecutionContract.AlreadyCompleted e) {
                        if(++blockedSelections>2) throw e;
                        observations.add(Map.of("status","ALREADY_COMPLETED","result",PromptCatalog.AGENT_ALREADY_COMPLETED.text()));
                        continue;
                    }
                }
                AgentToolSchema.validate(tool.inputSchema(),args);
                if (requireWebSearch && name.startsWith("mcp__") && name.toLowerCase(Locale.ROOT).contains("search")) webSearchAttempted=true;
                String fingerprint=name+":"+canonical(args);
                int attempt=repeats.merge(fingerprint,1,Integer::sum);
                if(attempt==2 && Boolean.TRUE.equals(transientFailures.get(fingerprint))) {
                    Thread.sleep(Math.min(100,remaining(deadline))); check(deadline,cancelled);
                } else if(attempt>1) return outcome("LIMIT_REACHED",partial("检测到重复工具调用，已停止循环",lastResult),plan,refs,"REPEATED_CALL",iteration,c,calls,startTime,started,steps);
                calls++;
                var call=new Step(steps.size()+1,iteration,"TOOL","RUNNING",tool.description(),name,summary,clean(args.toString()),"",Instant.now().toString(),0,null,selectedGoal,null);
                steps.add(call); publish.accept(execution("RUNNING",iteration,c,calls,"",startTime,started,steps)); long toolStarted=System.nanoTime();
                AgentTrace.goal(selectedGoal,"RUNNING",true);
                Result result; String state="COMPLETED";
                try { result=name.equals("read_task_evidence") ? readEvidence(archive,args) : invoke(executor,name,args,deadline); check(deadline,cancelled); }
                catch(InterruptedException e) { throw e; }
                catch(BudgetExpired e) { throw e; }
                catch(Exception e) { check(deadline,cancelled); state="ERROR"; transientFailures.put(fingerprint,ToolFailurePolicy.mayRetry(name,e));
                    boolean retryable=ToolFailurePolicy.mayRetry(name,e);
                    boolean timedOut=ToolFailurePolicy.isTimeout(e);
                    var failureStatus=timedOut ? (retryable ? ToolOutcome.Status.TIMEOUT : ToolOutcome.Status.UNKNOWN_EFFECT) : ToolOutcome.Status.ERROR;
                    result=new Result("工具执行失败："+clean(Objects.toString(e.getMessage(),"未知错误"))
                            +(retryable?"；只读瞬时故障允许至多一次相同参数重试。":"；不可自动重试，请依据证据修正计划或说明未完成。"),"",List.of(),false,
                            new ToolOutcome(failureStatus,"UNKNOWN",ToolFailurePolicy.failureCode(name,e),retryable,null)); }
                var structured=safeOutcome(result.outcome());
                boolean satisfied=structured.satisfiesGoal();
                state=satisfied ? "COMPLETED" : structured.status()==ToolOutcome.Status.PARTIAL ? "PARTIAL" : "ERROR";
                // A tool cannot grant itself retry permission. Only built-in reads with typed transient codes qualify.
                boolean retryGranted=attempt<2 && calls<c.maxToolCalls() && iteration<c.maxIterations()
                        && !satisfied && structured.retryable()
                        && Set.of(ToolOutcome.Status.ERROR,ToolOutcome.Status.TIMEOUT).contains(structured.status())
                        && Set.of("TOOL_TIMEOUT","TRANSIENT_FAILURE").contains(structured.errorCode())
                        && ToolFailurePolicy.mayRetry(name,structured.status()==ToolOutcome.Status.TIMEOUT ? new TimeoutException() : new SQLTransientException());
                transientFailures.put(fingerprint,retryGranted);
                structured=new ToolOutcome(structured.status(),structured.businessStatus(),structured.errorCode(),retryGranted,structured.data());
                String observed=clean(result.text()); lastResult=observed;
                String observationId="obs-"+(archive.size()+1);
                if(!name.equals("read_task_evidence")) {
                    String full=AiLogSanitizer.redact(result.text(),32768);
                    var saved=new AgentTelemetry.Evidence(observationId,name,call.arguments(),state,full,Objects.toString(result.text(),"").length()>32768,result.references());
                    String taskId=MDC.get("aiTaskId");
                    if(taskId!=null && taskId.matches("[A-Za-z0-9_-]{1,40}")) store.put("AGENT_EVIDENCE","evidence:"+taskId+":"+observationId,taskId,saved);
                    archive.put(observationId,saved);
                    AgentTrace.evidence(new AgentTelemetry.Evidence(saved.id(),saved.tool(),saved.arguments(),saved.status(),
                            full.substring(0,Math.min(240,full.length()))+(full.length()>240?"[这里只是预览；完整归档请按证据ID回读]":""),full.length()>240));
                } else observationId="evidence-read-"+calls;
                if (contract != null && satisfied && selectedGoal!=null) { verifiedGoals.add(selectedGoal); verifiedOutcomes.put(selectedGoal,structured); }
                AgentTrace.goal(selectedGoal,satisfied?"SUCCEEDED":"FAILED",false);
                steps.set(steps.size()-1,new Step(call.sequence(),iteration,"TOOL",state,call.title(),name,summary,call.arguments(),observed,call.startedAt(),elapsed(toolStarted),structured,selectedGoal,observationId));
                observations.add(Map.of("observationId",observationId,"tool",name,"arguments",call.arguments(),"status",state,"result",observed,"outcome",structured));
                if(!result.planId().isBlank()) plan=result.planId();
                for(var ref:result.references()) refs.put(ref.get("url"),ref);
                AgentReplanPolicy.Decision repair=null;
                if(contract!=null && selectedGoal!=null && !satisfied) {
                    repair=AgentReplanPolicy.decide(contract,selectedGoal,name,structured,verifiedGoals,failedGoals,replanCount);
                    if(repair.action()!=AgentReplanPolicy.Action.RETRY_SAME_CALL) {
                        failedGoals.add(selectedGoal);disabledGoals.addAll(repair.disabledGoals());
                        for(var blocked:repair.disabledGoals()) if(!failedGoals.contains(blocked)) AgentTrace.goal(blocked,"BLOCKED",false);
                    }
                    if(repair.action()==AgentReplanPolicy.Action.CONTINUE_INDEPENDENT && calls<c.maxToolCalls() && iteration<c.maxIterations()) {
                        replanCount++;
                        var retained=contract.calls().stream().map(IntentExecutionContract.Call::goalId).filter(verifiedGoals::contains).toList();
                        AgentTrace.replan(new AgentTelemetry.Replan(replanCount,iteration,selectedGoal,structured.status().name(),retained,repair.disabledGoals(),repair.eligibleGoals()));
                        observations.add(Map.of("status","PLAN_REVISED","result",PromptCatalog.AGENT_REPLAN.render(Map.of(
                                "eligibleGoals",json.writeValueAsString(repair.eligibleGoals()),"disabledGoals",json.writeValueAsString(repair.disabledGoals())))));
                    }
                }
                publish.accept(execution("RUNNING",iteration,c,calls,"",startTime,started,steps));
                if(repair!=null) switch(repair.action()) {
                    case REVIEW_REQUIRED -> { return outcome("LIMIT_REACHED",partial("工具结果或访问权限需要人工核对，本轮没有自动重放。",lastResult),plan,refs,"TOOL_REVIEW_REQUIRED",iteration,c,calls,startTime,started,steps); }
                    case REQUEST_INPUT -> { return outcome("LIMIT_REACHED",partial("请核对不完整证据或补充明确查询条件后重新发起。",lastResult),plan,refs,"TASK_INPUT_REQUIRED",iteration,c,calls,startTime,started,steps); }
                    case STOP -> { return outcome("LIMIT_REACHED",partial("目标尚无成功工具证据",lastResult),plan,refs,"INSUFFICIENT_EVIDENCE",iteration,c,calls,startTime,started,steps); }
                    case LIMIT -> { return outcome("LIMIT_REACHED",partial("已达到本轮两次计划调整上限，请核对后重新发起。",lastResult),plan,refs,"REPLAN_LIMIT",iteration,c,calls,startTime,started,steps); }
                    case CONTINUE_INDEPENDENT -> {
                        if(calls>=c.maxToolCalls()) return outcome("LIMIT_REACHED",partial("已达到工具调用上限",lastResult),plan,refs,"TOOL_LIMIT",iteration,c,calls,startTime,started,steps);
                        if(iteration>=c.maxIterations()) return outcome("LIMIT_REACHED",partial("已达到循环次数上限",lastResult),plan,refs,"ITERATION_LIMIT",iteration,c,calls,startTime,started,steps);
                    }
                    case RETRY_SAME_CALL -> { /* Existing same-argument retry and shared budget remain authoritative. */ }
                }
                if(contract!=null && !disabledGoals.isEmpty() && contract.calls().stream().noneMatch(item->!disabledGoals.contains(item.goalId()) && !verifiedGoals.contains(item.goalId())))
                    return outcome("LIMIT_REACHED",partial("已完成独立查询；仍有失败或受依赖阻断的目标，请核对执行过程后重新发起。",lastResult),plan,refs,"PARTIAL_PLAN",iteration,c,calls,startTime,started,steps);
                if(rawAnswers && result.terminal() && satisfied) {
                    directAnswers.add(observed);
                    if(contract==null || verifiedGoals.containsAll(contract.requiredGoals()))
                        return outcome("COMPLETED",String.join("\n\n",directAnswers),plan,refs,"FINAL",iteration,c,calls,startTime,started,steps);
                } else if(result.terminal() && satisfied && !DIRECT_READS.contains(name)) return outcome("COMPLETED",observed,plan,refs,"DRAFT_READY",iteration,c,calls,startTime,started,steps);
            }
            return outcome("LIMIT_REACHED",partial("已达到循环次数上限",lastResult),plan,refs,"ITERATION_LIMIT",c.maxIterations(),c,calls,startTime,started,steps);
        } catch(IntentExecutionContract.PlanBlocked e) {
            return outcome("LIMIT_REACHED",partial(e.getMessage(),lastResult),plan,refs,"PLAN_BLOCKED",Math.min(iteration,c.maxIterations()),c,calls,startTime,started,steps);
        } catch(IntentExecutionContract.BindingUnavailable e) {
            return outcome("LIMIT_REACHED",partial(e.getMessage(),lastResult),plan,refs,"INPUT_BINDING_UNAVAILABLE",Math.min(iteration,c.maxIterations()),c,calls,startTime,started,steps);
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt(); return outcome("CANCELLED",partial("已停止执行",lastResult),plan,refs,"CANCELLED",Math.min(iteration,c.maxIterations()),c,calls,startTime,started,steps);
        } catch(BudgetExpired e) {
            return outcome("TIMEOUT",partial("已达到总执行时间上限",lastResult),plan,refs,"TIMEOUT",Math.min(iteration,c.maxIterations()),c,calls,startTime,started,steps);
        } catch(Exception e) {
            if(System.nanoTime()>=deadline) return outcome("TIMEOUT",partial("已达到总执行时间上限",lastResult),plan,refs,"TIMEOUT",Math.min(iteration,c.maxIterations()),c,calls,startTime,started,steps);
            return outcome("ERROR","Agent处理失败："+clean(Objects.toString(e.getMessage(),"未知错误")),plan,refs,"ERROR",Math.min(iteration,c.maxIterations()),c,calls,startTime,started,steps);
        }
    }
    public Outcome intentFailure(Exception failure, TaskBudget budget) {
        boolean interrupted = failure instanceof InterruptedException || Thread.currentThread().isInterrupted();
        boolean timeout = failure instanceof TaskBudget.Expired || failure instanceof TimeoutException
                || System.nanoTime() >= budget.deadline();
        String status = interrupted ? "CANCELLED" : timeout ? "TIMEOUT" : "ERROR";
        String reason = interrupted ? "CANCELLED" : timeout ? "TIMEOUT"
                : Objects.toString(failure.getMessage(),"").startsWith("INTENT_PARSE_ERROR") ? "INTENT_PARSE_ERROR" : "INTENT_ERROR";
        if (interrupted) Thread.currentThread().interrupt();
        var step = new Step(1,0,"INTENT",status,"识别业务目标","","意图识别未完成；没有执行工具。","","",budget.startedAt(),budget.elapsedMs());
        return outcome(status,clean("意图识别未完成："+Objects.toString(failure.getMessage(),reason)),"",new LinkedHashMap<>(),reason,0,budget.config() == null ? config() : budget.config(),0,budget.startedAt(),budget.started(),List.of(step));
    }

    public Outcome completeIntent(IntentExecutionContract contract, TaskBudget budget, BooleanSupplier cancelled) throws InterruptedException {
        budget.check(cancelled);
        var config = budget.config() == null ? config() : budget.config();
        for(var goal:contract.decision().goals()) AgentTrace.goal(goal.goalId(),switch(contract.decision().route()) {
            case CLARIFY -> "WAITING_INPUT"; case UNSUPPORTED -> "UNSUPPORTED"; default -> "SUCCEEDED";
        },false);
        String reason = switch (contract.decision().route()) {
            case CLARIFY -> "CLARIFICATION_REQUIRED";
            case UNSUPPORTED -> "UNSUPPORTED_CAPABILITY";
            default -> "FINAL";
        };
        var step = new Step(1,1,"INTENT","COMPLETED","识别业务目标","",contract.decision().reasonCode(),"","",budget.startedAt(),budget.elapsedMs());
        return outcome("COMPLETED",clean(contract.response()),"",new LinkedHashMap<>(),reason,1,config,0,budget.startedAt(),budget.started(),List.of(step));
    }

    public static boolean isCapabilityRequest(String request) {
        String normalized=Objects.toString(request, "").toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{P}\\p{Z}]", "");
        return Set.of("你能做什么","你可以做什么","你能帮我做什么","你能帮我干什么","你有什么功能","你有哪些功能","你有什么能力","你有哪些能力","介绍一下你的功能","介绍一下你的能力","whatcanyoudo","whatcanyouhelpwith").contains(normalized);
    }

    public static String capabilities(List<Tool> tools) {
        var descriptions=Map.of(
            "list_partners","查看已配置的交易伙伴",
            "get_self_as2_config","查询本方AS2 ID、接收URL和公钥证书信息",
            "get_partner_config","查询当前交易伙伴的AS2详细配置",
            "search_orders","按850订单接收时间、伙伴和状态查询订单，支持分页",
            "get_order_status","按订单号查询明细、855确认、856发货、MDN和997回执",
            "search_order","按订单号排查推送记录、HTTP状态和OpenObserve日志",
            "prepare_partner","生成交易伙伴配置草稿",
            "prepare_workflow","生成850接收工作流草稿");
        var text=new StringBuilder("我是 EDI 助手，可以帮你：\n\n- 解答问题、解释 EDI 知识，支持 Markdown 排版。\n");
        for(var tool:tools) {
            String description=descriptions.get(tool.name());
            if(description!=null) text.append("- ").append(description).append("。\n");
        }
        var external=tools.stream().filter(t->t.name().startsWith("mcp__")).toList();
        if(!external.isEmpty()) {
            text.append("\n**当前已开放的外部工具**：\n\n");
            for(var tool:external) text.append("- ").append(tool.name()).append("：").append(brief(tool.description())).append("\n");
            text.append("\n外部查询范围取决于这些工具实际提供的能力。\n");
        }
        if(external.stream().noneMatch(t->t.name().toLowerCase(Locale.ROOT).contains("search")))
            text.append("\n本轮未开放网页搜索。可在对话框点击“网页搜索”；若尚未配置，请打开 [MCP 工具](#/ai-settings?tab=mcp) 配置 Tavily。\n");
        text.append("\n配置草稿需要你核对并确认保存。我不会自动启用配置或推送订单。\n\n你可以试着问：");
        if(tools.stream().anyMatch(t->t.name().equals("get_order_status"))) text.append("“PO-1001发货了没？997收到没？”、");
        if(tools.stream().anyMatch(t->t.name().equals("search_orders"))) text.append("“最近一小时有哪些订单？”或");
        text.append("“解释一下 AS2 和 MDN 的关系”。");
        return text.toString();
    }

    private Result invoke(Executor executor,String name,JsonNode args,long deadline) throws Exception {
        String task=MDC.get("aiTaskId");
        var future=toolWorker.submit(()-> { if(task!=null) MDC.put("aiTaskId",task);try { return executor.execute(name,args,deadline); } finally { MDC.remove("aiTaskId"); } });
        try { return future.get(Math.min(30000,remaining(deadline)),TimeUnit.MILLISECONDS); }
        catch(TimeoutException e) {
            future.cancel(true);
            if(System.nanoTime()>=deadline) throw new BudgetExpired();
            throw new TimeoutException("单步工具超过30秒预算，已请求停止；外部请求不保证撤回");
        }
        catch(InterruptedException e) { future.cancel(true);Thread.currentThread().interrupt();throw e; }
        catch(ExecutionException e) { if(e.getCause() instanceof Exception cause) throw cause;throw new IllegalStateException("工具执行失败"); }
    }

    private ToolOutcome safeOutcome(ToolOutcome value) throws Exception {
        if(value==null) return new ToolOutcome(ToolOutcome.Status.PARTIAL,"UNKNOWN","MISSING_OUTCOME",false,null);
        JsonNode data=value.data();
        if(data!=null) {
            String encoded=json.writeValueAsString(data);
            if(encoded.length()>8192) return new ToolOutcome(ToolOutcome.Status.PARTIAL,"UNKNOWN","OUTCOME_TOO_LARGE",false,null);
            data=sanitizeData(data);
        }
        return new ToolOutcome(value.status(),clean(value.businessStatus()),value.errorCode().isBlank() ? "" : clean(value.errorCode()),value.retryable(),data);
    }
    private JsonNode sanitizeData(JsonNode value) {
        if(value.isObject()) {
            var object=json.createObjectNode();
            value.fields().forEachRemaining(e->object.set(clean(e.getKey()),e.getKey().matches("(?i)(api[-_]?key|access[-_]?token|refresh[-_]?token|token|password|passwd|client[-_]?secret|secret|authorization|密码|密钥)")
                    ? json.getNodeFactory().textNode("[REDACTED]") : sanitizeData(e.getValue())));
            return object;
        }
        if(value.isArray()) { var array=json.createArrayNode(); value.forEach(item->array.add(sanitizeData(item))); return array; }
        // Blank partner/status mean ALL/unfiltered. Log presentation fallbacks must never alter typed slots.
        return value.isTextual() && !value.asText().isBlank() ? json.getNodeFactory().textNode(clean(value.asText())) : value.deepCopy();
    }

    private Tool evidenceTool() {
        try { return new Tool("read_task_evidence","只读当前任务已经取得的证据；使用observationId及offset/limit读取压缩前正文，不能查询其他任务",
                json.readTree("{\"type\":\"object\",\"properties\":{\"observationId\":{\"type\":\"string\",\"maxLength\":32},\"offset\":{\"type\":\"integer\",\"minimum\":0,\"maximum\":32768},\"limit\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":3500}},\"required\":[\"observationId\"],\"additionalProperties\":false}"),"HARNESS"); }
        catch(Exception e) { throw new IllegalStateException(e); }
    }
    private Result readEvidence(Map<String,AgentTelemetry.Evidence> archive,JsonNode args) {
        var evidence=archive.get(args.path("observationId").asText());
        if(evidence==null) throw new IllegalArgumentException("当前任务没有这条证据，不能读取其他任务");
        int offset=args.path("offset").asInt(0),limit=args.path("limit").asInt(3500);
        if(offset>evidence.text().length()) throw new IllegalArgumentException("证据读取位置超过正文范围");
        int end=Math.min(evidence.text().length(),offset+limit);
        return new Result("证据 "+evidence.id()+" · "+evidence.tool()+" · "+evidence.status()+" · 字符 "+offset+"–"+end+" / "+evidence.text().length()
                +(evidence.truncated()?"；原始结果超过存档限额，存档也已截断":"")+"\n"+evidence.text().substring(offset,end));
    }

    static JsonNode parse(ObjectMapper json,String reply) throws Exception {
        if(reply==null || reply.length()>16000) throw new IllegalArgumentException("Agent规划输出过长或为空");
        JsonNode n=json.readTree(reply.trim().replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", ""));
        if(n==null || !n.isObject() || !Set.of("tool","final").contains(n.path("action").asText())) throw new IllegalArgumentException("Agent规划须为tool或final的JSON对象");
        return n;
    }
    private String canonical(JsonNode node) { if(node.isObject()) { var sorted=new TreeMap<String,String>(); node.fields().forEachRemaining(e->sorted.put(e.getKey(),canonical(e.getValue()))); return sorted.toString(); } return node.toString(); }
    static String brief(String text) { String value=clean(text).split("\\R",2)[0];return value.substring(0,Math.min(240,value.length())); }
    public static String clean(String text) { return AiLogSanitizer.diagnostic(text); }
    private static String partial(String reason,String text) {
        String lead=reason.endsWith("。") ? reason : reason+"。";
        return lead+"\n\n"+(text.isBlank() ? "本次尚未取得可核实结果，请调整请求或预算后重试。" : "### 已取得的工具结果\n"+text+"\n\n任务未完整完成，请核对以上结果后继续。");
    }
    private static long elapsed(long started) { return (System.nanoTime()-started)/1000000L; }
    static int remaining(long deadline) { return (int)Math.max(1,Math.min(Integer.MAX_VALUE,(deadline-System.nanoTime())/1000000L)); }
    private static void check(long deadline,BooleanSupplier cancelled) throws InterruptedException { if(Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new InterruptedException(); if(System.nanoTime()>=deadline) throw new BudgetExpired(); }
    private static class BudgetExpired extends RuntimeException {}
    private static Execution execution(String status,int iteration,Config c,int calls,String reason,String start,long started,List<Step> steps) { return new Execution(status,iteration,c.maxIterations(),calls,c.maxToolCalls(),reason,start,elapsed(started),List.copyOf(steps),AgentTrace.snapshot()); }
    private static Outcome outcome(String status,String text,String plan,Map<String,Map<String,String>> refs,String reason,int iteration,Config c,int calls,String start,long started,List<Step> steps) {
        AgentTrace.finish(status);
        var closed=steps.stream().map(s->s.status().equals("RUNNING") ? new Step(s.sequence(),s.iteration(),s.kind(),status.equals("CANCELLED") ? "CANCELLED" : "ERROR",s.title(),s.tool(),s.summary(),s.arguments(),s.result(),s.startedAt(),s.elapsedMs()) : s).toList();
        return new Outcome(status,text,plan,List.copyOf(refs.values()),execution(status,iteration,c,calls,reason,start,started,closed));
    }
}
