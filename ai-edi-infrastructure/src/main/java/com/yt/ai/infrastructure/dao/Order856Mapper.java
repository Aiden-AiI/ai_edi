package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository.*;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** SQL, row mapping and atomic task/attempt writes for the durable 856 queue. */
public class Order856Mapper {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    public Order856Mapper(DataSource source, boolean initialize) {
        jdbc = new JdbcTemplate(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        if (initialize) try (var stream = getClass().getResourceAsStream("/db/order856.sql")) {
            if (stream == null) throw new IllegalStateException("Missing 856 schema");
            for (String statement : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";"))
                if (!statement.isBlank()) SchemaIndexes.execute(source,jdbc,statement);
            widenPurchaseOrder(source);
        } catch (Exception e) { throw new IllegalStateException("856数据库初始化失败", e); }
        OutboundEnvironmentSchema.requireMigrated(source,"edi_order856_job","asn_number");
    }
    /** Preserve existing 850 identifiers when upgrading databases created with the former 22-character column. */
    private void widenPurchaseOrder(DataSource source) throws SQLException {
        try (var connection = source.getConnection()) {
            var metadata = connection.getMetaData();
            String table = metadata.storesUpperCaseIdentifiers() ? "EDI_ORDER856_JOB" : "edi_order856_job";
            String column = metadata.storesUpperCaseIdentifiers() ? "PURCHASE_ORDER" : "purchase_order";
            try (var columns = metadata.getColumns(connection.getCatalog(), null, table, column)) {
                if (columns.next() && columns.getInt("COLUMN_SIZE") < 128) {
                    String sql = metadata.getDatabaseProductName().equalsIgnoreCase("H2")
                        ? "ALTER TABLE edi_order856_job ALTER COLUMN purchase_order VARCHAR(128) NOT NULL"
                        : "ALTER TABLE edi_order856_job MODIFY COLUMN purchase_order VARCHAR(128) NOT NULL";
                    jdbc.execute(sql);
                }
            }
        }
    }
    public Workflow workflow(String partner) {
        var rows = jdbc.query("SELECT enabled,revision FROM edi_order856_workflow WHERE partner_code=?",
                (r, n) -> new Workflow(r.getBoolean(1), r.getInt(2)), partner);
        return rows.isEmpty() ? null : rows.get(0);
    }
    public Workflow attachWorkflow(String partner) {
        try { jdbc.update("INSERT INTO edi_order856_workflow(partner_code,enabled,revision) VALUES(?,TRUE,1)", partner); }
        catch (DuplicateKeyException ignored) { /* Repeated attachment preserves the existing state. */ }
        return workflow(partner);
    }
    public boolean updateWorkflow(String partner, boolean enabled, int revision) {
        return jdbc.update("UPDATE edi_order856_workflow SET enabled=?,revision=revision+1 WHERE partner_code=? AND revision=?", enabled, partner, revision) == 1;
    }
    public List<ShipmentReceiptState> forOrders(List<OrderKey> orders) {
        if (orders.isEmpty()) return List.of();
        if (orders.size() > 100) throw new IllegalArgumentException("订单状态单批最多100条");
        var clauses = new ArrayList<String>();
        var args = new ArrayList<Object>();
        for (var order : orders) {
            clauses.add("(partner_code=? AND purchase_order=?)");
            args.add(order.partnerCode()); args.add(order.purchaseOrder());
        }
        // Fetch frozen wire data in one batch; progress must follow the actual saved mapping, not mutable source JSON.
        return jdbc.query("SELECT id,partner_code,purchase_order,SUBSTRING(x12_body,103,1) AS usage_indicator,status,detail,updated_at,asn_number,x12_body FROM edi_order856_job WHERE " + String.join(" OR ", clauses) + " ORDER BY updated_at DESC,id DESC",
                (row, n) -> new ShipmentReceiptState(row.getString("id"), row.getString("partner_code"), row.getString("purchase_order"), row.getString("usage_indicator"), row.getString("status"), row.getString("detail"), row.getLong("updated_at"), row.getString("asn_number"), row.getString("x12_body")), args.toArray());
    }
    public Configuration configuration(String partner) {
        var rows = jdbc.query("SELECT enabled,auto_send,token_hash FROM edi_order856_config WHERE partner_code=?",
            (r, n) -> new Configuration(r.getBoolean(1), r.getBoolean(2), r.getString(3)), partner);
        return rows.isEmpty() ? new Configuration(false, false, "") : rows.get(0);
    }
    public void configure(String partner, Configuration c) {
        if (jdbc.update("UPDATE edi_order856_config SET enabled=?,auto_send=?,token_hash=? WHERE partner_code=?", c.enabled(), c.autoSend(), c.tokenHash(), partner) == 0)
            try { jdbc.update("INSERT INTO edi_order856_config(partner_code,enabled,auto_send,token_hash) VALUES(?,?,?,?)", partner, c.enabled(), c.autoSend(), c.tokenHash()); }
            catch (DuplicateKeyException e) { jdbc.update("UPDATE edi_order856_config SET enabled=?,auto_send=?,token_hash=? WHERE partner_code=?", c.enabled(), c.autoSend(), c.tokenHash(), partner); }
    }
    public Job createOrGet(Job j) {
        try { jdbc.update("INSERT INTO edi_order856_job(id,partner_code,asn_number,purchase_order,payload_hash,json_body,x12_body,status,event_id,detail,created_at,updated_at,mapping_profile) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
            j.id(), j.partnerCode(), j.asnNumber(), j.purchaseOrder(), j.payloadHash(), j.json(), j.x12(), j.status(), j.eventId(), j.detail(), j.createdAt(), j.updatedAt(),j.mappingProfile()); return j; }
        catch (DuplicateKeyException e) {
            var rows = jdbc.query("SELECT * FROM edi_order856_job WHERE partner_code=? AND asn_number=? AND environment=SUBSTRING(?,103,1)", this::job, j.partnerCode(), j.asnNumber(), j.x12());
            if (rows.isEmpty()) throw e;
            return rows.get(0);
        }
    }
    public Job get(String partner, String id) {
        var rows = jdbc.query("SELECT * FROM edi_order856_job WHERE partner_code=? AND id=?", this::job, partner, id);
        if (rows.isEmpty()) throw new IllegalArgumentException("856任务不存在");
        return rows.get(0);
    }
    public Page page(String partner, int page, int size) { return page(partner,page,size,"",""); }
    public Page page(String partner, int page, int size, String po, String status) {
        return queryPage(partner,page,size,po,status,false,null,null);
    }
    public Page browse(String partner, int page, int size, String po, String status) {
        return queryPage(partner,page,size,po,status,true,null,null);
    }
    public Page browse(String partner,int page,int size,String po,String status,String environment) { return queryPage(partner,page,size,po,status,true,environment,null); }
    public Page browse(String partner,int page,int size,String po,String status,String environment,java.util.Set<String> allowedPartners) { return queryPage(partner,page,size,po,status,true,environment,allowedPartners); }
    private Page queryPage(String partner, int page, int size, String po, String status, boolean allowAll, String environment, java.util.Set<String> allowedPartners) {
        if (allowedPartners != null && allowedPartners.isEmpty()) {
            return new Page(List.of(), 0L, page, size);
        }
        String where=" WHERE 1=1";
        var args=new ArrayList<Object>();
        if(!allowAll || (partner!=null&&!partner.isBlank())) { where+=" AND partner_code=?";args.add(partner); }
        if (allowedPartners != null && !allowedPartners.contains("*")) {
            String placeholders = String.join(",", java.util.Collections.nCopies(allowedPartners.size(), "?"));
            where += " AND partner_code IN (" + placeholders + ")";
            args.addAll(allowedPartners);
        }
        if(po!=null&&!po.isBlank()){where+=" AND purchase_order=?";args.add(po);}
        if(status!=null&&!status.isBlank()){where+=" AND status=?";args.add(status);}
        if(environment!=null&&!environment.isBlank()){where+=" AND environment=?";args.add(environment);}
        long total=jdbc.queryForObject("SELECT COUNT(*) FROM edi_order856_job"+where,Long.class,args.toArray());
        args.add(size);args.add((page-1)*size);
        var rows=jdbc.query("SELECT * FROM edi_order856_job"+where+" ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",this::job,args.toArray());
        return new Page(rows,total,page,size);
    }
    public List<String> x12ForEvent(String partner,String eventId) {
        return jdbc.queryForList("SELECT j.x12_body FROM edi_order856_job j WHERE j.partner_code=? AND (j.event_id=? OR EXISTS (SELECT 1 FROM edi_order856_attempt a WHERE a.job_id=j.id AND a.event_id=?)) LIMIT 2",String.class,partner,eventId,eventId);
    }
    public List<Attempt> attempts(String partner, String id) {
        get(partner, id);
        return jdbc.query("SELECT * FROM edi_order856_attempt WHERE job_id=? ORDER BY started_at DESC,id DESC", (r,n) -> new Attempt(r.getString("id"), r.getString("job_id"), r.getString("status"), r.getString("event_id"), r.getString("detail"), r.getString("review_note"), r.getLong("started_at"), r.getObject("finished_at", Long.class)), id);
    }
    public List<Job> candidates(int limit) {
        return jdbc.query("SELECT j.* FROM edi_order856_job j JOIN edi_order856_config c ON c.partner_code=j.partner_code JOIN edi_order856_workflow w ON w.partner_code=j.partner_code WHERE j.status='QUEUED' AND c.enabled=TRUE AND w.enabled=TRUE ORDER BY j.created_at LIMIT ?", this::job, limit);
    }
    public boolean queue(String partner, String id, String expectedStatus, String note) {
        return jdbc.update("UPDATE edi_order856_job SET status='QUEUED',detail=?,updated_at=? WHERE partner_code=? AND id=? AND status=?", note, System.currentTimeMillis(), partner, id, expectedStatus) == 1;
    }
    public boolean claim(String partner, String id, String owner, long deadline) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            long now = System.currentTimeMillis();
            if (jdbc.update("UPDATE edi_order856_job SET status='SENDING',owner=?,lease_until=?,updated_at=? WHERE partner_code=? AND id=? AND status='QUEUED' AND EXISTS (SELECT 1 FROM edi_order856_workflow w WHERE w.partner_code=edi_order856_job.partner_code AND w.enabled=TRUE) AND EXISTS (SELECT 1 FROM edi_order856_config c WHERE c.partner_code=edi_order856_job.partner_code AND c.enabled=TRUE)", owner, deadline, now, partner, id) != 1) return false;
            jdbc.update("INSERT INTO edi_order856_attempt(id,job_id,status,detail,review_note,started_at) VALUES(?,?,'SENDING','已取得发送租约',?,?)", owner, id, get(partner, id).detail(), now);
            return true;
        }));
    }
    public boolean owns(String id, String owner, long now) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM edi_order856_job WHERE id=? AND owner=? AND status='SENDING' AND lease_until>?", Integer.class, id, owner, now) == 1;
    }
    public void finish(String id, String owner, String status, String eventId, String detail) {
        tx.executeWithoutResult(s -> {
            long now = System.currentTimeMillis();
            if (jdbc.update("UPDATE edi_order856_job SET status=?,event_id=?,detail=?,updated_at=?,owner=NULL,lease_until=NULL WHERE id=? AND owner=? AND status='SENDING' AND lease_until>?", status, eventId, detail, now, id, owner, now) == 1)
                jdbc.update("UPDATE edi_order856_attempt SET status=?,event_id=?,detail=?,finished_at=? WHERE id=? AND status='SENDING'", status, eventId, detail, now, owner);
        });
    }
    public boolean completeAsyncMdn(String partner, String eventId, String toStatus, String detail) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            long now = System.currentTimeMillis();
            int updated = jdbc.update("UPDATE edi_order856_job SET status=?,detail=?,updated_at=? WHERE partner_code=? AND event_id=? AND status='WAITING_MDN'", toStatus, detail, now, partner, eventId);
            if (updated > 0) {
                jdbc.update("UPDATE edi_order856_attempt SET status=?,detail=?,finished_at=? WHERE event_id=? AND status='WAITING_MDN'", toStatus, detail, now, eventId);
            }
            return updated > 0;
        }));
    }
    public java.util.Optional<String> findJobIdByEvent(String partner, String eventId) {
        var rows = jdbc.queryForList("SELECT id FROM edi_order856_job WHERE partner_code=? AND event_id=? LIMIT 1", String.class, partner, eventId);
        return rows.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(rows.get(0));
    }
    public void recover(long now) {
        recoverAndReport(now);
    }
    public List<ExpiredSending> recoverAndReport(long now) {
        return tx.execute(s -> {
            var recovered = new ArrayList<ExpiredSending>();
            var rows = jdbc.query(
                    "SELECT id,partner_code,owner FROM edi_order856_job WHERE status='SENDING' AND lease_until<=?",
                    (r, n) -> new String[]{r.getString("id"), r.getString("partner_code"), r.getString("owner")},
                    now);
            for (String[] row : rows) {
                String detail = "发送租约过期，送达情况待核对；不自动重发";
                if (jdbc.update("UPDATE edi_order856_job SET status='UNCONFIRMED',detail=?,updated_at=?,owner=NULL,lease_until=NULL WHERE id=? AND owner=? AND status='SENDING' AND lease_until<=?", detail, now, row[0], row[2], now) == 1) {
                    jdbc.update("UPDATE edi_order856_attempt SET status='UNCONFIRMED',detail=?,finished_at=? WHERE id=? AND status='SENDING'", detail, now, row[2]);
                    recovered.add(new ExpiredSending(row[0], row[1]));
                }
            }
            return List.copyOf(recovered);
        });
    }
    private Job job(ResultSet r, int n) throws SQLException {
        return new Job(r.getString("id"), r.getString("partner_code"), r.getString("asn_number"), r.getString("purchase_order"), r.getString("payload_hash"), r.getString("json_body"), r.getString("x12_body"), r.getString("status"), r.getString("event_id"), r.getString("detail"), r.getLong("created_at"), r.getLong("updated_at"),r.getString("mapping_profile"));
    }
}
