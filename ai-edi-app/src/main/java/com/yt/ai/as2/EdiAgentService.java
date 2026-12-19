package com.yt.ai.as2;

import com.yt.ai.prompt.PromptCatalog;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.*;
import com.yt.ai.as2.intent.IntentExecutionContract;
import com.yt.ai.as2.intent.IntentRecognitionService;
import com.yt.ai.as2.intent.ConversationTaskProjector;
import com.yt.ai.as2.runtime.AgentMemoryService;
import com.yt.ai.as2.runtime.AgentTrace;
import com.yt.ai.as2.runtime.AgentModelPolicyService;
import com.yt.ai.as2.runtime.AgentResumeService;
import com.yt.ai.as2.runtime.AgentConversationLease;
import com.yt.ai.as2.runtime.AgentDispatchService;
import com.yt.ai.as2.runtime.AgentTaskEventJournal;
import org.springframework.scheduling.annotation.Scheduled;
import com.yt.ai.domain.ai.model.AgentActionCard;
import com.yt.ai.domain.ai.model.AgentTelemetry;
import com.yt.ai.domain.ai.model.IntentDecision;
import com.yt.ai.domain.ai.model.IntentType;
import com.yt.ai.domain.ai.model.ConversationTaskState;
import com.yt.ai.domain.ai.model.ToolOutcome;
import com.yt.ai.domain.ai.service.AgentActionCardPolicy;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.governance.service.RbacPolicy;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.reconcile.model.ReconcileModels.IssueStatus;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.governance.DataGovernanceService;
import com.yt.ai.governance.PartnerScopeFilter;
import com.yt.ai.governance.RbacService;
import com.yt.ai.inventory846.Inventory846GateService;
import com.yt.ai.inventory846.Inventory846Service;
import com.yt.ai.ops.CertificateExpiryScanner;
import com.yt.ai.ops.DocumentReconcileService;
import com.yt.ai.ops.ExceptionHubService;
import com.yt.ai.ops.OpsForbiddenException;
import com.yt.ai.order855.Order855Service;
import com.yt.ai.order856.Order856Service;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.types.enums.PermissionCode;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import com.yt.ai.domain.translation.service.X12TestMessageGenerator;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class EdiAgentService implements com.yt.ai.config.GracefulExecutors.Participant {

    public record Conversation(
            String id,
            String partner,
            String title,
            String timestamp,
            @JsonInclude(JsonInclude.Include.NON_NULL) String ownerAccount) {
        public Conversation(String id, String partner, String title, String timestamp) {
            this(id, partner, title, timestamp, null);
        }
    }

    public record Message(String id, String conversationId, String role, String text, String status, String planId, List<Map<String, String>> references, String timestamp, @JsonInclude(JsonInclude.Include.NON_NULL) AgentRuntimeService.Execution execution,
                          @JsonInclude(JsonInclude.Include.NON_NULL) IntentDecision intent,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Boolean webSearch,
                          @JsonInclude(JsonInclude.Include.NON_NULL) AgentModelPolicyService.Profile modelSelection,
                          @JsonInclude(JsonInclude.Include.NON_NULL) List<AgentActionCard> actionCards) {
        public Message(String id, String conversationId, String role, String text, String status, String planId,
                       List<Map<String,String>> references, String timestamp, AgentRuntimeService.Execution execution,
                       IntentDecision intent, Boolean webSearch, AgentModelPolicyService.Profile modelSelection) {
            this(id, conversationId, role, text, status, planId, references, timestamp, execution, intent, webSearch, modelSelection, null);
        }
        public Message(String id, String conversationId, String role, String text, String status, String planId,
                       List<Map<String,String>> references, String timestamp, AgentRuntimeService.Execution execution,
                       IntentDecision intent, Boolean webSearch) {
            this(id, conversationId, role, text, status, planId, references, timestamp, execution, intent, webSearch, null, null);
        }
        public Message(String id, String conversationId, String role, String text, String status, String planId,
                       List<Map<String,String>> references, String timestamp, AgentRuntimeService.Execution execution,
                       IntentDecision intent) {
            this(id, conversationId, role, text, status, planId, references, timestamp, execution, intent, null, null, null);
        }
        public Message(String id, String conversationId, String role, String text, String status, String planId,
                       List<Map<String,String>> references, String timestamp, AgentRuntimeService.Execution execution) {
            this(id, conversationId, role, text, status, planId, references, timestamp, execution, null, null, null, null);
        }
        public Message(String id, String conversationId, String role, String text, String status, String planId, List<Map<String,String>> references, String timestamp) {
            this(id, conversationId, role, text, status, planId, references, timestamp, null, null, null, null, null);
        }
    }

    public record OrderQueryWindow(String partner, String status, long start, long end, int minutes, String period, int page) {
    }

    public record Plan(String id, String conversationId, String kind, String status, Map<String, Object> fields, List<String> missing, String detail, String timestamp,
                       @JsonInclude(JsonInclude.Include.NON_NULL) String parentPlanId) {
        public Plan(String id,String conversationId,String kind,String status,Map<String,Object> fields,List<String> missing,String detail,String timestamp) {
            this(id,conversationId,kind,status,fields,missing,detail,timestamp,null);
        }
    }

    private final AiEvidenceRepository store;
    private final AgentConversationLease leases;
    private final AgentDispatchService dispatches;
    private String dispatchCursor = "";
    private String autoResumeCursor = "";
    @Value("${ai.agent.auto-resume-read-only:false}")
    private boolean autoResumeReadOnly;

    private final AiModelService model;

    private final Order850Database db;

    private final Order850Runtime orders;

    private final PartnerConfigurationService partners;

    private final OpenObserveLogService logs;

    private final As2Runtime as2;

    private final ObjectMapper json;
    private final EdiAgentToolCatalog toolCatalog;
    private final AgentResumeService resumes;

    private volatile McpReadToolsService gateway;
    private volatile AgentRuntimeService runtime;
    private volatile ExternalMcpService external;
    private volatile IntentRecognitionService intents;
    private volatile AgentMemoryService memories;
    @Autowired
    void attachMemory(AgentMemoryService memories) { this.memories=memories; }

    @Autowired
    void attachIntentRecognition(IntentRecognitionService intents) { this.intents = intents; }

    public IntentRecognitionService.Settings intentSettings() {
        return intents == null ? new IntentRecognitionService.Settings(0, IntentRecognitionService.Mode.OFF, 10000) : intents.settings();
    }
    public IntentRecognitionService.Settings saveIntentSettings(IntentRecognitionService.Settings settings) {
        if (intents == null) throw new IllegalStateException("意图识别服务尚未装配");
        return intents.save(settings);
    }
    private final ConcurrentMap<String, FutureTask<Void>> tasks = new ConcurrentHashMap<>();

    @Autowired
    void attachRuntime(AgentRuntimeService runtime, ExternalMcpService external) {
        this.runtime = runtime;
        this.external = external;
    }


    private volatile OrderLifecycleService lifecycle;
    @Autowired(required = false)
    void attachOrderLifecycle(OrderLifecycleService lifecycle) { this.lifecycle = lifecycle; }

    private volatile DataGovernanceService dataGovernance;
    @Autowired(required = false)
    void attachDataGovernance(DataGovernanceService dataGovernance) { this.dataGovernance = dataGovernance; }

    private volatile com.yt.ai.as2.runtime.AgentLiveText live;
    @Autowired(required = false)
    void attachLiveText(com.yt.ai.as2.runtime.AgentLiveText live) { this.live = live; }
    public com.yt.ai.as2.runtime.AgentLiveText.Snapshot liveText(String messageId) { return live == null ? null : live.snapshot(messageId); }

    private volatile ExceptionHubService exceptionHub;
    private volatile CertificateExpiryScanner certScanner;
    private volatile Order855Service order855;
    private volatile Order856Service order856;
    private volatile Inventory846Service inventory846;
    private volatile Inventory846GateService gate846;
    private volatile DocumentReconcileService reconcileService;
    private volatile RbacService rbacService;

    @Autowired(required = false)
    void attachOpsAndDomainServices(
            ExceptionHubService exceptionHub,
            CertificateExpiryScanner certScanner,
            Order855Service order855,
            Order856Service order856,
            Inventory846Service inventory846,
            Inventory846GateService gate846,
            DocumentReconcileService reconcileService,
            RbacService rbacService) {
        this.exceptionHub = exceptionHub;
        this.certScanner = certScanner;
        this.order855 = order855;
        this.order856 = order856;
        this.inventory846 = inventory846;
        this.gate846 = gate846;
        this.reconcileService = reconcileService;
        this.rbacService = rbacService;
    }

    @Autowired
    void attachGateway(McpReadToolsService gateway) {
        this.gateway = gateway;
    }

    private OpenObserveLogService.Result searchLogs(String order, long start, long end) throws Exception {
        return gateway != null && gateway.view().enabled() ? json.treeToValue(gateway.call("edi_search_order_logs", Map.of("order", order, "start", start, "end", end)), OpenObserveLogService.Result.class) : logs.search(order, start, end);
    }

    private final ExecutorService worker = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16), r -> {
        var t = new Thread(r, "edi-agent");
        t.setDaemon(true);
        return t;
    }, new ThreadPoolExecutor.AbortPolicy());

    public EdiAgentService(AiEvidenceRepository store, AiModelService model, Order850Database db, Order850Runtime orders, PartnerConfigurationService partners, OpenObserveLogService logs, As2Runtime as2, ObjectMapper json) {
        this.store = store;
        this.leases = new AgentConversationLease(store);
        this.dispatches = new AgentDispatchService(store);
        this.model = model;
        this.db = db;
        this.orders = orders;
        this.partners = partners;
        this.logs = logs;
        this.as2 = as2;
        this.json = json;
        this.toolCatalog = new EdiAgentToolCatalog(json);
        this.resumes = new AgentResumeService(store,json);
    }

    @PostConstruct
    public void recoverInterrupted() { store.interruptAgentMessages(); dispatchPending(); }

    @Scheduled(initialDelay=15000,fixedDelay=30000)
    public synchronized void recoverReadOnly() {
        if(!autoResumeReadOnly || intentSettings().mode()!=IntentRecognitionService.Mode.ENFORCE) return;
        var candidates=store.autoResumeCandidates(autoResumeCursor,System.currentTimeMillis()-15*60000L,50);
        for(var row:candidates) {
            autoResumeCursor=row.id();
            try {
                var source=store.decode(row.documentJson(),Message.class);
                if(!"MESSAGE".equals(row.kind()) || !row.partner().equals(source.conversationId())
                        || !source.id().equals(row.id()) || !"assistant".equals(source.role())
                        || store.get("AGENT_RESUME","resume:"+source.id(),AgentResumeService.Claim.class)!=null) continue;
                var prepared=resumes.prepareAutomatic(source.conversationId(),source.id(),builtInTools());
                log.info("AI_CHAT_AUTO_RESUME_QUEUED sourceTaskId={} childTaskId={}",source.id(),prepared.message().id());
            } catch(RuntimeException unavailable) {
                log.debug("AI_CHAT_AUTO_RESUME_SKIPPED taskId={} reason={}",row.id(),unavailable.getClass().getSimpleName());
            }
        }
        if(candidates.size()<50) autoResumeCursor="";
    }

    public record ExecutionCapacity(int active,int limit) {}
    public ExecutionCapacity executionCapacity() { return new ExecutionCapacity(store.activeAgentExecutions(),store.maxRunningTasks()); }

    public Conversation create(String partner) {
        String cleanPartner = Objects.toString(partner, "").trim();
        PartnerScopeFilter.requirePartner(cleanPartner);
        if (PartnerScopeFilter.isEmptyDenied()) {
            throw new OpsForbiddenException("当前账号未授予任何伙伴访问权限");
        }
        if (!cleanPartner.isEmpty())
            partners.get(cleanPartner);
        String owner = AdminPrincipalContext.current().map(AdminPrincipal::account).orElse(null);
        var c = new Conversation(UUID.randomUUID().toString(), cleanPartner, "新对话", Instant.now().toString(), owner);
        store.put("CONVERSATION", c.id(), c.partner(), c);
        return c;
    }

    public List<Conversation> conversations(String partner) {
        PartnerScopeFilter.requirePartner(partner);
        var list = store.list("CONVERSATION", partner, Conversation.class);
        var principal = AdminPrincipalContext.current().orElse(null);
        if (principal == null) {
            return list;
        }
        if (PartnerScopeFilter.isEmptyDenied()) {
            return List.of();
        }
        return list.stream().filter(c -> canAccessConversation(principal, c)).toList();
    }

    public List<Message> messages(String id) {
        conversation(id);
        return store.list("MESSAGE", id, Message.class).stream().sorted(Comparator.comparing(m->Instant.parse(m.timestamp()))).toList();
    }

    public ConversationTaskState taskState(String conversationId) {
        conversation(conversationId);
        return intentSettings().mode()==IntentRecognitionService.Mode.ENFORCE ? taskState(conversationId,"") : ConversationTaskState.empty();
    }
    private ConversationTaskState taskState(String conversationId,String currentTaskId) {
        var history=new ArrayList<>(messages(conversationId));
        if(!currentTaskId.isBlank()) {
            var current=store.get("MESSAGE",currentTaskId,Message.class);
            if(current==null || !current.conversationId().equals(conversationId)) throw new IllegalArgumentException("当前任务不属于此会话");
            history.removeIf(item->!Instant.parse(item.timestamp()).isBefore(Instant.parse(current.timestamp())));
        }
        for(int attempt=0;attempt<5;attempt++) {
            var previous=history.stream().filter(m->m.role().equals("assistant") && !m.id().equals(currentTaskId)).reduce((a,b)->b).orElse(null);
            var draft=previous==null || previous.planId().isBlank() ? null : store.get("PLAN",previous.planId(),Plan.class);
            var state=ConversationTaskProjector.project(history,currentTaskId,draft,json,System.currentTimeMillis());
            if(state.valid(System.currentTimeMillis())) return attempt==0 || state.query()==null ? state : ConversationTaskState.empty();
            // An unusable slot reply may ask again without replacing the pending task or draft.
            // Failed/cancelled turns and NEW_TASK never walk backwards; query changes never reuse an older query.
            if(previous==null || !previous.status().equals("COMPLETED") || previous.intent()==null
                    || previous.intent().route()!=IntentDecision.Route.CLARIFY
                    || !Set.of("SUPPLY_SLOT","CORRECT_SLOT").contains(previous.intent().dialogueAct().name())) break;
            history.remove(previous);
        }
        return ConversationTaskState.empty();
    }

    public AgentTaskEventJournal.Page taskEvents(String conversationId,String messageId,long afterSequence,int limit) {
        conversation(conversationId);
        var message=store.get("MESSAGE",messageId,Message.class);
        if(message==null || !message.role().equals("assistant") || !message.conversationId().equals(conversationId)) throw new IllegalArgumentException("任务不存在或不属于当前会话");
        return store.taskEvents(messageId,afterSequence,limit);
    }

    public Message assistantMessage(String conversationId, String messageId) {
        conversation(conversationId);
        var message = store.get("MESSAGE", messageId, Message.class);
        if (message == null || !"assistant".equals(message.role()) || !conversationId.equals(message.conversationId()))
            throw new IllegalArgumentException("任务不存在或不属于当前会话");
        return message;
    }

    public AgentTaskEventJournal.StatePage taskStates(String conversationId,String messageId,String kind,int afterSequence,int limit) {
        conversation(conversationId);
        var message=store.get("MESSAGE",messageId,Message.class);
        if(message==null || !message.role().equals("assistant") || !message.conversationId().equals(conversationId))
            throw new IllegalArgumentException("任务不存在或不属于当前会话");
        return store.taskStates(messageId,kind,afterSequence,limit);
    }

    public List<AgentTelemetry.ModelCall> modelUsage(String conversationId,String messageId) {
        conversation(conversationId);
        var message=store.get("MESSAGE",messageId,Message.class);
        if(message==null || !message.conversationId().equals(conversationId) || !message.role().equals("assistant")) throw new IllegalArgumentException("任务不存在或不属于当前会话");
        return model.taskUsage(messageId);
    }

    public AgentTelemetry.Evidence evidence(String conversationId,String messageId,String evidenceId,int offset,int limit) {
        conversation(conversationId);
        var message=store.get("MESSAGE",messageId,Message.class);
        if(message==null || !message.conversationId().equals(conversationId) || !message.role().equals("assistant")
                || !evidenceId.matches("obs-[0-9]{1,2}") || offset<0 || offset>32768 || limit<1 || limit>3500) throw new IllegalArgumentException("任务证据归属或范围无效");
        var found=store.get("AGENT_EVIDENCE","evidence:"+messageId+":"+evidenceId,AgentTelemetry.Evidence.class);
        if(found==null || offset>found.text().length()) throw new IllegalArgumentException("当前任务没有该证据或读取位置超过正文范围");
        return new AgentTelemetry.Evidence(found.id(),found.tool(),found.arguments(),found.status(),found.text().substring(offset,Math.min(found.text().length(),offset+limit)),found.truncated() || offset+limit<found.text().length(),found.references());
    }

    private Conversation conversation(String id) {
        var c = store.get("CONVERSATION", id, Conversation.class);
        if (c == null)
            throw new IllegalArgumentException("会话不存在");
        var principal = AdminPrincipalContext.current().orElse(null);
        if (principal != null && !canAccessConversation(principal, c)) {
            throw new OpsForbiddenException("无权访问该对话会话");
        }
        return c;
    }

    private Conversation conversationInternal(String id) {
        var c = store.get("CONVERSATION", id, Conversation.class);
        if (c == null)
            throw new IllegalArgumentException("会话不存在");
        return c;
    }

    private static boolean canAccessConversation(AdminPrincipal principal, Conversation c) {
        if (principal == null) {
            return true;
        }
        boolean isAdminAll = principal.role() == com.yt.ai.types.enums.RbacRole.ADMIN && principal.allPartners();
        if (isAdminAll) {
            return true;
        }
        if (PartnerScopeFilter.isEmptyDenied()) {
            return false;
        }
        if (c.partner() != null && !c.partner().isBlank() && !PartnerScopeFilter.allows(c.partner())) {
            return false;
        }
        if (c.ownerAccount() != null && !c.ownerAccount().isBlank()) {
            return c.ownerAccount().equals(principal.account());
        }
        // 历史未记录 ownerAccount 的全局空伙伴会话，仅允许全伙伴账号访问
        return c.partner() != null && !c.partner().isBlank() || principal.allPartners();
    }

    public synchronized Message send(String id, String text) {
        return send(id, text, false);
    }

    public synchronized Message send(String id, String text, boolean webSearch) {
        return send(id, text, webSearch, null, null);
    }

    private String resolveModelBaseUrl(AgentModelPolicyService.Profile selected) {
        try {
            if (selected != null && selected.providerId() != null) {
                var pv = model.providers();
                if (pv != null && pv.items() != null) {
                    for (var item : pv.items()) {
                        if (selected.providerId().equals(item.id())) {
                            return Objects.toString(item.baseUrl(), "");
                        }
                    }
                }
            }
            var mainView = model.view();
            return mainView == null ? "" : Objects.toString(mainView.baseUrl(), "");
        } catch (Exception ignored) {
            return "";
        }
    }

    public synchronized Message send(String id, String text, boolean webSearch, String providerId, String modelId) {
        var c = conversation(id);
        if (text == null || text.isBlank() || text.length() > 4000)
            throw new IllegalArgumentException("消息长度须为1至4000字符");
        if (text.matches("(?s).*(-----BEGIN.*PRIVATE KEY|sk-[A-Za-z0-9]{12,}|Bearer [A-Za-z0-9._-]{12,}).*"))
            throw new IllegalArgumentException("请勿在对话中填写密钥，使用配置页凭据引用");
        if (webSearch && dataGovernance != null && !dataGovernance.isWebSearchAllowed())
            throw new IllegalStateException("数据治理策略已禁用外部网页搜索，请在系统治理 → 数据治理策略中授权后使用");
        if (webSearch && (external == null || external.agentTools().stream().noneMatch(t -> isWebSearchTool(t.name()))))
            throw new IllegalStateException("网页搜索尚未就绪。请先在 AI 配置 → MCP 工具中保存 Tavily 凭据、读取工具并启用搜索工具");
        AgentModelPolicyService.Profile selected = null;
        if (providerId != null || modelId != null) {
            try { selected = model.chatProfile(providerId, modelId); }
            catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new IllegalStateException("读取模型配置失败", e); }
        }
        if (dataGovernance != null) {
            String targetUrl = resolveModelBaseUrl(selected);
            if (!targetUrl.isBlank() && !dataGovernance.isModelEndpointAllowed(targetUrl))
                throw new IllegalStateException("当前数据治理策略要求仅使用本地模型端点，已拦截外发模型请求");
        }
        var user = new Message(UUID.randomUUID().toString(), id, "user", text, "COMPLETED", "", List.of(), Instant.now().toString(), null, null, webSearch ? true : null, selected);
        var pending = new Message(UUID.randomUUID().toString(), id, "assistant", "思考中…", "QUEUED", "", List.of(), Instant.now().toString());
        boolean startNow = store.admissionTransaction(() -> {
            // The dispatch capacity gate serializes admissions across instances.
            dispatches.save(pending,user.id(),"REQUEST");
            var active = messages(id).stream().filter(m -> m.role().equals("assistant")
                    && Set.of("QUEUED", "RUNNING").contains(m.status())).toList();
            if (active.size() >= 8) throw new IllegalStateException("当前会话待处理消息已达上限（8条）");
            if (active.isEmpty()) leases.acquire(id, pending.id());
            store.put("MESSAGE", user.id(), id, user);
            store.put("CONVERSATION", id, c.partner(), new Conversation(id, c.partner(), text.substring(0, Math.min(30, text.length())), c.timestamp(), c.ownerAccount()));
            store.put("MESSAGE", pending.id(), id, pending);
            store.recordTaskTransition(null,pending);
            return active.isEmpty();
        });
        log.info("AI_CHAT_QUEUED taskId={} conversationId={}", pending.id(), id);
        if (startNow) enqueue(pending, AdminPrincipalContext.current().orElse(null), ()->respond(c,pending,user));
        return pending;
    }

    private void enqueue(Message pending, AdminPrincipal caller, Runnable work) {
        try {
            var task = new FutureTask<Void>(() -> {
                if (caller != null) AdminPrincipalContext.set(caller);
                else AdminPrincipalContext.clear();
                try {
                    work.run();
                } finally {
                    AdminPrincipalContext.clear();
                }
                return null;
            }) {
                @Override protected void done() { tasks.remove(pending.id(), this); }
            };
            if (tasks.putIfAbsent(pending.id(), task) != null) return;
            try { worker.execute(task); } catch (RejectedExecutionException ex) { tasks.remove(pending.id(), task); throw ex; }
        } catch (RejectedExecutionException e) {
            log.info("AI_CHAT_DISPATCH_DEFERRED taskId={}",pending.id());
        }
    }

    /** 后台队列回放时恢复原调用方 Principal；历史缺失快照且运行于完整 RBAC 环境时默认 Fail-Closed 空范围主体。 */
    private AdminPrincipal resolveDispatchPrincipal(AgentDispatchService.Dispatch dispatch) {
        if (dispatch != null && dispatch.principal() != null) {
            return dispatch.principal().toPrincipal();
        }
        if (rbacService != null) {
            return new AdminPrincipal(
                    com.yt.ai.domain.governance.model.RbacModels.DEFAULT_ORG_ID,
                    "background-unscoped",
                    "后台无归属任务",
                    com.yt.ai.types.enums.RbacRole.VIEWER,
                    Set.of(),
                    "DISPATCH_FALLBACK");
        }
        return null;
    }

    @Scheduled(initialDelay = 1000, fixedDelay = 5000)
    public synchronized void dispatchPending() {
        var batch=store.readyAgentDispatches(dispatchCursor,50);
        if(batch.isEmpty() && !dispatchCursor.isEmpty()) {
            dispatchCursor="";
            batch=store.readyAgentDispatches("",50);
        }
        if(batch.isEmpty()) return;
        for(var record:batch) {
            dispatchCursor=record.id();
            try {
                var dispatch=store.decode(record.documentJson(),AgentDispatchService.Dispatch.class);
                if(dispatch.version()!=1 || !dispatch.status().equals("READY") || !record.id().equals(AgentDispatchService.key(dispatch.taskId()))) continue;
                var queued=store.get("MESSAGE",dispatch.taskId(),Message.class);
                if(queued==null || !queued.status().equals("QUEUED")) { dispatches.closeTerminal(dispatch.taskId()); continue; }
                if(!queued.conversationId().equals(dispatch.conversationId())) continue;
                if(!leases.owns(queued) && !claimWaitingTask(queued)) continue;
                var c=conversationInternal(dispatch.conversationId());
                var dispatchPrincipal = resolveDispatchPrincipal(dispatch);
                if(dispatch.type().equals("REQUEST")) {
                    var request=store.get("MESSAGE",dispatch.requestId(),Message.class);
                    if(request==null || !request.role().equals("user") || !request.conversationId().equals(c.id())) throw new IllegalStateException("派发请求归属无效");
                    enqueue(queued, dispatchPrincipal, ()->respond(c,queued,request));
                } else if(dispatch.type().equals("RESUME")) {
                    if(runtime==null) continue;
                    var checkpoint=resumes.checkpoint(queued.id());
                    if(checkpoint==null || checkpoint.parentTaskId().isBlank() || !checkpoint.conversationId().equals(c.id())) throw new IllegalStateException("派发检查点归属无效");
                    var prepared=new AgentResumeService.Prepared(queued,checkpoint);
                    enqueue(queued, dispatchPrincipal, ()->respondResumed(c,prepared));
                } else throw new IllegalStateException("派发类型无效");
            } catch(Exception failure) {
                log.warn("AI_CHAT_DISPATCH_FAILURE dispatchId={} exceptionType={}",record.id(),failure.getClass().getSimpleName());
            }
        }
    }

    private boolean claimWaitingTask(Message queued) {
        try {
            return store.admissionTransaction(() -> {
                var current = store.get("MESSAGE", queued.id(), Message.class);
                if (current == null || !"QUEUED".equals(current.status())) return false;
                var first = messages(queued.conversationId()).stream()
                        .filter(m -> m.role().equals("assistant") && "QUEUED".equals(m.status()))
                        .findFirst().orElse(null);
                if (first == null || !first.id().equals(queued.id())) return false;
                var previous = store.get(AgentConversationLease.KIND,
                        AgentConversationLease.key(queued.conversationId()), AgentConversationLease.Lease.class);
                if (previous != null && previous.taskId().equals(queued.id())) return false;
                leases.acquire(queued.conversationId(), queued.id());
                return true;
            });
        } catch (IllegalStateException busy) {
            if (!"CONVERSATION_BUSY".equals(busy.getMessage())) throw busy;
            return false;
        }
    }

    public AgentResumeService.Availability resumeStatus(String conversationId,String sourceId) {
        conversation(conversationId);
        var state=resumes.availability(conversationId,sourceId,builtInTools());
        if(runtime==null || intentSettings().mode()!=IntentRecognitionService.Mode.ENFORCE)
            return new AgentResumeService.Availability(false,"ENFORCE_REQUIRED",0,0,0,"");
        return state;
    }
    public synchronized Message resume(String conversationId,String sourceId) {
        var c=conversation(conversationId);
        if(runtime==null || intentSettings().mode()!=IntentRecognitionService.Mode.ENFORCE) throw new IllegalStateException("ENFORCE_REQUIRED");
        var prepared=resumes.prepare(conversationId,sourceId,builtInTools());
        enqueue(prepared.message(), AdminPrincipalContext.current().orElse(null), ()->respondResumed(c,prepared));
        return prepared.message();
    }
    private void respondResumed(Conversation conversation,AgentResumeService.Prepared prepared) {
        var queued=prepared.message();
        var task=new Message(queued.id(),queued.conversationId(),queued.role(),queued.text(),"RUNNING",queued.planId(),queued.references(),queued.timestamp(),null,queued.intent());
        if(!dispatches.start(queued,task)) return;
        MDC.put("aiTaskId",task.id());
        var budget=new TaskBudget(runtime.config());
        try(var trace=AgentTrace.open()) {
            var root = store.get("MESSAGE", prepared.checkpoint().rootTaskId(), Message.class);
            if (root != null) messages(conversation.id()).stream()
                    .filter(message -> "user".equals(message.role()) && !Instant.parse(message.timestamp()).isAfter(Instant.parse(root.timestamp())))
                    .max(Comparator.comparing(Message::timestamp))
                    .ifPresent(message -> AgentTrace.modelOverride(message.modelSelection()));
            AgentRuntimeService.Outcome outcome;
            try {
                budget.check(()->cancelled(task.id()));
                if(intentSettings().mode()!=IntentRecognitionService.Mode.ENFORCE) throw new IllegalStateException("ENFORCE_REQUIRED");
                var checkpoint=prepared.checkpoint();
                var contract=resumes.contract(checkpoint,builtInTools());
                var retained=resumes.restore(checkpoint,builtInTools());
                AgentTrace.resume(new AgentTelemetry.ResumeInfo(checkpoint.parentTaskId(),checkpoint.rootTaskId(),checkpoint.resumeDepth(),retained.size()));
                var tools=builtInTools().stream().filter(t->contract.decision().allowedTools().contains(t.name())).toList();
                String context=PromptCatalog.AGENT_CONTRACT.render(Map.of("decision",store.encode(contract.decision()),"calls",store.encode(contract.calls())))
                        + "\n" + PromptCatalog.AGENT_RESUME.render(Map.of("sourceTaskId",checkpoint.parentTaskId(),"rootTaskId",checkpoint.rootTaskId(),"resumeDepth",String.valueOf(checkpoint.resumeDepth())));
                outcome=runtime.run(checkpoint.request(),context,tools,(name,args,deadline)->executeBuiltIn(conversation,name,args,deadline),
                        execution->publishExecution(task,execution),()->cancelled(task.id()),budget,contract,retained);
                recordAgentGatewayUsage(outcome, null);
            } catch(Exception failure) {
                recordAgentGatewayUsage(null, failure);
                outcome=runtime.intentFailure(failure,budget);
            }
            finishRuntime(task,outcome,prepared.checkpoint().decision());
            audit(task,"resume-read-only",outcome.status());
        } finally { MDC.remove("aiTaskId"); dispatches.closeTerminal(task.id()); leases.release(task); if(live!=null) live.clear(task.id()); dispatchPending(); }
    }

    private void finish(Message pending, String status, String text, String plan, List<Map<String, String>> refs) {
        if (live != null) live.clear(pending.id());
        var cards = deriveActionCards(pending.conversationId(), "", text, refs, null);
        leases.replace(
                pending,
                new Message(
                        pending.id(),
                        pending.conversationId(),
                        "assistant",
                        text,
                        status,
                        plan,
                        refs,
                        pending.timestamp(),
                        null,
                        pending.intent(),
                        pending.webSearch(),
                        pending.modelSelection(),
                        cards));
    }

    private List<AgentActionCard> deriveActionCards(
            String conversationId,
            String userText,
            String replyText,
            List<Map<String, String>> refs,
            AgentRuntimeService.Execution execution) {
        Conversation conv = store.get("CONVERSATION", conversationId, Conversation.class);
        String partner = conv == null ? "" : Objects.toString(conv.partner(), "");
        List<String> tools =
                execution == null || execution.steps() == null
                        ? List.of()
                        : execution.steps().stream()
                                .map(AgentRuntimeService.Step::tool)
                                .filter(t -> t != null && !t.isBlank())
                                .distinct()
                                .toList();
        var derived = AgentActionCardPolicy.deriveFromContext(partner, userText, replyText, refs, tools);
        return derived.isEmpty() ? null : derived;
    }

    static JsonNode intent(ObjectMapper json, String reply) throws Exception {
        String trimmed = reply.trim().replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "");
        if (trimmed.length() > 12000)
            throw new IllegalArgumentException("计划输出过长");
        var node = json.readTree(trimmed);
        if (!node.isObject() || !Set.of("search_orders", "search_order", "list_partners", "get_partner_config", "get_self_as2_config", "prepare_partner", "prepare_workflow", "reply").contains(node.path("action").asText()))
            throw new IllegalArgumentException("AI返回了不支持的工具请求");
        return node;
    }

    private void respond(Conversation c, Message queued, Message request) {
        var m = new Message(queued.id(), queued.conversationId(), queued.role(), queued.text(), "RUNNING", queued.planId(), queued.references(), queued.timestamp());
        if (!dispatches.start(queued, m))
            return;
        long started = System.nanoTime();
        MDC.put("aiTaskId", m.id());
        log.info("AI_CHAT_START taskId={} queueWaitMs={}", m.id(), Duration.between(Instant.parse(m.timestamp()), Instant.now()).toMillis());
        try (var trace=AgentTrace.open()) {
            AgentTrace.modelOverride(request.modelSelection());
            if (runtime != null) {
                runAgent(c, m, request);
                return;
            }
            if (intentSettings().mode() != IntentRecognitionService.Mode.OFF)
                throw new IllegalStateException("意图识别启用时必须使用有界执行器，不能回退旧规划路径");
            var priorUsers = messages(c.id()).stream().filter(x -> x.role().equals("user")
                    && Instant.parse(x.timestamp()).isBefore(Instant.parse(m.timestamp()))).toList();
            var history = priorUsers.stream().skip(Math.max(0, priorUsers.size() - 6)).map(Message::text).toList();
            String reply = model.completeForHost(PromptCatalog.PLANNER_SYSTEM.text(), PromptCatalog.PLANNER_USER.render(Map.of(
                    "request", request.text(),
                    "partner", Objects.toString(c.partner(), ""), "history", store.encode(history),
                    "previousQuery", store.encode(store.get("ORDER_QUERY", "order-query:" + c.id(), OrderQueryWindow.class)))), "");
            if (cancelled(m.id())) throw new InterruptedException("会话执行租约失效或任务已取消");
            var i = intent(json, reply);
            String action = i.path("action").asText();
            String scope = i.path("partner").asText(c.partner());
            PartnerScopeFilter.requirePartner(scope);
            if (!scope.isBlank() && !action.equals("get_self_as2_config"))
                partners.get(scope);
            if (action.equals("get_self_as2_config") || action.equals("get_partner_config")) {
                var result=executeBuiltIn(c,action,i,System.nanoTime()+TimeUnit.SECONDS.toNanos(10));
                finish(m,"COMPLETED",result.text(),"",result.references());
                audit(m,action,"COMPLETED");
                return;
            }
            if (action.equals("list_partners")) {
                var list = PartnerScopeFilter.filter(partners.list(), PartnerEntity::getPartnerCode);
                finish(m, "COMPLETED", list.isEmpty() ? "暂无交易伙伴。" : String.join("\n", list.stream().map(p -> p.getPartnerCode() + " · " + p.getPartnerName() + " · " + p.getStatus()).toList()), "", List.of());
                audit(m, action, "COMPLETED");
                return;
            }
            if (action.equals("search_orders")) {
                var result = searchOrdersByTime(c, i, scope);
                finish(m, "COMPLETED", result.text(), "", result.references());
                audit(m, action, "COMPLETED");
                return;
            }
            if (action.equals("search_order")) {
                var result = searchOrderWithEvidence(i, scope);
                finish(m, "COMPLETED", result.text(), "", result.references());
                audit(m, action, "COMPLETED");
                return;
            }
            if (action.equals("prepare_partner") || action.equals("prepare_workflow")) {
                var plan = prepareConfigurationDraft(c, i, action, scope);
                finish(m, "COMPLETED", draftReply(plan), plan.id(), List.of());
                audit(m, action, "DRAFT");
                return;
            }
            finish(m, "COMPLETED", "AI答复（本次未执行工具）：\n" + i.path("text").asText("请说明要查询的订单号，或提供新伙伴的AS2配置。"), "", List.of());
        } catch (Exception e) {
            log.warn("AI_CHAT_FAILURE taskId={} exceptionType={}", m.id(), e.getClass().getSimpleName());
            finish(m, "ERROR", Objects.toString(e.getMessage(), "AI处理失败"), "", List.of());
            audit(m, "request", "ERROR");
        } finally {
            log.info("AI_CHAT_END taskId={} elapsedMs={}", m.id(), Duration.ofNanos(System.nanoTime() - started).toMillis());
            MDC.remove("aiTaskId");
            dispatches.closeTerminal(m.id());
            leases.release(m);
            if (live != null) live.clear(m.id());
            dispatchPending();
        }
    }

    public synchronized Message cancel(String conversationId, String messageId) {
        conversation(conversationId);
        var m = store.get("MESSAGE", messageId, Message.class);
        if (m == null || !m.conversationId().equals(conversationId) || !m.role().equals("assistant")) throw new IllegalArgumentException("执行任务不存在");
        if (!Set.of("QUEUED", "RUNNING").contains(m.status())) return m;
        var e = m.execution();
        if (e != null) e = new AgentRuntimeService.Execution("CANCELLED", e.iteration(), e.maxIterations(), e.toolCalls(), e.maxToolCalls(), "CANCELLED", e.startedAt(), Math.max(e.elapsedMs(), Duration.between(Instant.parse(e.startedAt()), Instant.now()).toMillis()), e.steps().stream().map(step -> step.status().equals("RUNNING") ? new AgentRuntimeService.Step(step.sequence(),step.iteration(),step.kind(),"CANCELLED",step.title(),step.tool(),step.summary(),step.arguments(),step.result(),step.startedAt(),step.elapsedMs(),step.outcome(),step.goalId(),step.observationId()) : step).toList(),e.telemetry()==null?null:e.telemetry().interrupted());
        var next = new Message(m.id(),m.conversationId(),m.role(),"已停止执行。已完成的工具记录保留；外部已发出的请求不保证撤回。","CANCELLED",m.planId(),m.references(),m.timestamp(),e,m.intent());
        boolean saved=store.transaction(()-> {
            if(!store.replace("MESSAGE",m.id(),m,next)) return false;
            store.recordTaskTransition(m,next);
            return true;
        });
        if (!saved) return cancel(conversationId, messageId);
        dispatches.closeTerminal(messageId);
        var task = tasks.get(messageId);
        if (task != null) { task.cancel(true); workerQueueRemove(task); }
        dispatchPending();
        return next;
    }

    private void workerQueueRemove(FutureTask<Void> task) {
        if (worker instanceof ThreadPoolExecutor pool) pool.remove(task);
    }

    private boolean cancelled(String id) {
        var current=store.get("MESSAGE",id,Message.class);
        return current==null || !Set.of("RUNNING","QUEUED").contains(current.status()) || !leases.owns(current);
    }

    private void publishExecution(Message original, AgentRuntimeService.Execution execution) {
        for(int attempt=0;attempt<3;attempt++) {
            var current=store.get("MESSAGE",original.id(),Message.class);
            if(current==null || !current.status().equals("RUNNING")) return;
            var next=new Message(current.id(),current.conversationId(),current.role(),"正在执行第"+execution.iteration()+"轮…",current.status(),current.planId(),current.references(),current.timestamp(),execution,current.intent());
            if(leases.replace(current,next)) return;
        }
    }

    private void publishIntent(Message original,IntentDecision decision) {
        for(int attempt=0;attempt<3;attempt++) {
            var current=store.get("MESSAGE",original.id(),Message.class);
            if(current==null || !current.status().equals("RUNNING")) return;
            var next=new Message(current.id(),current.conversationId(),current.role(),current.text(),current.status(),current.planId(),current.references(),current.timestamp(),current.execution(),decision);
            if(leases.replace(current,next)) return;
        }
    }

    private volatile AiGatewayService aiGateway;

    @Autowired(required = false)
    void attachAiGateway(AiGatewayService aiGateway) {
        this.aiGateway = aiGateway;
    }

    private void runAgent(Conversation c, Message m, Message latestUser) throws Exception {
        var budget = new TaskBudget(runtime.config());
        if (aiGateway != null && !aiGateway.isCapabilityAvailable(AiCapabilityRegistry.CAP_AGENT_CHAT)) {
            var snapshot = aiGateway.health();
            var fallback = new AgentRuntimeService.Outcome(
                    "COMPLETED",
                    "AI 对话助手当前处于" + snapshot.state().name() + "模式（"
                            + (snapshot.reason() == null || snapshot.reason().isBlank() ? "规则模式" : snapshot.reason())
                            + "）。\n\n所有核心业务能力不受影响，请直接前往：**运行概览**、**异常中心**、**订单同步**、**846库存** 或 **交易伙伴** 完成操作。",
                    "",
                    List.of(),
                    null);
            finishRuntime(m, latestUser.text(), fallback, null, true);
            audit(m, "react-loop", "DEGRADED");
            return;
        }
        var conversationMessages=messages(c.id());
        var completed=conversationMessages.stream().filter(x->Set.of("COMPLETED","LIMIT_REACHED").contains(x.status())
                && !x.id().equals(latestUser.id()) && Instant.parse(x.timestamp()).isBefore(Instant.parse(m.timestamp()))).toList();
        var history=completed.stream().skip(Math.max(0,completed.size()-12)).map(x->Map.of("role",x.role(),"text",AgentRuntimeService.clean(x.text()))).toList();
        String context = PromptCatalog.AGENT_CONTEXT.render(Map.of(
                "partner", Objects.toString(c.partner(), ""), "history", store.encode(history),
                "previousQuery", store.encode(store.get("ORDER_QUERY", "order-query:" + c.id(), OrderQueryWindow.class))));
        var tools=new ArrayList<>(builtInTools());
        boolean webSearch=Boolean.TRUE.equals(latestUser.webSearch());
        if(external!=null) tools.addAll(external.agentTools().stream().filter(t -> webSearch || !isWebSearchTool(t.name())).toList());
        if (webSearch) context += "\n用户已为本轮开启网页搜索。回答前先调用已开放的 search 工具，依据来源回答；不得将业务数据发给外部服务。";
        var searches=new SearchCallBudget();
        IntentExecutionContract contract = null;
        AgentRuntimeService.Outcome outcome;
        try {
            if (!webSearch && intentSettings().mode() == IntentRecognitionService.Mode.ENFORCE) {
                Instant recentSince=Instant.parse(m.timestamp()).minus(Duration.ofMinutes(30));
                String previousUserRequest=completed.stream().filter(x->x.role().equals("user")
                                && !Instant.parse(x.timestamp()).isBefore(recentSince))
                        .reduce((a,b)->b).map(Message::text).orElse("");
                contract = intents.recognize(latestUser.text(),c.partner(),tools,budget,()->cancelled(m.id()),
                        taskState(c.id(),m.id()),partnerInventory(),previousUserRequest);
                var recognized = contract;
                contract = leases.guarded(m, () -> resumes.capture(m,latestUser.text(),recognized));
                publishIntent(m,contract.decision());
                AgentTrace.plan(contract);
                boolean hasExplanation = contract.decision().goals().stream()
                        .anyMatch(g -> g.type() == IntentType.GENERAL_EXPLAIN);
                if (contract.conversational()) {
                    // Degraded or conversational turns must not keep draft-preparation tools available.
                    outcome=runtime.run(latestUser.text(),context,IntentRecognitionService.conversationalTools(tools),(name,args,deadline)->executeRuntimeTool(c,name,args,deadline,searches),
                            e->publishExecution(m,e),()->cancelled(m.id()),budget,contract);
                } else if (contract.decision().route() == IntentDecision.Route.CLARIFY
                        || contract.decision().route() == IntentDecision.Route.UNSUPPORTED
                        || (contract.decision().route() == IntentDecision.Route.DIRECT && !hasExplanation)) {
                    outcome = runtime.completeIntent(contract,budget,()->cancelled(m.id()));
                } else {
                    var accepted = contract;
                    var scopedTools = tools.stream().filter(t -> accepted.decision().allowedTools().contains(t.name())).toList();
                    // The contract is trusted state. Historical prose cannot replace locked arguments.
                    String intentContext = PromptCatalog.AGENT_CONTRACT.render(Map.of(
                            "decision", store.encode(contract.decision()), "calls", store.encode(contract.calls())))
                            + (memories == null ? "" : "\n" + PromptCatalog.AGENT_MEMORY.render(Map.of(
                                    "memory", store.encode(memories.retrieve(contract.decision())))));
                    outcome = runtime.run(latestUser.text(),intentContext,scopedTools,
                            (name,args,deadline)->executeBuiltIn(c,name,args,deadline),
                            e->publishExecution(m,e),()->cancelled(m.id()),budget,contract);
                }
            } else {
                outcome=runtime.run(latestUser.text(),context,tools,(name,args,deadline)->executeRuntimeTool(c,name,args,deadline,searches),e->publishExecution(m,e),()->cancelled(m.id()),budget,webSearch);
            }
            recordAgentGatewayUsage(outcome, null);
        } catch (Exception ex) {
            recordAgentGatewayUsage(null, ex);
            outcome = runtime.intentFailure(ex,budget);
        }
        var decision = contract == null ? null : contract.decision();
        finishRuntime(m, latestUser.text(), outcome, decision, false);
        audit(m,"react-loop",outcome.status());
    }

    private void recordAgentGatewayUsage(AgentRuntimeService.Outcome outcome, Exception failure) {
        if (aiGateway == null) {
            return;
        }
        // directUsageSink 已在每次底层 ModelCall 完成时即时入账；此处仅记录补差或断路器成功/失败状态，绝不重复累计 Token
        if (failure != null) {
            aiGateway.recordFailure(AiCapabilityRegistry.CAP_AGENT_CHAT, failure);
        } else if (outcome != null && "COMPLETED".equals(outcome.status())) {
            aiGateway.recordSuccess(AiCapabilityRegistry.CAP_AGENT_CHAT, "agent", 0L, 0L);
        } else if (outcome != null && "ERROR".equals(outcome.status())) {
            aiGateway.recordFailure(AiCapabilityRegistry.CAP_AGENT_CHAT, new IllegalStateException(outcome.text()));
        }
    }

    private IntentRecognitionService.PartnerInventory partnerInventory() {
        try {
            var names=new LinkedHashMap<String,String>();
            var disabled=new LinkedHashMap<String,String>();
            for(var p:partners.list()) if(p.getPartnerCode()!=null && PartnerScopeFilter.allows(p.getPartnerCode())) {
                names.put(p.getPartnerCode(),Objects.toString(p.getPartnerName(),""));
                if(p.getStatus()==EdiEnum.PartnerStatus.DISABLED)
                    disabled.put(p.getPartnerCode(),Objects.toString(p.getPartnerName(),""));
            }
            return new IntentRecognitionService.PartnerInventory(names,disabled,true);
        } catch(RuntimeException unavailable) {
            log.warn("AI_INTENT_PARTNER_INVENTORY_UNAVAILABLE type={}",unavailable.getClass().getSimpleName());
            return IntentRecognitionService.PartnerInventory.unavailable();
        }
    }

    private void finishRuntime(Message m,AgentRuntimeService.Outcome outcome,IntentDecision decision) {
        finishRuntime(m, "", outcome, decision, false);
    }

    private void finishRuntime(
            Message m,
            String userText,
            AgentRuntimeService.Outcome outcome,
            IntentDecision decision,
            boolean degradedFallback) {
        if (live != null) live.clear(m.id());
        for(int attempt=0;attempt<3;attempt++) {
            var current=store.get("MESSAGE",m.id(),Message.class);
            if(current==null || !current.status().equals("RUNNING")) break;
            List<AgentActionCard> cards;
            if (degradedFallback) {
                Conversation conv = store.get("CONVERSATION", current.conversationId(), Conversation.class);
                var fallbackCards = AgentActionCardPolicy.degradedFallbackCards(conv == null ? "" : conv.partner());
                cards = fallbackCards.isEmpty() ? null : fallbackCards;
            } else {
                cards = deriveActionCards(
                        current.conversationId(),
                        userText,
                        outcome.text(),
                        outcome.references(),
                        outcome.execution());
            }
            var next=new Message(current.id(),current.conversationId(),current.role(),outcome.text(),outcome.status(),outcome.planId(),outcome.references(),current.timestamp(),outcome.execution(),decision,current.webSearch(),current.modelSelection(),cards);
            if(leases.replace(current,next)) break;
        }
    }

    List<AgentRuntimeService.Tool> builtInTools() {
        return toolCatalog.tools();
    }
    private <T> T taskWrite(Callable<T> action) {
        String taskId = MDC.get("aiTaskId");
        if (taskId == null) return store.transaction(action); // Direct, non-worker callers retain existing semantics.
        var task = store.get("MESSAGE", taskId, Message.class);
        if (task == null) throw new AgentConversationLease.LostLease();
        return leases.guarded(task, action);
    }

    private void checkTaskOwnership() throws InterruptedException {
        String taskId = MDC.get("aiTaskId");
        if (taskId != null && cancelled(taskId)) throw new InterruptedException("会话执行租约失效或任务已取消");
    }

    private AgentRuntimeService.Result executeRuntimeTool(Conversation c,String name,JsonNode args,long deadline,SearchCallBudget searches) throws Exception {
        checkTaskOwnership();
        if(!name.startsWith("mcp__")) return executeBuiltIn(c,name,args,deadline);
        String lower=name.toLowerCase(java.util.Locale.ROOT);
        if(lower.contains("search") || lower.contains("extract")) {
            searches.consume(name);
            SearchArgumentGuard.check(args,searchSensitiveTerms());
        }
        return external.call(name,args,deadline);
    }
    private static boolean isWebSearchTool(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.startsWith("mcp__") && (lower.contains("search") || lower.contains("extract"));
    }
    private List<String> searchSensitiveTerms() {
        var terms=new ArrayList<String>();
        try { for(var partner:partners.list()) { terms.add(partner.getPartnerCode()); terms.add(partner.getPartnerName()); terms.add(partner.getAs2Id()); } }
        catch(RuntimeException ignored) { /* A partner-store failure must not turn a public search into a crash. */ }
        try {
            var self=as2.self();
            terms.add(self.as2Id());
            if(self.receiveUrl()!=null) terms.add(java.net.URI.create(self.receiveUrl()).getHost());
        } catch(Exception ignored) { /* No local identity yet. */ }
        return terms;
    }

    private AgentRuntimeService.Result executeBuiltIn(Conversation c,String name,JsonNode args,long deadline) throws Exception {
        checkTaskOwnership();
        if(Thread.currentThread().isInterrupted() || System.nanoTime()>=deadline) throw new InterruptedException();
        var definition=toolCatalog.require(name);
        AgentToolSchema.validate(definition.tool().inputSchema(),args);
        String scope=args.path("partner").asText(c.partner());
        PartnerScopeFilter.requirePartner(scope);
        if(name.equals("get_self_as2_config")) {
            if (PartnerScopeFilter.isEmptyDenied()) throw new OpsForbiddenException("当前账号未授予任何伙伴访问权限");
            return selfConfigResult();
        }
        if(name.equals("get_partner_config")) return partnerConfigResult(scope);
        if(!scope.isBlank()) partners.get(scope);
        if(name.equals("list_partners")) {
            var list=PartnerScopeFilter.filter(partners.list(), PartnerEntity::getPartnerCode);
            return new AgentRuntimeService.Result(list.isEmpty() ? "暂无交易伙伴。" : String.join("\n",list.stream().map(p->p.getPartnerCode()+" · "+p.getPartnerName()+" · "+p.getStatus()).toList()),"",List.of(),false,
                    new ToolOutcome(list.isEmpty() ? ToolOutcome.Status.EMPTY : ToolOutcome.Status.SUCCESS,"NOT_APPLICABLE","",false,json.createObjectNode().put("count",list.size())));
        }
        if(name.equals("check_partner_connectivity")) return connectivityResult(scope);
        if(name.equals("prepare_connectivity_test")) return prepareConnectivityTest(c,scope);
        if(name.equals("get_order_status")) {
            if(lifecycle==null) throw new IllegalStateException("订单全链路查询服务未启用");
            var result=lifecycle.lookup(args.path("orderId").asText(),scope);
            return new AgentRuntimeService.Result(result.text(),"",result.references(),false,result.outcome());
        }
        if(name.equals("search_orders") || name.equals("search_order")) {
            var result=name.equals("search_orders") ? searchOrdersByTime(c,args,scope) : searchOrderWithEvidence(args,scope);
            return new AgentRuntimeService.Result(result.text(),"",result.references(),false,result.outcome());
        }
        if(name.equals("list_exceptions")) return listExceptionsTool(args, scope);
        if(name.equals("list_cert_expiry")) return listCertExpiryTool(scope);
        if(name.equals("search_confirmations")) return searchConfirmationsTool(args, scope);
        if(name.equals("search_shipments")) return searchShipmentsTool(args, scope);
        if(name.equals("get_inventory_batch")) return getInventoryBatchTool(args, scope);
        if(name.equals("get_reconcile_issues")) return getReconcileIssuesTool(args, scope);
        if(name.equals("prepare_846_gate_decision")) return prepare846GateDecisionTool(c, args, scope);
        if (definition.effect()!=EdiAgentToolCatalog.Effect.DRAFT
                || !Set.of("prepare_partner","prepare_workflow").contains(name))
            throw new IllegalStateException("内置工具尚无执行实现："+name);
        var plan=prepareConfigurationDraft(c,args,name,scope);
        return new AgentRuntimeService.Result(draftReply(plan),plan.id(),List.of(),true,
                new ToolOutcome(ToolOutcome.Status.SUCCESS,"DRAFT_ONLY","",false,json.createObjectNode().put("draftId",plan.id()).put("missingFields",plan.missing().size())));
    }

    private AgentRuntimeService.Result selfConfigResult() throws Exception {
        var self=as2.self();
        if(self==null || !self.configured()) return new AgentRuntimeService.Result("本方 AS2 身份尚未配置。请在 **EDI 设置 → 本方 AS2** 中创建身份和公钥证书。","",List.of(),true,
                new ToolOutcome(ToolOutcome.Status.EMPTY,"NOT_APPLICABLE","",false,json.createObjectNode().put("configured",false)));
        String text="**本方 AS2 配置**\n\n"
                +"- AS2 ID：`"+safeConfig(self.as2Id())+"`\n"
                +"- 接收 URL：`"+safeConfig(self.receiveUrl())+"`\n"
                +"- 公钥证书 SHA-256 指纹：`"+safeConfig(self.fingerprint())+"`\n"
                +"- 证书到期时间：`"+safeConfig(self.expiresAt())+"`\n\n"
                +"公钥证书可在 **EDI 设置 → 本方 AS2** 下载；私钥不会在对话中显示。";
        return new AgentRuntimeService.Result(text,"",List.of(),true,
                new ToolOutcome(ToolOutcome.Status.SUCCESS,"NOT_APPLICABLE","",false,json.createObjectNode().put("configured",true)));
    }

    private AgentRuntimeService.Result partnerConfigResult(String code) {
        if(code==null || code.isBlank()) throw new IllegalArgumentException("请选择要查看的交易伙伴，或提供伙伴编码");
        var partner=partners.get(code);
        var certificates=partners.certificates(code).stream()
                .filter(cert -> cert.getStatus()==EdiEnum.CertStatus.ACTIVE || cert.getStatus()==EdiEnum.CertStatus.PARALLEL)
                .toList();
        var text=new StringBuilder("**交易伙伴 AS2 配置**\n\n")
                .append("- 伙伴编码：`").append(safeConfig(partner.getPartnerCode())).append("`\n")
                .append("- 伙伴名称：`").append(safeConfig(partner.getPartnerName())).append("`\n")
                .append("- 状态：`").append(safeConfig(partner.getStatus())).append("`\n")
                .append("- 伙伴 AS2 ID：`").append(safeConfig(partner.getAs2Id())).append("`\n")
                .append("- 伙伴发送 URL：`").append(safeConfig(partner.getAs2Url())).append("`\n")
                .append("- 签名算法：`").append(safeConfig(partner.getSignAlgorithm())).append("`\n")
                .append("- 加密算法：`").append(safeConfig(partner.getEncryptAlgorithm())).append("`\n")
                .append("- MDN 模式：`").append(safeConfig(partner.getMdnMode())).append("`\n")
                .append("- 证书：").append(certificates.isEmpty()?"未发现活动公钥证书":"已配置 "+certificates.size()+" 张活动或并行公钥证书").append("\n");
        for(var cert:certificates) text.append("  - `").append(safeConfig(cert.getFingerprintSha256())).append("` · ")
                .append(safeConfig(cert.getStatus())).append(" · 到期 ").append(safeConfig(cert.getNotAfter())).append("\n");
        return new AgentRuntimeService.Result(text.toString(),"",List.of(),true,
                new ToolOutcome(ToolOutcome.Status.SUCCESS,"NOT_APPLICABLE","",false,json.createObjectNode().put("certificateCount",certificates.size())));
    }

    private static String safeConfig(Object value) {
        String text=Objects.toString(value,"").trim();
        return text.isBlank() ? "未配置" : AgentRuntimeService.clean(text).replace('`',' ').replace('\n',' ').replace('\r',' ').replace('|',' ');
    }

    private Plan prepareConfigurationDraft(Conversation conversation, JsonNode intent, String action, String scope) throws Exception {
        String kind = action.equals("prepare_partner") ? "PARTNER" : "WORKFLOW";
        Map<String, Object> fields = kind.equals("PARTNER") ? partnerDraftFields(intent) : workflowDraftFields(intent, scope);
        String targetPartner = Objects.toString(fields.get("partnerCode"), scope);
        PartnerScopeFilter.requirePartner(targetPartner);
        String parentId=intent.path("parentDraftId").asText("");
        Plan parent=null;
        if(!parentId.isBlank()) {
            parent=plan(parentId);
            if(!kind.equals("PARTNER") || !parent.kind().equals("PARTNER") || !parent.conversationId().equals(conversation.id()) || !parent.status().equals("DRAFT"))
                throw new IllegalStateException("原草稿已变化，请重新核对草稿");
            if(parent.fields().get("partnerCode")!=null && !Objects.equals(parent.fields().get("partnerCode"),fields.get("partnerCode")))
                throw new IllegalArgumentException("更换伙伴编码须生成独立草稿");
        }
        var missing = kind.equals("PARTNER") ? missing(fields) : List.<String>of();
        var plan = new Plan(UUID.randomUUID().toString(), conversation.id(), kind, "DRAFT", Map.copyOf(fields), missing, kind.equals("WORKFLOW") ? "应用会暂停该伙伴现有850工作流；节点配置保留，核对后手动启用。" : partnerDraftDetail(fields), Instant.now().toString(),parentId.isBlank() ? null : parentId);
        var previous = parent;
        return taskWrite(() -> {
            store.put("PLAN", plan.id(), conversation.id(), plan);
            if(previous!=null && !store.replace("PLAN",previous.id(),previous,new Plan(previous.id(),previous.conversationId(),previous.kind(),"SUPERSEDED",previous.fields(),previous.missing(),"已被补充后的新草稿替代，请核对新版本。",previous.timestamp(),previous.parentPlanId()))) {
                store.delete("PLAN",plan.id(),plan);
                throw new IllegalStateException("原草稿已被其他操作更新，请刷新");
            }
            return plan;
        });
    }

    private String connectivitySummary(String code) throws Exception {
        if(code.isBlank()) throw new IllegalArgumentException("请指定要检查的交易伙伴");
        var partner=partners.get(code);
        var readiness=as2.readiness(code);
        var lines=new ArrayList<String>();
        lines.add("### "+code+" AS2 连通检查");
        lines.add("- 本地配置："+(Boolean.TRUE.equals(readiness.get("ready")) ? "通过" : "未通过")+" · "+readiness.get("message"));
        lines.add("- 对方接收地址："+Objects.toString(partner.getAs2Url(),"未配置")+" · 伙伴状态 "+partner.getStatus());
        var events=as2.events(code);
        var sent=events.stream().filter(e->"OUT".equals(e.direction())).findFirst().orElse(null);
        var received=events.stream().filter(e->"IN".equals(e.direction())).findFirst().orElse(null);
        lines.add("- 最近发送："+(sent==null ? "没有记录" : OrderLifecycleService.mdnLabel(sent.status())+" · "+sent.timestamp()+(sent.detail()==null ? "" : " · "+AgentRuntimeService.brief(sent.detail()))));
        lines.add("- 最近接收："+(received==null ? "没有记录" : received.status()+" · "+received.timestamp()));
        return String.join("\n",lines);
    }

    private AgentRuntimeService.Result connectivityResult(String code) throws Exception {
        return new AgentRuntimeService.Result(connectivitySummary(code),"",List.of(),false,
                new ToolOutcome(ToolOutcome.Status.SUCCESS,"NOT_APPLICABLE","",false,json.createObjectNode().put("partner",code)));
    }

    private AgentRuntimeService.Result prepareConnectivityTest(Conversation conversation,String code) throws Exception {
        String summary=connectivitySummary(code);
        if(!Boolean.TRUE.equals(as2.readiness(code).get("ready")))
            return new AgentRuntimeService.Result(summary+"\n\n当前不能发送测试报文。请先按上述本地配置检查结果处理，再重新测试。","",List.of(),true,
                    new ToolOutcome(ToolOutcome.Status.SUCCESS,"NOT_READY","",false,json.createObjectNode().put("partner",code).put("ready",false)));
        var plan=new Plan(UUID.randomUUID().toString(),conversation.id(),"AS2_TEST","DRAFT",Map.of("partnerCode",code,"as2Url",Objects.toString(partners.get(code).getAs2Url(),"")),List.of(),
                "确认后将自动生成一份测试X12，经AS2真实发送给该伙伴并记录MDN结果；不会创建订单。",Instant.now().toString(),null);
        taskWrite(()->{ store.put("PLAN",plan.id(),conversation.id(),plan); return plan; });
        return new AgentRuntimeService.Result(summary+"\n\n已准备测试发送，请在下方核对后确认。",plan.id(),List.of(),true,
                new ToolOutcome(ToolOutcome.Status.SUCCESS,"DRAFT_ONLY","",false,json.createObjectNode().put("draftId",plan.id()).put("partner",code)));
    }

    private Plan applyConnectivityTest(String id,Plan plan) throws Exception {
        if(!plan.status().equals("DRAFT")) throw new IllegalStateException("测试任务已处理，请刷新");
        String code=Objects.toString(plan.fields().get("partnerCode"),"");
        var applying=claimDraftForApplication(id,plan);
        try {
            var sample=as2.testMessage(code,X12TestMessageGenerator.Direction.OUTBOUND);
            var event=as2.send(code,sample.content().getBytes(StandardCharsets.UTF_8),true);
            var fields=new LinkedHashMap<String,Object>(plan.fields());
            fields.put("eventId",event.id()); fields.put("eventStatus",event.status());
            var done=new Plan(plan.id(),plan.conversationId(),plan.kind(),"APPLIED",Map.copyOf(fields),List.of(),
                    "测试报文已发送 · MDN："+OrderLifecycleService.mdnLabel(event.status())+"。可在通信记录查看详情。",plan.timestamp(),plan.parentPlanId());
            if(!store.replace("PLAN",id,applying,done)) throw new IllegalStateException("测试任务状态已变化，请在通信记录核对");
            store.put("TOOL",UUID.randomUUID().toString(),plan.conversationId(),Map.of("planId",id,"tool","as2_test_send","status",event.status(),"timestamp",Instant.now().toString()));
            return done;
        } catch(Exception e) {
            store.put("PLAN",id,plan.conversationId(),new Plan(plan.id(),plan.conversationId(),plan.kind(),"FAILED",plan.fields(),List.of(),
                    "测试发送失败："+AgentRuntimeService.brief(Objects.toString(e.getMessage(),e.getClass().getSimpleName())),plan.timestamp(),plan.parentPlanId()));
            throw e;
        }
    }

    private Map<String, Object> partnerDraftFields(JsonNode intent) throws Exception {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (!intent.path("fields").isObject())
            throw new IllegalArgumentException("缺少伙伴草稿字段");
        for (String key : List.of("partnerCode", "partnerName", "as2Id", "as2Url", "certificate", "signAlgorithm", "encryptAlgorithm", "compress", "mdnMode", "mdnSigned", "isaId", "selfIsaId", "gsId", "selfGsId")) {
            var value = intent.path("fields").get(key);
            if (value != null && !value.isNull()) {
                if (Set.of("compress", "mdnSigned").contains(key) && !value.isBoolean())
                    throw new IllegalArgumentException("布尔配置类型不正确");
                fields.put(key, value.isBoolean() ? value.booleanValue() : value.asText());
            }
        }
        var self = as2.self();
        if (self.configured())
            fields.put("selfAs2Id", self.as2Id());
        return fields;
    }

    private Map<String, Object> workflowDraftFields(JsonNode intent, String scope) throws Exception {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (scope.isBlank())
            throw new IllegalArgumentException("创建工作流请先选择交易伙伴");
        String template = intent.path("template").asText("inbound_850_to_http");
        if (!Set.of("inbound_850_to_http", "outbound_855", "outbound_856", "outbound_846", "outbound_810").contains(template))
            throw new IllegalArgumentException("不支持的工作流模板：" + template);
        fields.put("partnerCode", scope);
        fields.put("template", template);
        if ("inbound_850_to_http".equals(template)) {
            fields.put("workflowRevision", orders.workflow(scope).revision());
        } else {
            fields.put("workflowRevision", 1);
        }
        return fields;
    }

    /** 严禁在上下文缺失 Principal 时回退到 localDevPrincipal()，防止后台任务或无认证路径越权提权为全伙伴管理员。 */
    private AdminPrincipal currentPrincipalOrFallback() {
        return AdminPrincipalContext.current()
                .orElseThrow(() -> new OpsForbiddenException("未认证主体无权执行该操作"));
    }

    private AgentRuntimeService.Result listExceptionsTool(JsonNode args, String scope) {
        if (exceptionHub == null) throw new IllegalStateException("异常中心服务未装配");
        AdminPrincipal actor = currentPrincipalOrFallback();
        if (actor == null) throw new OpsForbiddenException("未认证主体无权查询异常中心");
        String statusRaw = args.path("status").asText("");
        ExceptionStatus st = statusRaw.isBlank() ? null : ExceptionStatus.valueOf(statusRaw.toUpperCase(Locale.ROOT));
        int limit = Math.min(Math.max(1, args.path("limit").asInt(10)), 50);
        var page = exceptionHub.list(actor, scope, null, st, args.path("errorCode").asText(""), 1, limit);
        var refs = new ArrayList<Map<String, String>>();
        var sb = new StringBuilder("异常中心待办共 " + page.total() + " 条：\n");
        for (var it : page.items()) {
            sb.append("- ").append(it.partnerCode()).append(" · ").append(it.docType()).append(" · ")
                    .append(it.errorCode()).append(" [").append(it.status()).append("] ")
                    .append(AgentRuntimeService.brief(it.summary())).append("\n");
            refs.add(Map.of("label", "异常 " + it.errorCode() + " (" + it.partnerCode() + ")", "url", "#/exceptions?id=" + it.id()));
        }
        return new AgentRuntimeService.Result(page.items().isEmpty() ? "当前无匹配的异常记录。" : sb.toString().strip(), "", refs, false,
                new ToolOutcome(page.items().isEmpty() ? ToolOutcome.Status.EMPTY : ToolOutcome.Status.SUCCESS, "NOT_APPLICABLE", "", false,
                        json.createObjectNode().put("total", page.total())));
    }

    private AgentRuntimeService.Result listCertExpiryTool(String scope) {
        if (certScanner == null) throw new IllegalStateException("证书巡检服务未装配");
        PartnerScopeFilter.requirePartner(scope);
        var res = certScanner.scan(false);
        var items = PartnerScopeFilter.filter(res.items(), it -> it.partnerCode());
        if (!scope.isBlank()) items = items.stream().filter(it -> scope.equals(it.partnerCode())).toList();
        var sb = new StringBuilder("证书巡检共 " + items.size() + " 项：\n");
        for (var it : items.stream().limit(20).toList()) {
            sb.append("- ").append(it.partnerCode()).append(" (").append(it.ownerType()).append(") · 状态=")
                    .append(it.alertBucket()).append(" · 剩余 ").append(it.daysRemaining()).append(" 天\n");
        }
        var refs = List.of(Map.of("label", "查看证书到期预警", "url", "#/alerts"));
        return new AgentRuntimeService.Result(items.isEmpty() ? "未发现可访问的证书记录。" : sb.toString().strip(), "", refs, false,
                new ToolOutcome(items.isEmpty() ? ToolOutcome.Status.EMPTY : ToolOutcome.Status.SUCCESS, "NOT_APPLICABLE", "", false,
                        json.createObjectNode().put("count", items.size())));
    }

    private AgentRuntimeService.Result searchConfirmationsTool(JsonNode args, String scope) {
        if (order855 == null) throw new IllegalStateException("855 服务未装配");
        PartnerScopeFilter.requirePartner(scope);
        int pageNum = Math.max(1, args.path("page").asInt(1));
        var page = order855.browse(scope.isBlank() ? null : scope, pageNum, 20,
                args.path("purchaseOrder").asText(""), args.path("status").asText(""), null, PartnerScopeFilter.allowedPartners());
        var sb = new StringBuilder("855 订单确认共 " + page.total() + " 条：\n");
        for (var j : page.items()) {
            sb.append("- ").append(j.partnerCode()).append(" · PO=").append(j.purchaseOrder())
                    .append(" · ").append(j.status()).append("\n");
        }
        var refs = List.of(Map.of("label", "查看 855 确认台账", "url", scope.isBlank() ? "#/confirmations" : "#/confirmations?partner=" + url(scope)));
        return new AgentRuntimeService.Result(page.items().isEmpty() ? "暂无匹配的 855 记录。" : sb.toString().strip(), "", refs, false,
                new ToolOutcome(page.items().isEmpty() ? ToolOutcome.Status.EMPTY : ToolOutcome.Status.SUCCESS, "NOT_APPLICABLE", "", false,
                        json.createObjectNode().put("total", page.total())));
    }

    private AgentRuntimeService.Result searchShipmentsTool(JsonNode args, String scope) {
        if (order856 == null) throw new IllegalStateException("856 服务未装配");
        PartnerScopeFilter.requirePartner(scope);
        int pageNum = Math.max(1, args.path("page").asInt(1));
        var page = order856.browse(scope.isBlank() ? null : scope, pageNum, 20,
                args.path("purchaseOrder").asText(""), args.path("status").asText(""), null, PartnerScopeFilter.allowedPartners());
        var sb = new StringBuilder("856 发货通知共 " + page.total() + " 条：\n");
        for (var j : page.items()) {
            sb.append("- ").append(j.partnerCode()).append(" · PO=").append(j.purchaseOrder())
                    .append(" · ").append(j.status()).append("\n");
        }
        var refs = List.of(Map.of("label", "查看 856 发货台账", "url", scope.isBlank() ? "#/shipments" : "#/shipments?partner=" + url(scope)));
        return new AgentRuntimeService.Result(page.items().isEmpty() ? "暂无匹配的 856 记录。" : sb.toString().strip(), "", refs, false,
                new ToolOutcome(page.items().isEmpty() ? ToolOutcome.Status.EMPTY : ToolOutcome.Status.SUCCESS, "NOT_APPLICABLE", "", false,
                        json.createObjectNode().put("total", page.total())));
    }

    private AgentRuntimeService.Result getInventoryBatchTool(JsonNode args, String scope) {
        if (inventory846 == null) throw new IllegalStateException("846 库存服务未装配");
        PartnerScopeFilter.requirePartner(scope);
        String batchId = args.path("batchId").asText("");
        int limit = Math.min(Math.max(1, args.path("limit").asInt(10)), 50);
        var page = inventory846.page(scope, batchId, 1, limit, PartnerScopeFilter.allowedPartners());
        var gates = gate846 == null ? Map.<String, com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateRecord>of()
                : gate846.mapByBatchIds(page.items().stream().map(IInventory846Repository.Job::id).toList());
        var sb = new StringBuilder("846 库存批次共 " + page.total() + " 条：\n");
        for (var j : page.items()) {
            var g = gates.get(j.id());
            sb.append("- ").append(j.partner()).append(" · 批次=").append(j.id())
                    .append(" · 状态=").append(j.status())
                    .append(g == null ? "" : " · 闸门=" + g.status()).append("\n");
        }
        var refs = List.of(Map.of("label", "打开 846 库存与闸门", "url", scope.isBlank() ? "#/inventory" : "#/inventory?partner=" + url(scope)));
        return new AgentRuntimeService.Result(page.items().isEmpty() ? "暂无匹配的 846 库存批次。" : sb.toString().strip(), "", refs, false,
                new ToolOutcome(page.items().isEmpty() ? ToolOutcome.Status.EMPTY : ToolOutcome.Status.SUCCESS, "NOT_APPLICABLE", "", false,
                        json.createObjectNode().put("total", page.total())));
    }

    private AgentRuntimeService.Result getReconcileIssuesTool(JsonNode args, String scope) {
        if (reconcileService == null) throw new IllegalStateException("全链路对账服务未装配");
        AdminPrincipal actor = currentPrincipalOrFallback();
        String statusRaw = args.path("status").asText("");
        IssueStatus st = statusRaw.isBlank() ? null : IssueStatus.valueOf(statusRaw.toUpperCase(Locale.ROOT));
        int limit = Math.min(Math.max(1, args.path("limit").asInt(10)), 50);
        var page = reconcileService.pageIssues(actor, scope, "", null, st, 1, limit);
        var sb = new StringBuilder("全链路对账差异共 " + page.total() + " 条：\n");
        for (var it : page.items()) {
            sb.append("- ").append(it.partnerCode()).append(" · PO=").append(it.poNumber())
                    .append(" · ").append(it.ruleCode()).append(" [").append(it.status()).append("]\n");
        }
        var refs = List.of(Map.of("label", "前往对账核销", "url", "#/exceptions?tab=reconcile"));
        return new AgentRuntimeService.Result(page.items().isEmpty() ? "当前无匹配的跨单据对账差异。" : sb.toString().strip(), "", refs, false,
                new ToolOutcome(page.items().isEmpty() ? ToolOutcome.Status.EMPTY : ToolOutcome.Status.SUCCESS, "NOT_APPLICABLE", "", false,
                        json.createObjectNode().put("total", page.total())));
    }

    private AgentRuntimeService.Result prepare846GateDecisionTool(Conversation c, JsonNode args, String scope) {
        if (gate846 == null) throw new IllegalStateException("846 质量闸门服务未装配");
        String batchId = args.path("batchId").asText("").trim();
        String decision = args.path("decision").asText("").trim().toUpperCase(Locale.ROOT);
        String reason = args.path("reason").asText("").trim();
        if (!Set.of("APPROVE", "REJECT").contains(decision)) throw new IllegalArgumentException("decision 必须为 APPROVE 或 REJECT");
        AdminPrincipal actor = currentPrincipalOrFallback();
        var detail = gate846.detail(actor, batchId);
        String targetPartner = scope.isBlank() ? detail.record().partnerCode() : scope;
        if (!detail.record().partnerCode().equals(targetPartner)) {
            throw new IllegalArgumentException("批次所属伙伴与指定伙伴不一致");
        }
        var fields = Map.<String, Object>of(
                "partnerCode", targetPartner,
                "batchId", batchId,
                "decision", decision,
                "reason", reason);
        var plan = new Plan(
                UUID.randomUUID().toString(),
                c.id(),
                "GATE846_DECISION",
                "DRAFT",
                fields,
                List.of(),
                "仅生成 846 闸门审批草稿（" + decision + "），需具备 EXCEPTION_HANDLE 权限的操作员确认应用后才执行。",
                Instant.now().toString(),
                null);
        taskWrite(() -> { store.put("PLAN", plan.id(), c.id(), plan); return plan; });
        return new AgentRuntimeService.Result(
                "已生成 846 质量闸门审批草稿（批次 " + batchId + " · " + decision + "），请在下方核对后人工确认执行。",
                plan.id(),
                List.of(Map.of("label", "查看 846 闸门详情", "url", "#/inventory?partner=" + url(targetPartner))),
                true,
                new ToolOutcome(ToolOutcome.Status.SUCCESS, "DRAFT_ONLY", "", false,
                        json.createObjectNode().put("draftId", plan.id()).put("batchId", batchId)));
    }

    private static String draftReply(Plan plan) {
        String kind = plan.kind();
        var missing = plan.missing();
        if (missing.isEmpty())
            return "已生成" + (kind.equals("PARTNER") ? "交易伙伴" : "850工作流") + "草稿。请核对下方配置。";
        var lines = new StringBuilder("已生成交易伙伴草稿。下面几项还没给出，请在这条回复的草稿卡片里填写，仍是本轮，不用再发一条消息：\n");
        for (String key : missing)
            lines.append("- ").append(fieldLabel(key)).append("：").append(fieldHint(key)).append("\n");
        return lines.toString().strip();
    }

    static String partnerDraftDetail(Map<String, Object> fields) {
        boolean certificate = fields.get("certificate") != null && !fields.get("certificate").toString().isBlank();
        return certificate
                ? "草稿还未保存。确认保存后伙伴保持停用，公钥证书会一并写入。补齐待补充项后再确认。"
                : "草稿还未保存。确认保存后伙伴保持停用。补齐待补充项后确认保存，再到伙伴配置上传证书并核对启用。";
    }

    static String fieldLabel(String key) {
        return switch (key) {
            case "partnerCode" -> "伙伴编码";
            case "partnerName" -> "伙伴名称";
            case "as2Id" -> "对方 AS2 ID";
            case "selfAs2Id" -> "本方 AS2 ID";
            case "as2Url" -> "对方接收 URL";
            case "certificate" -> "公钥证书";
            case "signAlgorithm" -> "签名算法";
            case "encryptAlgorithm" -> "加密算法";
            case "compress" -> "是否压缩";
            case "mdnMode" -> "MDN 回执模式";
            case "mdnSigned" -> "MDN 是否签名";
            case "isaId" -> "对方 ISA ID";
            case "selfIsaId" -> "本方 ISA ID";
            case "gsId" -> "对方 GS ID";
            case "selfGsId" -> "本方 GS ID";
            default -> key;
        };
    }

    static String fieldHint(String key) {
        return switch (key) {
            case "partnerCode" -> "本系统里这家分销商的唯一编码，用字母、数字或下划线，例如 DIST_TEST";
            case "partnerName" -> "页面上显示的名称，例如 测试分销商";
            case "as2Id" -> "对方的 AS2 ID";
            case "selfAs2Id" -> "本方 AS2 ID。请先在 EDI 设置中配置本方身份";
            case "as2Url" -> "对方的 AS2 接收地址，以 http:// 或 https:// 开头";
            case "signAlgorithm" -> "对方要求的签名算法，填 SHA-256、SHA-384 或 SHA-512";
            case "encryptAlgorithm" -> "对方要求的加密算法，填 AES256_CBC 或 AES128_CBC";
            case "compress" -> "发送前是否压缩报文：压缩或不压缩";
            case "mdnMode" -> "MDN 回执方式：SYNC 同步、ASYNC 异步，或 NONE 不要求回执";
            case "mdnSigned" -> "MDN 回执是否签名：签名或不签名";
            default -> "请按对方资料补充";
        };
    }

    private record OrderSearchReply(String text, List<Map<String, String>> references, ToolOutcome outcome) {
    }

    private OrderSearchReply searchOrderWithEvidence(JsonNode intent, String scope) throws Exception {
        String number = intent.path("orderId").asText();
        if (number.isBlank() || number.length() > 128)
            throw new IllegalArgumentException("请提供完整订单号");
        PartnerScopeFilter.requirePartner(scope);
        var allowed = PartnerScopeFilter.allowedPartners();
        var candidates = allowed == null
                ? db.jobs(scope, null, number, 1, 100)
                : db.jobs(scope, null, number, 1, 100, allowed);
        var found = candidates.items().stream().filter(x -> x.orderId().equals(number) && PartnerScopeFilter.allows(x.partnerCode())).toList();
        var refs = new ArrayList<Map<String, String>>();
        var parts = new ArrayList<String>();
        boolean partial=candidates.total()>candidates.items().size();
        for (var job : found) {
            if(Thread.currentThread().isInterrupted()) throw new InterruptedException();
            partial |= appendOrderEvidence(job, parts, refs);
        }
        return new OrderSearchReply(parts.isEmpty() ? "没有找到该完整订单号的订单任务，请核对交易伙伴；可在通信记录查看尚未转换的报文。" : String.join("\n\n", parts), refs,
                new ToolOutcome(partial ? ToolOutcome.Status.PARTIAL : found.isEmpty() ? ToolOutcome.Status.EMPTY : ToolOutcome.Status.SUCCESS,
                        "UNKNOWN",partial ? "INCOMPLETE_ORDER_EVIDENCE" : "",false,json.createObjectNode().put("count",found.size()).put("orderId",number).put("candidateTotal",candidates.total()).put("candidateLimit",100)));
    }

    private boolean appendOrderEvidence(Order850Runtime.Job job, List<String> parts, List<Map<String, String>> refs) throws Exception {
        var trace = orders.orderTrace(job.partnerCode(), job.id());
        parts.add(job.partnerCode() + " · " + job.orderId() + "：HTTP处理状态 " + job.status() + "；推送记录 " + trace.attempts().size() + " 次。" + job.detail());
        refs.add(Map.of("label", "订单 " + job.orderId(), "url", "#/order-sync?partner=" + url(job.partnerCode()) + "&query=" + url(job.orderId())));
        var result = loadOrderLogEvidence(job);
        parts.add("OMS核对：" + result.status() + " · " + result.detail());
        for (var log : result.logs().stream().limit(10).toList()) {
            parts.add(log.timestamp() + " · " + log.service() + " · " + log.summary());
        }
        if(result.logs().size()>10) parts.add("当前工具最多展示10条关联日志，其余日志请在来源页面核对。");
        if (!result.sourceLink().isBlank())
            refs.add(Map.of("label", "内部日志 " + job.orderId(), "url", result.sourceLink()));
        return Set.of("QUERY_ERROR","TIMEOUT","NOT_CONFIGURED","PARTIAL_EVIDENCE").contains(result.status()) || result.truncated() || result.logs().size()>10;
    }

    private OpenObserveLogService.Result loadOrderLogEvidence(Order850Runtime.Job job) throws InterruptedException {
        long t = Instant.parse(job.timestamp()).toEpochMilli();
        try {
            return searchLogs(job.orderId(), Math.max(0, t - 300000), Math.min(System.currentTimeMillis(), t + 1800000));
        } catch (Exception ex) {
            if(Thread.currentThread().isInterrupted()) throw new InterruptedException();
            return new OpenObserveLogService.Result(job.orderId(), Math.max(0, t - 300000), t + 1800000, "QUERY_ERROR", "日志查询失败；HTTP处理结果保留，OMS结果待核对。", List.of(), "", false);
        }
    }

    private OrderSearchReply searchOrdersByTime(Conversation conversation, JsonNode intent, String scope) {
        PartnerScopeFilter.requirePartner(scope);
        var window = resolveOrderQueryWindow(conversation.id(), intent, scope);
        var allowed = PartnerScopeFilter.allowedPartners();
        var found = allowed == null
                ? db.receivedJobs(window.partner(), window.start(), window.end(), window.status(), window.page(), 50)
                : db.receivedJobs(window.partner(), window.start(), window.end(), window.status(), window.page(), 50, allowed);
        taskWrite(() -> { store.put("ORDER_QUERY", "order-query:" + conversation.id(), scope, window); return null; });
        return formatOrderSearchReply(window, found);
    }

    private OrderQueryWindow resolveOrderQueryWindow(String conversationId, JsonNode intent, String scope) {
        long end = System.currentTimeMillis();
        long start;
        int requestedMinutes = intent.path("lastMinutes").asInt(60);
        String period = intent.path("period").asText("");
        if (intent.path("period").asText().equals("today"))
            start = LocalDate.now(ZoneId.of("Asia/Shanghai")).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();
        else {
            int minutes = intent.path("lastMinutes").asInt(60);
            if (minutes < 1 || minutes > 44640)
                throw new IllegalArgumentException("请查询1分钟至31天以内的订单");
            start = Math.max(0, end - minutes * 60000L);
        }
        int page = intent.path("page").asInt(1);
        String status = intent.path("status").asText("");
        if (!status.isBlank() && !Set.of("SYNCED", "ERROR", "UNCONFIRMED", "READY", "PAUSED", "DISPATCHING", "PENDING").contains(status))
            throw new IllegalArgumentException("不支持的订单状态筛选");
        var previous = store.get("ORDER_QUERY", "order-query:" + conversationId, OrderQueryWindow.class);
        if (page > 1 && previous != null && previous.partner().equals(scope) && previous.status().equals(status) && previous.minutes() == requestedMinutes && previous.period().equals(period)) {
            start = previous.start();
            end = previous.end();
        }
        if(intent.has("queryStart") || intent.has("queryEnd")) {
            if(!intent.path("queryStart").isIntegralNumber() || !intent.path("queryEnd").isIntegralNumber())
                throw new IllegalArgumentException("续接时间窗口不完整");
            start=intent.path("queryStart").asLong(); end=intent.path("queryEnd").asLong();
            if(start<0 || end<start || end>System.currentTimeMillis() || end-start>44640L*60000)
                throw new IllegalArgumentException("续接时间窗口超出允许范围");
        }
        return new OrderQueryWindow(scope, status, start, end, requestedMinutes, period, page);
    }

    private OrderSearchReply formatOrderSearchReply(OrderQueryWindow window, IOrder850Repository.Page<Order850Runtime.Job> found) {
        long start = window.start();
        long end = window.end();
        String scope = window.partner();
        int page = window.page();
        var refs = new ArrayList<Map<String, String>>();
        var parts = new ArrayList<String>();
        var fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"));
        parts.add("订单接收时间（北京时间）：" + fmt.format(Instant.ofEpochMilli(start)) + " 至 " + fmt.format(Instant.ofEpochMilli(end)) + "；范围：" + (scope.isBlank() ? "全部伙伴" : scope) + "。\n共 " + found.total() + " 条，第 " + page + " 页，本页 " + found.items().size() + " 条（每页50条）。\n当前HTTP状态统计：" + found.counts() + "。接收范围包含重传，订单任务不会因同一报文重传而重复列出。");
        for (var job : found.items()) {
            parts.add(job.partnerCode() + " · " + job.orderId() + " · " + job.status() + "\n" + job.detail());
            refs.add(Map.of("label", "订单 " + job.orderId(), "url", "#/order-sync?partner=" + url(job.partnerCode()) + "&query=" + url(job.orderId())));
        }
        if (found.total() > page * 50L)
            parts.add("还有后续订单，可发送：查询同一时间范围的第 " + (page + 1) + " 页。");
        if (found.total() == 0)
            parts.add("该范围没有已转换的订单任务；未转换报文请查看通信记录。");
        parts.add("列表展示本方HTTP处理结果，未批量查询内部日志或证明OMS最终结果。可指定其中一单继续查链路日志。");
        var data=json.createObjectNode().put("total",found.total()).put("count",found.items().size()).put("hasMore",found.total()>page*50L);
        data.set("window",json.valueToTree(window));
        if(found.total()==1 && found.items().size()==1 && page==1) {
            var single=found.items().get(0);
            data.set("order",json.createObjectNode().put("orderId",single.orderId()).put("partner",single.partnerCode()));
        }
        return new OrderSearchReply(String.join("\n\n", parts), refs,new ToolOutcome(found.items().isEmpty() ? ToolOutcome.Status.EMPTY : ToolOutcome.Status.SUCCESS,"UNKNOWN","",false,data));
    }

    static List<String> missing(Map<String, Object> f) {
        return List.of("partnerCode", "partnerName", "as2Id", "selfAs2Id", "as2Url", "signAlgorithm", "encryptAlgorithm", "compress", "mdnMode", "mdnSigned").stream().filter(k -> f.get(k) == null || f.get(k).toString().isBlank()).toList();
    }

    public Plan supplement(String id, Map<String, Object> input) {
        var plan = plan(id);
        if (!plan.kind().equals("PARTNER") || !plan.status().equals("DRAFT"))
            throw new IllegalStateException("这份草稿不能再补充");
        if (input == null || input.isEmpty())
            throw new IllegalArgumentException("请填写待补充项");
        var fields = new LinkedHashMap<>(plan.fields());
        for (var entry : input.entrySet()) {
            if (!plan.missing().contains(entry.getKey()))
                throw new IllegalArgumentException("只能补充当前缺少的字段");
            fields.put(entry.getKey(), supplementValue(entry.getKey(), entry.getValue()));
        }
        PartnerScopeFilter.requirePartner(Objects.toString(fields.get("partnerCode"), ""));
        var missing = missing(fields);
        var next = new Plan(plan.id(), plan.conversationId(), plan.kind(), plan.status(), Map.copyOf(fields), missing, partnerDraftDetail(fields), plan.timestamp(), plan.parentPlanId());
        if (!store.replace("PLAN", id, plan, next))
            throw new IllegalStateException("草稿已被其他操作更新，请刷新");
        for (var message : messages(plan.conversationId())) {
            if (message.role().equals("assistant") && id.equals(message.planId()))
                store.put("MESSAGE", message.id(), message.conversationId(), new Message(message.id(), message.conversationId(), message.role(), draftReply(next), message.status(), message.planId(), message.references(), message.timestamp(), message.execution(), message.intent(), message.webSearch(), message.modelSelection(), message.actionCards()));
        }
        return next;
    }

    static Object supplementValue(String key, Object raw) {
        if (raw == null)
            throw new IllegalArgumentException(fieldLabel(key) + "不能为空");
        if (Set.of("compress", "mdnSigned").contains(key)) {
            if (!(raw instanceof Boolean value))
                throw new IllegalArgumentException(fieldLabel(key) + "须选择是或否");
            return value;
        }
        String text = raw instanceof String value ? value.trim() : "";
        if (text.isEmpty() || text.length() > 500)
            throw new IllegalArgumentException(fieldLabel(key) + "无效");
        boolean ok = switch (key) {
            case "partnerCode" -> text.matches("[A-Za-z0-9_-]{1,40}");
            case "partnerName", "as2Id", "selfAs2Id" -> text.length() <= 80 && !text.chars().anyMatch(Character::isISOControl);
            case "as2Url" -> text.matches("https?://\\S{1,300}");
            case "signAlgorithm" -> text.matches("SHA-256|SHA-384|SHA-512");
            case "encryptAlgorithm" -> text.matches("AES256_CBC|AES128_CBC");
            case "mdnMode" -> text.matches("SYNC|ASYNC|NONE");
            default -> false;
        };
        if (!ok)
            throw new IllegalArgumentException(fieldLabel(key) + "格式不正确");
        return text;
    }

    public Plan plan(String id) {
        var p = store.get("PLAN", id, Plan.class);
        if (p == null)
            throw new IllegalArgumentException("草稿不存在");
        var principal = AdminPrincipalContext.current().orElse(null);
        if (principal != null) {
            var conv = store.get("CONVERSATION", p.conversationId(), Conversation.class);
            if (conv != null) {
                if (!canAccessConversation(principal, conv)) {
                    throw new OpsForbiddenException("无权访问该草稿所属对话");
                }
            } else if (!principal.allPartners()) {
                throw new OpsForbiddenException("无权访问未知对话归属的草稿");
            }
        }
        String targetPartner = Objects.toString(p.fields().get("partnerCode"), "");
        PartnerScopeFilter.requirePartner(targetPartner);
        return p;
    }

    public Plan apply(String id, boolean confirmed) throws Exception {
        if (!confirmed)
            throw new IllegalArgumentException("请核对并确认应用草稿");
        var plan = plan(id);
        if (plan.status().equals("APPLIED"))
            return plan;
        if (plan.kind().equals("AS2_TEST"))
            return applyConnectivityTest(id, plan);
        if (plan.kind().equals("GATE846_DECISION"))
            return applyGate846Decision(id, plan);
        var application = validateDraftForApplication(plan);
        var applying = claimDraftForApplication(id, plan);
        try {
            saveDraftConfiguration(application, plan);
            return completeDraftApplication(id, plan, applying);
        } catch (Exception e) {
            markDraftForReview(id, plan);
            throw e;
        }
    }

    private record DraftApplication(String partnerCode, PartnerEntity partner) {
    }

    private DraftApplication validateDraftForApplication(Plan plan) throws Exception {
        if (!plan.status().equals("DRAFT") || !plan.missing().isEmpty())
            throw new IllegalStateException("草稿不能应用，请先补齐字段或核对执行状态");
        String partnerCode = Objects.toString(plan.fields().get("partnerCode"), "");
        PartnerEntity partnerToCreate = null;
        if (plan.kind().equals("WORKFLOW") && orders.workflow(partnerCode).revision() != Integer.parseInt(Objects.toString(plan.fields().get("workflowRevision"), "-1")))
            throw new IllegalStateException("工作流已变化，请重新生成草稿核对");
        if (plan.kind().equals("PARTNER")) {
            if (partners.list().stream().anyMatch(x -> x.getPartnerCode().equals(partnerCode)))
                throw new IllegalArgumentException("伙伴编码已存在，草稿不会覆盖已有配置");
            partnerToCreate = entity(plan.fields());
        }
        return new DraftApplication(partnerCode, partnerToCreate);
    }

    private Plan claimDraftForApplication(String id, Plan plan) {
        var applying = new Plan(plan.id(), plan.conversationId(), plan.kind(), "APPLYING", plan.fields(), plan.missing(), "正在保存配置", plan.timestamp(),plan.parentPlanId());
        if (!store.replace("PLAN", id, plan, applying))
            throw new IllegalStateException("草稿已被其他请求处理，请刷新");
        return applying;
    }

    private void saveDraftConfiguration(DraftApplication application, Plan plan) throws Exception {
        if (application.partner() != null)
            partners.create(application.partner());
        String certificate = Objects.toString(plan.fields().get("certificate"), "");
        if (!certificate.isBlank())
            partners.uploadCertificate(application.partnerCode(), certificate.getBytes(StandardCharsets.US_ASCII), EdiEnum.CertStatus.ACTIVE);
        String partnerCode = application.partnerCode();
        String template = Objects.toString(plan.fields().get("template"), "inbound_850_to_http");
        if (!plan.kind().equals("WORKFLOW") || "inbound_850_to_http".equals(template)) {
            var flow = orders.workflow(partnerCode);
            orders.configureWorkflow(partnerCode, false, flow.revision());
        }
    }

    private Plan applyGate846Decision(String id, Plan plan) {
        if (gate846 == null) throw new IllegalStateException("846 质量闸门服务未装配");
        if (!plan.status().equals("DRAFT")) throw new IllegalStateException("草稿状态已变更，请刷新");
        AdminPrincipal actor = currentPrincipalOrFallback();
        String batchId = string(plan.fields(), "batchId");
        String decision = string(plan.fields(), "decision");
        String reason = string(plan.fields(), "reason");
        String partnerCode = string(plan.fields(), "partnerCode");
        if (!RbacPolicy.canAccess(actor, PermissionCode.EXCEPTION_HANDLE, partnerCode)) {
            throw new OpsForbiddenException("执行 846 闸门放行/驳回需要 EXCEPTION_HANDLE 权限及对应伙伴范围");
        }
        var applying = claimDraftForApplication(id, plan);
        try {
            if ("APPROVE".equals(decision)) {
                gate846.approve(actor, batchId, reason);
            } else {
                gate846.reject(actor, batchId, reason);
            }
            var done = new Plan(
                    plan.id(), plan.conversationId(), plan.kind(), "APPLIED", plan.fields(), List.of(),
                    "已执行 846 质量闸门审批（" + decision + "）：" + reason, plan.timestamp(), plan.parentPlanId());
            if (!store.replace("PLAN", id, applying, done)) {
                throw new IllegalStateException("草稿状态已变更");
            }
            return done;
        } catch (RuntimeException ex) {
            markDraftForReview(id, plan);
            throw ex;
        }
    }

    private Plan completeDraftApplication(String id, Plan plan, Plan applying) {
        String certificate = Objects.toString(plan.fields().get("certificate"), "");
        String note = certificate.isBlank()
                ? "已保存并暂停工作流；请在伙伴配置中上传公钥证书，配置X12/MAP/REST，然后核对启用。未发送测试报文。"
                : "已保存并暂停工作流；公钥证书已写入伙伴配置。请配置X12/MAP/REST，然后核对启用。未发送测试报文。";
        var done = new Plan(plan.id(), plan.conversationId(), plan.kind(), "APPLIED", plan.fields(), List.of(), note, plan.timestamp(),plan.parentPlanId());
        if (!store.replace("PLAN", id, applying, done))
            throw new IllegalStateException("保存任务已超时，请核对已有配置");
        store.put("TOOL", UUID.randomUUID().toString(), plan.conversationId(), Map.of("planId", id, "tool", "apply_plan", "status", "APPLIED", "timestamp", Instant.now().toString()));
        return done;
    }

    private void markDraftForReview(String id, Plan plan) {
        store.put("PLAN", id, plan.conversationId(), new Plan(plan.id(), plan.conversationId(), plan.kind(), "REVIEW_REQUIRED", plan.fields(), plan.missing(), "保存中断，可能已创建部分配置，请核对伙伴档案后处理，未自动重试。", plan.timestamp(),plan.parentPlanId()));
    }

    static PartnerEntity entity(Map<String, Object> f) {
        if (!missing(f).isEmpty())
            throw new IllegalArgumentException("缺少配置字段");
        var p = new PartnerEntity();
        p.setPartnerCode(string(f, "partnerCode"));
        p.setPartnerName(string(f, "partnerName"));
        p.setStatus(EdiEnum.PartnerStatus.DISABLED);
        p.setMode(EdiEnum.PartnerMode.LIVE);
        p.setAs2Id(string(f, "as2Id"));
        p.setSelfAs2Id(string(f, "selfAs2Id"));
        p.setAs2Url(string(f, "as2Url"));
        p.setSignAlgorithm(string(f, "signAlgorithm"));
        p.setEncryptAlgorithm(string(f, "encryptAlgorithm"));
        p.setCompress(Boolean.TRUE.equals(f.get("compress")));
        p.setMdnSigned(Boolean.TRUE.equals(f.get("mdnSigned")));
        p.setMdnMode(EdiEnum.MdnMode.valueOf(string(f, "mdnMode")));
        p.setConnectTimeoutMs(15000);
        p.setReadTimeoutMs(60000);
        p.setIsaQualifier("ZZ");
        p.setSelfIsaQualifier("ZZ");
        p.setIsaId(string(f, "isaId"));
        p.setSelfIsaId(string(f, "selfIsaId"));
        p.setGsId(string(f, "gsId"));
        p.setSelfGsId(string(f, "selfGsId"));
        p.setX12Version("00401");
        p.setGsVersion("004010");
        p.setUsageIndicator("T");
        p.setElementSeparator('*');
        p.setSegmentTerminator('~');
        p.setComponentSeparator('>');
        return p;
    }

    private static String string(Map<String, Object> f, String key) {
        return Objects.toString(f.get(key), "");
    }

    private static String url(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }

    private void audit(Message m, String tool, String status) {
        store.put("TOOL", UUID.randomUUID().toString(), m.conversationId(), Map.of("messageId", m.id(), "tool", tool, "status", status, "timestamp", Instant.now().toString()));
    }

    @Override
    public java.util.List<com.yt.ai.config.GracefulExecutors.Pool> managedExecutors() {
        return java.util.List.of(com.yt.ai.config.GracefulExecutors.primary("edi-agent-worker", worker));
    }

    @PreDestroy
    public void stop() {
        com.yt.ai.config.GracefulExecutors.shutdown(worker, "edi-agent-worker", 5);
    }
}
