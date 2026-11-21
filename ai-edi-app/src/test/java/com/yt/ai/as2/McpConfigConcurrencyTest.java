package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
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
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class McpConfigConcurrencyTest {
    @TempDir Path directory;
    final ObjectMapper json=new ObjectMapper();
    AiEvidenceRepository store;
    ExternalMcpService first,second;
    @BeforeEach void setup() {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        store=PersistenceTestSupport.evidence(source,json,PersistenceTestSupport.orderDatabase(source,json),directory.toString());
        var vault=new AiSecretVault("long-test-keystore-password");
        first=new ExternalMcpService(store,vault,json);
        second=new ExternalMcpService(store,vault,json);
    }
    @AfterEach void close() { store.close(); }
    ExternalMcpService.Config config(String id,int revision,String name) {
        return new ExternalMcpService.Config(id,revision,name,false,"https://mcp.example.test/api","2025-06-18","NONE","",List.of());
    }
    int race(Callable<?> left,Callable<?> right) throws Exception {
        var barrier=new CyclicBarrier(2);
        var pool=Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> one=()->{barrier.await(5,TimeUnit.SECONDS);return accepted(left);};
            Callable<Boolean> two=()->{barrier.await(5,TimeUnit.SECONDS);return accepted(right);};
            int winners=0;
            for(var result:pool.invokeAll(List.of(one,two))) if(result.get(10,TimeUnit.SECONDS)) winners++;
            return winners;
        } finally { pool.shutdownNow(); }
    }
    boolean accepted(Callable<?> action) throws Exception {
        try { action.call();return true; }
        catch(IllegalStateException | IllegalArgumentException conflict) { return false; }
    }
    @Test void firstCreateAndRevisionUpdatesHaveOneWinnerAcrossInstances() throws Exception {
        assertEquals(1,race(()->first.save(config("shared",0,"First")),()->second.save(config("shared",0,"Second"))));
        var saved=store.get("MCP_SERVER","shared",ExternalMcpService.Config.class);
        assertEquals(1,saved.revision());
        assertNotNull(store.get("MCP_CATALOG","catalog:shared",ExternalMcpService.Catalog.class));
        assertEquals(1,race(()->first.save(config("shared",1,"Third")),()->second.save(config("shared",1,"Fourth"))));
        assertEquals(2,store.get("MCP_SERVER","shared",ExternalMcpService.Config.class).revision());
    }
    @Test void twoConcurrentCreationsCannotExceedEightConnections() throws Exception {
        for(int index=0;index<7;index++) first.save(config("existing"+index,0,"Existing"+index));
        assertEquals(1,race(()->first.save(config("new-a",0,"A")),()->second.save(config("new-b",0,"B"))));
        assertEquals(8,store.list("MCP_SERVER",null,ExternalMcpService.Config.class).size());
    }
}
