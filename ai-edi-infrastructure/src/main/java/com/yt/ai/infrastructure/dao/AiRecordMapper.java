package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository.ArchiveUsage;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository.ArchiveRun;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository.ArchiveCheck;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository.ArchiveCheckPage;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository.StoredRecord;
import com.yt.ai.domain.ai.model.ArchiveDigest;
import com.yt.ai.domain.ai.model.AgentQueueFullException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.jdbc.datasource.DataSourceUtils;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.ResultSet;
import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Comparator;
import java.util.stream.Stream;
import java.util.stream.Collectors;
import java.util.concurrent.Callable;

/** Parameterized relational statements for AI records. JSON transitions belong to the domain policy. */
@Component
public class AiRecordMapper {
    private static final List<String> ARCHIVABLE=List.of("AGENT_TASK_EVENT","AGENT_STEP","AGENT_ATTEMPT","AGENT_EVIDENCE","AI_MODEL_USAGE");
    private static final String ARCHIVE_COLUMNS="a.id,a.kind,a.partner_code,a.updated_at,a.document_json,a.archived_at,a.batch_id,a.integrity_version,d.sha256,d.kind AS digest_kind,d.batch_id AS digest_batch";
    private static final String ARCHIVE_FROM=" FROM edi_ai_record_archive a LEFT JOIN edi_ai_archive_digest d ON d.id=a.id";
    private record Document(String id,String json,long updatedAt,boolean archived) {}
    private record Cold(String id,String kind,String partner,long updatedAt,String json,long archivedAt,String batchId,int integrityVersion,
                        String sha256,String digestKind,String digestBatch) {
        Document document() { return new Document(id,json,updatedAt,true); }
    }
    private Cold cold(ResultSet row) throws SQLException {
        return new Cold(row.getString("id"),row.getString("kind"),row.getString("partner_code"),row.getLong("updated_at"),
                row.getString("document_json"),row.getLong("archived_at"),row.getString("batch_id"),row.getInt("integrity_version"),
                row.getString("sha256"),row.getString("digest_kind"),row.getString("digest_batch"));
    }
    private String integrity(Cold row) {
        if(row.integrityVersion()==0) return row.sha256()==null?"LEGACY_UNVERIFIED":"CORRUPT";
        if(row.integrityVersion()!=1 || row.sha256()==null) return "CORRUPT";
        if(!row.kind().equals(row.digestKind()) || !row.batchId().equals(row.digestBatch())) return "CORRUPT";
        return ArchiveDigest.sha256(row.kind(),row.id(),row.partner(),row.updatedAt(),row.json(),row.archivedAt(),row.batchId())
                .equals(row.sha256())?"VERIFIED":"CORRUPT";
    }
    private String checked(Cold row) {
        if(integrity(row).equals("CORRUPT")) throw new IllegalStateException("Archived AI record integrity check failed");
        return row.json();
    }
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final TransactionTemplate admissions;
    private final DataSource source;
    public AiRecordMapper(DataSource source) {
        this.source=source;
        jdbc = new JdbcTemplate(source);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        admissions = new TransactionTemplate(new DataSourceTransactionManager(source));
        admissions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }
    public <T> T admissionTransaction(Callable<T> action) {
        return admissions.execute(status -> {
            try { return action.call(); }
            catch(RuntimeException failure) { throw failure; }
            catch(Exception failure) { throw new IllegalStateException("AI任务接纳事务失败",failure); }
        });
    }
    public <T> T transaction(Callable<T> action) {
        return transactions.execute(status -> {
            try { return action.call(); }
            catch(RuntimeException failure) { throw failure; }
            catch(Exception failure) { throw new IllegalStateException("AI记录事务失败",failure); }
        });
    }

    public int replace(String kind, String id, String expectedJson, String nextJson, long now) {
        return jdbc.update("UPDATE edi_ai_record SET revision=revision+1,updated_at=?,document_json=? WHERE id=? AND kind=? AND document_json=?", now, nextJson, id, kind, expectedJson);
    }
    public int delete(String kind,String id,String expectedJson) {
        return jdbc.update("DELETE FROM edi_ai_record WHERE kind=? AND id=? AND document_json=?",kind,id,expectedJson);
    }
    public int update(String kind, String id, String documentJson, long now) {
        return jdbc.update("UPDATE edi_ai_record SET revision=revision+1,updated_at=?,document_json=? WHERE id=? AND kind=?", now, documentJson, id, kind);
    }
    public void insert(String kind, String id, String partner, String documentJson, long now) {
        if(ARCHIVABLE.contains(kind) && !jdbc.queryForList(
                "SELECT id FROM edi_ai_record_archive WHERE kind=? AND id=? FOR UPDATE",String.class,kind,id).isEmpty())
            throw new IllegalStateException("Archived AI record cannot be recreated");
        jdbc.update("INSERT INTO edi_ai_record(id,kind,partner_code,revision,updated_at,document_json) VALUES(?,?,?,0,?,?)", id, kind, partner, now, documentJson);
    }
    public String get(String kind, String id) {
        var rows = jdbc.queryForList("SELECT document_json FROM edi_ai_record WHERE kind=? AND id=?", String.class, kind, id);
        if(!rows.isEmpty()) return rows.get(0);
        if(!ARCHIVABLE.contains(kind)) return null;
        var archived=jdbc.query("SELECT "+ARCHIVE_COLUMNS+ARCHIVE_FROM+" WHERE a.kind=? AND a.id=?",
                (row,index)->cold(row),kind,id);
        return archived.isEmpty()?null:checked(archived.get(0));
    }
    public List<String> list(String kind, String partner) {
        if(ARCHIVABLE.contains(kind)) {
            boolean scoped=partner!=null && !partner.isBlank();
            var hot=jdbc.query("SELECT id,document_json,updated_at FROM edi_ai_record WHERE kind=?"+
                    (scoped?" AND partner_code=?":"")+" ORDER BY updated_at DESC,id DESC LIMIT 50",
                    (row,index)->new Document(row.getString("id"),row.getString("document_json"),row.getLong("updated_at"),false),
                    scoped?new Object[]{kind,partner}:new Object[]{kind});
            var cold=jdbc.query("SELECT "+ARCHIVE_COLUMNS+ARCHIVE_FROM+" WHERE a.kind=?"+
                    (scoped?" AND a.partner_code=?":"")+" ORDER BY a.updated_at DESC,a.id DESC LIMIT 50",
                    (row,index)->cold(row),scoped?new Object[]{kind,partner}:new Object[]{kind});
            var archived=cold.stream().collect(Collectors.toMap(Cold::id,row->row));
            return Stream.concat(hot.stream(),cold.stream().map(Cold::document))
                    .sorted(Comparator.comparingLong(Document::updatedAt).reversed().thenComparing(Document::id,Comparator.reverseOrder()))
                    .limit(50).map(row->row.archived()?checked(archived.get(row.id())):row.json()).toList();
        }
        if (partner == null || partner.isBlank())
            return jdbc.queryForList("SELECT document_json FROM edi_ai_record WHERE kind=? ORDER BY updated_at DESC LIMIT 50", String.class, kind);
        return jdbc.queryForList("SELECT document_json FROM edi_ai_record WHERE kind=? AND partner_code=? ORDER BY updated_at DESC LIMIT 50", String.class, kind, partner);
    }
    public List<StoredRecord> recoveryBatch(String kind, Long cutoff, String afterId, int limit) {
        if (limit < 1 || limit > 2000) throw new IllegalArgumentException("Recovery batch size must be 1-2000");
        String sql = "SELECT id,kind,document_json FROM edi_ai_record WHERE id>?";
        var args = new ArrayList<Object>();
        args.add(afterId);
        if (kind != null) { sql += " AND kind=?"; args.add(kind); }
        else sql += " AND kind IN ('MESSAGE','ANALYSIS','PLAN')";
        if (cutoff != null) { sql += " AND updated_at<?"; args.add(cutoff); }
        // Select candidates only. Domain policy checks the top-level status, never a nested step status.
        sql += " AND (document_json LIKE ? OR document_json LIKE ? OR document_json LIKE ?) ORDER BY id LIMIT ?";
        args.add("%QUEUED%"); args.add("%RUNNING%"); args.add("%APPLYING%"); args.add(limit);
        return jdbc.query(sql, (row, index) -> new StoredRecord(row.getString("id"), row.getString("kind"), row.getString("document_json")), args.toArray());
    }
    public List<StoredRecord> readyAgentDispatches(String afterId, int limit) {
        if (limit < 1 || limit > 200) throw new IllegalArgumentException("Dispatch batch size must be 1-200");
        return jdbc.query("SELECT id,kind,document_json FROM edi_ai_record WHERE kind=? AND id>? AND document_json LIKE ? ORDER BY id LIMIT ?",
                (row,index) -> new StoredRecord(row.getString("id"),row.getString("kind"),row.getString("document_json")),
                "AGENT_DISPATCH",afterId,"%READY%",limit);
    }
    public List<StoredRecord> taskEvents(String taskId,String afterId,int limit) {
        if(limit<1 || limit>101) throw new IllegalArgumentException("Event batch size must be 1-101");
        var hot=jdbc.query("SELECT id,kind,document_json FROM edi_ai_record WHERE kind=? AND partner_code=? AND id>? ORDER BY id LIMIT ?",
                (row,index)->new StoredRecord(row.getString("id"),row.getString("kind"),row.getString("document_json")),
                "AGENT_TASK_EVENT",taskId,afterId,limit);
        var cold=jdbc.query("SELECT "+ARCHIVE_COLUMNS+ARCHIVE_FROM+" WHERE a.kind=? AND a.partner_code=? AND a.id>? ORDER BY a.id LIMIT ?",
                (row,index)->cold(row),"AGENT_TASK_EVENT",taskId,afterId,limit);
        return Stream.concat(hot.stream(),cold.stream().map(row->new StoredRecord(row.id(),row.kind(),row.partner(),checked(row))))
                .sorted(Comparator.comparing(StoredRecord::id)).limit(limit).toList();
    }
    public List<StoredRecord> taskStateRows(String kind,String taskId,String afterId,int limit) {
        if(!List.of("AGENT_STEP","AGENT_ATTEMPT").contains(kind) || limit<1 || limit>101)
            throw new IllegalArgumentException("Task state kind or batch size invalid");
        var hot=jdbc.query("SELECT id,kind,partner_code,document_json FROM edi_ai_record WHERE kind=? AND partner_code=? AND id>? ORDER BY id LIMIT ?",
                (row,index)->new StoredRecord(row.getString("id"),row.getString("kind"),row.getString("partner_code"),row.getString("document_json")),
                kind,taskId,afterId,limit);
        var cold=jdbc.query("SELECT "+ARCHIVE_COLUMNS+ARCHIVE_FROM+" WHERE a.kind=? AND a.partner_code=? AND a.id>? ORDER BY a.id LIMIT ?",
                (row,index)->cold(row),kind,taskId,afterId,limit);
        return Stream.concat(hot.stream(),cold.stream().map(row->new StoredRecord(row.id(),row.kind(),row.partner(),checked(row))))
                .sorted(Comparator.comparing(StoredRecord::id)).limit(limit).toList();
    }
    public List<StoredRecord> autoResumeCandidates(String afterId,long updatedAfter,int limit) {
        if(afterId==null || afterId.length()>64 || updatedAfter<0 || limit<1 || limit>100)
            throw new IllegalArgumentException("Auto resume cursor or limit invalid");
        return jdbc.query("SELECT id,kind,partner_code,document_json FROM edi_ai_record WHERE kind='MESSAGE' AND id>? AND updated_at>=? "
                        + "AND (document_json LIKE ? OR document_json LIKE ?) ORDER BY id LIMIT ?",
                (row,index)->new StoredRecord(row.getString("id"),row.getString("kind"),row.getString("partner_code"),row.getString("document_json")),
                afterId,updatedAfter,"%\"stopReason\":\"RESTARTED\"%","%\"stopReason\":\"TIMEOUT\"%",limit);
    }
    public void reserveAgentDispatchCapacity(int limit) {
        if(limit<1 || limit>10000) throw new IllegalArgumentException("Pending task limit must be 1-10000");
        if(!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Agent admission requires a transaction");
        try {
            if(DataSourceUtils.getConnection(source).getTransactionIsolation()!=Connection.TRANSACTION_READ_COMMITTED)
                throw new IllegalStateException("Agent admission requires READ_COMMITTED isolation");
        } catch(SQLException failure) { throw new IllegalStateException("Cannot validate admission isolation",failure); }
        // This row is a lock, not a counter. Rollback and crashes cannot leak reservations.
        jdbc.update("INSERT INTO edi_ai_record(id,kind,partner_code,revision,updated_at,document_json) VALUES(?,?,?,0,?,?) ON DUPLICATE KEY UPDATE revision=revision+1",
                "agent:dispatch-capacity","AGENT_CAPACITY","",System.currentTimeMillis(),"{}");
        // RC sees prior gate holder's committed admissions without locking worker-owned dispatch rows.
        var pending=jdbc.queryForList("SELECT id FROM edi_ai_record WHERE kind=? AND document_json LIKE ? ORDER BY id LIMIT ?",
                String.class,"AGENT_DISPATCH","%READY%",limit);
        if(pending.size()>=limit) throw new AgentQueueFullException();
    }
    public boolean reserveAgentExecutionSlot(String taskId,String conversationId,long expiresAt,int limit) {
        if(limit<1 || limit>10000 || taskId==null || taskId.isBlank() || taskId.length()>64
                || conversationId==null || conversationId.isBlank() || conversationId.length()>64 || "__gate__".equals(taskId))
            throw new IllegalArgumentException("Invalid agent execution capacity request");
        if(!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Agent execution slot requires a transaction");
        try {
            if(DataSourceUtils.getConnection(source).getTransactionIsolation()!=Connection.TRANSACTION_READ_COMMITTED)
                throw new IllegalStateException("Agent execution slot requires READ_COMMITTED isolation");
        } catch(SQLException failure) { throw new IllegalStateException("Cannot validate execution isolation",failure); }
        long now=System.currentTimeMillis();
        if(expiresAt<=now) return false;
        jdbc.update("INSERT INTO edi_ai_agent_execution_slot(task_id,conversation_id,expires_at) VALUES('__gate__','',0) ON DUPLICATE KEY UPDATE expires_at=0");
        jdbc.update("DELETE FROM edi_ai_agent_execution_slot WHERE task_id<>'__gate__' AND expires_at<=?",now);
        var active=jdbc.queryForList("SELECT task_id FROM edi_ai_agent_execution_slot WHERE task_id<>'__gate__' ORDER BY task_id LIMIT ?",String.class,limit);
        if(active.size()>=limit) return false;
        jdbc.update("INSERT INTO edi_ai_agent_execution_slot(task_id,conversation_id,expires_at) VALUES(?,?,?)",taskId,conversationId,expiresAt);
        return true;
    }
    public void releaseAgentExecutionSlot(String taskId) {
        if(taskId==null || taskId.isBlank() || "__gate__".equals(taskId)) throw new IllegalArgumentException("Invalid task id");
        jdbc.update("DELETE FROM edi_ai_agent_execution_slot WHERE task_id=?",taskId);
    }
    public int activeAgentExecutions() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM edi_ai_agent_execution_slot WHERE task_id<>'__gate__' AND expires_at>?",Integer.class,System.currentTimeMillis());
    }
    public void lockAgentMemoryScope(String scopeKey) {
        if(scopeKey==null || !scopeKey.matches("memory:[a-f0-9]{32}")) throw new IllegalArgumentException("Invalid memory scope key");
        requireMemoryTransaction();
        jdbc.update("INSERT INTO edi_ai_record(id,kind,partner_code,revision,updated_at,document_json) VALUES(?,?,?,0,?,?) ON DUPLICATE KEY UPDATE revision=revision+1",
                "memory-capacity:"+scopeKey,"AGENT_MEMORY_CAPACITY",scopeKey,System.currentTimeMillis(),"{}");
    }
    public void lockAgentMemoryGlobal() {
        requireMemoryTransaction();
        jdbc.update("INSERT INTO edi_ai_record(id,kind,partner_code,revision,updated_at,document_json) VALUES(?,?,?,0,?,?) ON DUPLICATE KEY UPDATE revision=revision+1",
                "memory-total-capacity","AGENT_MEMORY_CAPACITY","",System.currentTimeMillis(),"{}");
    }
    public void lockMcpConfigGlobal() {
        if(!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("MCP configuration lock requires a transaction");
        try {
            if(DataSourceUtils.getConnection(source).getTransactionIsolation()!=Connection.TRANSACTION_READ_COMMITTED)
                throw new IllegalStateException("MCP configuration lock requires READ_COMMITTED isolation");
        } catch(SQLException failure) { throw new IllegalStateException("Cannot validate MCP configuration isolation",failure); }
        jdbc.update("INSERT INTO edi_ai_record(id,kind,partner_code,revision,updated_at,document_json) VALUES(?,?,?,0,?,?) ON DUPLICATE KEY UPDATE revision=revision+1",
                "mcp:config-capacity","MCP_CAPACITY","",System.currentTimeMillis(),"{}");
    }
    private void requireMemoryTransaction() {
        if(!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Memory capacity lock requires a transaction");
        try {
            if(DataSourceUtils.getConnection(source).getTransactionIsolation()!=Connection.TRANSACTION_READ_COMMITTED)
                throw new IllegalStateException("Memory capacity lock requires READ_COMMITTED isolation");
        } catch(SQLException failure) { throw new IllegalStateException("Cannot validate memory isolation",failure); }
    }
    public int countAgentMemory(String scopeKey) {
        if(scopeKey==null || !scopeKey.matches("memory:[a-f0-9]{32}")) throw new IllegalArgumentException("Invalid memory scope key");
        return jdbc.queryForObject("SELECT COUNT(*) FROM edi_ai_record WHERE kind=? AND partner_code=?",Integer.class,"AGENT_MEMORY",scopeKey);
    }
    public int countAgentMemoryAll() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM edi_ai_record WHERE kind=?",Integer.class,"AGENT_MEMORY");
    }
    public List<StoredRecord> agentMemoryBatch(String afterId,int limit) {
        if(afterId==null || afterId.length()>64 || limit<1 || limit>101) throw new IllegalArgumentException("Invalid memory sweep page");
        return jdbc.query("SELECT id,kind,partner_code,document_json FROM edi_ai_record WHERE kind=? AND id>? ORDER BY id LIMIT ?",
                (row,index)->new StoredRecord(row.getString("id"),row.getString("kind"),row.getString("partner_code"),row.getString("document_json")),
                "AGENT_MEMORY",afterId,limit);
    }
    public List<StoredRecord> retentionBatch(String kind,long cutoff,String afterId,int limit) {
        if(!List.of("AGENT_DISPATCH","AGENT_CHECKPOINT","AGENT_TASK_EVENT","AGENT_STEP","AGENT_ATTEMPT","AGENT_EVIDENCE","AI_MODEL_USAGE").contains(kind) || limit<1 || limit>200)
            throw new IllegalArgumentException("Invalid retention batch");
        return jdbc.query("SELECT id,kind,partner_code,document_json FROM edi_ai_record WHERE kind=? AND updated_at<? AND id>? ORDER BY id LIMIT ?",
                (row,index)->new StoredRecord(row.getString("id"),row.getString("kind"),row.getString("partner_code"),row.getString("document_json")),kind,cutoff,afterId,limit);
    }
    public boolean lockRetentionRecord(StoredRecord record,long cutoff) {
        return jdbc.update("UPDATE edi_ai_record SET revision=revision+1 WHERE kind=? AND id=? AND document_json=? AND updated_at<?",
                record.kind(),record.id(),record.documentJson(),cutoff)==1;
    }
    public boolean archiveRecord(StoredRecord record,long cutoff,String batchId) {
        if(!ARCHIVABLE.contains(record.kind()) || batchId==null || !batchId.matches("[a-f0-9-]{36}"))
            throw new IllegalArgumentException("Invalid archive request");
        if(!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Archive transfer requires a transaction");
        int copied=jdbc.update("INSERT INTO edi_ai_record_archive(id,kind,partner_code,revision,updated_at,document_json,archived_at,batch_id,integrity_version) SELECT id,kind,partner_code,revision,updated_at,document_json,?,?,1 FROM edi_ai_record WHERE kind=? AND id=? AND partner_code=? AND document_json=? AND updated_at<?",
                System.currentTimeMillis(),batchId,record.kind(),record.id(),record.partner(),record.documentJson(),cutoff);
        if(copied!=1) return false;
        var archived=jdbc.query("SELECT "+ARCHIVE_COLUMNS+ARCHIVE_FROM+" WHERE a.id=?",(row,index)->cold(row),record.id()).get(0);
        jdbc.update("INSERT INTO edi_ai_archive_digest(id,kind,batch_id,sha256,recorded_at) VALUES(?,?,?,?,?)",
                archived.id(),archived.kind(),archived.batchId(),ArchiveDigest.sha256(archived.kind(),archived.id(),archived.partner(),archived.updatedAt(),archived.json(),archived.archivedAt(),archived.batchId()),System.currentTimeMillis());
        if(jdbc.update("DELETE FROM edi_ai_record WHERE kind=? AND id=? AND partner_code=? AND document_json=? AND updated_at<?",
                record.kind(),record.id(),record.partner(),record.documentJson(),cutoff)!=1)
            throw new IllegalStateException("Archive source changed during transfer");
        return true;
    }
    public List<ArchiveUsage> archiveUsage(List<String> kinds) {
        if(kinds==null || kinds.size()>ARCHIVABLE.size() || kinds.stream().anyMatch(k->!ARCHIVABLE.contains(k))) throw new IllegalArgumentException("Invalid archive kinds");
        return kinds.stream().map(kind->{
            var active=jdbc.queryForMap("SELECT COUNT(*) AS records, COALESCE(SUM(CHAR_LENGTH(document_json)),0) AS characters FROM edi_ai_record WHERE kind=?",kind);
            var archived=jdbc.queryForMap("SELECT COUNT(*) AS records, COALESCE(SUM(CHAR_LENGTH(document_json)),0) AS characters FROM edi_ai_record_archive WHERE kind=?",kind);
            return new ArchiveUsage(kind,((Number)active.get("records")).longValue(),((Number)archived.get("records")).longValue(),
                    ((Number)active.get("characters")).longValue(),((Number)archived.get("characters")).longValue());
        }).toList();
    }
    public List<ArchiveRun> archiveRuns(int limit) {
        if(limit<1 || limit>100) throw new IllegalArgumentException("Invalid archive run limit");
        return jdbc.query("SELECT batch_id,kind,COUNT(*) AS records,MAX(archived_at) AS archived_at FROM edi_ai_record_archive GROUP BY batch_id,kind ORDER BY archived_at DESC LIMIT ?",
                (row,index)->new ArchiveRun(row.getString("batch_id"),row.getString("kind"),row.getLong("records"),row.getLong("archived_at")),limit);
    }
    public ArchiveCheckPage verifyArchiveBatch(String batchId,String cursor,int limit) {
        if(batchId==null || !batchId.matches("[a-f0-9-]{36}") || cursor==null || cursor.length()>64 || limit<1 || limit>100)
            throw new IllegalArgumentException("Invalid archive verification request");
        var rows=jdbc.query("SELECT "+ARCHIVE_COLUMNS+ARCHIVE_FROM+" WHERE a.batch_id=? AND a.id>? ORDER BY a.id LIMIT ?",
                (row,index)->cold(row),batchId,cursor,limit+1);
        boolean more=rows.size()>limit;
        var page=rows.stream().limit(limit).toList();
        return new ArchiveCheckPage(batchId,page.stream().map(row->new ArchiveCheck(row.id(),integrity(row))).toList(),
                page.isEmpty()?cursor:page.get(page.size()-1).id(),more);
    }
}
