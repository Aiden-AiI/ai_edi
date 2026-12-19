package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.evidence.adapter.repository.IActivityEvidenceRepository.Scope;
import com.yt.ai.domain.evidence.adapter.repository.IActivityEvidenceRepository.Snapshot;
import com.yt.ai.domain.evidence.adapter.repository.IActivityEvidenceRepository.Duplicate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import javax.sql.DataSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Relational activity aggregation and fixed-column duplicate detection. */
@Component
public class ActivityEvidenceMapper {
    private final JdbcTemplate jdbc;
    public ActivityEvidenceMapper(DataSource source) { jdbc = new JdbcTemplate(source); }

    public Snapshot activity(Scope s) {
        if (s.allowedPartners() != null && s.allowedPartners().isEmpty()) {
            return new Snapshot(0L, 0L, 0L, 0L, 0L, 0L, Map.of(), List.of(), List.of(), List.of());
        }
        var args = new ArrayList<Object>();
        String filter = where(s, args);
        String metadata = rangedEvents(filter,"id,partner_code,direction,message_id,payload_hash,status,event_time,doc_types");
        String documents = rangedEvents(filter,"id,event_time,event_json");
        String business = rangedOrders(filter);
        args.addAll(List.copyOf(args));
        String w=" WHERE 1=1";
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM " + metadata + w, Long.class, args.toArray());
        var counts = new LinkedHashMap<String, Long>();
        jdbc.query("SELECT direction,status,COUNT(*) n FROM " + metadata + w + " GROUP BY direction,status", rs -> {
            counts.put(rs.getString(1) + ":" + rs.getString(2), rs.getLong(3));
        }, args.toArray());
        var dup = new ArrayList<Duplicate>();
        for (String field : List.of("message_id", "payload_hash")) jdbc.query("SELECT partner_code," + field + " ref,COUNT(*) n,COUNT(DISTINCT message_id) mids,MIN(event_time) first_time,MAX(event_time) last_time FROM " + metadata + w + " AND direction='IN' AND " + field + " IS NOT NULL AND " + field + "<>'' GROUP BY partner_code," + field + " HAVING COUNT(*)>1" + (field.equals("payload_hash") ? " AND COUNT(DISTINCT message_id)>1" : "") + " ORDER BY n DESC LIMIT 100", rs -> {
            dup.add(new Duplicate(field.equals("message_id") ? "MESSAGE_ID" : "CONTENT", rs.getString(1), rs.getString(2), rs.getLong(3), rs.getLong(3) - 1, rs.getLong(4), Instant.ofEpochMilli(rs.getLong(5)).toString(), Instant.ofEpochMilli(rs.getLong(6)).toString()));
        }, args.toArray());
        jdbc.query("SELECT e.partner_code,e.order_id,COUNT(DISTINCT e.id) n,COUNT(DISTINCT e.message_id) mids,MIN(e.event_time),MAX(e.event_time) FROM " + business + w + " AND e.direction='IN' GROUP BY e.partner_code,e.order_id,e.doc_types HAVING COUNT(DISTINCT e.id)>1 AND COUNT(DISTINCT e.payload_hash)>1 ORDER BY n DESC LIMIT 100", rs -> {
            dup.add(new Duplicate("BUSINESS_ORDER", rs.getString(1), rs.getString(2), rs.getLong(3), rs.getLong(3) - 1, rs.getLong(4), Instant.ofEpochMilli(rs.getLong(5)).toString(), Instant.ofEpochMilli(rs.getLong(6)).toString()));
        }, args.toArray());
        var paged = new ArrayList<>(args);
        paged.add(s.size());
        paged.add((long) (s.page() - 1) * s.size());
        var events = jdbc.query("SELECT event_json FROM " + documents + w + " ORDER BY event_time DESC,id DESC LIMIT ? OFFSET ?", (rs, n) -> rs.getString(1), paged.toArray());
        var oa = new ArrayList<Object>();
        String ow = " WHERE updated_at>=? AND updated_at<=?";
        oa.add(s.start());
        oa.add(s.end());
        if (s.partner() != null && !s.partner().isBlank()) {
            ow += " AND partner_code=?";
            oa.add(s.partner());
        }
        if (s.allowedPartners() != null && !s.allowedPartners().contains("*")) {
            String placeholders = String.join(",", java.util.Collections.nCopies(s.allowedPartners().size(), "?"));
            ow += " AND partner_code IN (" + placeholders + ")";
            oa.addAll(s.allowedPartners());
        }
        if (s.order() != null && !s.order().isBlank()) {
            ow += " AND order_id=?";
            oa.add(s.order());
        }
        if (s.type() != null && !s.type().isBlank() && !s.type().equals("850"))
            ow += " AND 1=0";
        long errors = jdbc.queryForObject("SELECT COUNT(*) FROM edi_850_job" + ow + " AND status='ERROR'", Long.class, oa.toArray());
        long unknown = jdbc.queryForObject("SELECT COUNT(*) FROM edi_850_job" + ow + " AND status='UNCONFIRMED'", Long.class, oa.toArray());
        var ids = jdbc.queryForList("SELECT id FROM edi_850_job" + ow + " ORDER BY updated_at DESC,id DESC LIMIT 100", String.class, oa.toArray());
        return new Snapshot(total, counts.entrySet().stream().filter(e -> e.getKey().startsWith("IN:")).mapToLong(Map.Entry::getValue).sum(), counts.entrySet().stream().filter(e -> e.getKey().startsWith("OUT:")).mapToLong(Map.Entry::getValue).sum(), counts.getOrDefault("IN:DUPLICATE_RECEIVED", 0L), errors, unknown, counts, dup, events, ids);
    }

    private String rangedEvents(String filter,String columns){
        return "(SELECT "+columns+" FROM edi_as2_event_index e"+filter+" UNION ALL SELECT "+columns+" FROM edi_as2_event_history e"+filter.replace("edi_event_order_link ","edi_event_order_link_history ")+") e";
    }
    private String rangedOrders(String filter){
        String columns="e.id,e.partner_code,e.direction,e.message_id,e.payload_hash,e.event_time,e.doc_types,l.order_id";
        return "(SELECT "+columns+" FROM edi_as2_event_index e JOIN edi_event_order_link l ON l.event_id=e.id"+filter+" UNION ALL SELECT "+columns+" FROM edi_as2_event_history e JOIN edi_event_order_link_history l ON l.event_id=e.id"+filter.replace("edi_event_order_link ","edi_event_order_link_history ")+") e";
    }

    private String where(Scope s, List<Object> a) {
        String w = " WHERE event_time>=? AND event_time<=?";
        a.add(s.start());
        a.add(s.end());
        if (s.partner() != null && !s.partner().isBlank()) {
            w += " AND e.partner_code=?";
            a.add(s.partner());
        }
        if (s.allowedPartners() != null && !s.allowedPartners().contains("*")) {
            String placeholders = String.join(",", java.util.Collections.nCopies(s.allowedPartners().size(), "?"));
            w += " AND e.partner_code IN (" + placeholders + ")";
            a.addAll(s.allowedPartners());
        }
        if (s.type() != null && !s.type().isBlank()) {
            if (!s.type().matches("[0-9]{3}"))
                throw new IllegalArgumentException("报文类型须为3位数字");
            w += " AND doc_types LIKE ?";
            a.add("%," + s.type() + ",%");
        }
        if (s.order() != null && !s.order().isBlank()) {
            w += " AND EXISTS(SELECT 1 FROM edi_event_order_link l WHERE l.event_id=e.id AND l.order_id=?)";
            a.add(s.order());
        }
        return w;
    }

}
