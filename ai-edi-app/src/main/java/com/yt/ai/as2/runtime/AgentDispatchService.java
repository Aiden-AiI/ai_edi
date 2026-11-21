package com.yt.ai.as2.runtime;

import com.yt.ai.as2.AiEvidenceRepository;
import com.yt.ai.as2.EdiAgentService.Message;
import java.util.Set;

/** Transactional outbox for tasks that have not begun. STARTED tasks are never replayed. */
public final class AgentDispatchService {
    public static final String KIND = "AGENT_DISPATCH";
    public record Dispatch(int version,String taskId,String conversationId,String requestId,String type,String status) {
        Dispatch status(String next) { return new Dispatch(version,taskId,conversationId,requestId,type,next); }
    }
    private final AiEvidenceRepository store;
    private final AgentConversationLease leases;
    public AgentDispatchService(AiEvidenceRepository store) { this.store=store; this.leases=new AgentConversationLease(store); }
    public static String key(String taskId) { return "dispatch:"+taskId; }
    /** Called in the transaction that saves the queued task, lease and request/checkpoint. */
    public void save(Message task,String requestId,String type) {
        if(!Set.of("REQUEST","RESUME").contains(type)) throw new IllegalArgumentException("Invalid dispatch type");
        store.reserveAgentDispatchCapacity();
        var dispatch=new Dispatch(1,task.id(),task.conversationId(),requestId,type,"READY");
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
