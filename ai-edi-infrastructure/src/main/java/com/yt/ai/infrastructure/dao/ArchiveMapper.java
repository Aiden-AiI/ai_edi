package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.archive.adapter.repository.IArchiveRepository;
import com.yt.ai.domain.archive.adapter.repository.IArchiveRepository.*;
import java.util.*;
import java.util.function.LongSupplier;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Bounded SQL-only archival. Never scans, moves or removes NAS files. */
public final class ArchiveMapper {
    private static final long LEASE_MS=120000;
    private static final String EVENT_COLUMNS="id,partner_code,direction,message_id,payload_hash,status,event_time,doc_types,event_json";
    private static final String PORT_COLUMNS="id,partner_code,workflow_code,node_id,port,side,execution_id,reference_value,format,status,event_time,revision,origin,detail,body_bytes,sha256,body,payload_base64";
    private static final Set<String> EVENT_FINAL=Set.of("RECEIVED","DUPLICATE_RECEIVED","MDN_VERIFIED","SENT");
    private static final Set<String> PORT_FINAL=Set.of("SUCCESS","RECEIVED","ACCEPTED","GENERATED","SYNCED","SENT","MDN_VERIFIED","PARSED","MDN_ARCHIVED","NOT_ARCHIVED");
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final LongSupplier clock;
    public ArchiveMapper(DataSource source){this(source,System::currentTimeMillis);}
    public ArchiveMapper(DataSource source,LongSupplier clock){
        jdbc=new JdbcTemplate(source);jdbc.setQueryTimeout(5);tx=new TransactionTemplate(new DataSourceTransactionManager(source));tx.setTimeout(10);this.clock=clock;
        try{jdbc.update("INSERT INTO edi_archive_control(id,enabled,hot_days,batch_size,interval_ms,preview_days,revision) VALUES('global',FALSE,90,100,60000,365,0)");}
        catch(DuplicateKeyException existing){/* Persisted policy wins. */}
    }
    public Status status(long now){
        return jdbc.queryForObject("SELECT * FROM edi_archive_control WHERE id='global'",(r,n)->new Status(new Policy(r.getBoolean("enabled"),r.getInt("hot_days"),r.getInt("batch_size"),r.getLong("interval_ms"),r.getInt("preview_days"),r.getLong("revision")),r.getLong("lease_until")>now,r.getLong("last_run"),r.getInt("last_events"),r.getInt("last_ports"),r.getInt("last_scanned"),r.getInt("last_skipped"),r.getString("last_error")));
    }
    public Policy save(Policy p){
        if(p.hotDays()<1||p.hotDays()>3650||p.batchSize()<1||p.batchSize()>500||p.intervalMs()<10000||p.intervalMs()>86400000||p.previewDays()<=p.hotDays()||p.previewDays()>36500)throw new IllegalArgumentException("热数据保留1至3650天、批次1至500条、间隔10秒至1天；预览保留期须大于热数据保留期");
        return tx.execute(s->{
            if(jdbc.update("UPDATE edi_archive_control SET enabled=?,hot_days=?,batch_size=?,interval_ms=?,preview_days=?,revision=revision+1,owner=NULL,lease_until=0 WHERE id='global' AND revision=?",p.enabled(),p.hotDays(),p.batchSize(),p.intervalMs(),p.previewDays(),p.revision())!=1)throw new IArchiveRepository.PolicyConflict();
            jdbc.update("DELETE FROM edi_archive_scan");return status(clock.getAsLong()).policy();
        });
    }
    public boolean claim(String owner,long now,boolean manual){
        return jdbc.update("UPDATE edi_archive_control SET owner=?,lease_until=?,last_events=0,last_ports=0,last_scanned=0,last_skipped=0,last_error='' WHERE id='global' AND lease_until<=?"+(manual?"":" AND enabled=TRUE AND last_run<=?-interval_ms"),manual?new Object[]{owner,now+LEASE_MS,now}:new Object[]{owner,now+LEASE_MS,now,now})==1;
    }
    private void fence(String owner){
        long now=clock.getAsLong();
        if(jdbc.update("UPDATE edi_archive_control SET lease_until=? WHERE id='global' AND owner=? AND lease_until>?",now+LEASE_MS,owner,now)!=1)throw new IllegalStateException("归档租约已失效");
    }
    public Batch archive(String owner,long now){
        var p=status(now).policy();long cutoff=Math.max(0,now-p.hotDays()*86400000L);
        var events=scan("EVENT",owner,cutoff,p.batchSize(),true);
        var ports=scan("PORT",owner,cutoff,p.batchSize(),false);
        return new Batch(events[0],ports[0],events[1]+ports[1],events[1]+ports[1]-events[0]-ports[0]);
    }
    private record Position(long time,String id){}
    private int[] scan(String kind,String owner,long cutoff,int limit,boolean event){
        String table=event?"edi_as2_event_index":"edi_workflow_port_log";
        var old=jdbc.query("SELECT event_time,id FROM edi_archive_scan WHERE kind=?",(r,n)->new Position(r.getLong(1),r.getString(2)),kind);
        var args=new ArrayList<Object>();args.add(cutoff);
        String where="event_time>0 AND event_time<?";
        if(!old.isEmpty()&&old.get(0).id()!=null){where+=" AND (event_time>? OR (event_time=? AND id>?))";args.add(old.get(0).time());args.add(old.get(0).time());args.add(old.get(0).id());}
        args.add(limit);
        var rows=jdbc.query("SELECT event_time,id FROM "+table+" WHERE "+where+" ORDER BY event_time,id LIMIT ?",(r,n)->new Position(r.getLong(1),r.getString(2)),args.toArray());
        int moved=0;
        for(var row:rows){
            if(Thread.currentThread().isInterrupted())throw new IllegalStateException("归档任务已中断");
            boolean done=Boolean.TRUE.equals(tx.execute(s->{
                fence(owner);boolean changed=event?moveEvent(row.id(),cutoff,now()):movePort(row.id(),cutoff,now());fence(owner);
                jdbc.update("UPDATE edi_archive_control SET last_scanned=last_scanned+1,last_skipped=last_skipped+?,"+(event?"last_events":"last_ports")+"="+(event?"last_events":"last_ports")+"+? WHERE id='global' AND owner=?",changed?0:1,changed?1:0,owner);
                return changed;
            }));if(done)moved++;
        }
        Position last=rows.isEmpty()?new Position(0,null):rows.get(rows.size()-1);
        tx.executeWithoutResult(s->{
            fence(owner);
            if(jdbc.update("UPDATE edi_archive_scan SET event_time=?,id=? WHERE kind=?",last.time(),last.id(),kind)==0)jdbc.update("INSERT INTO edi_archive_scan(kind,event_time,id) VALUES(?,?,?)",kind,last.time(),last.id());
        });
        return new int[]{moved,rows.size()};
    }
    private long now(){return clock.getAsLong();}
    private boolean moveEvent(String id,long cutoff,long archivedAt){
        var rows=jdbc.query("SELECT partner_code,status,event_time FROM edi_as2_event_index WHERE id=? FOR UPDATE",(r,n)->new Object[]{r.getString(1),r.getString(2),r.getLong(3)},id);
        if(rows.isEmpty())return false;var row=rows.get(0);
        if((long)row[2]>=cutoff||!EVENT_FINAL.contains(row[1])||!safe((String)row[0],id))return false;
        jdbc.update("INSERT INTO edi_as2_event_history("+EVENT_COLUMNS+",archived_at) SELECT "+EVENT_COLUMNS+",? FROM edi_as2_event_index WHERE id=?",archivedAt,id);
        jdbc.update("INSERT INTO edi_as2_event_type_history(event_id,partner_code,doc_type,event_time) SELECT event_id,partner_code,doc_type,event_time FROM edi_as2_event_type WHERE event_id=?",id);
        jdbc.update("INSERT INTO edi_event_order_link_history(event_id,partner_code,order_id) SELECT event_id,partner_code,order_id FROM edi_event_order_link WHERE event_id=?",id);
        jdbc.update("DELETE FROM edi_as2_event_type WHERE event_id=?",id);jdbc.update("DELETE FROM edi_event_order_link WHERE event_id=?",id);
        jdbc.update("DELETE FROM edi_as2_event_index WHERE id=?",id);return true;
    }
    private boolean movePort(String id,long cutoff,long archivedAt){
        var rows=jdbc.query("SELECT partner_code,workflow_code,execution_id,status,event_time FROM edi_workflow_port_log WHERE id=? FOR UPDATE",(r,n)->new Object[]{r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getLong(5)},id);
        if(rows.isEmpty())return false;var row=rows.get(0);
        String partner=(String)row[0],workflow=(String)row[1],execution=(String)row[2];
        if((long)row[4]>=cutoff||!Set.of("850","855","856","846").contains(workflow)||!PORT_FINAL.contains(row[3])||!safe(partner,execution))return false;
        var related=jdbc.queryForList("SELECT related_execution_id FROM edi_workflow_port_execution_link WHERE partner_code=? AND workflow_code=? AND execution_id=? LIMIT 101 FOR UPDATE",String.class,partner,workflow,execution);
        if(related.size()>100)return false;
        for(String relation:related)if(!safe(partner,relation))return false;
        jdbc.update("INSERT INTO edi_workflow_port_log_history("+PORT_COLUMNS+",archived_at) SELECT "+PORT_COLUMNS+",? FROM edi_workflow_port_log WHERE id=?",archivedAt,id);
        jdbc.update("DELETE FROM edi_workflow_port_log WHERE id=?",id);return true;
    }
    private boolean all(String sql,Set<String> terminal,Object... args){var rows=jdbc.queryForList(sql+" LIMIT 101 FOR UPDATE",String.class,args);return rows.size()<=100&&rows.stream().allMatch(terminal::contains);}
    /** Lock relevant business rows while deciding; their data and idempotency keys never move. */
    private boolean safe(String partner,String id){
        if(!all("SELECT status FROM edi_850_inbox WHERE partner_code=? AND id=?",Set.of("DONE"),partner,id))return false;
        if(!all("SELECT status FROM edi_850_source WHERE partner_code=? AND id=?",Set.of("PARSED"),partner,id))return false;
        if(!all("SELECT status FROM edi_850_job WHERE partner_code=? AND source_id=?",Set.of("SYNCED"),partner,id))return false;
        if(!all("SELECT status FROM edi_850_job WHERE partner_code=? AND id=?",Set.of("SYNCED"),partner,id))return false;
        if(!all("SELECT status FROM edi_850_attempt WHERE partner_code=? AND id=?",Set.of("SYNCED"),partner,id))return false;
        var orders=jdbc.queryForList("SELECT order_id FROM edi_event_order_link WHERE event_id=? UNION SELECT order_id FROM edi_event_order_link_history WHERE event_id=? LIMIT 101",String.class,id,id);
        if(orders.size()>100)return false;
        for(String order:orders)if(!all("SELECT status FROM edi_850_job WHERE partner_code=? AND order_id=?",Set.of("SYNCED"),partner,order))return false;
        for(String type:List.of("855","856")){
            if(!all("SELECT status FROM edi_order"+type+"_job WHERE partner_code=? AND id=?",Set.of("SENT"),partner,id))return false;
            if(!all("SELECT status FROM edi_order"+type+"_job WHERE partner_code=? AND event_id=?",Set.of("SENT"),partner,id))return false;
            if(!all("SELECT j.status FROM edi_order"+type+"_attempt a JOIN edi_order"+type+"_job j ON j.id=a.job_id WHERE j.partner_code=? AND a.id=?",Set.of("SENT"),partner,id))return false;
            if(!all("SELECT j.status FROM edi_order"+type+"_attempt a JOIN edi_order"+type+"_job j ON j.id=a.job_id WHERE j.partner_code=? AND a.event_id=?",Set.of("SENT"),partner,id))return false;
        }
        if(!all("SELECT status FROM edi_inventory846_job WHERE partner_code=? AND id=?",Set.of("SENT"),partner,id))return false;
        if(!all("SELECT status FROM edi_inventory846_job WHERE partner_code=? AND event_id=?",Set.of("SENT"),partner,id))return false;
        if(!all("SELECT status FROM edi_x12_ack_task WHERE partner_code=? AND source_id=?",Set.of("ACK_SENT","ACK_MATCHED","ACK_SKIPPED"),partner,id))return false;
        if(!all("SELECT status FROM edi_x12_ack_expected WHERE partner_code=? AND event_id=?",Set.of("ACK_RECEIVED"),partner,id))return false;
        var states=jdbc.queryForList("SELECT status FROM edi_as2_event_index WHERE partner_code=? AND id=? UNION SELECT status FROM edi_as2_event_history WHERE partner_code=? AND id=?",String.class,partner,id,partner,id);
        return states.stream().allMatch(EVENT_FINAL::contains);
    }
    public void finish(String owner,long now,Batch b,String error){
        jdbc.update("UPDATE edi_archive_control SET owner=NULL,lease_until=0,last_run=?,last_error=? WHERE id='global' AND owner=? AND lease_until>?",now,error,owner,now);
    }
    public List<Preview> preview(long cutoff,int limit){
        if(limit<1||limit>100)throw new IllegalArgumentException("预览数量须为1至100");
        return jdbc.query("SELECT l.id,l.partner_code,l.workflow_code,l.event_time,p.payload_hash,l.body_bytes FROM edi_workflow_port_log_history l LEFT JOIN edi_workflow_port_payload p ON p.log_id=l.id WHERE l.event_time<? ORDER BY l.event_time,l.id LIMIT ?",(r,n)->new Preview(r.getString(1),r.getString(2),r.getString(3),r.getLong(4),r.getString(5),r.getLong(6),r.getString(5)!=null,"历史记录及其他业务仍可能引用原文；NAS引用未完全核验，不可自动删除"),cutoff,limit);
    }
}
