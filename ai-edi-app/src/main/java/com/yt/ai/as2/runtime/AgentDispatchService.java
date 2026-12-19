package com.yt.ai.as2.runtime;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.yt.ai.as2.AiEvidenceRepository;
import com.yt.ai.as2.EdiAgentService.Message;
import com.yt.ai.domain.governance.model.RbacModels;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.types.enums.RbacRole;
import java.util.List;
import java.util.Set;

/** Transactional outbox for tasks that have not begun. STARTED tasks are never replayed. */
public final class AgentDispatchService {
    public static final String KIND = "AGENT_DISPATCH";

    /** 持久化调用方身份快照，确保后台 @Scheduled 回放时严格以原始调用方权限执行，杜绝空主体越权。 */
    public record PrincipalSnapshot(
            String orgId,
            String account,
            String displayName,
            String role,
            List<String> partnerScopes,
            String authSource) {

        public static PrincipalSnapshot from(AdminPrincipal principal) {
            if (principal == null) return null;
            return new PrincipalSnapshot(
                    principal.orgId(),
                    principal.account(),
                    principal.displayName(),
                    principal.role() == null ? RbacRole.VIEWER.name() : principal.role().name(),
                    principal.partnerScopes() == null ? List.of() : principal.partnerScopes().stream().sorted().toList(),
                    principal.authChannel());
        }

        public AdminPrincipal toPrincipal() {
            RbacRole parsed;
            try {
                parsed = role == null || role.isBlank() ? RbacRole.VIEWER : RbacRole.valueOf(role);
            } catch (IllegalArgumentException ignored) {
                parsed = RbacRole.VIEWER;
            }
            Set<String> scopes = partnerScopes == null ? Set.of() : Set.copyOf(partnerScopes);
            return new AdminPrincipal(
                    orgId == null || orgId.isBlank() ? RbacModels.DEFAULT_ORG_ID : orgId,
                    account == null ? "anonymous" : account,
                    displayName == null ? "" : displayName,
                    parsed,
                    scopes,
                    authSource == null || authSource.isBlank() ? "DISPATCH" : authSource);
        }
    }

    public record Dispatch(
            int version,
            String taskId,
            String conversationId,
            String requestId,
            String type,
            String status,
            @JsonInclude(JsonInclude.Include.NON_NULL) PrincipalSnapshot principal) {

        public Dispatch(int version, String taskId, String conversationId, String requestId, String type, String status) {
            this(version, taskId, conversationId, requestId, type, status, null);
        }

        Dispatch status(String next) {
            return new Dispatch(version, taskId, conversationId, requestId, type, next, principal);
        }
    }

    private final AiEvidenceRepository store;
    private final AgentConversationLease leases;
    public AgentDispatchService(AiEvidenceRepository store) { this.store=store; this.leases=new AgentConversationLease(store); }
    public static String key(String taskId) { return "dispatch:"+taskId; }
    /** Called in the transaction that saves the queued task, lease and request/checkpoint. */
    public void save(Message task,String requestId,String type) {
        save(task, requestId, type, AdminPrincipalContext.current().orElse(null));
    }
    public void save(Message task,String requestId,String type,AdminPrincipal caller) {
        if(!Set.of("REQUEST","RESUME").contains(type)) throw new IllegalArgumentException("Invalid dispatch type");
        store.reserveAgentDispatchCapacity();
        var dispatch=new Dispatch(1,task.id(),task.conversationId(),requestId,type,"READY",PrincipalSnapshot.from(caller));
        if(!store.createIfAbsent(KIND,key(task.id()),task.conversationId(),dispatch)) throw new IllegalStateException("DISPATCH_CONFLICT");
    }
    public Dispatch get(String taskId) { return store.get(KIND,key(taskId),Dispatch.class); }
    public boolean start(Message queued,Message running) {
        try {
            return store.admissionTransaction(()->leases.guarded(queued,()-> {
                var current=get(queued.id());
                if(current==null || current.version()!=1 || !current.status().equals("READY")
                        || !current.conversationId().equals(queued.conversationId()) || !current.taskId().equals(queued.id())
                        || !queued.status().equals("QUEUED")) return false;
                var lease=store.get(AgentConversationLease.KIND,AgentConversationLease.key(queued.conversationId()),AgentConversationLease.Lease.class);
                if(lease==null || !store.reserveAgentExecutionSlot(queued.id(),queued.conversationId(),lease.expiresAt())) return false;
                if(!store.replace("MESSAGE",queued.id(),queued,running)) {
                    store.releaseAgentExecutionSlot(queued.id());
                    return false;
                }
                if(!store.replace(KIND,key(queued.id()),current,current.status("STARTED"))) throw new AgentConversationLease.LostLease();
                return true;
            }));
        } catch(AgentConversationLease.LostLease lost) { return false; }
    }
    public void closeTerminal(String taskId) {
        var task=store.get("MESSAGE",taskId,Message.class);
        if(task!=null && Set.of("QUEUED","RUNNING").contains(task.status())) return;
        var dispatch=get(taskId);
        if(dispatch!=null && !dispatch.status().equals("DONE")) store.replace(KIND,key(taskId),dispatch,dispatch.status("DONE"));
        store.releaseAgentExecutionSlot(taskId);
    }
}
