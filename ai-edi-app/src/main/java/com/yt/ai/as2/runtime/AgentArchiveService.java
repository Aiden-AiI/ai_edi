package com.yt.ai.as2.runtime;

import com.yt.ai.as2.AiEvidenceRepository;
import com.yt.ai.as2.EdiAgentService.Message;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository.ArchiveRun;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository.ArchiveCheckPage;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository.ArchiveUsage;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository.StoredRecord;
import com.yt.ai.domain.ai.model.AgentTaskCheckpoint;
import com.yt.ai.domain.ai.model.AgentTaskEvent;
import com.yt.ai.domain.ai.model.AgentAttemptState;
import com.yt.ai.domain.ai.model.AgentStepState;
import com.yt.ai.domain.ai.model.AgentTelemetry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Moves old task artifacts to a read-through cold table; never discards audit or proof content. */
@Service
public class AgentArchiveService {
    private static final Logger log=LoggerFactory.getLogger(AgentArchiveService.class);
    private static final List<String> KINDS=List.of("AGENT_TASK_EVENT","AGENT_STEP","AGENT_ATTEMPT","AGENT_EVIDENCE","AI_MODEL_USAGE");
    private static final Set<String> TERMINAL=Set.of("COMPLETED","ERROR","TIMEOUT","LIMIT_REACHED","CANCELLED");
    private final AiEvidenceRepository store;
    private final Map<String,String> cursors=new HashMap<>();
    @Value("${ai.agent.archive.enabled:false}") private boolean enabled=false;
    @Value("${ai.agent.archive.event-days:30}") private int eventDays=30;
    @Value("${ai.agent.archive.evidence-days:30}") private int evidenceDays=30;
    @Value("${ai.agent.archive.usage-days:365}") private int usageDays=365;
    public AgentArchiveService(AiEvidenceRepository store) { this.store=store; }

    public record Batch(boolean dryRun,String kind,String batchId,int scanned,int eligible,int archived,
                        int protectedRecords,String nextCursor,boolean hasMore,List<String> eligibleIds) {}
    public record Policy(boolean enabled,int eventDays,int evidenceDays,int usageDays) {}
    public Policy policy() { return new Policy(enabled,eventDays,evidenceDays,usageDays); }
    public List<ArchiveUsage> usage() { return store.archiveUsage(KINDS); }
    public List<ArchiveRun> runs(int limit) { return store.archiveRuns(limit); }
    public ArchiveCheckPage verify(String batchId,String cursor,int limit) { return store.verifyArchiveBatch(batchId,cursor,limit); }

    public Batch batch(String kind,String cursor,int limit,boolean dryRun) {
        int days=days(kind);
        if(cursor==null || cursor.length()>64 || limit<1 || limit>100 || days<1 || days>3650)
            throw new IllegalArgumentException("Invalid archive request or configuration");
        if(!dryRun && !enabled) throw new IllegalStateException("Agent archive is disabled; preview only");
        long now=System.currentTimeMillis(),cutoff=now-days*86400000L;
        var rows=store.retentionBatch(kind,cutoff,cursor,limit+1);
        boolean more=rows.size()>limit;
        var page=rows.stream().limit(limit).toList();
        String batchId=dryRun?"":UUID.randomUUID().toString();
        var eligibleIds=new ArrayList<String>();
        int archived=0;
        for(var row:page) {
            if(!eligible(row,now)) continue;
            eligibleIds.add(row.id());
            if(!dryRun && store.transaction(()->store.lockStored(row,cutoff)
                    && eligible(row,System.currentTimeMillis()) && store.archiveStored(row,cutoff,batchId))) archived++;
        }
        return new Batch(dryRun,kind,batchId,page.size(),eligibleIds.size(),archived,
                page.size()-eligibleIds.size(),page.isEmpty()?cursor:page.get(page.size()-1).id(),more,List.copyOf(eligibleIds));
    }

    private int days(String kind) {
        return switch(kind) {
            case "AGENT_TASK_EVENT","AGENT_STEP","AGENT_ATTEMPT" -> eventDays;
            case "AGENT_EVIDENCE" -> evidenceDays;
            case "AI_MODEL_USAGE" -> usageDays;
            default -> throw new IllegalArgumentException("Unsupported archive kind");
        };
    }

    private boolean eligible(StoredRecord row,long now) {
        try {
            String taskId=row.partner();
            if(taskId==null || !taskId.matches("[A-Za-z0-9_-]{1,40}")) return false;
            var owner=store.get("MESSAGE",taskId,Message.class);
            if(owner==null || !taskId.equals(owner.id()) || !"assistant".equals(owner.role())
                    || !TERMINAL.contains(owner.status())) return false;
            var checkpoint=store.get("AGENT_CHECKPOINT","checkpoint:"+taskId,AgentTaskCheckpoint.class);
            if(checkpoint!=null && (checkpoint.schemaVersion()!=1 || !taskId.equals(checkpoint.taskId())
                    || !owner.conversationId().equals(checkpoint.conversationId()) || checkpoint.expiresAt()>now)) return false;
            return switch(row.kind()) {
                case "AGENT_TASK_EVENT" -> {
                    var event=store.decode(row.documentJson(),AgentTaskEvent.class);
                    yield event.version()==1 && taskId.equals(event.taskId())
                            && owner.conversationId().equals(event.conversationId())
                            && row.id().equals(AgentTaskEventJournal.key(taskId,event.sequence()));
                }
                case "AGENT_STEP" -> {
                    var step=store.decode(row.documentJson(),AgentStepState.class);
                    yield step.version()==1 && taskId.equals(step.taskId())
                            && owner.conversationId().equals(step.conversationId())
                            && row.id().equals(AgentTaskEventJournal.stateKey(row.kind(),taskId,step.sequence()));
                }
                case "AGENT_ATTEMPT" -> {
                    var attempt=store.decode(row.documentJson(),AgentAttemptState.class);
                    yield attempt.version()==1 && taskId.equals(attempt.taskId())
                            && owner.conversationId().equals(attempt.conversationId())
                            && row.id().equals(AgentTaskEventJournal.stateKey(row.kind(),taskId,attempt.stepSequence()));
                }
                case "AGENT_EVIDENCE" -> {
                    var proof=store.decode(row.documentJson(),AgentTelemetry.Evidence.class);
                    yield proof.id()!=null && proof.id().matches("obs-[0-9]{1,2}")
                            && row.id().equals("evidence:"+taskId+":"+proof.id());
                }
                case "AI_MODEL_USAGE" -> {
                    var call=store.decode(row.documentJson(),AgentTelemetry.ModelCall.class);
                    yield call.requestId()!=null && row.id().equals(call.requestId());
                }
                default -> false;
            };
        } catch(RuntimeException invalid) { return false; }
    }

    @Scheduled(initialDelay=60000,fixedDelay=60000)
    public synchronized void sweep() {
        if(!enabled) return;
        for(String kind:KINDS) {
            try {
                var result=batch(kind,cursors.getOrDefault(kind,""),100,false);
                cursors.put(kind,result.hasMore()?result.nextCursor():"");
                log.info("AGENT_ARCHIVE kind={} batchId={} scanned={} archived={} protected={}",kind,result.batchId(),result.scanned(),result.archived(),result.protectedRecords());
            } catch(RuntimeException failure) { log.warn("AGENT_ARCHIVE_FAILED kind={} type={}",kind,failure.getClass().getSimpleName()); }
        }
    }
}
