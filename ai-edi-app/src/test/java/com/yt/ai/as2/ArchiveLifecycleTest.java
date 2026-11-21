package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.archive.adapter.repository.IArchiveRepository;
import com.yt.ai.domain.evidence.adapter.repository.IActivityEvidenceRepository;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowPortLogRepository;
import com.yt.ai.infrastructure.adapter.repository.*;
import com.yt.ai.infrastructure.dao.*;
import com.yt.ai.infrastructure.storage.WorkflowPayloadFiles;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.types.paging.ArchiveTier;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ArchiveLifecycleTest {
    @TempDir Path root;
    final ObjectMapper json=new ObjectMapper();
    final AtomicLong time=new AtomicLong(System.currentTimeMillis());
    DataSource source;JdbcTemplate jdbc;ArchiveMapper archive;
    As2FileStore files;As2EventIndex index;IWorkflowPortLogRepository logs;
    WorkflowPayloadFiles payloads;
    @BeforeEach void setup(){
        source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        PersistenceTestSupport.orderDatabase(source,json);
        logs=new WorkflowPortLogRepository(new WorkflowPortLogMapper(source,true));
        new Order855Mapper(source,true);new Order856Mapper(source,true);new Inventory846Mapper(source,json,true);
        jdbc=new JdbcTemplate(source);archive=new ArchiveMapper(source,time::get);
        files=new As2FileStore(root,json);payloads=new WorkflowPayloadFiles(root);
        index=PersistenceTestSupport.eventIndex(source,json,files);index.repair();
    }
    @AfterEach void close(){index.close();}
    long old(int days){return time.get()-days*86400000L;}
    As2Runtime.Event event(String id,int age,String status) throws Exception {
        var e=new As2Runtime.Event(id,"P","IN","MSG_"+id,status,Instant.ofEpochMilli(old(age)).toString(),"saved evidence","hash",8);
        var meta=new As2Runtime.MessageMetadata(List.of("850"),List.of("ORDER_"+id));
        files.write("metadata/"+id+".json",meta);files.write("events/"+id+".json",e);index.index(e,meta);return e;
    }
    String port(String execution,int age,String status,String workflow) throws Exception {
        String id=As2FileStore.hash((execution+workflow).getBytes(StandardCharsets.UTF_8));String body="<original/>";String hash=payloads.put(body.getBytes(StandardCharsets.UTF_8));
        var entry=new IWorkflowPortLogRepository.Entry(id,"P",workflow,"MAP","MAP","OUTPUT",execution,"ORDER_"+execution,"XML",status,old(age),1,"LIVE","saved",body.length(),hash,true);
        logs.insert(new IWorkflowPortLogRepository.Snapshot(entry,body,null,null,hash));return id;
    }
    IArchiveRepository.Batch batch(){String owner=UUID.randomUUID().toString();assertTrue(archive.claim(owner,time.get(),true));var b=archive.archive(owner,time.get());archive.finish(owner,time.get(),b,"");return b;}
    long count(String table){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table,Long.class);}
    As2Runtime.EventCursorPage events(ArchiveTier tier,String cursor,Long since,Long until){return index.cursorPage(new IEventIndexRepository.CursorQuery("P","IN","850",null,null,cursor,since,until,1,tier));}
    IWorkflowPortLogRepository.CursorPage ports(ArchiveTier tier){return logs.cursorPage(new IWorkflowPortLogRepository.CursorQuery("P","850","MAP","MAP","OUTPUT","",null,null,null,20,tier));}

    @Test void physicalArchiveKeepsAssociationsOriginalsAndTierIsolation() throws Exception {
        var old=event("old",100,"RECEIVED");event("new",1,"RECEIVED");String port=port("old",100,"SUCCESS","850");
        files.write("inbox/old.json",new As2Runtime.StoredPayload(old.messageId(),As2FileStore.hash("<original/>".getBytes(StandardCharsets.UTF_8)),"<original/>".getBytes(StandardCharsets.UTF_8),true,true));
        var result=batch();assertEquals(1,result.events());assertEquals(1,result.ports());
        assertEquals(1,count("edi_as2_event_index"));assertEquals(1,count("edi_as2_event_history"));assertEquals(1,count("edi_as2_event_type_history"));assertEquals(1,count("edi_event_order_link_history"));
        assertEquals("new",events(ArchiveTier.ACTIVE,null,null,null).items().get(0).event().id());
        assertEquals("old",events(ArchiveTier.HISTORY,null,null,null).items().get(0).event().id());
        assertEquals(0,ports(ArchiveTier.ACTIVE).items().size());assertEquals(port,ports(ArchiveTier.HISTORY).items().get(0).id());
        var raw=logs.get("P","850","MAP","MAP",port);assertEquals("<original/>",raw.body());
        try(var in=payloads.open(raw.artifactHash())){assertEquals("<original/>",new String(in.readAllBytes(),StandardCharsets.UTF_8));}
        assertEquals("<original/>",new String(files.read("inbox/old.json",As2Runtime.StoredPayload.class).payload(),StandardCharsets.UTF_8));
        assertNull(logs.get("FOREIGN","850","MAP","MAP",port));assertNull(logs.get("P","850","OTHER","MAP",port));
        assertEquals(0,batch().events());assertEquals(0,batch().ports());
    }
    @Test void pendingOrders997AndUnknownStatusesRemainCurrent() throws Exception {
        event("pending",100,"RECEIVED");event("ack",100,"MDN_VERIFIED");event("failed",100,"UNCONFIRMED");event("good",100,"RECEIVED");
        jdbc.update("INSERT INTO edi_850_inbox(id,partner_code,message_id,status,updated_at) VALUES('pending','P','m','WAITING',?)",old(100));
        jdbc.update("INSERT INTO edi_x12_ack_expected(id,partner_code,event_id,functional_id,group_control,usage_indicator,status,due_at,updated_at) VALUES('ack-check','P','ack','PO','1','T','WAITING_997',?,?)",old(100),old(100));
        port("pending",100,"SUCCESS","850");port("ack",100,"SUCCESS","850");
        var b=batch();assertEquals(1,b.events());assertEquals(0,b.ports());assertEquals(3,count("edi_as2_event_index"));
        jdbc.update("UPDATE edi_850_inbox SET status='DONE' WHERE id='pending'");jdbc.update("UPDATE edi_x12_ack_expected SET status='ACK_RECEIVED' WHERE id='ack-check'");
        batch(); // End the previous scan before revisiting skipped rows.
        assertEquals(2,batch().events());
    }
    @Test void readyOutboundBusinessProtectsItsInputSnapshot() throws Exception {
        String id=UUID.randomUUID().toString();String p=port(id,100,"SUCCESS","855");
        jdbc.update("INSERT INTO edi_order855_job(id,partner_code,order_id,purchase_order,payload_hash,json_body,x12_body,status,detail,created_at,updated_at) VALUES(?,'P','o','po','h','{}',?,'READY','',?,?)",id," ".repeat(102)+"T",old(100),old(100));
        assertEquals(0,batch().ports());assertNotNull(logs.get("P","855","MAP","MAP",p));
        jdbc.update("UPDATE edi_order855_job SET status='SENT' WHERE id=?",id);batch();assertEquals(1,batch().ports());
    }
    @Test void blockedOldestCandidateDoesNotStarveLaterRecords() throws Exception {
        var p=archive.status(time.get()).policy();archive.save(new IArchiveRepository.Policy(false,90,1,60000,365,p.revision()));
        event("blocked",102,"UNCONFIRMED");event("allowed",100,"RECEIVED");
        assertEquals(0,batch().events());assertEquals(1,batch().events());assertEquals(1,count("edi_as2_event_history"));
    }
    @Test void copyFailureRollsBackEventAndItsProjection() throws Exception {
        event("broken",100,"RECEIVED");jdbc.execute("ALTER TABLE edi_as2_event_type_history ADD CONSTRAINT reject_type CHECK(doc_type <> '850')");
        String owner="rollback";assertTrue(archive.claim(owner,time.get(),true));assertThrows(DataAccessException.class,()->archive.archive(owner,time.get()));
        assertEquals(1,count("edi_as2_event_index"));assertEquals(1,count("edi_as2_event_type"));assertEquals(1,count("edi_event_order_link"));assertEquals(0,count("edi_as2_event_history"));assertEquals(0,archive.status(time.get()).scanned());
    }
    @Test void liveUpdateRestoresHotButHistoricalRepairStaysCold() throws Exception {
        var old=event("update",100,"RECEIVED");batch();String expected=new As2EventIndexMapper(source).current("update");
        var metadata=new As2Runtime.MessageMetadata(List.of("850"),List.of("ORDER_update"));
        assertTrue(index.indexHistorical(old,metadata,expected));assertEquals(0,count("edi_as2_event_index"));
        var newer=new As2Runtime.Event(old.id(),old.partnerCode(),old.direction(),old.messageId(),"DUPLICATE_RECEIVED",Instant.ofEpochMilli(time.get()).toString(),"new state",old.payloadHash(),old.bytes());
        files.write("events/update.json",newer);index.index(newer,metadata);
        assertEquals(1,count("edi_as2_event_index"));assertEquals(0,count("edi_as2_event_history"));assertEquals(0,count("edi_as2_event_type_history"));
        assertFalse(index.indexHistorical(old,metadata,expected));assertEquals("DUPLICATE_RECEIVED",events(ArchiveTier.ACTIVE,null,null,null).items().get(0).event().status());
    }
    @Test void historicalPortReimportDoesNotDuplicateArchivedSnapshot() throws Exception {
        String id=port("reimport",100,"SUCCESS","850");var before=logs.get("P","850","MAP","MAP",id);batch();logs.insert(before);
        assertEquals(0,count("edi_workflow_port_log"));assertEquals(1,count("edi_workflow_port_log_history"));assertEquals(before.artifactHash(),logs.get("P","850","MAP","MAP",id).artifactHash());
    }
    @Test void leaseOwnershipAndPolicyRevisionFenceOldWorkers() throws Exception {
        event("lease",100,"RECEIVED");assertTrue(archive.claim("first",time.get(),true));assertFalse(archive.claim("second",time.get(),true));
        time.addAndGet(120001);var second=new ArchiveMapper(source,time::get);assertTrue(second.claim("second",time.get(),true));
        assertThrows(IllegalStateException.class,()->archive.archive("first",time.get()));archive.finish("first",time.get(),new IArchiveRepository.Batch(999,999,999,0),"");assertTrue(second.status(time.get()).running());
        assertEquals(1,second.archive("second",time.get()).events());second.finish("second",time.get(),new IArchiveRepository.Batch(1,0,1,0),"");
        var p=second.status(time.get()).policy();second.save(new IArchiveRepository.Policy(true,90,20,60000,365,p.revision()));
        assertThrows(IArchiveRepository.PolicyConflict.class,()->second.save(p));assertTrue(second.status(time.get()).policy().enabled());
    }
    @Test void leaseExpiresBeforeCommitRollsBackTheWholeMove() throws Exception {
        event("timeout",100,"RECEIVED");assertTrue(archive.claim("first",time.get(),true));
        var observed=spy((JdbcTemplate)ReflectionTestUtils.getField(archive,"jdbc"));ReflectionTestUtils.setField(archive,"jdbc",observed);
        doAnswer(invocation->{Object result=invocation.callRealMethod();time.addAndGet(120001);return result;}).when(observed).update(startsWith("INSERT INTO edi_as2_event_history("),any(Object[].class));
        assertThrows(IllegalStateException.class,()->archive.archive("first",time.get()));
        assertEquals(1,count("edi_as2_event_index"));assertEquals(0,count("edi_as2_event_history"));assertTrue(archive.claim("second",time.get(),true));
    }
    @Test void historyCursorCannotBeReplayedInActiveScope() throws Exception {
        event("one",100,"RECEIVED");event("two",101,"RECEIVED");batch();var first=events(ArchiveTier.HISTORY,null,null,null);assertTrue(first.hasMore());
        assertThrows(IllegalArgumentException.class,()->events(ArchiveTier.ACTIVE,first.nextCursor(),first.since(),first.until()));
        var next=events(ArchiveTier.HISTORY,first.nextCursor(),first.since(),first.until());assertNotEquals(first.items().get(0).event().id(),next.items().get(0).event().id());
    }
    @Test void cleanupPreviewPreservesSqlReferenceAndActualFile() throws Exception {
        String id=port("retention",400,"SUCCESS","850");var original=logs.get("P","850","MAP","MAP",id);batch();
        var candidates=archive.preview(old(365),20);assertEquals(1,candidates.size());assertTrue(candidates.get(0).sqlReferenced());assertNotNull(logs.get("P","850","MAP","MAP",id));assertTrue(Files.exists(payloads.path(original.artifactHash())));
    }
    @Test void disabledPolicyPreventsAutomaticClaimButAllowsManualOneBatch(){assertFalse(archive.claim("auto",time.get(),false));assertTrue(archive.claim("manual",time.get(),true));}
    @Test void activityAnalysisStillIncludesArchivedEvidence() throws Exception {
        event("analysis",100,"RECEIVED");batch();
        var scope=new IActivityEvidenceRepository.Scope("P",old(101),old(99),"850","ORDER_analysis",1,20);
        var report=new ActivityEvidenceMapper(source).activity(scope);
        assertEquals(1,report.total());assertEquals(1,report.incoming());assertEquals(1,report.eventDocuments().size());
    }
    @Test void committedEarlierRowsSurviveLaterFailureAndResumeWithoutDuplication() throws Exception {
        event("first",102,"RECEIVED");event("later",100,"RECEIVED");
        jdbc.execute("ALTER TABLE edi_as2_event_type_history ADD CONSTRAINT fail_later CHECK(event_id <> 'later')");
        assertTrue(archive.claim("one",time.get(),true));assertThrows(DataAccessException.class,()->archive.archive("one",time.get()));
        assertEquals(1,count("edi_as2_event_history"));assertEquals(1,count("edi_as2_event_index"));assertEquals(1,archive.status(time.get()).events());
        archive.finish("one",time.get(),new IArchiveRepository.Batch(0,0,0,0),"failure");
        jdbc.execute("ALTER TABLE edi_as2_event_type_history DROP CONSTRAINT fail_later");assertEquals(1,batch().events());assertEquals(2,count("edi_as2_event_history"));
    }
    @Test void crossTierExecutionReferenceStillMatchesWithoutCrossPartnerLeak() throws Exception {
        String archived=port("parent",100,"SUCCESS","850");batch();
        String active=port("child",1,"SUCCESS","850");logs.linkExecutions("P","850","child","parent");
        var result=logs.cursorPage(new IWorkflowPortLogRepository.CursorQuery("P","850","MAP","MAP","OUTPUT","ORDER_parent",null,old(2),time.get(),20,ArchiveTier.ACTIVE));
        assertEquals(active,result.items().get(0).id());
        assertNull(logs.get("OTHER","850","MAP","MAP",archived));
    }
}
