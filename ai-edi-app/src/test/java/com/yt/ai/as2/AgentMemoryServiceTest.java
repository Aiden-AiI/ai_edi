package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.runtime.*;
import com.yt.ai.domain.ai.model.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class AgentMemoryServiceTest {
    @TempDir Path directory;
    final ObjectMapper json=new ObjectMapper();
    AiEvidenceRepository store;AgentMemoryService memory;JdbcTemplate jdbc;
    final Clock clock=Clock.fixed(Instant.parse("2026-10-12T01:00:00Z"),ZoneOffset.UTC);
    @BeforeEach void setup() {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        var db=PersistenceTestSupport.orderDatabase(source,json);store=PersistenceTestSupport.evidence(source,json,db,directory.toString());memory=new AgentMemoryService(store,clock);
        jdbc=new JdbcTemplate(source);
    }
    @AfterEach void close() { store.close(); }
    AgentMemoryService.Save save(String scope,String key,int revision,String text) { return new AgentMemoryService.Save(revision,scope,key,List.of(IntentType.ORDER_DIAGNOSE),text,"docs/agent-runtime.md",24,true); }
    @Test void curatedMemoryRequiresConfirmationAndOptimisticVersion() {
        assertThrows(IllegalArgumentException.class,()->memory.save(new AgentMemoryService.Save(0,"GLOBAL","x",List.of(IntentType.ORDER_QUERY),"说明","source",24,false)));
        var first=memory.save(save("GLOBAL","evidence-policy",0,"HTTP成功不能证明OMS成功"));assertEquals(1,first.revision());
        assertEquals(2,memory.save(save("GLOBAL","evidence-policy",1,"没有日志不代表同步成功")).revision());
        assertThrows(IllegalStateException.class,()->memory.save(save("GLOBAL","evidence-policy",1,"过时版本")));
        assertThrows(IllegalStateException.class,()->memory.delete("GLOBAL","evidence-policy",1));
        assertTrue(memory.delete("GLOBAL","evidence-policy",2));assertTrue(memory.list("GLOBAL").isEmpty());
    }
    @Test void expiredMemoryIsDeletedAndNoLongerRetrieved() {
        memory.save(save("GLOBAL","old",0,"旧事实"));
        var later=new AgentMemoryService(store,Clock.offset(clock,Duration.ofHours(25)));
        assertTrue(later.list("GLOBAL").isEmpty());
        assertEquals(1,later.save(save("GLOBAL","old",0,"重新核验事实")).revision());
    }
    @Test void retrievalUsesActualIntentPartnerInsteadOfOtherPartnerMemory() throws Exception {
        memory.save(save("GLOBAL","global",0,"共享指南"));memory.save(save("PARTNER:A","a",0,"A专属说明"));memory.save(save("PARTNER:B","b",0,"B专属说明"));
        var goal=new IntentDecision.Goal("g1",IntentType.ORDER_DIAGNOSE,List.of(),json.readTree("{\"partnerScope\":{\"mode\":\"EXPLICIT\",\"partnerCode\":\"B\"}}"),List.of(),List.of(),List.of(),"READY");
        var decision=new IntentDecision(1,"LLM",DialogueAct.NEW_TASK,List.of(goal),IntentDecision.Route.EXECUTE,List.of("search_order"),"ACCEPTED_GOALS","test",1);
        var retrieved=memory.retrieve(decision);assertEquals(2,retrieved.size());assertTrue(retrieved.stream().anyMatch(e->e.scope().equals("PARTNER:B")));
        assertFalse(retrieved.stream().anyMatch(e->e.scope().equals("PARTNER:A")));
    }
    @Test void capacityAndRetrievalBudgetsAreBounded() throws Exception {
        for(int i=0;i<50;i++) memory.save(save("GLOBAL","item"+i,0,"事实"+i));
        assertThrows(IllegalStateException.class,()->memory.save(save("GLOBAL","extra",0,"超出限额")));
        var goal=new IntentDecision.Goal("g1",IntentType.ORDER_DIAGNOSE,List.of(),json.createObjectNode(),List.of(),List.of(),List.of(),"READY");
        var decision=new IntentDecision(1,"LLM",DialogueAct.NEW_TASK,List.of(goal),IntentDecision.Route.EXECUTE,List.of("search_order"),"ACCEPTED_GOALS","test",1);
        assertTrue(memory.retrieve(decision).size()<=6);
    }
    @Test void credentialsAndUnscopedNamesCannotBecomeMemory() {
        assertThrows(IllegalArgumentException.class,()->memory.save(save("GLOBAL","secret",0,"password=private-value")));
        assertThrows(IllegalArgumentException.class,()->memory.save(save("tenant-other","x",0,"说明")));
        assertThrows(IllegalArgumentException.class,()->memory.save(save("GLOBAL","credential-url",0,"https://user:private@example.com/api")));
        assertThrows(IllegalArgumentException.class,()->memory.save(save("GLOBAL","embedded-url",0,"接口说明 https://user:private@example.com/api 请核对")));
        assertTrue(memory.list("GLOBAL").isEmpty());
    }
    @Test void separateInstancesCannotBothCreateTheFiftiethMemory() throws Exception {
        for(int i=0;i<49;i++) memory.save(save("GLOBAL","item"+i,0,"事实"+i));
        var other=new AgentMemoryService(store,clock);
        var barrier=new CyclicBarrier(2);var pool=Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> first=()->attemptCreate(memory,save("GLOBAL","last-a",0,"第一条"),barrier);
            Callable<Boolean> second=()->attemptCreate(other,save("GLOBAL","last-b",0,"第二条"),barrier);
            int accepted=0;
            for(var result:pool.invokeAll(List.of(first,second))) if(result.get(5,TimeUnit.SECONDS)) accepted++;
            assertEquals(1,accepted);
            assertEquals(50,memory.list("GLOBAL").size());
        } finally { pool.shutdownNow(); }
    }
    @Test void concurrentFirstCreateForSameKeyCannotOverwriteWinner() throws Exception {
        var other=new AgentMemoryService(store,clock);
        var barrier=new CyclicBarrier(2);var pool=Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> first=()->attemptCreate(memory,save("PARTNER:A","policy",0,"第一版本"),barrier);
            Callable<Boolean> second=()->attemptCreate(other,save("PARTNER:A","policy",0,"第二版本"),barrier);
            int accepted=0;
            for(var result:pool.invokeAll(List.of(first,second))) if(result.get(5,TimeUnit.SECONDS)) accepted++;
            assertEquals(1,accepted);
            assertEquals(1,memory.list("PARTNER:A").size());
            assertTrue(Set.of("第一版本","第二版本").contains(memory.list("PARTNER:A").get(0).content()));
        } finally { pool.shutdownNow(); }
    }
    boolean attemptCreate(AgentMemoryService service,AgentMemoryService.Save entry,CyclicBarrier barrier) throws Exception {
        barrier.await(5,TimeUnit.SECONDS);
        try { service.save(entry);return true; }
        catch(IllegalStateException rejected) {
            assertTrue(rejected.getMessage().contains("最多50条") || rejected.getMessage().contains("版本已变化")
                    || rejected.getMessage().contains("总量已达上限"));
            return false;
        }
    }
    @Test void scheduledSweepReachesExpiredMemoriesAcrossScopesInBoundedPages() {
        for(int scope=0;scope<3;scope++) for(int i=0;i<40;i++)
            memory.save(new AgentMemoryService.Save(0,"PARTNER:P"+scope,"old-"+i,List.of(IntentType.ORDER_DIAGNOSE),
                    "过期事实"+i,"docs/agent-runtime.md",1,true));
        memory.save(save("GLOBAL","active",0,"有效事实"));
        store.put("AGENT_MEMORY","malformed","memory:"+"0".repeat(32),Map.of("unexpected","shape"));
        var later=new AgentMemoryService(store,Clock.offset(clock,Duration.ofHours(2)));
        assertEquals(122,jdbc.queryForObject("SELECT COUNT(*) FROM edi_ai_record WHERE kind='AGENT_MEMORY'",Integer.class));
        later.sweep();
        int afterFirst=jdbc.queryForObject("SELECT COUNT(*) FROM edi_ai_record WHERE kind='AGENT_MEMORY'",Integer.class);
        assertTrue(afterFirst>=22 && afterFirst<=23);
        later.sweep();
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM edi_ai_record WHERE kind='AGENT_MEMORY'",Integer.class));
        assertNotNull(store.get("AGENT_MEMORY","malformed",Object.class));
        assertEquals(1,later.list("GLOBAL").size());
        assertThrows(IllegalArgumentException.class,()->later.sweepBatch("",101));
    }
    @Test void deploymentWideMemoryLimitIsAtomicAcrossDifferentScopesAndUpdatesRemainAllowed() throws Exception {
        var other=new AgentMemoryService(store,clock);
        ReflectionTestUtils.setField(memory,"maxTotal",1);
        ReflectionTestUtils.setField(other,"maxTotal",1);
        var barrier=new CyclicBarrier(2);var pool=Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> first=()->attemptCreate(memory,save("PARTNER:A","one",0,"第一项"),barrier);
            Callable<Boolean> second=()->attemptCreate(other,save("PARTNER:B","two",0,"第二项"),barrier);
            int accepted=0;
            for(var result:pool.invokeAll(List.of(first,second))) if(result.get(5,TimeUnit.SECONDS)) accepted++;
            assertEquals(1,accepted);
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM edi_ai_record WHERE kind='AGENT_MEMORY'",Integer.class));
            String winner=memory.list("PARTNER:A").isEmpty()?"PARTNER:B":"PARTNER:A";
            String key=winner.equals("PARTNER:A")?"one":"two";
            assertEquals(2,memory.save(save(winner,key,1,"更新已有项")).revision());
        } finally { pool.shutdownNow(); }
    }
}
