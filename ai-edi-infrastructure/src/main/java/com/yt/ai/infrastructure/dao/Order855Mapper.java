package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository.*;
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

/** SQL, row mapping and atomic task/attempt writes for the durable 855 queue. */
public class Order855Mapper {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    public Order855Mapper(DataSource source, boolean initialize) {
        jdbc = new JdbcTemplate(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        if (initialize) try (var stream = getClass().getResourceAsStream("/db/order855.sql")) {
            if (stream == null) throw new IllegalStateException("Missing 855 schema");
            for (String statement : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";"))
                if (!statement.isBlank()) SchemaIndexes.execute(source,jdbc,statement);
        } catch (Exception e) { throw new IllegalStateException("855数据库初始化失败", e); }
        OutboundEnvironmentSchema.requireMigrated(source, "edi_order855_job", "order_id");
    }
    public Workflow workflow(String partner) {
        var rows = jdbc.query("SELECT enabled,revision FROM edi_order855_workflow WHERE partner_code=?",
                (r, n) -> new Workflow(r.getBoolean(1), r.getInt(2)), partner);
        return rows.isEmpty() ? null : rows.get(0);
    }
    public Workflow attachWorkflow(String partner) {
        try { jdbc.update("INSERT INTO edi_order855_workflow(partner_code,enabled,revision) VALUES(?,TRUE,1)", partner); }
        catch (DuplicateKeyException ignored) { /* Repeated attachment preserves the existing state. */ }
        return workflow(partner);
    }
    public boolean updateWorkflow(String partner, boolean enabled, int revision) {
        return jdbc.update("UPDATE edi_order855_workflow SET enabled=?,revision=revision+1 WHERE partner_code=? AND revision=?", enabled, partner, revision) == 1;
    }
    public List<ConfirmationState> forOrders(List<OrderKey> orders) {
        if (orders.isEmpty()) return List.of();
        if (orders.size() > 100) throw new IllegalArgumentException("订单状态单批最多100条");
        var clauses = new ArrayList<String>();
        var args = new ArrayList<Object>();
        for (var order : orders) {
            clauses.add("(partner_code=? AND purchase_order=?)");
            args.add(order.partnerCode()); args.add(order.purchaseOrder());
        }
        // ISA15 is at character 103 in the validated fixed-width interchange. Avoid fetching full payloads for a list page.
        return jdbc.query("SELECT id,partner_code,purchase_order,SUBSTRING(x12_body,103,1) AS usage_indicator,status,detail,updated_at FROM edi_order855_job WHERE " + String.join(" OR ", clauses) + " ORDER BY updated_at DESC,id DESC",
                (row, n) -> new ConfirmationState(row.getString("id"), row.getString("partner_code"), row.getString("purchase_order"), row.getString("usage_indicator"), row.getString("status"), row.getString("detail"), row.getLong("updated_at")), args.toArray());
    }
    public Configuration configuration(String partner) {
        var rows = jdbc.query("SELECT enabled,auto_send,token_hash FROM edi_order855_config WHERE partner_code=?",
            (r, n) -> new Configuration(r.getBoolean(1), r.getBoolean(2), r.getString(3)), partner);
        return rows.isEmpty() ? new Configuration(false, false, "") : rows.get(0);
    }
    public void configure(String partner, Configuration c) {
        if (jdbc.update("UPDATE edi_order855_config SET enabled=?,auto_send=?,token_hash=? WHERE partner_code=?", c.enabled(), c.autoSend(), c.tokenHash(), partner) == 0)
            try { jdbc.update("INSERT INTO edi_order855_config(partner_code,enabled,auto_send,token_hash) VALUES(?,?,?,?)", partner, c.enabled(), c.autoSend(), c.tokenHash()); }
            catch (DuplicateKeyException e) { jdbc.update("UPDATE edi_order855_config SET enabled=?,auto_send=?,token_hash=? WHERE partner_code=?", c.enabled(), c.autoSend(), c.tokenHash(), partner); }
    }
    public Job createOrGet(Job j) {
        try { jdbc.update("INSERT INTO edi_order855_job(id,partner_code,order_id,purchase_order,payload_hash,json_body,x12_body,status,event_id,detail,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
            j.id(), j.partnerCode(), j.orderId(), j.purchaseOrder(), j.payloadHash(), j.json(), j.x12(), j.status(), j.eventId(), j.detail(), j.createdAt(), j.updatedAt()); return j; }
        catch (DuplicateKeyException e) {
            var rows = jdbc.query("SELECT * FROM edi_order855_job WHERE partner_code=? AND order_id=? AND environment=SUBSTRING(?,103,1)", this::job, j.partnerCode(), j.orderId(), j.x12());
            if (rows.isEmpty()) throw e;
            return rows.get(0);
        }
    }
    public Job get(String partner, String id) {
        var rows = jdbc.query("SELECT * FROM edi_order855_job WHERE partner_code=? AND id=?", this::job, partner, id);
        if (rows.isEmpty()) throw new IllegalArgumentException("855任务不存在");
        return rows.get(0);
    }
    public Page page(String partner, int page, int size) {
        return browse(partner, page, size, null, null);
    }
    public Page browse(String partner, int page, int size, String purchaseOrder, String status) {
        return browse(partner, page, size, purchaseOrder, status, null);
    }
    public Page browse(String partner, int page, int size, String purchaseOrder, String status, String environment) {
        return browse(partner, page, size, purchaseOrder, status, environment, null);
    }
    public Page browse(String partner, int page, int size, String purchaseOrder, String status, String environment, java.util.Set<String> allowedPartners) {
        if (allowedPartners != null && allowedPartners.isEmpty()) {
            return new Page(List.of(), 0L, page, size);
        }
        var clauses = new ArrayList<String>();
        var args = new ArrayList<Object>();
        if (partner != null && !partner.isBlank()) { clauses.add("partner_code=?"); args.add(partner); }
        if (allowedPartners != null && !allowedPartners.contains("*")) {
            String placeholders = String.join(",", java.util.Collections.nCopies(allowedPartners.size(), "?"));
            clauses.add("partner_code IN (" + placeholders + ")");
            args.addAll(allowedPartners);
        }
        if (purchaseOrder != null && !purchaseOrder.isBlank()) { clauses.add("purchase_order=?"); args.add(purchaseOrder); }
        if (status != null && !status.isBlank()) { clauses.add("status=?"); args.add(status); }
        if (environment != null && !environment.isBlank()) { clauses.add("environment=?"); args.add(environment); }
        String where = clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses);
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM edi_order855_job" + where, Long.class, args.toArray());
        args.add(size); args.add((page - 1) * size);
        var rows = jdbc.query("SELECT * FROM edi_order855_job" + where + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?", this::job, args.toArray());
        return new Page(rows, total, page, size);
    }
    public List<String> x12ForEvent(String partner,String eventId) {
        return jdbc.queryForList("SELECT j.x12_body FROM edi_order855_job j WHERE j.partner_code=? AND (j.event_id=? OR EXISTS (SELECT 1 FROM edi_order855_attempt a WHERE a.job_id=j.id AND a.event_id=?)) LIMIT 2",String.class,partner,eventId,eventId);
    }
    public List<Attempt> attempts(String partner, String id) {
        get(partner, id);
        return jdbc.query("SELECT * FROM edi_order855_attempt WHERE job_id=? ORDER BY started_at DESC,id DESC", (r,n) -> new Attempt(r.getString("id"), r.getString("job_id"), r.getString("status"), r.getString("event_id"), r.getString("detail"), r.getString("review_note"), r.getLong("started_at"), r.getObject("finished_at", Long.class)), id);
    }
    public List<Job> candidates(int limit) {
        return jdbc.query("SELECT j.* FROM edi_order855_job j JOIN edi_order855_config c ON c.partner_code=j.partner_code JOIN edi_order855_workflow w ON w.partner_code=j.partner_code WHERE j.status='QUEUED' AND c.enabled=TRUE AND w.enabled=TRUE ORDER BY j.created_at LIMIT ?", this::job, limit);
    }
    public boolean queue(String partner, String id, String expectedStatus, String note) {
        return jdbc.update("UPDATE edi_order855_job SET status='QUEUED',detail=?,updated_at=? WHERE partner_code=? AND id=? AND status=?", note, System.currentTimeMillis(), partner, id, expectedStatus) == 1;
    }
    public boolean claim(String partner, String id, String owner, long deadline) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            long now = System.currentTimeMillis();
            if (jdbc.update("UPDATE edi_order855_job SET status='SENDING',owner=?,lease_until=?,updated_at=? WHERE partner_code=? AND id=? AND status='QUEUED' AND EXISTS (SELECT 1 FROM edi_order855_workflow w WHERE w.partner_code=edi_order855_job.partner_code AND w.enabled=TRUE) AND EXISTS (SELECT 1 FROM edi_order855_config c WHERE c.partner_code=edi_order855_job.partner_code AND c.enabled=TRUE)", owner, deadline, now, partner, id) != 1) return false;
            jdbc.update("INSERT INTO edi_order855_attempt(id,job_id,status,detail,review_note,started_at) VALUES(?,?,'SENDING','已取得发送租约',?,?)", owner, id, get(partner, id).detail(), now);
            return true;
        }));
    }
    public boolean owns(String id, String owner, long now) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM edi_order855_job WHERE id=? AND owner=? AND status='SENDING' AND lease_until>?", Integer.class, id, owner, now) == 1;
    }
    public void finish(String id, String owner, String status, String eventId, String detail) {
        tx.executeWithoutResult(s -> {
            long now = System.currentTimeMillis();
            if (jdbc.update("UPDATE edi_order855_job SET status=?,event_id=?,detail=?,updated_at=?,owner=NULL,lease_until=NULL WHERE id=? AND owner=? AND status='SENDING' AND lease_until>?", status, eventId, detail, now, id, owner, now) == 1)
                jdbc.update("UPDATE edi_order855_attempt SET status=?,event_id=?,detail=?,finished_at=? WHERE id=? AND status='SENDING'", status, eventId, detail, now, owner);
        });
    }
    public boolean completeAsyncMdn(String partner, String eventId, String toStatus, String detail) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            long now = System.currentTimeMillis();
            int updated = jdbc.update("UPDATE edi_order855_job SET status=?,detail=?,updated_at=? WHERE partner_code=? AND event_id=? AND status='WAITING_MDN'", toStatus, detail, now, partner, eventId);
            if (updated > 0) {
                jdbc.update("UPDATE edi_order855_attempt SET status=?,detail=?,finished_at=? WHERE event_id=? AND status='WAITING_MDN'", toStatus, detail, now, eventId);
            }
            return updated > 0;
        }));
    }
    public java.util.Optional<String> findJobIdByEvent(String partner, String eventId) {
        var rows = jdbc.queryForList("SELECT id FROM edi_order855_job WHERE partner_code=? AND event_id=? LIMIT 1", String.class, partner, eventId);
        return rows.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(rows.get(0));
    }
    public void recover(long now) {
        recoverAndReport(now);
    }
    public List<ExpiredSending> recoverAndReport(long now) {
        return tx.execute(s -> {
            var recovered = new ArrayList<ExpiredSending>();
            var rows = jdbc.query(
                    "SELECT id,partner_code,owner FROM edi_order855_job WHERE status='SENDING' AND lease_until<=?",
                    (r, n) -> new String[]{r.getString("id"), r.getString("partner_code"), r.getString("owner")},
                    now);
            for (String[] row : rows) {
                String detail = "发送租约过期，送达情况待核对；不自动重发";
                if (jdbc.update("UPDATE edi_order855_job SET status='UNCONFIRMED',detail=?,updated_at=?,owner=NULL,lease_until=NULL WHERE id=? AND owner=? AND status='SENDING' AND lease_until<=?", detail, now, row[0], row[2], now) == 1) {
                    jdbc.update("UPDATE edi_order855_attempt SET status='UNCONFIRMED',detail=?,finished_at=? WHERE id=? AND status='SENDING'", detail, now, row[2]);
                    recovered.add(new ExpiredSending(row[0], row[1]));
                }
            }
            return List.copyOf(recovered);
        });
    }
    private Job job(ResultSet r, int n) throws SQLException {
        return new Job(r.getString("id"), r.getString("partner_code"), r.getString("order_id"), r.getString("purchase_order"), r.getString("payload_hash"), r.getString("json_body"), r.getString("x12_body"), r.getString("status"), r.getString("event_id"), r.getString("detail"), r.getLong("created_at"), r.getLong("updated_at"));
    }
}
