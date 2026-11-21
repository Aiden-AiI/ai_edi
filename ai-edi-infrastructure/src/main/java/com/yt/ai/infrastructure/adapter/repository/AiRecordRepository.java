package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository;
import com.yt.ai.infrastructure.dao.AiRecordMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;

@Repository
public class AiRecordRepository implements IAiRecordRepository {
    private final AiRecordMapper mapper;
    public AiRecordRepository(AiRecordMapper mapper) {
        this.mapper = mapper;
    }
    @Override
    public boolean replace(String kind, String id, String expectedJson, String nextJson) {
        return mapper.replace(kind, id, expectedJson, nextJson, System.currentTimeMillis()) == 1;
    }
    @Override
    public <T> T transaction(Callable<T> action) { return mapper.transaction(action); }
    @Override public <T> T admissionTransaction(Callable<T> action) { return mapper.admissionTransaction(action); }
    @Override
    public boolean createIfAbsent(String kind,String id,String partner,String documentJson) {
        try { mapper.insert(kind,id,Objects.toString(partner,""),documentJson,System.currentTimeMillis()); return true; }
        catch(DuplicateKeyException alreadyExists) { return false; }
    }
    @Override
    public void put(String kind, String id, String partner, String documentJson) {
        long now = System.currentTimeMillis();
        if (mapper.update(kind, id, documentJson, now) != 0) return;
        try { mapper.insert(kind, id, Objects.toString(partner, ""), documentJson, now); }
        catch (DuplicateKeyException concurrentInsert) {
            if (mapper.update(kind, id, documentJson, now) == 0) throw concurrentInsert;
        }
    }
    @Override
    public boolean delete(String kind,String id,String expectedJson) { return mapper.delete(kind,id,expectedJson)==1; }
    @Override
    public String get(String kind, String id) {
        return mapper.get(kind, id);
    }
    @Override
    public List<String> list(String kind, String partner) {
        return mapper.list(kind, partner);
    }
    @Override
    public List<StoredRecord> recoveryBatch(String kind, Long cutoff, String afterId, int limit) {
        return mapper.recoveryBatch(kind, cutoff, afterId, limit);
    }
    @Override
    public List<StoredRecord> readyAgentDispatches(String afterId, int limit) { return mapper.readyAgentDispatches(afterId, limit); }
    @Override
    public List<StoredRecord> taskEvents(String taskId,String afterId,int limit) { return mapper.taskEvents(taskId,afterId,limit); }
    @Override
    public List<StoredRecord> taskStateRows(String kind,String taskId,String afterId,int limit) { return mapper.taskStateRows(kind,taskId,afterId,limit); }
    @Override
    public List<StoredRecord> autoResumeCandidates(String afterId,long updatedAfter,int limit) { return mapper.autoResumeCandidates(afterId,updatedAfter,limit); }
    @Override public void lockMcpConfigGlobal() { mapper.lockMcpConfigGlobal(); }
    @Override public void reserveAgentDispatchCapacity(int limit) { mapper.reserveAgentDispatchCapacity(limit); }
    @Override public boolean reserveAgentExecutionSlot(String taskId,String conversationId,long expiresAt,int limit) { return mapper.reserveAgentExecutionSlot(taskId,conversationId,expiresAt,limit); }
    @Override public void releaseAgentExecutionSlot(String taskId) { mapper.releaseAgentExecutionSlot(taskId); }
    @Override public int activeAgentExecutions() { return mapper.activeAgentExecutions(); }
    @Override public void lockAgentMemoryScope(String scopeKey) { mapper.lockAgentMemoryScope(scopeKey); }
    @Override public int countAgentMemory(String scopeKey) { return mapper.countAgentMemory(scopeKey); }
    @Override public void lockAgentMemoryGlobal() { mapper.lockAgentMemoryGlobal(); }
    @Override public int countAgentMemoryAll() { return mapper.countAgentMemoryAll(); }
    @Override public List<StoredRecord> agentMemoryBatch(String afterId,int limit) { return mapper.agentMemoryBatch(afterId,limit); }
    @Override public List<StoredRecord> retentionBatch(String kind,long cutoff,String afterId,int limit) { return mapper.retentionBatch(kind,cutoff,afterId,limit); }
    @Override public boolean lockRetentionRecord(StoredRecord record,long cutoff) { return mapper.lockRetentionRecord(record,cutoff); }
    @Override public boolean archiveRecord(StoredRecord record,long cutoff,String batchId) { return mapper.archiveRecord(record,cutoff,batchId); }
    @Override public List<ArchiveUsage> archiveUsage(List<String> kinds) { return mapper.archiveUsage(kinds); }
    @Override public List<ArchiveRun> archiveRuns(int limit) { return mapper.archiveRuns(limit); }
    @Override public ArchiveCheckPage verifyArchiveBatch(String batchId,String cursor,int limit) { return mapper.verifyArchiveBatch(batchId,cursor,limit); }
}
