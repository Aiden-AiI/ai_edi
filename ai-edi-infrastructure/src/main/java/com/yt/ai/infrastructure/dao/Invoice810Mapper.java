package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository.Attempt;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository.Configuration;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository.Job;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository.OrderKey;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository.Page;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository.Workflow;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** EDI 810 发票配置、工作流开关与任务/尝试原子状态流转 JDBC Mapper。 */
public class Invoice810Mapper {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public Invoice810Mapper(DataSource source, boolean initialize) {
        this.jdbc = new JdbcTemplate(source);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        if (initialize) {
            try (var stream = getClass().getResourceAsStream("/db/invoice810.sql")) {
                if (stream == null) {
                    throw new IllegalStateException("Missing invoice810 schema");
                }
                for (String statement : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!statement.isBlank()) {
                        SchemaIndexes.execute(source, jdbc, statement);
                    }
                }
            } catch (Exception e) {
                throw new IllegalStateException("810数据库初始化失败", e);
            }
        }
    }

    public Workflow workflow(String partner) {
        var rows = jdbc.query(
                "SELECT enabled,revision,updated_at FROM edi_invoice810_workflow WHERE partner_code=?",
                (r, n) -> new Workflow(r.getBoolean("enabled"), r.getInt("revision"), r.getLong("updated_at")),
                partner);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Workflow attachWorkflow(String partner) {
        long now = System.currentTimeMillis();
        try {
            jdbc.update(
                    "INSERT INTO edi_invoice810_workflow(partner_code,enabled,revision,updated_at) VALUES(?,TRUE,1,?)",
                    partner,
                    now);
        } catch (DuplicateKeyException ignored) {
            // Preserve existing enabled/revision state on repeated publish.
        }
        return workflow(partner);
    }

    public boolean updateWorkflow(String partner, boolean enabled, int revision) {
        return jdbc.update(
                "UPDATE edi_invoice810_workflow SET enabled=?,revision=revision+1,updated_at=? WHERE partner_code=? AND revision=?",
                enabled,
                System.currentTimeMillis(),
                partner,
                revision) == 1;
    }

    public Configuration configuration(String partner) {
        var rows = jdbc.query(
                "SELECT enabled,auto_send,token_hash,require_order_match,amount_tolerance,updated_at FROM edi_invoice810_config WHERE partner_code=?",
                (r, n) -> new Configuration(
                        r.getBoolean("enabled"),
                        r.getBoolean("auto_send"),
                        r.getString("token_hash"),
                        r.getBoolean("require_order_match"),
                        r.getBigDecimal("amount_tolerance"),
                        r.getLong("updated_at")),
                partner);
        return rows.isEmpty()
                ? new Configuration(false, false, "", false, new BigDecimal("0.0100"), 0L)
                : rows.get(0);
    }

    public void configure(String partner, Configuration c) {
        long now = System.currentTimeMillis();
        BigDecimal tol = c.amountTolerance() == null ? new BigDecimal("0.0100") : c.amountTolerance();
        int updated = jdbc.update(
                "UPDATE edi_invoice810_config SET enabled=?,auto_send=?,token_hash=?,require_order_match=?,amount_tolerance=?,updated_at=? WHERE partner_code=?",
                c.enabled(),
                c.autoSend(),
                c.tokenHash(),
                c.requireOrderMatch(),
                tol,
                now,
                partner);
        if (updated == 0) {
            try {
                jdbc.update(
                        "INSERT INTO edi_invoice810_config(partner_code,enabled,auto_send,token_hash,require_order_match,amount_tolerance,updated_at) VALUES(?,?,?,?,?,?,?)",
                        partner,
                        c.enabled(),
                        c.autoSend(),
                        c.tokenHash(),
                        c.requireOrderMatch(),
                        tol,
                        now);
            } catch (DuplicateKeyException dup) {
                jdbc.update(
                        "UPDATE edi_invoice810_config SET enabled=?,auto_send=?,token_hash=?,require_order_match=?,amount_tolerance=?,updated_at=? WHERE partner_code=?",
                        c.enabled(),
                        c.autoSend(),
                        c.tokenHash(),
                        c.requireOrderMatch(),
                        tol,
                        now,
                        partner);
            }
        }
    }

    public Job createOrGet(Job j) {
        try {
            jdbc.update(
                    "INSERT INTO edi_invoice810_job(id,partner_code,invoice_no,po_number,asn_number,idempotency_key,environment,payload_hash,payload_json,x12_body,status,event_id,total_amount,currency_code,line_count,mapping_profile,detail,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    j.id(),
                    j.partnerCode(),
                    j.invoiceNo(),
                    j.poNumber(),
                    j.asnNumber(),
                    j.idempotencyKey(),
                    j.environment(),
                    j.payloadHash(),
                    j.payloadJson(),
                    j.x12(),
                    j.status(),
                    j.eventId(),
                    j.totalAmount(),
                    j.currencyCode(),
                    j.lineCount(),
                    j.mappingProfile(),
                    truncate(j.detail(), 1000),
                    j.createdAt(),
                    j.updatedAt());
            return j;
        } catch (DuplicateKeyException dup) {
            var byIdem = jdbc.query(
                    "SELECT * FROM edi_invoice810_job WHERE partner_code=? AND idempotency_key=?",
                    this::jobRow,
                    j.partnerCode(),
                    j.idempotencyKey());
            if (!byIdem.isEmpty()) {
                return byIdem.get(0);
            }
            var byNo = jdbc.query(
                    "SELECT * FROM edi_invoice810_job WHERE partner_code=? AND environment=? AND invoice_no=?",
                    this::jobRow,
                    j.partnerCode(),
                    j.environment(),
                    j.invoiceNo());
            if (!byNo.isEmpty()) {
                return byNo.get(0);
            }
            throw dup;
        }
    }

    public Job get(String partner, String id) {
        var rows = jdbc.query(
                "SELECT * FROM edi_invoice810_job WHERE partner_code=? AND id=?",
                this::jobRow,
                partner,
                id);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("810发票任务不存在");
        }
        return rows.get(0);
    }

    public Page browse(
            String partner,
            int page,
            int size,
            String invoiceNo,
            String poNumber,
            String status,
            String environment,
            Set<String> allowedPartners) {
        if (allowedPartners != null && allowedPartners.isEmpty()) {
            return new Page(List.of(), 0L, page, size);
        }
        var clauses = new ArrayList<String>();
        var args = new ArrayList<Object>();
        if (partner != null && !partner.isBlank()) {
            clauses.add("partner_code=?");
            args.add(partner.trim());
        }
        if (allowedPartners != null && !allowedPartners.contains("*")) {
            String placeholders = String.join(",", Collections.nCopies(allowedPartners.size(), "?"));
            clauses.add("partner_code IN (" + placeholders + ")");
            args.addAll(allowedPartners);
        }
        if (invoiceNo != null && !invoiceNo.isBlank()) {
            clauses.add("invoice_no LIKE ?");
            args.add("%" + invoiceNo.trim() + "%");
        }
        if (poNumber != null && !poNumber.isBlank()) {
            clauses.add("po_number LIKE ?");
            args.add("%" + poNumber.trim() + "%");
        }
        if (status != null && !status.isBlank()) {
            clauses.add("status=?");
            args.add(status.trim());
        }
        if (environment != null && !environment.isBlank()) {
            clauses.add("environment=?");
            args.add(environment.trim());
        }
        String where = clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM edi_invoice810_job" + where, Long.class, args.toArray());
        var pageArgs = new ArrayList<Object>(args);
        pageArgs.add(size);
        pageArgs.add((page - 1) * size);
        var rows = jdbc.query(
                "SELECT * FROM edi_invoice810_job" + where + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",
                this::jobRow,
                pageArgs.toArray());
        return new Page(rows, total == null ? 0L : total, page, size);
    }

    public List<Job> forOrders(List<OrderKey> orders) {
        if (orders == null || orders.isEmpty()) {
            return List.of();
        }
        if (orders.size() > 100) {
            throw new IllegalArgumentException("订单关联发票查询单批最多100条");
        }
        var clauses = new ArrayList<String>();
        var args = new ArrayList<Object>();
        for (var k : orders) {
            clauses.add("(partner_code=? AND po_number=?)");
            args.add(k.partnerCode());
            args.add(k.purchaseOrder());
        }
        return jdbc.query(
                "SELECT * FROM edi_invoice810_job WHERE " + String.join(" OR ", clauses) + " ORDER BY updated_at DESC,id DESC",
                this::jobRow,
                args.toArray());
    }

    public List<String> x12ForEvent(String partner, String eventId) {
        return jdbc.queryForList(
                "SELECT j.x12_body FROM edi_invoice810_job j WHERE j.partner_code=? AND (j.event_id=? OR EXISTS (SELECT 1 FROM edi_invoice810_attempt a WHERE a.job_id=j.id AND a.event_id=?)) LIMIT 2",
                String.class,
                partner,
                eventId,
                eventId);
    }

    public List<Attempt> attempts(String partner, String id) {
        get(partner, id);
        return jdbc.query(
                "SELECT * FROM edi_invoice810_attempt WHERE job_id=? ORDER BY started_at DESC,id DESC",
                (r, n) -> new Attempt(
                        r.getString("id"),
                        r.getString("job_id"),
                        r.getString("status"),
                        r.getString("event_id"),
                        r.getString("detail"),
                        r.getString("review_note"),
                        r.getLong("started_at"),
                        r.getObject("finished_at", Long.class)),
                id);
    }

    public List<Job> candidates(int limit) {
        return jdbc.query(
                "SELECT j.* FROM edi_invoice810_job j JOIN edi_invoice810_config c ON c.partner_code=j.partner_code JOIN edi_invoice810_workflow w ON w.partner_code=j.partner_code WHERE j.status='QUEUED' AND c.enabled=TRUE AND w.enabled=TRUE ORDER BY j.created_at LIMIT ?",
                this::jobRow,
                limit);
    }

    public boolean queue(String partner, String id, String expectedStatus, String note) {
        return jdbc.update(
                "UPDATE edi_invoice810_job SET status='QUEUED',detail=?,updated_at=? WHERE partner_code=? AND id=? AND status=?",
                truncate(note, 1000),
                System.currentTimeMillis(),
                partner,
                id,
                expectedStatus) == 1;
    }

    public boolean claim(String partner, String id, String owner, long deadline) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            long now = System.currentTimeMillis();
            int updated = jdbc.update(
                    "UPDATE edi_invoice810_job SET status='SENDING',owner=?,lease_until=?,updated_at=? WHERE partner_code=? AND id=? AND status='QUEUED' AND EXISTS (SELECT 1 FROM edi_invoice810_workflow w WHERE w.partner_code=edi_invoice810_job.partner_code AND w.enabled=TRUE) AND EXISTS (SELECT 1 FROM edi_invoice810_config c WHERE c.partner_code=edi_invoice810_job.partner_code AND c.enabled=TRUE)",
                    owner,
                    deadline,
                    now,
                    partner,
                    id);
            if (updated != 1) {
                return false;
            }
            jdbc.update(
                    "INSERT INTO edi_invoice810_attempt(id,job_id,status,detail,review_note,started_at) VALUES(?,?,'SENDING','已取得发送租约',?,?)",
                    owner,
                    id,
                    truncate(get(partner, id).detail(), 1000),
                    now);
            return true;
        }));
    }

    public boolean owns(String id, String owner, long now) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM edi_invoice810_job WHERE id=? AND owner=? AND status='SENDING' AND lease_until>?",
                Integer.class,
                id,
                owner,
                now);
        return count != null && count == 1;
    }

    public void finish(String id, String owner, String status, String eventId, String detail) {
        tx.executeWithoutResult(s -> {
            long now = System.currentTimeMillis();
            if (jdbc.update(
                    "UPDATE edi_invoice810_job SET status=?,event_id=?,detail=?,updated_at=?,owner=NULL,lease_until=NULL WHERE id=? AND owner=? AND status='SENDING' AND lease_until>?",
                    status,
                    eventId,
                    truncate(detail, 1000),
                    now,
                    id,
                    owner,
                    now) == 1) {
                jdbc.update(
                        "UPDATE edi_invoice810_attempt SET status=?,event_id=?,detail=?,finished_at=? WHERE id=? AND status='SENDING'",
                        status,
                        eventId,
                        truncate(detail, 1000),
                        now,
                        owner);
            }
        });
    }

    public boolean completeAsyncMdn(String partner, String eventId, String toStatus, String detail) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            long now = System.currentTimeMillis();
            int updated = jdbc.update(
                    "UPDATE edi_invoice810_job SET status=?,detail=?,updated_at=? WHERE partner_code=? AND event_id=? AND status='WAITING_MDN'",
                    toStatus,
                    truncate(detail, 1000),
                    now,
                    partner,
                    eventId);
            if (updated > 0) {
                jdbc.update(
                        "UPDATE edi_invoice810_attempt SET status=?,detail=?,finished_at=? WHERE event_id=? AND status='WAITING_MDN'",
                        toStatus,
                        truncate(detail, 1000),
                        now,
                        eventId);
            }
            return updated > 0;
        }));
    }

    public java.util.Optional<String> findJobIdByEvent(String partner, String eventId) {
        var rows = jdbc.queryForList(
                "SELECT id FROM edi_invoice810_job WHERE partner_code=? AND event_id=? LIMIT 1",
                String.class,
                partner,
                eventId);
        return rows.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(rows.get(0));
    }

    public void recover(long now) {
        recoverAndReport(now);
    }

    public List<com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository.ExpiredSending> recoverAndReport(long now) {
        return tx.execute(s -> {
            var recovered = new ArrayList<com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository.ExpiredSending>();
            var rows = jdbc.query(
                    "SELECT id,partner_code,owner FROM edi_invoice810_job WHERE status='SENDING' AND lease_until<=?",
                    (r, n) -> new String[]{r.getString("id"), r.getString("partner_code"), r.getString("owner")},
                    now);
            for (String[] row : rows) {
                String detail = "发送租约过期，送达情况待核对；不自动重发";
                if (jdbc.update(
                        "UPDATE edi_invoice810_job SET status='UNCONFIRMED',detail=?,updated_at=?,owner=NULL,lease_until=NULL WHERE id=? AND owner=? AND status='SENDING' AND lease_until<=?",
                        detail,
                        now,
                        row[0],
                        row[2],
                        now) == 1) {
                    jdbc.update(
                            "UPDATE edi_invoice810_attempt SET status='UNCONFIRMED',detail=?,finished_at=? WHERE id=? AND status='SENDING'",
                            detail,
                            now,
                            row[2]);
                    recovered.add(new com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository.ExpiredSending(row[0], row[1]));
                }
            }
            return List.copyOf(recovered);
        });
    }

    private Job jobRow(ResultSet r, int n) throws SQLException {
        return new Job(
                r.getString("id"),
                r.getString("partner_code"),
                r.getString("invoice_no"),
                r.getString("po_number"),
                r.getString("asn_number"),
                r.getString("idempotency_key"),
                r.getString("environment"),
                r.getString("payload_hash"),
                r.getString("payload_json"),
                r.getString("x12_body"),
                r.getString("status"),
                r.getString("event_id"),
                r.getBigDecimal("total_amount"),
                r.getString("currency_code"),
                r.getInt("line_count"),
                r.getString("mapping_profile"),
                r.getString("detail"),
                r.getLong("created_at"),
                r.getLong("updated_at"));
    }

    private static String truncate(String val, int maxLen) {
        if (val == null) return "";
        return val.length() <= maxLen ? val : val.substring(0, maxLen);
    }
}
