package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.runtime.AgentDispatchService;
import com.yt.ai.as2.runtime.AgentResumeService;
import com.yt.ai.as2.runtime.AgentRetentionService;
import com.yt.ai.domain.ai.model.AgentTaskCheckpoint;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentCapacityRetentionTest {
    @TempDir Path directory;
    final ObjectMapper json=new ObjectMapper();
    AiEvidenceRepository store;
    AgentRetentionService retention;
    JdbcTemplate jdbc;
    @BeforeEach void setup() throws Exception {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        store=PersistenceTestSupport.evidence(source,json,PersistenceTestSupport.orderDatabase(source,json),directory.toString());
        jdbc=new JdbcTemplate(source);
        retention=new AgentRetentionService(store);
    }
    @AfterEach void close() { store.close(); }
    EdiAgentService.Message task(String id,String status) {
        var task=new EdiAgentService.Message(id,"conversation-"+id,"assistant","task",status,"",List.of(),Instant.now().toString());
        store.put("MESSAGE",id,task.conversationId(),task);
        return task;
    }
    void old(String id) { jdbc.update("UPDATE edi_ai_record SET updated_at=? WHERE id=?",System.currentTimeMillis()-40*86400000L,id); }
    void dispatch(String id,String status) {
        var task=task(id,status.equals("DONE")?"COMPLETED":"QUEUED");
        store.put(AgentDispatchService.KIND,AgentDispatchService.key(id),task.conversationId(),new AgentDispatchService.Dispatch(1,id,task.conversationId(),"request","REQUEST",status));
        old(AgentDispatchService.key(id));
    }
    void checkpoint(String id,String status,long expiry) {
        var task=task(id,status);
        store.put("AGENT_CHECKPOINT","checkpoint:"+id,task.conversationId(),new AgentTaskCheckpoint(1,id,task.conversationId(),id,"","request",null,List.of(),"",0,expiry,List.of()));
        old("checkpoint:"+id);
    }
    void enable() { ReflectionTestUtils.setField(retention,"enabled",true); }

    @Test void twoSubmittersCannotOverbookLastSlotAndRejectedTransactionRollsBack() throws Exception {
        ReflectionTestUtils.setField(store,"maxPendingTasks",1);
        var pool=Executors.newFixedThreadPool(2);
        var barrier=new CyclicBarrier(2);
        try {
            Callable<Boolean> first=()->submit("one",barrier);
            Callable<Boolean> second=()->submit("two",barrier);
            int accepted=0;
            for(var future:pool.invokeAll(List.of(first,second))) if(future.get(5,TimeUnit.SECONDS)) accepted++;
            assertEquals(1,accepted);
            assertEquals(1,store.readyAgentDispatches("",50).size());
            assertEquals(1,store.list("MESSAGE",null,EdiAgentService.Message.class).size());
        } finally { pool.shutdownNow(); }
    }
    boolean submit(String id,CyclicBarrier barrier) throws Exception {
        barrier.await(5,TimeUnit.SECONDS);
        try {
            store.transaction(()-> { var task=task(id,"QUEUED"); new AgentDispatchService(store).save(task,"request","REQUEST"); return null; });
            return true;
        } catch(IllegalStateException full) { assertTrue(full.getMessage().startsWith("AGENT_QUEUE_FULL"));return false; }
    }
    @Test void rollbackDoesNotLeakSlotAndStartedWorkNoLongerCountsAsPending() {
        ReflectionTestUtils.setField(store,"maxPendingTasks",1);
        assertThrows(IllegalStateException.class,()->store.transaction(()-> {
            new AgentDispatchService(store).save(task("rollback","QUEUED"),"request","REQUEST"); throw new IllegalStateException("rollback");
        }));
        store.transaction(()->{new AgentDispatchService(store).save(task("first","QUEUED"),"request","REQUEST");return null;});
        assertThrows(IllegalStateException.class,()->store.transaction(()->{new AgentDispatchService(store).save(task("second","QUEUED"),"request","RESUME");return null;}));
        var first=new AgentDispatchService(store).get("first");
        assertTrue(store.replace(AgentDispatchService.KIND,AgentDispatchService.key("first"),first,new AgentDispatchService.Dispatch(1,"first",first.conversationId(),"request","REQUEST","STARTED")));
        store.transaction(()->{new AgentDispatchService(store).save(task("second","QUEUED"),"request","RESUME");return null;});
        assertNotNull(new AgentDispatchService(store).get("second"));
    }
    @Test void capacityMustBeCheckedInTransactionAndConfiguredWithinBounds() {
        assertThrows(IllegalStateException.class,store::reserveAgentDispatchCapacity);
        ReflectionTestUtils.setField(store,"maxPendingTasks",0);
        assertThrows(IllegalArgumentException.class,()->store.transaction(()->{store.reserveAgentDispatchCapacity();return null;}));
    }
    @Test void previewNeverDeletesAndApplyRequiresExplicitEnablement() {
        dispatch("done","DONE");
        var result=retention.batch("AGENT_DISPATCH","",50,true);
        assertEquals(1,result.eligible()); assertEquals(0,result.deleted());
        assertThrows(IllegalStateException.class,()->retention.batch("AGENT_DISPATCH","",50,false));
        retention.sweep(); assertNotNull(new AgentDispatchService(store).get("done"));
        enable(); assertEquals(1,retention.batch("AGENT_DISPATCH","",50,false).deleted());
        assertNotNull(store.get("MESSAGE","done",EdiAgentService.Message.class));
    }
    @Test void keysetCleanupReachesBeyondFiftyWithoutDeletingFreshActiveOrForeignRecords() {
        for(int i=0;i<65;i++) dispatch(String.format("old-%03d",i),"DONE");
        dispatch("active","READY"); dispatch("fresh","DONE");
        var fresh=new AgentDispatchService(store).get("fresh");store.put(AgentDispatchService.KIND,AgentDispatchService.key("fresh"),fresh.conversationId(),fresh);
        dispatch("owner-running","DONE");task("owner-running","RUNNING");
        store.put("AI_MODEL_USAGE","usage","old-000",java.util.Map.of("tokens",20));
        store.put("AGENT_EVIDENCE","evidence:old-000:obs-1","old-000",java.util.Map.of("proof","keep"));
        enable();
        String cursor="";int removed=0;boolean more;
        do { var page=retention.batch("AGENT_DISPATCH",cursor,20,false);removed+=page.deleted();cursor=page.nextCursor();more=page.hasMore(); } while(more);
        assertEquals(65,removed);
        assertNotNull(new AgentDispatchService(store).get("active"));assertNotNull(new AgentDispatchService(store).get("fresh"));
        assertNotNull(new AgentDispatchService(store).get("owner-running"));
        assertNotNull(store.get("AI_MODEL_USAGE","usage",Object.class));assertNotNull(store.get("AGENT_EVIDENCE","evidence:old-000:obs-1",Object.class));
    }
    @Test void checkpointCleanupProtectsLiveActiveAndClaimedAncestors() {
        long now=System.currentTimeMillis();
        checkpoint("expired","ERROR",now-1000);checkpoint("live","ERROR",now+60000);
        checkpoint("active","RUNNING",now-1000);checkpoint("ancestor","ERROR",now-1000);
        store.put("AGENT_RESUME","resume:ancestor","conversation-ancestor",new AgentResumeService.Claim("ancestor","active",Instant.now().toString()));
        enable();var result=retention.batch("AGENT_CHECKPOINT","",50,false);
        assertEquals(List.of("checkpoint:expired"),result.eligibleIds());assertEquals(1,result.deleted());
        assertNotNull(store.get("AGENT_CHECKPOINT","checkpoint:ancestor",AgentTaskCheckpoint.class));
        assertNotNull(store.get("AGENT_CHECKPOINT","checkpoint:active",AgentTaskCheckpoint.class));
    }
    @Test void changedDocumentBetweenScanAndDeletionFailsCasAndIsPreserved() {
        dispatch("changed","DONE");enable();
        var spy=spy(store);
        doAnswer(call->{
            var dispatch=new AgentDispatchService(store).get("changed");
            store.put(AgentDispatchService.KIND,AgentDispatchService.key("changed"),dispatch.conversationId(),new AgentDispatchService.Dispatch(1,"changed",dispatch.conversationId(),"new","REQUEST","READY"));
            return call.callRealMethod();
        }).when(spy).lockStored(any(),anyLong());
        var service=new AgentRetentionService(spy);ReflectionTestUtils.setField(service,"enabled",true);
        assertEquals(0,service.batch("AGENT_DISPATCH","",50,false).deleted());
        assertEquals("READY",new AgentDispatchService(store).get("changed").status());
    }
    @Test void sameDocumentRefreshedAfterScanIsNotDeletedAsOld() {
        dispatch("refreshed","DONE");
        var spy=spy(store);
        doAnswer(call->{
            var d=new AgentDispatchService(store).get("refreshed");
            store.put(AgentDispatchService.KIND,AgentDispatchService.key("refreshed"),d.conversationId(),d);
            return call.callRealMethod();
        }).when(spy).lockStored(any(),anyLong());
        var service=new AgentRetentionService(spy);ReflectionTestUtils.setField(service,"enabled",true);
        assertEquals(0,service.batch("AGENT_DISPATCH","",50,false).deleted());
        assertNotNull(new AgentDispatchService(store).get("refreshed"));
    }
    @Test void unknownSchemaMissingOwnerAndUnsupportedKindFailClosed() {
        store.put("AGENT_DISPATCH","dispatch:missing","c",new AgentDispatchService.Dispatch(1,"missing","c","r","REQUEST","DONE"));old("dispatch:missing");
        dispatch("unknown","DONE");var d=new AgentDispatchService(store).get("unknown");
        store.put("AGENT_DISPATCH","dispatch:unknown",d.conversationId(),new AgentDispatchService.Dispatch(2,d.taskId(),d.conversationId(),d.requestId(),d.type(),d.status()));old("dispatch:unknown");
        enable();assertEquals(0,retention.batch("AGENT_DISPATCH","",50,false).deleted());
        assertThrows(IllegalArgumentException.class,()->retention.batch("AI_MODEL_USAGE","",50,false));
        assertThrows(IllegalArgumentException.class,()->retention.batch("AGENT_DISPATCH","",101,false));
    }
}
