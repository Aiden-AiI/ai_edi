package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.runtime.AgentArchiveService;
import com.yt.ai.as2.runtime.AgentModelPolicyService;
import com.yt.ai.as2.runtime.AgentTaskEventJournal;
import com.yt.ai.domain.ai.model.AgentTaskCheckpoint;
import com.yt.ai.domain.ai.model.AgentTaskEvent;
import com.yt.ai.domain.ai.model.AgentAttemptState;
import com.yt.ai.domain.ai.model.AgentStepState;
import com.yt.ai.domain.ai.model.AgentTelemetry;
import com.yt.ai.infrastructure.adapter.repository.AiRecordRepository;
import com.yt.ai.infrastructure.dao.AiRecordMapper;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentArchiveIntegrationTest {
    @TempDir Path directory;
    final ObjectMapper json=new ObjectMapper();
    AiEvidenceRepository store;
    AgentArchiveService archive;
    JdbcTemplate jdbc;
    @BeforeEach void setup() throws Exception {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        store=PersistenceTestSupport.evidence(source,json,PersistenceTestSupport.orderDatabase(source,json),directory.toString());
        archive=new AgentArchiveService(store);jdbc=new JdbcTemplate(source);
    }
    @AfterEach void close() { store.close(); }
    String task(String status) {
        String id=UUID.randomUUID().toString();
        store.put("MESSAGE",id,"conversation",new EdiAgentService.Message(id,"conversation","assistant","done",status,"",List.of(),Instant.now().toString()));
        return id;
    }
    void old(String id) { jdbc.update("UPDATE edi_ai_record SET updated_at=? WHERE id=?",System.currentTimeMillis()-400L*86400000L,id); }
    void enable() { ReflectionTestUtils.setField(archive,"enabled",true); }
    long active(String kind) { return jdbc.queryForObject("SELECT COUNT(*) FROM edi_ai_record WHERE kind=?",Long.class,kind); }
    long cold(String kind) { return jdbc.queryForObject("SELECT COUNT(*) FROM edi_ai_record_archive WHERE kind=?",Long.class,kind); }
    AgentTaskEvent event(String task,int seq) {
        return new AgentTaskEvent(1,seq,task,"conversation","TASK_FINISHED",Instant.now().toString(),0,0,"","",0,"RUNNING","COMPLETED","","","",false);
    }
    @Test void archiveIsDisabledByDefaultAndPreviewIsReadOnly() {
        String id=task("COMPLETED");String key="evt:"+id+":00000001";
        store.put("AGENT_TASK_EVENT",key,id,event(id,1));old(key);
        assertEquals(1,archive.batch("AGENT_TASK_EVENT","",50,true).eligible());
        assertEquals(1,active("AGENT_TASK_EVENT"));assertEquals(0,cold("AGENT_TASK_EVENT"));
        assertThrows(IllegalStateException.class,()->archive.batch("AGENT_TASK_EVENT","",50,false));
        archive.sweep();assertEquals(1,active("AGENT_TASK_EVENT"));
    }
    @Test void existingP11ArchiveTableReceivesLegacyIntegrityVersion() {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        var old=new JdbcTemplate(source);
        old.execute("CREATE TABLE edi_ai_record_archive (id VARCHAR(64) PRIMARY KEY,kind VARCHAR(32) NOT NULL,partner_code VARCHAR(64) NOT NULL,revision INT NOT NULL,updated_at BIGINT NOT NULL,document_json LONGTEXT NOT NULL,archived_at BIGINT NOT NULL,batch_id VARCHAR(64) NOT NULL)");
        old.update("INSERT INTO edi_ai_record_archive(id,kind,partner_code,revision,updated_at,document_json,archived_at,batch_id) VALUES(?,?,?,0,?,?,?,?)",
                "legacy","AGENT_EVIDENCE","task",1L,"{}",2L,UUID.randomUUID().toString());
        PersistenceTestSupport.orderDatabase(source,json);
        assertEquals(0,old.queryForObject("SELECT integrity_version FROM edi_ai_record_archive WHERE id=?",Integer.class,"legacy"));
    }
    @Test void movingEvidencePreservesAuthenticatedReadThroughAndBatchAudit() {
        String id=task("COMPLETED"),key="evidence:"+id+":obs-1";
        store.put("AGENT_EVIDENCE",key,id,new AgentTelemetry.Evidence("obs-1","search_orders","{}","COMPLETED","original proof",false));old(key);
        enable();var result=archive.batch("AGENT_EVIDENCE","",50,false);
        assertEquals(1,result.archived());assertFalse(result.batchId().isBlank());
        assertEquals("VERIFIED",archive.verify(result.batchId(),"",50).records().get(0).status());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM edi_ai_archive_digest WHERE id=?",Integer.class,key));
        assertEquals(0,active("AGENT_EVIDENCE"));assertEquals(1,cold("AGENT_EVIDENCE"));
        assertEquals("original proof",store.get("AGENT_EVIDENCE",key,AgentTelemetry.Evidence.class).text());
        assertThrows(IllegalStateException.class,()->store.put("AGENT_EVIDENCE",key,id,
                new AgentTelemetry.Evidence("obs-1","search_orders","{}","COMPLETED","late duplicate",false)));
        assertEquals(0,active("AGENT_EVIDENCE"));
        var stats=archive.usage().stream().filter(s->s.kind().equals("AGENT_EVIDENCE")).findFirst().orElseThrow();
        assertEquals(0,stats.activeRecords());assertEquals(1,stats.archivedRecords());
        assertTrue(stats.archivedCharacters()>0);
        assertEquals(result.batchId(),archive.runs(20).get(0).batchId());
        assertEquals(1,archive.runs(20).get(0).records());
        assertEquals(0,archive.batch("AGENT_EVIDENCE","",50,false).archived());
    }
    @Test void eventCursorMergesHotAndColdRowsBeyondFiftyWithoutGaps() {
        String id=task("COMPLETED");
        for(int i=1;i<=65;i++) {
            String key=AgentTaskEventJournal.key(id,i);
            store.put("AGENT_TASK_EVENT",key,id,event(id,i));old(key);
        }
        enable();var first=archive.batch("AGENT_TASK_EVENT","",50,false);
        assertEquals(50,first.archived());assertTrue(first.hasMore());
        var journal=new AgentTaskEventJournal(new AiRecordRepository(new AiRecordMapper(jdbc.getDataSource())),json);
        var page=journal.page(id,0,50);
        assertEquals(50,page.events().size());assertTrue(page.hasMore());assertEquals(50,page.nextSequence());
        var rest=journal.page(id,page.nextSequence(),50);
        assertEquals(15,rest.events().size());assertEquals(65,rest.nextSequence());assertFalse(rest.hasMore());
        assertEquals(15,archive.batch("AGENT_TASK_EVENT",first.nextCursor(),50,false).archived());
        assertEquals(0,active("AGENT_TASK_EVENT"));assertEquals(65,cold("AGENT_TASK_EVENT"));
    }
    @Test void stepAndAttemptStatesArchiveWithVerifiedPagedReadThrough() {
        String id=task("COMPLETED");
        for(int sequence=1;sequence<=60;sequence++) {
            var step=new AgentStepState(1,id,"conversation",sequence,1,"TOOL","g1","search_orders","COMPLETED",sequence,
                    "obs-1",Instant.now().toString(),Instant.now().toString());
            var attempt=new AgentAttemptState(1,id,"conversation",sequence,1,"g1","search_orders",sequence,
                    "COMPLETED","SUCCESS",false,"obs-1",Instant.now().toString(),Instant.now().toString());
            String stepId=AgentTaskEventJournal.stateKey(AgentTaskEventJournal.STEP_KIND,id,sequence);
            String attemptId=AgentTaskEventJournal.stateKey(AgentTaskEventJournal.ATTEMPT_KIND,id,sequence);
            store.put(AgentTaskEventJournal.STEP_KIND,stepId,id,step);old(stepId);
            store.put(AgentTaskEventJournal.ATTEMPT_KIND,attemptId,id,attempt);old(attemptId);
        }
        enable();
        var steps=archive.batch(AgentTaskEventJournal.STEP_KIND,"",50,false);
        var attempts=archive.batch(AgentTaskEventJournal.ATTEMPT_KIND,"",50,false);
        assertEquals(50,steps.archived());assertEquals(50,attempts.archived());
        assertEquals("VERIFIED",archive.verify(steps.batchId(),"",50).records().get(0).status());
        var first=store.taskStates(id,AgentTaskEventJournal.STEP_KIND,0,50);
        assertEquals(50,first.steps().size());assertTrue(first.hasMore());assertEquals(50,first.nextSequence());
        var remaining=store.taskStates(id,AgentTaskEventJournal.STEP_KIND,50,50);
        assertEquals(10,remaining.steps().size());assertFalse(remaining.hasMore());
        var attemptPage=store.taskStates(id,AgentTaskEventJournal.ATTEMPT_KIND,0,50);
        assertEquals(50,attemptPage.attempts().size());assertTrue(attemptPage.hasMore());
        assertEquals(1,attemptPage.attempts().get(0).stepSequence());
        assertEquals(10,archive.batch(AgentTaskEventJournal.STEP_KIND,steps.nextCursor(),50,false).archived());
        assertEquals(10,archive.batch(AgentTaskEventJournal.ATTEMPT_KIND,attempts.nextCursor(),50,false).archived());
        assertEquals(0,active(AgentTaskEventJournal.STEP_KIND));assertEquals(60,cold(AgentTaskEventJournal.STEP_KIND));
        assertEquals(0,active(AgentTaskEventJournal.ATTEMPT_KIND));assertEquals(60,cold(AgentTaskEventJournal.ATTEMPT_KIND));
    }
    @Test void usageRemainsAvailableAndDoesNotLoseOriginalPricing() {
        String id=task("COMPLETED");
        var call=new AgentTelemetry.ModelCall("call-1","ANSWER","model-a","model-a","COMPLETED",10,100,1024,
                new AgentTelemetry.Usage(100L,20L,0L,0L,null,"provider"),new java.math.BigDecimal("0.00024"),"USD","v1");
        store.put("AI_MODEL_USAGE",call.requestId(),id,call);old(call.requestId());
        enable();assertEquals(1,archive.batch("AI_MODEL_USAGE","",50,false).archived());
        var restored=new AgentModelPolicyService(store).usage(id);
        assertEquals(List.of(call),restored);assertEquals(0,active("AI_MODEL_USAGE"));
        assertEquals(1,cold("AI_MODEL_USAGE"));
    }
    @Test void activeTaskAndLiveCheckpointStayHot() {
        String running=task("RUNNING"),waiting=task("ERROR"),key="evidence:"+waiting+":obs-1";
        store.put("AGENT_EVIDENCE","evidence:"+running+":obs-1",running,new AgentTelemetry.Evidence("obs-1","search_orders","{}","COMPLETED","proof",false));old("evidence:"+running+":obs-1");
        store.put("AGENT_EVIDENCE",key,waiting,new AgentTelemetry.Evidence("obs-1","search_orders","{}","COMPLETED","proof",false));old(key);
        store.put("AGENT_CHECKPOINT","checkpoint:"+waiting,"conversation",new AgentTaskCheckpoint(1,waiting,"conversation",waiting,"","request",null,List.of(),"",0,System.currentTimeMillis()+60000,List.of()));
        enable();var page=archive.batch("AGENT_EVIDENCE","",50,false);
        assertEquals(0,page.archived());assertEquals(2,page.protectedRecords());
        assertEquals(2,active("AGENT_EVIDENCE"));
    }
    @Test void malformedOwnerAndMismatchedDocumentAreProtected() {
        String id=task("COMPLETED");
        store.put("AGENT_TASK_EVENT",AgentTaskEventJournal.key(id,1),id,event("different",1));old(AgentTaskEventJournal.key(id,1));
        store.put("AI_MODEL_USAGE","orphan","missing",Map.of("requestId","orphan"));old("orphan");
        enable();assertEquals(0,archive.batch("AGENT_TASK_EVENT","",50,false).archived());
        assertEquals(0,archive.batch("AI_MODEL_USAGE","",50,false).archived());
        assertEquals(0,cold("AGENT_TASK_EVENT"));assertEquals(0,cold("AI_MODEL_USAGE"));
        assertThrows(IllegalArgumentException.class,()->archive.batch("MESSAGE","",50,false));
        assertThrows(IllegalArgumentException.class,()->archive.batch("AGENT_EVIDENCE","",101,false));
    }
    @Test void sourceChangeAndTransferFailureDoNotProducePartialArchive() {
        String id=task("COMPLETED"),key="evidence:"+id+":obs-1";
        var proof=new AgentTelemetry.Evidence("obs-1","search_orders","{}","COMPLETED","proof",false);
        store.put("AGENT_EVIDENCE",key,id,proof);old(key);enable();
        var spy=spy(store);
        doAnswer(call->{store.put("AGENT_EVIDENCE",key,id,new AgentTelemetry.Evidence("obs-1","search_orders","{}","COMPLETED","changed",false));return call.callRealMethod();})
                .when(spy).lockStored(any(),anyLong());
        var changed=new AgentArchiveService(spy);ReflectionTestUtils.setField(changed,"enabled",true);
        assertEquals(0,changed.batch("AGENT_EVIDENCE","",50,false).archived());assertEquals(0,cold("AGENT_EVIDENCE"));
        store.put("AGENT_EVIDENCE",key,id,proof);old(key);
        var rollback=spy(store);
        doAnswer(call->{call.callRealMethod();throw new IllegalStateException("after transfer");}).when(rollback).archiveStored(any(),anyLong(),anyString());
        var service=new AgentArchiveService(rollback);ReflectionTestUtils.setField(service,"enabled",true);
        assertThrows(IllegalStateException.class,()->service.batch("AGENT_EVIDENCE","",50,false));
        assertEquals(1,active("AGENT_EVIDENCE"));assertEquals(0,cold("AGENT_EVIDENCE"));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM edi_ai_archive_digest WHERE id=?",Integer.class,key));
    }
    @Test void changedColdContentFailsReadThroughAndIsReportedWithoutReturningContent() {
        String id=task("COMPLETED"),key="evidence:"+id+":obs-1";
        store.put("AGENT_EVIDENCE",key,id,new AgentTelemetry.Evidence("obs-1","search_orders","{}","COMPLETED","original",false));old(key);
        enable();String batch=archive.batch("AGENT_EVIDENCE","",50,false).batchId();
        jdbc.update("UPDATE edi_ai_record_archive SET document_json=? WHERE id=?","{\"text\":\"tampered\"}",key);
        assertEquals("CORRUPT",archive.verify(batch,"",50).records().get(0).status());
        assertThrows(IllegalStateException.class,()->store.get("AGENT_EVIDENCE",key,AgentTelemetry.Evidence.class));
        assertThrows(IllegalStateException.class,()->store.list("AGENT_EVIDENCE",id,AgentTelemetry.Evidence.class));
    }
    @Test void missingLegacyDigestIsExplicitlyUnverifiedAndVerificationIsPaged() {
        String id=task("COMPLETED");
        for(int i=1;i<=3;i++) {
            String key=AgentTaskEventJournal.key(id,i);
            store.put("AGENT_TASK_EVENT",key,id,event(id,i));old(key);
        }
        enable();String batch=archive.batch("AGENT_TASK_EVENT","",50,false).batchId();
        String legacy=AgentTaskEventJournal.key(id,2);
        jdbc.update("UPDATE edi_ai_record_archive SET integrity_version=0 WHERE id=?",legacy);
        jdbc.update("DELETE FROM edi_ai_archive_digest WHERE id=?",legacy);
        var first=archive.verify(batch,"",2);
        assertEquals(List.of("VERIFIED","LEGACY_UNVERIFIED"),first.records().stream().map(row->row.status()).toList());
        assertTrue(first.hasMore());
        var second=archive.verify(batch,first.nextCursor(),2);
        assertEquals(1,second.records().size());assertEquals("VERIFIED",second.records().get(0).status());assertFalse(second.hasMore());
        var journal=new AgentTaskEventJournal(new AiRecordRepository(new AiRecordMapper(jdbc.getDataSource())),json);
        assertEquals(3,journal.page(id,0,50).events().size());
        assertThrows(IllegalArgumentException.class,()->archive.verify("bad","",2));
        assertThrows(IllegalArgumentException.class,()->archive.verify(batch,"",101));
    }
    @Test void metadataChangeIsCorruptAndDigestWriteFailureRollsBackTransfer() {
        String id=task("COMPLETED"),key="evidence:"+id+":obs-1";
        store.put("AGENT_EVIDENCE",key,id,new AgentTelemetry.Evidence("obs-1","search_orders","{}","COMPLETED","proof",false));old(key);
        enable();
        jdbc.update("INSERT INTO edi_ai_archive_digest(id,kind,batch_id,sha256,recorded_at) VALUES(?,?,?,?,?)",
                key,"AGENT_EVIDENCE",UUID.randomUUID().toString(),"0".repeat(64),System.currentTimeMillis());
        assertThrows(RuntimeException.class,()->archive.batch("AGENT_EVIDENCE","",50,false));
        assertEquals(1,active("AGENT_EVIDENCE"));assertEquals(0,cold("AGENT_EVIDENCE"));
        jdbc.update("DELETE FROM edi_ai_archive_digest WHERE id=?",key);
        String batch=archive.batch("AGENT_EVIDENCE","",50,false).batchId();
        String originalDigest=jdbc.queryForObject("SELECT sha256 FROM edi_ai_archive_digest WHERE id=?",String.class,key);
        jdbc.update("DELETE FROM edi_ai_archive_digest WHERE id=?",key);
        assertEquals("CORRUPT",archive.verify(batch,"",50).records().get(0).status());
        assertThrows(IllegalStateException.class,()->store.get("AGENT_EVIDENCE",key,AgentTelemetry.Evidence.class));
        jdbc.update("INSERT INTO edi_ai_archive_digest(id,kind,batch_id,sha256,recorded_at) VALUES(?,?,?,?,?)",
                key,"AGENT_EVIDENCE",batch,originalDigest,System.currentTimeMillis());
        jdbc.update("UPDATE edi_ai_record_archive SET partner_code=? WHERE id=?","other",key);
        assertEquals("CORRUPT",archive.verify(batch,"",50).records().get(0).status());
        assertThrows(IllegalStateException.class,()->store.get("AGENT_EVIDENCE",key,AgentTelemetry.Evidence.class));
    }
}
