package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.intent.IntentRecognitionService;
import com.yt.ai.as2.runtime.AgentModelPolicyService;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AgentSettingsConcurrencyTest {
    @TempDir Path directory;
    AiEvidenceRepository store;
    final ObjectMapper json=new ObjectMapper();
    @BeforeEach void setup() {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        store=PersistenceTestSupport.evidence(source,json,PersistenceTestSupport.orderDatabase(source,json),directory.toString());
    }
    @AfterEach void close() { store.close(); }
    AiEvidenceRepository withSimultaneousReads() {
        var barrier=new CyclicBarrier(2);var delayed=spy(store);
        doAnswer(call->{
            Object current=call.callRealMethod();
            barrier.await(5,TimeUnit.SECONDS);
            return current;
        }).when(delayed).get(anyString(),anyString(),any(Class.class));
        return delayed;
    }
    int race(Callable<Boolean> first,Callable<Boolean> second) throws Exception {
        var pool=Executors.newFixedThreadPool(2);
        try {
            int accepted=0;
            for(var result:pool.invokeAll(List.of(first,second))) if(result.get(5,TimeUnit.SECONDS)) accepted++;
            return accepted;
        } finally { pool.shutdownNow(); }
    }
    boolean save(Callable<?> action) throws Exception {
        try { action.call();return true; }
        catch(IllegalStateException conflict) {
            assertTrue(conflict.getMessage().contains("变化"));
            return false;
        }
    }
    @Test void runtimeSettingsFirstCreateHasOneWinnerAcrossInstances() throws Exception {
        var delayed=withSimultaneousReads();var model=mock(AiModelService.class);
        var first=new AgentRuntimeService(delayed,model,json);var second=new AgentRuntimeService(delayed,model,json);
        try {
            assertEquals(1,race(()->save(()->first.save(new AgentRuntimeService.Config(0,4,4,60000))),
                    ()->save(()->second.save(new AgentRuntimeService.Config(0,6,6,90000)))));
            assertEquals(1,store.get("AGENT_SETTINGS","react",AgentRuntimeService.Config.class).revision());
        } finally { first.stop();second.stop(); }
    }
    @Test void intentSettingsFirstCreateHasOneWinnerAcrossInstances() throws Exception {
        var delayed=withSimultaneousReads();var model=mock(AiModelService.class);
        var first=new IntentRecognitionService(delayed,model,json);var second=new IntentRecognitionService(delayed,model,json);
        assertEquals(1,race(()->save(()->first.save(new IntentRecognitionService.Settings(0,IntentRecognitionService.Mode.OFF,3000))),
                ()->save(()->second.save(new IntentRecognitionService.Settings(0,IntentRecognitionService.Mode.ENFORCE,4000)))));
        assertEquals(1,new IntentRecognitionService(store,model,json).settings().revision());
    }
    @Test void modelPolicyFirstCreateAndUpdateUseDatabaseCas() throws Exception {
        var delayed=withSimultaneousReads();
        var first=new AgentModelPolicyService(delayed);var second=new AgentModelPolicyService(delayed);
        var a=new AgentModelPolicyService.Settings(0,Map.of("INTENT",new AgentModelPolicyService.Profile("small-a",8192,512)),List.of());
        var b=new AgentModelPolicyService.Settings(0,Map.of("INTENT",new AgentModelPolicyService.Profile("small-b",8192,512)),List.of());
        assertEquals(1,race(()->save(()->first.save(a)),()->save(()->second.save(b))));
        var committed=new AgentModelPolicyService(store).settings();
        assertEquals(1,committed.revision());
        var delayedUpdate=withSimultaneousReads();
        var third=new AgentModelPolicyService(delayedUpdate);var fourth=new AgentModelPolicyService(delayedUpdate);
        var c=new AgentModelPolicyService.Settings(1,Map.of("ANSWER",new AgentModelPolicyService.Profile("answer-a",8192,512)),List.of());
        var d=new AgentModelPolicyService.Settings(1,Map.of("ANSWER",new AgentModelPolicyService.Profile("answer-b",8192,512)),List.of());
        assertEquals(1,race(()->save(()->third.save(c)),()->save(()->fourth.save(d))));
        assertEquals(2,new AgentModelPolicyService(store).settings().revision());
    }
    @Test void settingsProfilesPreserveInsertionOrderForStableCas() throws Exception {
        // Map.copyOf(MapN) 的迭代顺序随 JVM 进程随机，会导致保存时 CAS 重序列化 old
        // 与库中 document_json 字节不一致而误报“并发变化”。这里验证 profiles 保序且 JSON 稳定。
        var ordered = new LinkedHashMap<String, AgentModelPolicyService.Profile>();
        for (String phase : List.of("DEFAULT","INTENT","EXECUTION_SIMPLE","EXECUTION_COMPLEX","ANSWER","MAPPING","ACTIVITY","INCIDENT"))
            ordered.put(phase, new AgentModelPolicyService.Profile("m", 65536, 8192, "p"));
        var settings = new AgentModelPolicyService.Settings(1, ordered, List.of());
        // 迭代顺序必须与插入顺序一致（而不是随机）
        assertEquals(List.of("DEFAULT","INTENT","EXECUTION_SIMPLE","EXECUTION_COMPLEX","ANSWER","MAPPING","ACTIVITY","INCIDENT"),
                List.copyOf(settings.profiles().keySet()));
        // 序列化→反序列化→再序列化必须字节一致，CAS 才不会误判
        String once = json.writeValueAsString(settings);
        var reloaded = json.readValue(once, AgentModelPolicyService.Settings.class);
        String twice = json.writeValueAsString(reloaded);
        assertEquals(once, twice);
    }
}
