package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.as2.adapter.repository.IAs2ExchangeRepository;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository;
import com.yt.ai.infrastructure.adapter.repository.EventIndexRepository;
import com.yt.ai.infrastructure.dao.As2EventIndexMapper;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class As2ScaleStorageTest {
    @TempDir Path root;
    ObjectMapper json=new ObjectMapper();As2FileStore files;As2EventIndex index;
    DataSource source;IEventIndexRepository repository;
    @BeforeEach void setup(){
        files=new As2FileStore(root,json);source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        PersistenceTestSupport.orderDatabase(source,json);repository=new EventIndexRepository(new As2EventIndexMapper(source));index=new As2EventIndex(repository,json,files);index.repair();
    }
    @AfterEach void close(){index.close();}
    As2Runtime.Event event(String id,String partner,long time,String status){return new As2Runtime.Event(id,partner,"IN","MSG_"+id,status,Instant.ofEpochMilli(time).toString(),"detail","hash",1);}
    void save(As2Runtime.Event event) throws Exception {
        var metadata=new As2Runtime.MessageMetadata(List.of("850"),List.of("ORDER_"+event.id()));
        files.write("metadata/"+event.id()+".json",metadata);files.write("events/"+event.id()+".json",event);index.index(event,metadata);
    }
    @Test void restartUsesCheckpointWithoutReadingCompletedEventFiles() throws Exception {
        save(event("saved","P",1000,"RECEIVED"));
        Files.writeString(files.pathForRead("events/saved.json"),"corrupt but not needed for a metadata list");
        var observed=spy(new As2FileStore(root,json));
        try(var restarted=new As2EventIndex(repository,json,observed)){
            assertTrue(restarted.complete());restarted.repair();
            assertEquals(1,restarted.cursorPage(query("P",null,null,0L,2000L,20)).items().size());
            verify(observed,never()).files("events");verify(observed,never()).read(eq("events/saved.json"),any());
        }
    }
    @Test void unfinishedProjectionIsReplayedAfterRestartWithoutHistoricalScan() throws Exception {
        save(event("changed","P",1000,"RECEIVED"));
        files.write("events/changed.json",event("changed","P",1001,"DUPLICATE_RECEIVED"));
        var observed=spy(new As2FileStore(root,json));
        try(var restarted=new As2EventIndex(repository,json,observed)){
            assertFalse(restarted.complete());restarted.repair();assertTrue(restarted.complete());
            assertEquals("DUPLICATE_RECEIVED",restarted.cursorPage(query("P",null,null,0L,2000L,20)).items().get(0).event().status());
            verify(observed,never()).files("events");
            try(var pending=files.files("index-pending")){assertEquals(0,pending.count());}
        }
    }
    private IEventIndexRepository.CursorQuery query(String partner,String search,String cursor,Long since,Long until,int size){return new IEventIndexRepository.CursorQuery(partner,"IN","850",search,null,cursor,since,until,size);}
    @Test void cursorHasStableTiesLiteralPrefixAndFilterScope() throws Exception {
        for(int i=0;i<7;i++)save(event("event-"+i,"P",1000,"RECEIVED"));
        save(event("foreign","OTHER",1000,"RECEIVED"));
        var page=index.cursorPage(query("P","ORDER_",null,0L,2000L,2));
        assertTrue(page.hasMore());var ids=new HashSet<String>();
        while(true){for(var item:page.items())assertTrue(ids.add(item.event().id()));if(!page.hasMore())break;page=index.cursorPage(query("P","ORDER_",page.nextCursor(),0L,2000L,2));}
        assertEquals(7,ids.size());
        var first=index.cursorPage(query("P",null,null,0L,2000L,2));
        assertThrows(IllegalArgumentException.class,()->index.cursorPage(query("OTHER",null,first.nextCursor(),0L,2000L,2)));
        assertThrows(IllegalArgumentException.class,()->index.cursorPage(query("P",null,null,0L,32L*86400000,2)));
        assertEquals(0,index.cursorPage(query("P","ORDER%",null,0L,2000L,20)).items().size());
    }
    @Test void flatArchivesAndNewHashedPathsBothRemainReadable() throws Exception {
        Files.createDirectories(root.resolve("inbox"));
        var old=new As2Runtime.StoredPayload("old","h",new byte[]{1,2,3},true,true);
        Files.write(root.resolve("inbox/old.json"),json.writeValueAsBytes(old));
        assertArrayEquals(old.payload(),files.read("inbox/old.json",As2Runtime.StoredPayload.class).payload());
        files.write("inbox/new.json",old);
        assertTrue(files.pathForRead("inbox/new.json").toString().contains(".v2"));
        assertArrayEquals(old.payload(),files.read("inbox/new.json",As2Runtime.StoredPayload.class).payload());
        assertFalse(json.readTree(Files.readAllBytes(files.pathForRead("inbox/new.json"))).has("payload"));
        files.write("exchanges/outbound/reply.json",new IAs2ExchangeRepository.Outbound("reply","P",null,null,"now",old.payload()));
        try(var paths=Files.walk(root.resolve("port-payloads"))){assertEquals(1,paths.filter(p->p.toString().endsWith(".bin")).count());}
        for(String category:List.of("order850/maps","order850/requests","order850/responses")) {
            files.write(category+"/saved.json",Map.of("saved","original"));
            assertTrue(files.pathForRead(category+"/saved.json").toString().contains(".v2"));
            assertEquals("original",files.read(category+"/saved.json",Map.class).get("saved"));
        }
    }
}
