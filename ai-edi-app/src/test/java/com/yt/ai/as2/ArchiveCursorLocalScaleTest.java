package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowPortLogRepository;
import com.yt.ai.infrastructure.dao.As2EventIndexMapper;
import com.yt.ai.infrastructure.dao.WorkflowPortLogMapper;
import com.yt.ai.types.paging.ArchiveCursor;
import com.yt.ai.types.paging.ArchiveTier;
import java.lang.reflect.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in, bounded local database probe. Does not connect to MySQL or configured storage. */
@EnabledIfSystemProperty(named="edi.scale.local",matches="true")
class ArchiveCursorLocalScaleTest {
    @Test void oneHundredThousandRowsPerListUseOnlyBoundedMetadataQueries() throws Exception {
        var database=new DriverManagerDataSource("jdbc:h2:mem:cursor-scale;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        var json=new ObjectMapper();PersistenceTestSupport.orderDatabase(database,json);
        var sql=new ArrayList<String>();DataSource observed=new AbstractDataSource(){
            @Override public Connection getConnection() throws SQLException {return observe(database.getConnection(),sql);}
            @Override public Connection getConnection(String name,String password) throws SQLException{return observe(database.getConnection(name,password),sql);}
        };
        var ports=new WorkflowPortLogMapper(observed,true);var events=new As2EventIndexMapper(observed);
        int rows=100000;long now=System.currentTimeMillis();long seedStart=System.nanoTime();
        try(var connection=database.getConnection()) {
            connection.setAutoCommit(false);
            try(var port=connection.prepareStatement("INSERT INTO edi_workflow_port_log(id,partner_code,workflow_code,node_id,port,side,execution_id,reference_value,format,status,event_time,revision,origin,detail,body_bytes,sha256) VALUES(?,'P','850','MAP','MAP','OUTPUT',?,?,'XML','SUCCESS',?,1,'LIVE','metadata',0,'hash')");
                var event=connection.prepareStatement("INSERT INTO edi_as2_event_index(id,partner_code,direction,message_id,payload_hash,status,event_time,doc_types,event_json) VALUES(?,'P','IN',?,'hash','RECEIVED',?,',850,',?)");
                var type=connection.prepareStatement("INSERT INTO edi_as2_event_type(event_id,partner_code,doc_type,event_time) VALUES(?,'P','850',?)")) {
                for(int i=0;i<rows;i++) {
                    String id=String.format("%064x",i);long time=now-i/3;
                    port.setString(1,id);port.setString(2,"run-"+i);port.setString(3,"ORDER_"+i);port.setLong(4,time);port.addBatch();
                    event.setString(1,id);event.setString(2,"MSG_"+i);event.setLong(3,time);event.setString(4,"{\"id\":\""+id+"\"}");event.addBatch();
                    type.setString(1,id);type.setLong(2,time);type.addBatch();
                    if((i+1)%1000==0){port.executeBatch();event.executeBatch();type.executeBatch();connection.commit();}
                }
            }
        }
        boolean withHistory=Boolean.getBoolean("edi.scale.history");
        if(withHistory) {
            var seed=new JdbcTemplate(database);
            seed.update("INSERT INTO edi_as2_event_history(id,partner_code,direction,message_id,payload_hash,status,event_time,doc_types,event_json,archived_at) SELECT CONCAT('a',SUBSTRING(id,2)),partner_code,direction,message_id,payload_hash,status,event_time-?,doc_types,REPLACE(event_json,id,CONCAT('a',SUBSTRING(id,2))),? FROM edi_as2_event_index",100L*86400000,now);
            seed.update("INSERT INTO edi_as2_event_type_history(event_id,partner_code,doc_type,event_time) SELECT CONCAT('a',SUBSTRING(event_id,2)),partner_code,doc_type,event_time-? FROM edi_as2_event_type",100L*86400000);
            seed.update("INSERT INTO edi_workflow_port_log_history(id,partner_code,workflow_code,node_id,port,side,execution_id,reference_value,format,status,event_time,revision,origin,detail,body_bytes,sha256,archived_at) SELECT CONCAT('a',SUBSTRING(id,2)),partner_code,workflow_code,node_id,port,side,execution_id,reference_value,format,status,event_time-?,revision,origin,detail,body_bytes,sha256,? FROM edi_workflow_port_log",100L*86400000,now);
        }
        long seedMs=(System.nanoTime()-seedStart)/1000000;sql.clear();
        var portTimes=new ArrayList<Double>();var eventTimes=new ArrayList<Double>();
        var coldPortTimes=new ArrayList<Double>();var coldEventTimes=new ArrayList<Double>();
        for(int i=0;i<35;i++) {
            long start=System.nanoTime();
            var first=ports.cursorPage(new IWorkflowPortLogRepository.CursorQuery("P","850","MAP","MAP","OUTPUT","",null,now-86400000,now,20));
            var next=ports.cursorPage(new IWorkflowPortLogRepository.CursorQuery("P","850","MAP","MAP","OUTPUT","",first.nextCursor(),now-86400000,now,20));
            assertEquals(20,next.items().size());assertTrue(first.hasMore());
            assertTrue(Collections.disjoint(first.items().stream().map(v->v.id()).toList(),next.items().stream().map(v->v.id()).toList()));
            if(i>=5)portTimes.add((System.nanoTime()-start)/1000000.0/2);
            start=System.nanoTime();
            var e=events.cursorPage(new IEventIndexRepository.CursorQuery("P","IN","850",null,null,null,now-86400000,now,20));
            var en=events.cursorPage(new IEventIndexRepository.CursorQuery("P","IN","850",null,null,e.nextCursor(),now-86400000,now,20));
            assertEquals(20,en.documents().size());assertTrue(e.hasMore());
            if(i>=5)eventTimes.add((System.nanoTime()-start)/1000000.0/2);
            if(withHistory) {
                long end=now-100L*86400000,startTime=end-86400000;
                start=System.nanoTime();
                var cold=ports.cursorPage(new IWorkflowPortLogRepository.CursorQuery("P","850","MAP","MAP","OUTPUT","",null,startTime,end,20,ArchiveTier.HISTORY));
                var coldNext=ports.cursorPage(new IWorkflowPortLogRepository.CursorQuery("P","850","MAP","MAP","OUTPUT","",cold.nextCursor(),startTime,end,20,ArchiveTier.HISTORY));
                assertEquals(20,coldNext.items().size());assertTrue(cold.items().get(0).id().startsWith("a"));
                if(i>=5)coldPortTimes.add((System.nanoTime()-start)/1000000.0/2);
                start=System.nanoTime();
                var ce=events.cursorPage(new IEventIndexRepository.CursorQuery("P","IN","850",null,null,null,startTime,end,20,ArchiveTier.HISTORY));
                var cen=events.cursorPage(new IEventIndexRepository.CursorQuery("P","IN","850",null,null,ce.nextCursor(),startTime,end,20,ArchiveTier.HISTORY));
                assertEquals(20,cen.documents().size());assertTrue(ce.documents().get(0).contains("\"id\":\"a"));
                if(i>=5)coldEventTimes.add((System.nanoTime()-start)/1000000.0/2);
            }
        }
        var search=ports.cursorPage(new IWorkflowPortLogRepository.CursorQuery("P","850","MAP","MAP","OUTPUT","ORDER_99999",null,now-86400000,now,20));
        assertEquals(1,search.items().size());
        var window=new ArchiveCursor(now-86400000,now,null,null);
        String middleId=String.format("%064x",rows/2);long middleTime=now-(rows/2)/3;
        String deepPort=window.next(middleTime,middleId,ArchiveCursor.scope("P","850","MAP","MAP","OUTPUT","",ArchiveTier.ACTIVE));
        String deepEvent=window.next(middleTime,middleId,ArchiveCursor.scope("P","IN","850","",null,ArchiveTier.ACTIVE));
        var deep=ports.cursorPage(new IWorkflowPortLogRepository.CursorQuery("P","850","MAP","MAP","OUTPUT","",deepPort,now-86400000,now,20));
        assertEquals(20,deep.items().size());
        assertTrue(deep.items().stream().allMatch(v->v.timestamp()<middleTime||v.timestamp()==middleTime&&v.id().compareTo(middleId)<0));
        assertEquals(20,events.cursorPage(new IEventIndexRepository.CursorQuery("P","IN","850",null,null,deepEvent,now-86400000,now,20)).documents().size());
        assertFalse(sql.isEmpty());
        for(String statement:sql) {
            String text=statement.toLowerCase(Locale.ROOT);
            assertFalse(text.contains("count("),statement);assertFalse(text.contains("offset"),statement);assertFalse(text.contains("body like"),statement);
            assertFalse(text.contains("payload_base64"),statement);assertTrue(text.contains("limit ?"),statement);
        }
        var result=new LinkedHashMap<String,Object>();result.put("database","H2 in-memory, warm cache");result.put("java",System.getProperty("java.version"));
        result.put("maxHeapMiB",Runtime.getRuntime().maxMemory()/1048576);result.put("rowsPerList",rows);result.put("seedMs",seedMs);result.put("pageSize",20);
        result.put("portPageMs",percentiles(portTimes));result.put("as2PageMs",percentiles(eventTimes));result.put("capturedListQueries",sql.size());
        result.put("historyRowsPerList",withHistory?rows:0);
        if(withHistory){result.put("historyPortPageMs",percentiles(coldPortTimes));result.put("historyAs2PageMs",percentiles(coldEventTimes));}
        result.put("checks",List.of("no COUNT","no OFFSET","no body search","no Base64 projection","stable first/second page","seek from middle of 100k rows","identifier prefix search"));
        result.put("limits","Local H2 metadata only; no NAS IO, MySQL plan, concurrent load, or production capacity conclusion.");
        Path output=Path.of(System.getProperty("edi.scale.report","target/archive-cursor-local.json"));Files.createDirectories(output.toAbsolutePath().getParent());
        json.writerWithDefaultPrettyPrinter().writeValue(output.toFile(),result);
        new JdbcTemplate(database).execute("SHUTDOWN");
    }
    private static Map<String,Double> percentiles(List<Double> values){values.sort(Double::compare);return Map.of("p50",values.get(values.size()/2),"p95",values.get((int)Math.ceil(values.size()*.95)-1));}
    private static Connection observe(Connection connection,List<String> sql) {
        return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class[]{Connection.class},(proxy,method,args)->{
            if(method.getName().equals("prepareStatement"))sql.add((String)args[0]);
            try{return method.invoke(connection,args);}catch(InvocationTargetException error){throw error.getCause();}
        });
    }
}
