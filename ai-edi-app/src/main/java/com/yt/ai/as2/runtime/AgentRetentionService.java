package com.yt.ai.as2.runtime;

import com.yt.ai.as2.AiEvidenceRepository;
import com.yt.ai.as2.EdiAgentService.Message;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository.StoredRecord;
import com.yt.ai.domain.ai.model.AgentTaskCheckpoint;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Conservative housekeeping: recovery proofs, events, claims and accounting are never deleted. */
@Service
public class AgentRetentionService {
    private static final Logger log=LoggerFactory.getLogger(AgentRetentionService.class);
    private static final Set<String> TERMINAL=Set.of("COMPLETED","ERROR","TIMEOUT","LIMIT_REACHED","CANCELLED");
    private static final List<String> KINDS=List.of("AGENT_DISPATCH","AGENT_CHECKPOINT");
    private final AiEvidenceRepository store;
    private final Map<String,String> cursors=new HashMap<>();
    @Value("${ai.agent.retention.enabled:false}") private boolean enabled=false;
    @Value("${ai.agent.retention.days:30}") private int days=30;
    public AgentRetentionService(AiEvidenceRepository store) { this.store=store; }
    public record Batch(boolean dryRun,String kind,int scanned,int eligible,int deleted,int protectedRecords,
                        String nextCursor,boolean hasMore,List<String> eligibleIds) {}

    public Batch batch(String kind,String cursor,int limit,boolean dryRun) {
        if(!KINDS.contains(kind) || limit<1 || limit>100 || cursor==null || cursor.length()>64 || days<1 || days>3650)
            throw new IllegalArgumentException("Invalid retention request or configuration");
        if(!dryRun && !enabled) throw new IllegalStateException("Agent retention is disabled; preview only");
        long now=System.currentTimeMillis();
        long cutoff=now-days*86400000L;
        var rows=store.retentionBatch(kind,cutoff,cursor,limit+1);
        boolean more=rows.size()>limit;
        var page=rows.stream().limit(limit).toList();
        var ids=new ArrayList<String>();
        int deleted=0;
        for(var row:page) {
            // Recheck the domain record in the deletion transaction; never trust caller-supplied IDs.
            boolean candidate=eligible(row,now);
            if(!candidate) continue;
            ids.add(row.id());
            if(!dryRun && store.transaction(()->store.lockStored(row,cutoff) && eligible(row,System.currentTimeMillis()) && store.deleteStored(row))) deleted++;
        }
        String next=page.isEmpty()?cursor:page.get(page.size()-1).id();
        return new Batch(dryRun,kind,page.size(),ids.size(),deleted,page.size()-ids.size(),next,more,List.copyOf(ids));
    }

    private boolean eligible(StoredRecord row,long now) {
        try {
            String taskId,conversation;
            if(row.kind().equals("AGENT_DISPATCH")) {
                var dispatch=store.decode(row.documentJson(),AgentDispatchService.Dispatch.class);
                if(dispatch.version()!=1 || !"DONE".equals(dispatch.status())
                        || !row.id().equals(AgentDispatchService.key(dispatch.taskId()))) return false;
                taskId=dispatch.taskId(); conversation=dispatch.conversationId();
            } else {
                var checkpoint=store.decode(row.documentJson(),AgentTaskCheckpoint.class);
                if(checkpoint.schemaVersion()!=1 || checkpoint.expiresAt()<=0 || checkpoint.expiresAt()>now
                        || !row.id().equals("checkpoint:"+checkpoint.taskId())) return false;
                // Claimed ancestors can still be referenced by descendants; retain them conservatively.
                if(store.get("AGENT_RESUME","resume:"+checkpoint.taskId(),AgentResumeService.Claim.class)!=null) return false;
                taskId=checkpoint.taskId(); conversation=checkpoint.conversationId();
            }
            var task=store.get("MESSAGE",taskId,Message.class);
            // Missing or malformed owners are quarantined, rather than guessed safe.
            return task!=null && taskId.equals(task.id()) && conversation.equals(task.conversationId())
                    && "assistant".equals(task.role()) && TERMINAL.contains(task.status());
        } catch(RuntimeException invalid) { return false; }
    }

    @Scheduled(initialDelay=60000,fixedDelay=60000)
    public synchronized void sweep() {
        if(!enabled) return;
        for(String kind:KINDS) {
            try {
                var result=batch(kind,cursors.getOrDefault(kind,""),100,false);
                cursors.put(kind,result.hasMore()?result.nextCursor():"");
                log.info("AGENT_RETENTION kind={} scanned={} deleted={} protected={}",kind,result.scanned(),result.deleted(),result.protectedRecords());
            } catch(RuntimeException failure) { log.warn("AGENT_RETENTION_FAILED kind={} type={}",kind,failure.getClass().getSimpleName()); }
        }
    }
}
