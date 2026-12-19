package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.config.As2Settings;
import com.yt.ai.as2.runtime.AgentTaskEventJournal;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository;
import com.yt.ai.domain.evidence.adapter.repository.IActivityEvidenceRepository;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import jakarta.annotation.PreDestroy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.DependsOn;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@DependsOn("configurationWriterLease")
public class AiEvidenceRepository {
    @Value("${ai.agent.max-pending-tasks:128}")
    private int maxPendingTasks=128;
    @Value("${ai.agent.max-running-tasks:8}")
    private int maxRunningTasks=8;

    private final IAiRecordRepository records;
    private final IActivityEvidenceRepository activity;
    private final AiTaskRecoveryService recovery;

    private final ObjectMapper json;

    private final As2FileStore files;

    private final As2EventIndex eventIndex;

    @Autowired
    public AiEvidenceRepository(IAiRecordRepository records, IActivityEvidenceRepository activity, IEventIndexRepository events,
                                ObjectMapper json, Order850Database initialized, AiTaskRecoveryService recovery, As2Settings settings) {
        this.records = records;
        this.activity = activity;
        this.recovery = recovery;
        this.json = json;
        files = new As2FileStore(Path.of(settings.getDataDir()), json);
        eventIndex = new As2EventIndex(events, json, files);
    }

    public void index(As2Runtime.Event event, As2Runtime.MessageMetadata metadata) {
        eventIndex.index(event, metadata);
    }

    public void indexFailed() {
        eventIndex.failed();
    }

    public void requestIndexRebuild() { eventIndex.requestRebuild(); }

    public boolean eventIndexComplete() { return eventIndex.complete(); }

    public String eventIndexError() { return eventIndex.error(); }

    @Scheduled(initialDelay = 1000, fixedDelay = 60000)
    public void repair() {
        eventIndex.repair();
    }

    public As2Runtime.EventPage eventsPage(String code, String direction, String docType, String query, String status, int page, int size) {
        return eventIndex.page(code, direction, docType, query, status, page, size);
    }

    public As2Runtime.EventCursorPage eventsCursor(IEventIndexRepository.CursorQuery query) { return eventIndex.cursorPage(query); }

    @PreDestroy
    public void close() {
        eventIndex.close();
    }

    public void interruptAgentMessages() { recovery.interruptAgentMessages(); }

    @Scheduled(initialDelay = 30000, fixedDelay = 60000)
    public void expireTasks() { expireTasks(System.currentTimeMillis() - 600000); }

    void expireTasks(long cutoff) { recovery.expireTasks(cutoff); }

    public record Scope(String partner, long start, long end, String type, String order, int page, int size) {
    }

    public record Duplicate(String kind, String partner, String reference, long receipts, long extra, long messageIds, String first, String last) {
    }

    public record Activity(Scope scope, boolean indexComplete, String indexError, long total, long incoming, long outgoing, long duplicateReceipts, long httpErrors, long unconfirmed, Map<String, Long> statuses, List<Duplicate> duplicates, List<As2Runtime.Event> events, List<Order850Runtime.Job> orders) {
    }

    public Activity activity(Scope s, Order850Database orders) {
        return activity(s, orders, null);
    }

    public Activity activity(Scope s, Order850Database orders, java.util.Set<String> allowedPartners) {
        validate(s);
        var projection = activity.activity(new IActivityEvidenceRepository.Scope(s.partner(),s.start(),s.end(),s.type(),s.order(),s.page(),s.size(),allowedPartners));
        var duplicates = projection.duplicates().stream().map(d -> new Duplicate(d.kind(),d.partner(),d.reference(),d.receipts(),d.extra(),d.messageIds(),d.first(),d.last())).toList();
        var events = projection.eventDocuments().stream().map(eventIndex::decodeEvent).toList();
        var jobs = projection.jobIds().stream().map(orders::job).toList();
        return new Activity(s,eventIndex.complete(),eventIndex.error(),projection.total(),projection.incoming(),projection.outgoing(),projection.duplicateReceipts(),projection.httpErrors(),projection.unconfirmed(),projection.statuses(),duplicates,events,jobs);
    }

    static void validate(Scope s) {
        if (s.start() < 0 || s.end() < s.start() || s.end() - s.start() > 31L * 86400000 || s.page() < 1 || s.page() > 1000000 || s.size() < 1 || s.size() > 100)
            throw new IllegalArgumentException("查询最多31天，page>=1，size为1至100");
        if (s.order() != null && s.order().length() > 128)
            throw new IllegalArgumentException("订单号过长");
    }

    public String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public <T> T decode(String value, Class<T> type) {
        try {
            return json.readValue(value, type);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public void recordTaskTransition(Object previous,Object next) { new AgentTaskEventJournal(records,json).record(previous,next); }
    public void recordTaskInterruption(Object previous,Object next) { new AgentTaskEventJournal(records,json).record(previous,next,true); }
    public AgentTaskEventJournal.Page taskEvents(String taskId,long afterSequence,int limit) { return new AgentTaskEventJournal(records,json).page(taskId,afterSequence,limit); }
    public AgentTaskEventJournal.StatePage taskStates(String taskId,String kind,int afterSequence,int limit) { return new AgentTaskEventJournal(records,json).states(taskId,kind,afterSequence,limit); }
    public List<IAiRecordRepository.StoredRecord> autoResumeCandidates(String afterId,long updatedAfter,int limit) { return records.autoResumeCandidates(afterId,updatedAfter,limit); }
    public void lockMcpConfigGlobal() { records.lockMcpConfigGlobal(); }

    public boolean replace(String kind, String id, Object expected, Object next) {
        return records.replace(kind, id, encode(expected), encode(next));
    }
    public <T> T transaction(Callable<T> action) { return records.transaction(action); }
    public <T> T admissionTransaction(Callable<T> action) { return records.admissionTransaction(action); }
    public boolean createIfAbsent(String kind,String id,String partner,Object value) {
        return records.createIfAbsent(kind,id,partner,encode(value));
    }
    public boolean delete(String kind,String id,Object expected) { return records.delete(kind,id,encode(expected)); }
    public void put(String kind, String id, String partner, Object value) { records.put(kind, id, partner, encode(value)); }
    public <T> T get(String kind, String id, Class<T> type) {
        String value = records.get(kind, id);
        return value == null ? null : decode(value, type);
    }
    public <T> List<T> list(String kind, String partner, Class<T> type) {
        return records.list(kind, partner).stream().map(value -> decode(value, type)).toList();
    }
    public List<IAiRecordRepository.StoredRecord> readyAgentDispatches(String afterId,int limit) { return records.readyAgentDispatches(afterId,limit); }
    public void reserveAgentDispatchCapacity() { records.reserveAgentDispatchCapacity(maxPendingTasks); }
    public boolean reserveAgentExecutionSlot(String taskId,String conversationId,long expiresAt) { return records.reserveAgentExecutionSlot(taskId,conversationId,expiresAt,maxRunningTasks); }
    public void releaseAgentExecutionSlot(String taskId) { records.releaseAgentExecutionSlot(taskId); }
    public int activeAgentExecutions() { return records.activeAgentExecutions(); }
    public int maxRunningTasks() { return maxRunningTasks; }
    public void lockAgentMemoryScope(String scopeKey) { records.lockAgentMemoryScope(scopeKey); }
    public int countAgentMemory(String scopeKey) { return records.countAgentMemory(scopeKey); }
    public void lockAgentMemoryGlobal() { records.lockAgentMemoryGlobal(); }
    public int countAgentMemoryAll() { return records.countAgentMemoryAll(); }
    public List<IAiRecordRepository.StoredRecord> agentMemoryBatch(String afterId,int limit) { return records.agentMemoryBatch(afterId,limit); }
    public List<IAiRecordRepository.StoredRecord> retentionBatch(String kind,long cutoff,String afterId,int limit) { return records.retentionBatch(kind,cutoff,afterId,limit); }
    public boolean deleteStored(IAiRecordRepository.StoredRecord record) { return records.delete(record.kind(),record.id(),record.documentJson()); }
    public boolean lockStored(IAiRecordRepository.StoredRecord record,long cutoff) { return records.lockRetentionRecord(record,cutoff); }
    public boolean archiveStored(IAiRecordRepository.StoredRecord record,long cutoff,String batchId) { return records.archiveRecord(record,cutoff,batchId); }
    public List<IAiRecordRepository.ArchiveUsage> archiveUsage(List<String> kinds) { return records.archiveUsage(kinds); }
    public List<IAiRecordRepository.ArchiveRun> archiveRuns(int limit) { return records.archiveRuns(limit); }
    public IAiRecordRepository.ArchiveCheckPage verifyArchiveBatch(String batchId,String cursor,int limit) { return records.verifyArchiveBatch(batchId,cursor,limit); }
}
