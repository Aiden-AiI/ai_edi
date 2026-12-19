package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository.AckLease;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository.Candidate;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository.Configuration;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository.Expected;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository.Receipt;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class X12ProtocolMapper {
    private final JdbcTemplate jdbc;
    public X12ProtocolMapper(DataSource source) { jdbc = new JdbcTemplate(source); }
    public Configuration configuration(String partner) {
        var rows = jdbc.query("SELECT auto_reply_997,require_997,ack_timeout_minutes FROM edi_x12_config WHERE partner_code=?",
                (row,index) -> new Configuration(row.getBoolean(1),row.getBoolean(2),row.getInt(3)),partner);
        return rows.isEmpty() ? null : rows.get(0);
    }
    public int updateConfiguration(String partner, Configuration configuration) {
        return jdbc.update("UPDATE edi_x12_config SET auto_reply_997=?,require_997=?,ack_timeout_minutes=? WHERE partner_code=?",configuration.autoReply997(),configuration.require997(),configuration.ackTimeoutMinutes(),partner);
    }
    public void insertConfiguration(String partner, Configuration configuration) {
        jdbc.update("INSERT INTO edi_x12_config(partner_code,auto_reply_997,require_997,ack_timeout_minutes) VALUES(?,?,?,?)",partner,configuration.autoReply997(),configuration.require997(),configuration.ackTimeoutMinutes());
    }
    public void registerInbound(String id, String partner, boolean autoReply, long now) {
        jdbc.update("INSERT INTO edi_x12_ack_task(id,partner_code,source_id,auto_reply,status,updated_at) VALUES(?,?,?,?,'READY',?)",id,partner,id,autoReply,now);
    }
    public void registerExpected(String id, String partner, String event, String functionalId, String groupControl, String usage, String detail, long dueAt, long now, String transactionsJson, boolean required) {
        jdbc.update("INSERT INTO edi_x12_ack_expected(id,partner_code,event_id,functional_id,group_control,usage_indicator,status,detail,due_at,updated_at,transactions_json) VALUES(?,?,?,?,?,?,?,?,?,?,?)",id,partner,event,functionalId,groupControl,usage,required?"WAITING_997":"NOT_REQUIRED",detail,dueAt,now,transactionsJson);
    }
    public Receipt inboundReceipt(String partner, String source) {
        var rows=jdbc.query("SELECT id,source_id,status,detail,updated_at FROM edi_x12_ack_task WHERE partner_code=? AND id=?",
                (row,index)->new Receipt(row.getString(1),row.getString(2),row.getString(3),row.getString(4),row.getLong(5)),partner,source);
        return rows.isEmpty()?null:rows.get(0);
    }
    public List<Receipt> records(String partner) {
        var records=new ArrayList<Receipt>();
        records.addAll(jdbc.query("SELECT id,source_id,status,detail,updated_at FROM edi_x12_ack_task WHERE partner_code=? ORDER BY updated_at DESC LIMIT 100",(row,index)->new Receipt(row.getString(1),row.getString(2),row.getString(3),row.getString(4),row.getLong(5)),partner));
        records.addAll(jdbc.query("SELECT id,event_id,status,detail,updated_at FROM edi_x12_ack_expected WHERE partner_code=? ORDER BY updated_at DESC LIMIT 100",(row,index)->new Receipt(row.getString(1),row.getString(2),row.getString(3),row.getString(4),row.getLong(5)),partner));
        records.sort(Comparator.comparingLong(Receipt::updatedAt).reversed());
        return records.stream().limit(100).toList();
    }
    public void expire(long now) {
        // 越过外发边界失联的旧代次 PROCESSING 任务必须转 UNCONFIRMED（清 owner/lease_until 但保留 generation），禁止自动重发
        jdbc.update("UPDATE edi_x12_ack_task SET status='UNCONFIRMED',owner=NULL,lease_until=0,detail='Worker interrupted; verify delivery before resending',updated_at=? WHERE status='PROCESSING' AND lease_until<?",now,now);
        jdbc.update("UPDATE edi_x12_ack_expected SET status='ACK_TIMEOUT',detail='997 not received before timeout; no automatic resend',updated_at=? WHERE status='WAITING_997' AND due_at<?",now,now);
    }
    public List<Candidate> candidates(int limit) {
        return jdbc.query("SELECT id,partner_code,source_id,auto_reply FROM edi_x12_ack_task WHERE status='READY' ORDER BY updated_at LIMIT ?",(row,index)->new Candidate(row.getString(1),row.getString(2),row.getString(3),row.getBoolean(4)),limit);
    }
    public boolean claim(String id, long leaseUntil, long now) {
        return claimWithLease(id, UUID.randomUUID().toString(), leaseUntil, now).isPresent();
    }
    public Optional<AckLease> claimWithLease(String id, String owner, long leaseUntil, long now) {
        int updated = jdbc.update(
                "UPDATE edi_x12_ack_task SET status='PROCESSING',owner=?,generation=generation+1,lease_until=?,updated_at=? WHERE id=? AND status='READY'",
                owner, leaseUntil, now, id);
        if (updated != 1) {
            return Optional.empty();
        }
        var rows = jdbc.query(
                "SELECT generation,lease_until FROM edi_x12_ack_task WHERE id=? AND status='PROCESSING' AND owner=?",
                (row, index) -> new AckLease(id, owner, row.getLong(1), row.getLong(2)),
                id, owner);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }
    public boolean renewLease(AckLease lease, long newLeaseUntil, long now) {
        if (lease == null || lease.owner() == null) {
            return false;
        }
        return jdbc.update(
                "UPDATE edi_x12_ack_task SET lease_until=?,updated_at=? WHERE id=? AND status='PROCESSING' AND owner=? AND generation=? AND lease_until>=?",
                newLeaseUntil, now, lease.id(), lease.owner(), lease.generation(), now) == 1;
    }
    public void finish(String id, String status, String detail, long now) {
        jdbc.update("UPDATE edi_x12_ack_task SET status=?,owner=NULL,lease_until=0,detail=?,updated_at=? WHERE id=? AND status='PROCESSING'",status,detail,now,id);
    }
    public boolean finishOwned(AckLease lease, String status, String detail, long now) {
        if (lease == null || lease.owner() == null) {
            return false;
        }
        // 代次围栏校验：影响 0 行表示租约已过期或任务已被接管，严禁覆盖新状态
        return jdbc.update(
                "UPDATE edi_x12_ack_task SET status=?,owner=NULL,lease_until=0,detail=?,updated_at=? WHERE id=? AND status='PROCESSING' AND owner=? AND generation=? AND lease_until>=?",
                status, detail, now, lease.id(), lease.owner(), lease.generation(), now) == 1;
    }
    public List<Expected> expected(String partner,String functionalId,String usage,String groupControl) {
        // Equivalent zero padding is bounded; indexed equality avoids scanning a partner's entire send history.
        var controls=new ArrayList<String>();
        for(int length=groupControl.length();length<=32;length++)controls.add("0".repeat(length-groupControl.length())+groupControl);
        var args=new ArrayList<Object>();args.add(partner);args.add(functionalId);args.add(usage);args.addAll(controls);
        return jdbc.query("SELECT * FROM edi_x12_ack_expected WHERE partner_code=? AND functional_id=? AND usage_indicator=? AND status<>'NOT_REQUIRED' AND group_control IN ("+String.join(",",Collections.nCopies(controls.size(),"?"))+")",this::expectedRow,args.toArray());
    }
    public List<Expected> forEvents(List<String> events) {
        if(events.isEmpty())return List.of();
        if(events.size()>100)throw new IllegalArgumentException("997查询最多100条通信记录");
        return jdbc.query("SELECT * FROM edi_x12_ack_expected WHERE event_id IN ("+String.join(",",Collections.nCopies(events.size(),"?"))+") ORDER BY updated_at DESC,id",this::expectedRow,events.toArray());
    }
    private Expected expectedRow(ResultSet r,int index) throws SQLException {
        return new Expected(r.getString("id"),r.getString("partner_code"),r.getString("event_id"),r.getString("functional_id"),r.getString("group_control"),r.getString("usage_indicator"),r.getString("status"),r.getString("detail"),r.getLong("due_at"),r.getLong("updated_at"),r.getString("transactions_json"));
    }
    public int acknowledge(String id,String status,String detail,long now) {
        return jdbc.update("UPDATE edi_x12_ack_expected SET status=?,detail=?,updated_at=? WHERE id=? AND status IN ('WAITING_997','ACK_TIMEOUT')",status,detail,now,id);
    }
    public boolean owns(String id, long now) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM edi_x12_ack_task WHERE id=? AND status='PROCESSING' AND lease_until>?",Integer.class,id,now)==1;
    }
    public boolean ownsLease(AckLease lease, long now) {
        if (lease == null || lease.owner() == null) {
            return false;
        }
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM edi_x12_ack_task WHERE id=? AND status='PROCESSING' AND owner=? AND generation=? AND lease_until>=?",
                Integer.class, lease.id(), lease.owner(), lease.generation(), now) == 1;
    }
    public void releaseToReady(String id, long now) {
        jdbc.update("UPDATE edi_x12_ack_task SET status='READY',owner=NULL,lease_until=0,detail='Waiting for communication concurrency slot',updated_at=? WHERE id=? AND status='PROCESSING'",now,id);
    }
    public boolean releaseToReadyOwned(AckLease lease, long now) {
        if (lease == null || lease.owner() == null) {
            return false;
        }
        return jdbc.update(
                "UPDATE edi_x12_ack_task SET status='READY',owner=NULL,lease_until=0,detail='Waiting for communication concurrency slot',updated_at=? WHERE id=? AND status='PROCESSING' AND owner=? AND generation=? AND lease_until>=?",
                now, lease.id(), lease.owner(), lease.generation(), now) == 1;
    }
}
