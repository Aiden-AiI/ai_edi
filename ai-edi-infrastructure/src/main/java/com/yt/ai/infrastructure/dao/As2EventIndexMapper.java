package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository.CursorPage;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository.CursorQuery;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository.Entry;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository.Legacy;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository.Page;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository.Query;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository.UnifiedQuery;
import com.yt.ai.types.paging.ArchiveCursor;
import com.yt.ai.types.paging.ArchiveTier;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class As2EventIndexMapper {
    private final JdbcTemplate jdbc;
    private final boolean mysql;
    private final TransactionTemplate writes;
    private final TransactionTemplate reads;
    public As2EventIndexMapper(DataSource source) {
        jdbc = new JdbcTemplate(source);
        try (var connection = source.getConnection()) {
            mysql = connection.getMetaData().getDatabaseProductName().equalsIgnoreCase("MySQL");
        } catch (SQLException ex) { throw new IllegalStateException("Cannot identify event index database", ex); }
        var manager = new DataSourceTransactionManager(source);
        writes = new TransactionTemplate(manager);
        reads = new TransactionTemplate(manager);
        reads.setReadOnly(true);
        reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public boolean bootstrapped(String key) {
        var rows = jdbc.queryForList("SELECT completed FROM edi_as2_index_bootstrap WHERE archive_key=? AND projection_version=3", Boolean.class, key);
        return !rows.isEmpty() && Boolean.TRUE.equals(rows.get(0));
    }
    public void bootstrapState(String key, boolean complete) {
        if (jdbc.update("UPDATE edi_as2_index_bootstrap SET completed=?,projection_version=3 WHERE archive_key=?", complete, key) == 0)
            try { jdbc.update("INSERT INTO edi_as2_index_bootstrap(archive_key,projection_version,completed) VALUES(?,3,?)", key, complete); }
            catch (DuplicateKeyException race) { jdbc.update("UPDATE edi_as2_index_bootstrap SET completed=?,projection_version=3 WHERE archive_key=?", complete, key); }
    }
    public boolean save(Entry entry, List<String> orderNumbers, String expected, boolean historical) {
        long time = entry.eventTime();
        String types = entry.docTypes(), document = entry.documentJson();
        return Boolean.TRUE.equals(writes.execute(tx -> {
            if(historical && !jdbc.queryForList("SELECT id FROM edi_as2_event_history WHERE id=?",String.class,entry.id()).isEmpty())return saveHistoricalHistory(entry,orderNumbers,expected);
            int updated = 0;
            if (!historical || expected != null) {
                var args = new ArrayList<Object>(Arrays.asList(entry.messageId(), entry.payloadHash(),
                        entry.status(), time, types, document, entry.id()));
                if (historical) args.add(expected);
                updated = jdbc.update("UPDATE edi_as2_event_index SET message_id=?,payload_hash=?,status=?,event_time=?,doc_types=?,event_json=? WHERE id=?"
                        + (historical ? " AND event_json=?" : ""), args.toArray());
                if (historical && updated == 0) return saveHistoricalHistory(entry,orderNumbers,expected);
            }
            if (updated == 0) {
                try {
                    jdbc.update("INSERT INTO edi_as2_event_index(id,partner_code,direction,message_id,payload_hash,status,event_time,doc_types,event_json) VALUES(?,?,?,?,?,?,?,?,?)", entry.id(),
                            entry.partner(), entry.direction(), entry.messageId(), entry.payloadHash(),
                            entry.status(), time, types, document);
                } catch (DuplicateKeyException race) {
                    if (historical) return false;
                    jdbc.update("UPDATE edi_as2_event_index SET message_id=?,payload_hash=?,status=?,event_time=?,doc_types=?,event_json=? WHERE id=?",
                            entry.messageId(), entry.payloadHash(), entry.status(), time, types, document, entry.id());
                }
            }
            jdbc.update("DELETE FROM edi_as2_event_type WHERE event_id=?",entry.id());
            for(String type:new LinkedHashSet<>(Arrays.asList(types.split(",")))) if(type.matches("[0-9]{3}"))
                jdbc.update("INSERT INTO edi_as2_event_type(event_id,partner_code,doc_type,event_time) VALUES(?,?,?,?)",entry.id(),entry.partner(),type,time);
            jdbc.update("DELETE FROM edi_event_order_link WHERE event_id=?", entry.id());
            for (String order : new LinkedHashSet<>(orderNumbers)) {
                if (order != null && order.length() <= 128) {
                    try { jdbc.update("INSERT INTO edi_event_order_link(event_id,partner_code,order_id) VALUES(?,?,?)", entry.id(), entry.partner(), order); }
                    catch (DuplicateKeyException ignored) { /* MySQL's collation may equate distinct spellings. */ }
                }
            }
            if(!historical) {
                jdbc.update("DELETE FROM edi_as2_event_type_history WHERE event_id=?",entry.id());
                jdbc.update("DELETE FROM edi_event_order_link_history WHERE event_id=?",entry.id());
                jdbc.update("DELETE FROM edi_as2_event_history WHERE id=?",entry.id());
            }
            return true;
        }));
    }

    private boolean saveHistoricalHistory(Entry e,List<String> orders,String expected) {
        if(expected==null||jdbc.update("UPDATE edi_as2_event_history SET message_id=?,payload_hash=?,status=?,event_time=?,doc_types=?,event_json=? WHERE id=? AND event_json=?",e.messageId(),e.payloadHash(),e.status(),e.eventTime(),e.docTypes(),e.documentJson(),e.id(),expected)==0)return false;
        jdbc.update("DELETE FROM edi_as2_event_type_history WHERE event_id=?",e.id());
        for(String type:new LinkedHashSet<>(Arrays.asList(e.docTypes().split(","))))if(type.matches("[0-9]{3}"))jdbc.update("INSERT INTO edi_as2_event_type_history(event_id,partner_code,doc_type,event_time) VALUES(?,?,?,?)",e.id(),e.partner(),type,e.eventTime());
        jdbc.update("DELETE FROM edi_event_order_link_history WHERE event_id=?",e.id());
        for(String order:new LinkedHashSet<>(orders))if(order!=null&&order.length()<=128)try{jdbc.update("INSERT INTO edi_event_order_link_history(event_id,partner_code,order_id) VALUES(?,?,?)",e.id(),e.partner(),order);}catch(DuplicateKeyException same){}
        return true;
    }

    public List<String> outboundByPayload(String partner,String hash) {
        var ids=new LinkedHashSet<String>();
        for(String table:List.of("edi_as2_event_index","edi_as2_event_history")) {
            var args=new ArrayList<Object>();String where=exact("partner_code",partner,args)+" AND direction='OUT' AND payload_hash=?";args.add(hash);
            ids.addAll(jdbc.queryForList("SELECT id FROM "+table+" WHERE "+where+" ORDER BY event_time DESC,id DESC LIMIT 100",String.class,args.toArray()));
        }
        return ids.stream().limit(100).toList();
    }
    public Page page(Query q) {
        String partner=q.partner(), direction=q.direction(), type=q.type(), query=q.search(), status=q.status();
        int page=q.page(), size=q.size();
        var args = new ArrayList<Object>();
        String where = " WHERE " + exact("partner_code", partner, args);
        if (direction != null) where += " AND " + exact("direction", direction, args);
        if (status != null) where += " AND " + exact("status", status, args);
        if (type != null) { where += " AND doc_types LIKE ?"; args.add("%," + type + ",%"); }
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (!needle.isEmpty()) {
            where += " AND event_json REGEXP ?";
            String hex = HexFormat.of().formatHex(needle.getBytes(StandardCharsets.UTF_8));
            args.add("\"_searchHex\"[ \t\r\n]*:[ \t\r\n]*\"([0-9a-f][0-9a-f])*" + hex + "([0-9a-f][0-9a-f])*\"");
        }
        final String filter = where;
        return reads.execute(tx -> {
            long total = jdbc.queryForObject("SELECT COUNT(*) FROM edi_as2_event_index" + filter,
                    Long.class, args.toArray());
            var paged = new ArrayList<>(args);
            paged.add(size); paged.add((long) (page - 1) * size);
            var rows = jdbc.query("SELECT event_json FROM edi_as2_event_index" + filter
                    + " ORDER BY event_time DESC,id DESC LIMIT ? OFFSET ?",
                    (rs, n) -> rs.getString(1), paged.toArray());
            return new Page(List.copyOf(rows), total, page, size);
        });
    }

    public Page unifiedPage(UnifiedQuery q) {
        int page = Math.max(1, q.page());
        int size = Math.min(Math.max(1, q.size()), 100);
        if (q.allowedPartners() != null && q.allowedPartners().isEmpty()) {
            return new Page(List.of(), 0L, page, size);
        }
        var args = new ArrayList<Object>();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        if (q.partner() != null && !q.partner().isBlank()) {
            where.append(" AND partner_code=?");
            args.add(q.partner().trim());
        }
        if (q.allowedPartners() != null && !q.allowedPartners().contains("*")) {
            String placeholders = String.join(",", Collections.nCopies(q.allowedPartners().size(), "?"));
            where.append(" AND partner_code IN (").append(placeholders).append(")");
            args.addAll(q.allowedPartners());
        }
        if (q.direction() != null && !q.direction().isBlank()) {
            where.append(" AND direction=?");
            args.add(q.direction().trim().toUpperCase(Locale.ROOT));
        }
        if (q.status() != null && !q.status().isBlank()) {
            where.append(" AND status=?");
            args.add(q.status().trim());
        }
        if (q.docType() != null && !q.docType().isBlank()) {
            where.append(" AND doc_types LIKE ?");
            args.add("%," + q.docType().trim() + ",%");
        }
        String needle = q.search() == null ? "" : q.search().trim();
        if (!needle.isEmpty()) {
            String escaped = "%" + needle.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            where.append(" AND (message_id LIKE ? ESCAPE '!' OR id LIKE ? ESCAPE '!' OR EXISTS ("
                    + "SELECT 1 FROM edi_event_order_link l WHERE l.event_id = edi_as2_event_index.id AND l.order_id LIKE ? ESCAPE '!'))");
            args.add(escaped);
            args.add(escaped);
            args.add(escaped);
        }
        final String filter = where.toString();
        return reads.execute(tx -> {
            long total = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM edi_as2_event_index" + filter, Long.class, args.toArray());
            var paged = new ArrayList<>(args);
            paged.add(size);
            paged.add((long) (page - 1) * size);
            var rows = jdbc.query(
                    "SELECT event_json FROM edi_as2_event_index" + filter + " ORDER BY event_time DESC, id DESC LIMIT ? OFFSET ?",
                    (rs, n) -> rs.getString(1),
                    paged.toArray());
            return new Page(List.copyOf(rows), total, page, size);
        });
    }

    public CursorPage cursorPage(CursorQuery q) {
        if(q.size()<1||q.size()>100||q.search()!=null&&q.search().length()>256||q.direction()!=null&&!Set.of("IN","OUT").contains(q.direction())||q.type()!=null&&!q.type().matches("[0-9]{3}"))throw new IllegalArgumentException("事件查询参数无效");
        String search=q.search()==null?"":q.search().trim();
        var tier=q.tier()==null?ArchiveTier.ACTIVE:q.tier();boolean archived=tier==ArchiveTier.HISTORY;
        String key=ArchiveCursor.scope(q.partner(),q.direction(),q.type(),search,q.status(),tier);
        Long until=q.until();
        if(archived && q.since()==null && until==null && (q.cursor()==null||q.cursor().isEmpty())) {
            var dateArgs=new ArrayList<Object>();String dateWhere=exact("partner_code",q.partner(),dateArgs);
            var dates=jdbc.queryForList("SELECT event_time FROM edi_as2_event_history WHERE "+dateWhere+" ORDER BY event_time DESC,id DESC LIMIT 1",Long.class,dateArgs.toArray());until=dates.isEmpty()?System.currentTimeMillis():dates.get(0);
        }
        var cursor=ArchiveCursor.parse(q.cursor(),key,q.since(),until);
        var args=new ArrayList<Object>();String where=exact("e.partner_code",q.partner(),args);
        String eventTable=archived?"edi_as2_event_history":"edi_as2_event_index",typeTable=archived?"edi_as2_event_type_history":"edi_as2_event_type",orderTable=archived?"edi_event_order_link_history":"edi_event_order_link";
        String from=eventTable+" e", time="e.event_time", id="e.id";
        if(q.type()!=null){from=typeTable+" t JOIN "+eventTable+" e ON e.id=t.event_id";where+=" AND t.partner_code=? AND t.doc_type=?";args.add(q.partner());args.add(q.type());time="t.event_time";id="t.event_id";}
        if(q.direction()!=null)where+=" AND "+exact("e.direction",q.direction(),args);
        if(q.status()!=null)where+=" AND "+exact("e.status",q.status(),args);
        where+=" AND "+time+">=? AND "+time+"<=?";args.add(cursor.since());args.add(cursor.until());
        if(!search.isEmpty()){
            where+=" AND (e.message_id LIKE ? ESCAPE '!' OR EXISTS (SELECT 1 FROM "+orderTable+" o WHERE o.event_id=e.id AND o.partner_code=e.partner_code AND o.order_id LIKE ? ESCAPE '!'))";
            String prefix=ArchiveCursor.prefix(search);args.add(prefix);args.add(prefix);
        }
        if(cursor.time()!=null){where+=" AND ("+time+"<? OR ("+time+"=? AND "+id+"<?))";args.add(cursor.time());args.add(cursor.time());args.add(cursor.id());}
        args.add(q.size()+1);
        record Row(String document,long time,String id){}
        var rows=jdbc.query("SELECT e.event_json,"+time+" AS position_time,"+id+" AS position_id FROM "+from+" WHERE "+where+" ORDER BY "+time+" DESC,"+id+" DESC LIMIT ?",(rs,n)->new Row(rs.getString(1),rs.getLong(2),rs.getString(3)),args.toArray());
        boolean more=rows.size()>q.size();var result=rows.subList(0,Math.min(rows.size(),q.size()));var last=result.isEmpty()?null:result.get(result.size()-1);
        return new CursorPage(result.stream().map(Row::document).toList(),more?cursor.next(last.time(),last.id(),key):null,more,cursor.since(),cursor.until());
    }
    private String exact(String column, String value, List<Object> args) {
        args.add(value);
        // Retain an indexable equality, then enforce Java's original case-sensitive match on MySQL.
        if (mysql) { args.add(value); return column + "=? AND BINARY " + column + "=BINARY ?"; }
        return column + "=?";
    }


    public List<Legacy> legacy(int limit) {
        return jdbc.query("SELECT id,doc_types,event_json FROM edi_as2_event_index WHERE event_json NOT LIKE ? LIMIT ?",
                (row,index) -> new Legacy(row.getString("id"),row.getString("doc_types"),row.getString("event_json")), "%\"_searchHex\"%", limit);
    }
    public String current(String id) { return scalarBoth("event_json",id); }
    public String docTypes(String id) { return scalarBoth("doc_types",id); }
    private String scalarBoth(String column,String id){String live=scalar("SELECT "+column+" FROM edi_as2_event_index WHERE id=?",id);return live!=null?live:scalar("SELECT "+column+" FROM edi_as2_event_history WHERE id=?",id);}
    private String scalar(String sql, String id) {
        var rows = jdbc.queryForList(sql, String.class, id);
        return rows.isEmpty() ? null : rows.get(0);
    }
    public List<String> orderNumbers(String id) {
        var live=jdbc.queryForList("SELECT order_id FROM edi_event_order_link WHERE event_id=? ORDER BY order_id",String.class,id);
        return live.isEmpty()?jdbc.queryForList("SELECT order_id FROM edi_event_order_link_history WHERE event_id=? ORDER BY order_id",String.class,id):live;
    }
}
