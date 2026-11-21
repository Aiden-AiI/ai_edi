package com.yt.ai.workflow;

import com.yt.ai.domain.workflow.adapter.repository.*;
import com.yt.ai.infrastructure.adapter.repository.WorkflowPortLogRepository;
import com.yt.ai.infrastructure.dao.WorkflowPortLogMapper;
import com.yt.ai.infrastructure.storage.WorkflowPayloadFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkflowStorageScaleTest {
    @TempDir Path root; WorkflowPortArchive archive;IWorkflowPortLogRepository logs;WorkflowPayloadFiles files;JdbcTemplate jdbc;
    @BeforeEach void setup(){
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        logs=new WorkflowPortLogRepository(new WorkflowPortLogMapper(source,true));jdbc=new JdbcTemplate(source);
        archive=new WorkflowPortArchive(logs,mock(IWorkflowRepository.class));files=new WorkflowPayloadFiles(root);archive.attachPayloads(files);
    }
    @Test void repeatedPortOriginalsShareOneFileAndReturnBoundedPreviews() throws Exception {
        String body="<xml>"+"内容".repeat(40000)+"</xml>";
        var c=archive.context("P","850","run","ORDER_1");
        archive.capture(c,"MAP","OUTPUT","one","XML","SUCCESS",body,"");
        archive.capture(c,"X12","INPUT","two","XML","RECEIVED",body,"");
        var first=logs.page("P","850","MAP","MAP","OUTPUT","",1,20).items().get(0);
        var raw=logs.get("P","850","MAP","MAP",first.id());
        assertNotNull(raw.artifactHash());assertNull(raw.base64());assertTrue(raw.body().getBytes(StandardCharsets.UTF_8).length<=65539);
        try(var in=files.open(raw.artifactHash())){assertArrayEquals(body.getBytes(StandardCharsets.UTF_8),in.readAllBytes());}
        try(var paths=Files.walk(root)){assertEquals(1,paths.filter(p->p.toString().endsWith(".bin")).count());}
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM edi_workflow_port_log WHERE payload_base64 IS NOT NULL",Integer.class));
        var downloads=new WorkflowPayloadDownloads();String url=downloads.issue(raw.artifactHash(),"original.xml",first.bytes());String token=url.substring(url.lastIndexOf('/')+1);
        assertEquals(raw.artifactHash(),downloads.consume(token).hash());assertThrows(NoSuchElementException.class,()->downloads.consume(token));
    }
    @Test void migrationVerifiesBytesAndRetainsLegacyOriginalWhenFileWriteFails() throws Exception {
        var legacy=new WorkflowPortArchive(logs,mock(IWorkflowRepository.class));
        legacy.capture(legacy.context("P","850","run","PO"),"MAP","OUTPUT","one","XML","SUCCESS","<saved/>","");
        var row=logs.page("P","850","MAP","MAP","OUTPUT","",1,20).items().get(0);String original=logs.get("P","850","MAP","MAP",row.id()).base64();
        var failure=mock(WorkflowPayloadFiles.class);when(failure.put(any())).thenThrow(new IOException("offline"));
        assertThrows(IOException.class,()->new WorkflowPayloadMigration(logs,failure).batch("",1));
        assertEquals(original,logs.get("P","850","MAP","MAP",row.id()).base64());
        var migrated=new WorkflowPayloadMigration(logs,files).batch("",1);assertEquals(1,migrated.migrated());
        var result=logs.get("P","850","MAP","MAP",row.id());assertNull(result.base64());assertNotNull(result.artifactHash());assertEquals("<saved/>",result.body());
        assertEquals(0,new WorkflowPayloadMigration(logs,files).batch("",1).migrated());
    }
    @Test void cursorScopesNodeDateAndLiteralReferencesWithoutPayloadSearch() {
        long now=System.currentTimeMillis();
        for(int i=0;i<5;i++)archive.historical("P","850","MAP","OUTPUT","run"+i,"ORDER_"+i,"item","XML","SUCCESS",now,"<secret keyword/>","");
        archive.historical("OTHER","850","MAP","OUTPUT","run","ORDER_9","item","XML","SUCCESS",now,"<foreign/>","");
        var q=new IWorkflowPortLogRepository.CursorQuery("P","850","MAP","MAP","OUTPUT","ORDER_",null,now-1000,now+1000,2);
        var first=logs.cursorPage(q);assertEquals(2,first.items().size());assertTrue(first.hasMore());
        var second=logs.cursorPage(new IWorkflowPortLogRepository.CursorQuery("P","850","MAP","MAP","OUTPUT","ORDER_",first.nextCursor(),now-1000,now+1000,2));
        assertEquals(2,second.items().size());assertNotEquals(first.items().get(0).id(),second.items().get(0).id());
        assertEquals(0,logs.cursorPage(new IWorkflowPortLogRepository.CursorQuery("P","850","MAP","MAP","OUTPUT","secret",null,now-1000,now+1000,20)).items().size());
        assertThrows(IllegalArgumentException.class,()->logs.cursorPage(new IWorkflowPortLogRepository.CursorQuery("OTHER","850","MAP","MAP","OUTPUT","ORDER_",first.nextCursor(),now-1000,now+1000,2)));
    }
    @Test void completedHistoryCheckpointSurvivesNewRepositoryInstance(){logs.historyComplete("P","850",true);assertTrue(logs.historyComplete("P","850"));assertFalse(logs.historyComplete("OTHER","850"));}
    @Test void corruptSharedOriginalIsRejectedBeforeDiscardingLegacyData() throws Exception {
        byte[] bytes="original".getBytes(StandardCharsets.UTF_8);String hash=files.put(bytes);
        Files.writeString(files.path(hash),"corrupted");
        assertThrows(IOException.class,()->files.put(bytes));
        assertThrows(IOException.class,()->files.verify(hash,bytes.length));
    }
    @Test void conflictingExistingPointerRollsBackLegacyRemoval() throws Exception {
        var legacy=new WorkflowPortArchive(logs,mock(IWorkflowRepository.class));
        legacy.capture(legacy.context("P","850","run","PO"),"MAP","OUTPUT","one","XML","SUCCESS","<saved/>","");
        var row=logs.page("P","850","MAP","MAP","OUTPUT","",1,20).items().get(0);
        String original=logs.get("P","850","MAP","MAP",row.id()).base64();
        jdbc.update("INSERT INTO edi_workflow_port_payload(log_id,payload_hash) VALUES(?,?)",row.id(),"a".repeat(64));
        assertThrows(IllegalStateException.class,()->new WorkflowPayloadMigration(logs,files).batch("",1));
        assertEquals(original,logs.get("P","850","MAP","MAP",row.id()).base64());
    }
    @Test void downloadReturnsExactBytesAndCannotReuseCapability() throws Exception {
        byte[] bytes=new byte[]{0,(byte)0xff,65,13,10};String hash=files.put(bytes);
        var downloads=new WorkflowPayloadDownloads();String url=downloads.issue(hash,"original.x12",bytes.length);
        var mvc=MockMvcBuilders.standaloneSetup(new WorkflowPayloadDownloadController(downloads,files)).build();
        mvc.perform(MockMvcRequestBuilders.get(url))
            .andExpect(MockMvcResultMatchers.status().isOk())
            .andExpect(MockMvcResultMatchers.content().bytes(bytes))
            .andExpect(MockMvcResultMatchers.header().string("X-Content-SHA256",hash));
        mvc.perform(MockMvcRequestBuilders.get(url)).andExpect(MockMvcResultMatchers.status().isNotFound());
    }
}
