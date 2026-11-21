package com.yt.ai.domain.ai.adapter.repository;

import java.util.List;
import java.util.concurrent.Callable;

/** Persistence port for durable AI records; callers never supply SQL. */
public interface IAiRecordRepository {
    record StoredRecord(String id, String kind, String partner, String documentJson) {
        public StoredRecord(String id,String kind,String documentJson) { this(id,kind,"",documentJson); }
    }
    record ArchiveUsage(String kind,long activeRecords,long archivedRecords,long activeCharacters,long archivedCharacters) {}
    record ArchiveRun(String batchId,String kind,long records,long archivedAt) {}
    record ArchiveCheck(String id,String status) {}
    record ArchiveCheckPage(String batchId,List<ArchiveCheck> records,String nextCursor,boolean hasMore) {
        public ArchiveCheckPage { records=List.copyOf(records); }
    }
    boolean replace(String kind, String id, String expectedJson, String nextJson);
    boolean createIfAbsent(String kind, String id, String partner, String documentJson);
    <T> T transaction(Callable<T> action);
    <T> T admissionTransaction(Callable<T> action);
    void put(String kind, String id, String partner, String documentJson);
    String get(String kind, String id);
    boolean delete(String kind,String id,String expectedJson);
    List<String> list(String kind, String partner);
    List<StoredRecord> recoveryBatch(String kind, Long cutoff, String afterId, int limit);
    List<StoredRecord> readyAgentDispatches(String afterId, int limit);
    List<StoredRecord> taskEvents(String taskId,String afterId,int limit);
    List<StoredRecord> taskStateRows(String kind,String taskId,String afterId,int limit);
    List<StoredRecord> autoResumeCandidates(String afterId,long updatedAfter,int limit);
    /** Serialize MCP connection creation and edits across service instances. */
    void lockMcpConfigGlobal();
    /** Current database read, serialized across submitters. Requires the admission transaction. */
    void reserveAgentDispatchCapacity(int limit);
    /** Reserve one globally serialized execution slot in a READ_COMMITTED transaction. */
    boolean reserveAgentExecutionSlot(String taskId,String conversationId,long expiresAt,int limit);
    void releaseAgentExecutionSlot(String taskId);
    int activeAgentExecutions();
    /** Lock one curated-memory scope before checking its global row count. */
    void lockAgentMemoryScope(String scopeKey);
    int countAgentMemory(String scopeKey);
    void lockAgentMemoryGlobal();
    int countAgentMemoryAll();
    List<StoredRecord> agentMemoryBatch(String afterId,int limit);
    List<StoredRecord> retentionBatch(String kind,long cutoff,String afterId,int limit);
    boolean lockRetentionRecord(StoredRecord record,long cutoff);
    boolean archiveRecord(StoredRecord record,long cutoff,String batchId);
    List<ArchiveUsage> archiveUsage(List<String> kinds);
    List<ArchiveRun> archiveRuns(int limit);
    ArchiveCheckPage verifyArchiveBatch(String batchId,String cursor,int limit);
}
