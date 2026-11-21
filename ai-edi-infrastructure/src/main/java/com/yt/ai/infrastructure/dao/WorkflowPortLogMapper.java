package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.workflow.adapter.repository.IWorkflowPortLogRepository.*;
import com.yt.ai.types.paging.ArchiveCursor;
import com.yt.ai.types.paging.ArchiveTier;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** All port history SQL and database pagination belong to this mapper. */
public class WorkflowPortLogMapper {
    private static final String COLUMNS = "id,partner_code,workflow_code,node_id,port,side,execution_id,reference_value,format,status,event_time,revision,origin,detail,body_bytes,sha256,(body IS NOT NULL) AS raw_available";
    private final JdbcTemplate jdbc;
    private final boolean mysql;
    private final TransactionTemplate tx;
    public WorkflowPortLogMapper(DataSource source, boolean initialize) {
        jdbc = new JdbcTemplate(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        try(var connection=source.getConnection()) { mysql=connection.getMetaData().getDatabaseProductName().equalsIgnoreCase("MySQL"); }
        catch(SQLException e) { throw new IllegalStateException("端口日志数据库类型识别失败",e); }
        if (initialize) try (var stream = getClass().getResourceAsStream("/db/workflow-port-log.sql")) {
            if (stream == null) throw new IllegalStateException("Missing port log schema");
            for (String sql : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";"))
                if (!sql.isBlank()) SchemaIndexes.execute(source,jdbc,sql);
        } catch (Exception e) { throw new IllegalStateException("端口日志数据库初始化失败", e); }
    }
    public boolean historyComplete(String partner,String workflow) {
        var rows=jdbc.queryForList("SELECT completed FROM edi_workflow_history_state WHERE partner_code=? AND workflow_code=?",Boolean.class,partner,workflow);
        return !rows.isEmpty()&&Boolean.TRUE.equals(rows.get(0));
    }
    public void historyComplete(String partner,String workflow,boolean complete) {
        if(jdbc.update("UPDATE edi_workflow_history_state SET completed=? WHERE partner_code=? AND workflow_code=?",complete,partner,workflow)==0)
            try{jdbc.update("INSERT INTO edi_workflow_history_state(partner_code,workflow_code,completed) VALUES(?,?,?)",partner,workflow,complete);}
            catch(DuplicateKeyException race){jdbc.update("UPDATE edi_workflow_history_state SET completed=? WHERE partner_code=? AND workflow_code=?",complete,partner,workflow);}
    }
    public void insert(Snapshot value) { tx.executeWithoutResult(status -> insertInternal(value)); }
    private void insertInternal(Snapshot value) {
        var e = value.entry();
        if(archivedInsert(value,false))return;
        try {
            jdbc.update("INSERT INTO edi_workflow_port_log(id,partner_code,workflow_code,node_id,port,side,execution_id,reference_value,format,status,event_time,revision,origin,detail,body_bytes,sha256,body,payload_base64) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    e.id(),e.partner(),e.workflow(),e.nodeId(),e.port(),e.side(),e.executionId(),e.reference(),e.format(),e.status(),e.timestamp(),e.revision(),e.origin(),e.detail(),e.bytes(),e.sha256(),value.body(),value.base64());
        } catch (DuplicateKeyException ignored) {
            if ("ARCHIVE".equals(e.origin()) && value.body()!=null) jdbc.update("UPDATE edi_workflow_port_log SET body=?,payload_base64=?,body_bytes=?,sha256=? WHERE id=? AND origin='ARCHIVE' AND body IS NULL",value.body(),value.base64(),e.bytes(),e.sha256(),e.id());
            if ("ARCHIVE".equals(e.origin())) jdbc.update("UPDATE edi_workflow_port_log SET status=?,detail=? WHERE id=? AND origin='ARCHIVE' AND sha256=?",e.status(),e.detail(),e.id(),e.sha256());
        }
        if(archivedInsert(value,true)){jdbc.update("DELETE FROM edi_workflow_port_log WHERE id=?",e.id());return;}
        if (value.artifactHash()!=null) linkPayload(e.id(), value.artifactHash());
    }
    private boolean archivedInsert(Snapshot value,boolean lock){
        var e=value.entry();
        if(jdbc.queryForList("SELECT id FROM edi_workflow_port_log_history WHERE id=?"+(lock?" FOR UPDATE":""),String.class,e.id()).isEmpty())return false;
        if("ARCHIVE".equals(e.origin())&&value.body()!=null)jdbc.update("UPDATE edi_workflow_port_log_history SET body=?,payload_base64=?,body_bytes=?,sha256=? WHERE id=? AND origin='ARCHIVE' AND body IS NULL",value.body(),value.base64(),e.bytes(),e.sha256(),e.id());
        if("ARCHIVE".equals(e.origin()))jdbc.update("UPDATE edi_workflow_port_log_history SET status=?,detail=? WHERE id=? AND origin='ARCHIVE' AND sha256=?",e.status(),e.detail(),e.id(),e.sha256());
        if(value.artifactHash()!=null)linkPayload(e.id(),value.artifactHash(),"edi_workflow_port_log_history");
        return true;
    }
    private void linkPayload(String id,String hash){linkPayload(id,hash,"edi_workflow_port_log");}
    private void linkPayload(String id, String hash,String table) {
        try { jdbc.update("INSERT INTO edi_workflow_port_payload(log_id,payload_hash) SELECT id,sha256 FROM "+table+" WHERE id=? AND sha256=? AND body IS NOT NULL",id,hash); }
        catch(DuplicateKeyException duplicate) {
            var existing=jdbc.queryForList("SELECT payload_hash FROM edi_workflow_port_payload WHERE log_id=?",String.class,id);
            if(existing.size()!=1||!hash.equals(existing.get(0)))throw new IllegalStateException("原文引用不一致；保留旧原文，需核对存储");
        }
    }
    public Snapshot legacyPayload(String id) {
        var rows=jdbc.query("SELECT "+COLUMNS+",body,payload_base64 FROM edi_workflow_port_log WHERE id=? AND payload_base64 IS NOT NULL AND CHAR_LENGTH(payload_base64)<=22369624",(r,n)->new Snapshot(entry(r,n),r.getString("body"),r.getString("payload_base64")),id);
        return rows.isEmpty()?null:rows.get(0);
    }
    public List<String> legacyPayloadIds(String after,int limit) {
        return jdbc.queryForList("SELECT id FROM edi_workflow_port_log WHERE id>? AND payload_base64 IS NOT NULL ORDER BY id LIMIT ?",String.class,after,limit);
    }
    public boolean replaceLegacyPayload(String id,String expected,String preview,String hash) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            int updated=jdbc.update("UPDATE edi_workflow_port_log SET body=?,payload_base64=NULL WHERE id=? AND payload_base64=? AND sha256=?",preview,id,expected,hash);
            if(updated==1) linkPayload(id,hash);
            return updated==1;
        }));
    }
    public List<String> communicationWorkflows(String partner,String execution) {
        var found=new LinkedHashSet<String>();
        for(String table:List.of("edi_workflow_port_log","edi_workflow_port_log_history"))found.addAll(jdbc.queryForList("SELECT DISTINCT workflow_code FROM "+table+" WHERE partner_code=? AND execution_id=?"+(mysql?" AND BINARY partner_code=BINARY ?":"")+" AND port='AS2' LIMIT 100",String.class,mysql?new Object[]{partner,execution,partner}:new Object[]{partner,execution}));
        return found.stream().limit(100).toList();
    }
    public void linkExecutions(String partner,String workflow,String execution,String related) {
        if(execution.equals(related))return;
        link(partner,workflow,execution,related);
        link(partner,workflow,related,execution);
    }
    private void link(String partner,String workflow,String execution,String related) {
        try { jdbc.update("INSERT INTO edi_workflow_port_execution_link(partner_code,workflow_code,execution_id,related_execution_id) VALUES(?,?,?,?)",partner,workflow,execution,related); }
        catch(DuplicateKeyException ignored) { /* Idempotent projection of a real association. */ }
    }
    private String scope(){return scope("edi_workflow_port_log");}
    private String scope(String table) {
        String base=" l.partner_code=? AND l.workflow_code=? AND l.port=? AND (l.node_id=? OR (l.node_id='' AND l.origin='ARCHIVE'))"+(mysql?" AND BINARY l.partner_code=BINARY ? AND BINARY l.workflow_code=BINARY ? AND (l.node_id='' OR BINARY l.node_id=BINARY ?)":"");
        String shadow="";
        for(String source:List.of("edi_workflow_port_log","edi_workflow_port_log_history"))shadow+=" AND NOT EXISTS(SELECT 1 FROM "+source+" live WHERE live.partner_code=l.partner_code AND live.workflow_code=l.workflow_code AND live.port=l.port AND live.side=l.side AND live.execution_id=l.execution_id AND live.origin='LIVE'"+(mysql?" AND BINARY live.partner_code=BINARY l.partner_code AND BINARY live.workflow_code=BINARY l.workflow_code":"")+")";
        return base+" AND (l.origin='LIVE' OR (1=1"+shadow+"))";
    }
    private ArrayList<Object> scopeArgs(String partner,String workflow,String node,String port) {
        var args=new ArrayList<Object>(List.of(partner,workflow,port,node));
        if(mysql)args.addAll(List.of(partner,workflow,node));
        return args;
    }
    public Page page(String partner,String workflow,String node,String port,String side,String search,int page,int size) {
        var args = scopeArgs(partner,workflow,node,port); args.add(side);
        String where = scope()+" AND side=?";
        if (!search.isEmpty()) {
            // Match this payload and order references from the same execution or an explicitly
            // linked transport execution. Never infer receipt relationships from body similarity.
            where += " AND (l.reference_value LIKE ? ESCAPE '!' OR l.execution_id LIKE ? ESCAPE '!' OR l.body LIKE ? ESCAPE '!'"
                +" OR EXISTS (SELECT 1 FROM edi_workflow_port_log r WHERE r.partner_code=l.partner_code AND r.workflow_code=l.workflow_code"
                +(mysql?" AND BINARY r.partner_code=BINARY l.partner_code AND BINARY r.workflow_code=BINARY l.workflow_code":"")
                +" AND r.reference_value LIKE ? ESCAPE '!' AND (r.execution_id=l.execution_id"
                +" OR EXISTS (SELECT 1 FROM edi_workflow_port_execution_link k WHERE k.partner_code=l.partner_code AND k.workflow_code=l.workflow_code AND k.execution_id=l.execution_id AND k.related_execution_id=r.execution_id"
                +(mysql?" AND BINARY k.partner_code=BINARY l.partner_code AND BINARY k.workflow_code=BINARY l.workflow_code":"")+"))))";
            String term = "%"+search.replace("!","!!").replace("%","!%").replace("_","!_")+"%";
            args.add(term); args.add(term); args.add(term); args.add(term);
        }
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM edi_workflow_port_log l WHERE"+where,Long.class,args.toArray());
        args.add(size); args.add((page-1)*size);
        return new Page(jdbc.query("SELECT "+COLUMNS+" FROM edi_workflow_port_log l WHERE"+where+" ORDER BY event_time DESC,id DESC LIMIT ? OFFSET ?",this::entry,args.toArray()),total,page,size);
    }
    public CursorPage cursorPage(CursorQuery q) {
        if(!Set.of("INPUT","OUTPUT").contains(q.side())||q.size()<1||q.size()>100||q.search().length()>128)throw new IllegalArgumentException("端口日志查询参数无效");
        var tier=q.tier()==null?ArchiveTier.ACTIVE:q.tier();boolean archived=tier==ArchiveTier.HISTORY;
        String table=archived?"edi_workflow_port_log_history":"edi_workflow_port_log";
        String scopeKey=ArchiveCursor.scope(q.partner(),q.workflow(),q.nodeId(),q.port(),q.side(),q.search(),tier);
        Long until=q.until();
        if(archived&&q.since()==null&&until==null&&(q.cursor()==null||q.cursor().isEmpty())) {
            var timeArgs=scopeArgs(q.partner(),q.workflow(),q.nodeId(),q.port());timeArgs.add(q.side());
            var dates=jdbc.queryForList("SELECT event_time FROM "+table+" l WHERE "+scope(table)+" AND side=? ORDER BY event_time DESC,id DESC LIMIT 1",Long.class,timeArgs.toArray());until=dates.isEmpty()?System.currentTimeMillis():dates.get(0);
        }
        var cursor=ArchiveCursor.parse(q.cursor(),scopeKey,q.since(),until);
        var args=scopeArgs(q.partner(),q.workflow(),q.nodeId(),q.port()); args.add(q.side());args.add(cursor.since());args.add(cursor.until());
        String where=scope(table)+" AND side=? AND event_time>=? AND event_time<=?";
        if(!q.search().isBlank()) {
            String term=ArchiveCursor.prefix(q.search());
            where+=" AND (l.reference_value LIKE ? ESCAPE '!' OR l.execution_id LIKE ? ESCAPE '!'";args.add(term);args.add(term);
            for(String references:List.of("edi_workflow_port_log","edi_workflow_port_log_history")) {
                where+=" OR EXISTS (SELECT 1 FROM "+references+" r WHERE r.partner_code=l.partner_code AND r.workflow_code=l.workflow_code"+
                    (mysql?" AND BINARY r.partner_code=BINARY l.partner_code AND BINARY r.workflow_code=BINARY l.workflow_code":"")+
                    " AND r.reference_value LIKE ? ESCAPE '!' AND (r.execution_id=l.execution_id OR EXISTS (SELECT 1 FROM edi_workflow_port_execution_link k WHERE k.partner_code=l.partner_code AND k.workflow_code=l.workflow_code AND k.execution_id=l.execution_id AND k.related_execution_id=r.execution_id"+
                    (mysql?" AND BINARY k.partner_code=BINARY l.partner_code AND BINARY k.workflow_code=BINARY l.workflow_code":"")+")))";
                args.add(term);
            }
            where+=")";
        }
        if(cursor.time()!=null){where+=" AND (event_time<? OR (event_time=? AND id<?))";args.add(cursor.time());args.add(cursor.time());args.add(cursor.id());}
        args.add(q.size()+1);
        var rows=jdbc.query("SELECT "+COLUMNS+" FROM "+table+" l WHERE"+where+" ORDER BY event_time DESC,id DESC LIMIT ?",this::entry,args.toArray());
        boolean more=rows.size()>q.size();var items=List.copyOf(rows.subList(0,Math.min(rows.size(),q.size())));
        var last=items.isEmpty()?null:items.get(items.size()-1);
        return new CursorPage(items,more?cursor.next(last.timestamp(),last.id(),scopeKey):null,more,cursor.since(),cursor.until());
    }
    public Snapshot get(String partner,String workflow,String node,String port,String id) {
        var args=scopeArgs(partner,workflow,node,port);args.add(id);
        for(String table:List.of("edi_workflow_port_log","edi_workflow_port_log_history")) {
            var rows=jdbc.query("SELECT "+COLUMNS+",body,payload_base64 FROM "+table+" l WHERE"+scope(table)+" AND id=?",(r,i)->new Snapshot(entry(r,i),r.getString("body"),r.getString("payload_base64")),args.toArray());
            if(rows.isEmpty())continue;
            var snapshot=rows.get(0);var payload=jdbc.queryForList("SELECT payload_hash FROM edi_workflow_port_payload WHERE log_id=?",String.class,id);
            return new Snapshot(snapshot.entry(),snapshot.body(),snapshot.base64(),null,payload.isEmpty()?null:payload.get(0));
        }
        return null;
    }
    private Entry entry(ResultSet r,int index) throws SQLException {
        return new Entry(r.getString("id"),r.getString("partner_code"),r.getString("workflow_code"),r.getString("node_id"),r.getString("port"),r.getString("side"),r.getString("execution_id"),r.getString("reference_value"),r.getString("format"),r.getString("status"),r.getLong("event_time"),r.getInt("revision"),r.getString("origin"),r.getString("detail"),r.getInt("body_bytes"),r.getString("sha256"),r.getBoolean("raw_available"));
    }
}
