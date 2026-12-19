package com.yt.ai.infrastructure.dao;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository.Attempt;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository.Inbox;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository.Page;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository.ShipmentOrder;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository.ShipmentOrderKey;
import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.types.enums.OrderJobState;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Relational queue. Claims and terminal writes use owner fencing; no transaction contains network I/O.
 */
public class Order850Mapper {

    private final JdbcTemplate jdbc;

    private final TransactionTemplate tx;

    private final ObjectMapper json;


    public Order850Mapper(DataSource dataSource, ObjectMapper json) {
        this(dataSource, json, true);
    }


    public Order850Mapper(DataSource dataSource, ObjectMapper json, boolean initialize) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.json = json;
        if (!initialize)
            return;
        // MySQL does not support CREATE INDEX IF NOT EXISTS. Use metadata to initialize indexes safely.
        try (var stream = getClass().getResourceAsStream("/db/order850.sql")) {
            if (stream == null)
                throw new IllegalStateException("Missing order850 schema");
            for (String sql : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                sql = sql.trim();
                if (sql.isEmpty())
                    continue;
                if (sql.startsWith("CREATE INDEX IF NOT EXISTS ")) {
                    String[] parts = sql.split("\\s+");
                    String index = parts[5], table = parts[7].split("\\(")[0];
                    boolean exists = false;
                    try (var connection = dataSource.getConnection();
                        var indexes = connection.getMetaData().getIndexInfo(connection.getCatalog(), null, table, false, false)) {
                        while (indexes.next()) if (index.equalsIgnoreCase(indexes.getString("INDEX_NAME")))
                            exists = true;
                    }
                    if (!exists)
                        try {
                            jdbc.execute(sql.replace("INDEX IF NOT EXISTS", "INDEX"));
                        } catch (DataAccessException ex) {
                            // Another instance may have initialized this exact index concurrently.
                            boolean found = false;
                            try (var connection = dataSource.getConnection();
                                var indexes = connection.getMetaData().getIndexInfo(connection.getCatalog(), null, table, false, false)) {
                                while (indexes.next()) if (index.equalsIgnoreCase(indexes.getString("INDEX_NAME")))
                                    found = true;
                            }
                            if (!found)
                                throw ex;
                        }
                } else
                    jdbc.execute(sql);
            }
            try (var connection=dataSource.getConnection()) {
                var metadata=connection.getMetaData();
                String table=metadata.storesUpperCaseIdentifiers()?"EDI_X12_ACK_EXPECTED":"edi_x12_ack_expected";
                String column=metadata.storesUpperCaseIdentifiers()?"TRANSACTIONS_JSON":"transactions_json";
                try(var columns=metadata.getColumns(connection.getCatalog(),null,table,column)) {
                    if(!columns.next()) jdbc.execute("ALTER TABLE edi_x12_ack_expected ADD COLUMN transactions_json LONGTEXT");
                }
                String archiveTable=metadata.storesUpperCaseIdentifiers()?"EDI_AI_RECORD_ARCHIVE":"edi_ai_record_archive";
                String versionColumn=metadata.storesUpperCaseIdentifiers()?"INTEGRITY_VERSION":"integrity_version";
                try(var columns=metadata.getColumns(connection.getCatalog(),null,archiveTable,versionColumn)) {
                    if(!columns.next()) jdbc.execute("ALTER TABLE edi_ai_record_archive ADD COLUMN integrity_version INT NOT NULL DEFAULT 0");
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("850数据库结构初始化失败", e);
        }
    }

    public <T> T transaction(Callable<T> action) {
        return tx.execute(status -> {
            try {
                return action.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private long time(String value) {
        return Instant.parse(value).toEpochMilli();
    }

    private String time(long value) {
        return Instant.ofEpochMilli(value).toString();
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private <T> T decode(String value, Class<T> type) {
        try {
            return json.readValue(value, type);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Order850Models.Job job(ResultSet r) throws SQLException {
        return new Order850Models.Job(r.getString("id"), r.getString("source_id"), r.getString("partner_code"), r.getString("order_id"), r.getString("usage_indicator"), r.getString("payload_hash"), decode(r.getString("body_json"), JsonNode.class), r.getString("status"), r.getString("detail"), time(r.getLong("updated_at")));
    }

    private Order850Models.Source source(ResultSet r, boolean xml) throws SQLException {
        return new Order850Models.Source(r.getString("id"), r.getString("partner_code"), r.getString("message_id"), r.getString("status"), r.getString("detail"), xml ? r.getString("xml_data") : null, time(r.getLong("updated_at")));
    }

    private Order850Models.Run run(ResultSet r) throws SQLException {
        return new Order850Models.Run(r.getString("id"), r.getString("partner_code"), r.getString("message_id"), r.getInt("revision"), List.of(decode(r.getString("steps_json"), Order850Models.Step[].class)), time(r.getLong("updated_at")));
    }

    public List<ShipmentOrder> shipmentOrders(List<ShipmentOrderKey> keys) {
        if (keys.isEmpty()) return List.of();
        if (keys.size() > 100) throw new IllegalArgumentException("订单核对单批最多100条");
        var clauses = new ArrayList<String>();
        var args = new ArrayList<Object>();
        for (var key : keys) {
            clauses.add("(j.partner_code=? AND j.order_id=?)");
            args.add(key.partnerCode()); args.add(key.purchaseOrder());
        }
        return jdbc.query("SELECT j.*,s.xml_data FROM edi_850_job j LEFT JOIN edi_850_source s ON s.id=j.source_id WHERE " + String.join(" OR ", clauses) + " ORDER BY j.updated_at DESC,j.id DESC",
            (r,n) -> new ShipmentOrder(job(r),r.getString("xml_data")),args.toArray());
    }

    public Order850Models.Job job(String id) {
        var rows = jdbc.query("SELECT * FROM edi_850_job WHERE id=?", (r, n) -> job(r), id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public List<Order850Models.Job> jobsByIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<String> unique = ids.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (unique.isEmpty()) {
            return List.of();
        }
        // 分批 IN 查询（每批 <= 1000），避免循环逐条查库并符合 MySQL 批量查询规范
        List<Order850Models.Job> rows = new ArrayList<>(unique.size());
        for (int start = 0; start < unique.size(); start += 1000) {
            List<String> batch = unique.subList(start, Math.min(unique.size(), start + 1000));
            String placeholders = String.join(",", java.util.Collections.nCopies(batch.size(), "?"));
            rows.addAll(jdbc.query("SELECT * FROM edi_850_job WHERE id IN (" + placeholders + ")", (r, n) -> job(r), batch.toArray()));
        }
        return rows;
    }

    public Order850Models.Job lockedJob(String id) {
        var rows = jdbc.query("SELECT * FROM edi_850_job WHERE id=? FOR UPDATE", (row, index) -> job(row), id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public boolean insertJob(Order850Models.Job j) {
        return insertJob(j, encode(j.body()));
    }

    public boolean insertJob(Order850Models.Job j, String bodyJson) {
        try {
            long firstReceivedAt = time(j.timestamp());
            // received_at 仅在订单首次插入时写入不可变 UTC 毫秒时间戳，后续任何 UPDATE（重试/状态推进/核对）严禁改写
            jdbc.update("INSERT INTO edi_850_job(id,source_id,partner_code,order_id,usage_indicator,payload_hash,body_json,status,detail,received_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)", j.id(), j.sourceId(), j.partnerCode(), j.orderId(), j.usageIndicator(), j.payloadHash(), bodyJson, j.status(), j.detail(), firstReceivedAt, firstReceivedAt);
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    public void source(Order850Models.Source s) {
        int updated = jdbc.update("UPDATE edi_850_source SET status=?,detail=?,xml_data=?,updated_at=? WHERE id=?", s.status(), s.detail(), s.xml(), time(s.timestamp()), s.id());
        if (updated == 0)
            jdbc.update("INSERT INTO edi_850_source(id,partner_code,message_id,status,detail,xml_data,updated_at) VALUES(?,?,?,?,?,?,?)", s.id(), s.partnerCode(), s.messageId(), s.status(), s.detail(), s.xml(), time(s.timestamp()));
    }

    public Order850Models.Source source(String id) {
        var rows = jdbc.query("SELECT * FROM edi_850_source WHERE id=?", (r, n) -> source(r, true), id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public void run(Order850Models.Run r) {
        int updated = jdbc.update("UPDATE edi_850_run SET revision=?,steps_json=?,updated_at=? WHERE id=?", r.revision(), encode(r.steps()), time(r.timestamp()), r.id());
        if (updated == 0)
            jdbc.update("INSERT INTO edi_850_run(id,partner_code,message_id,revision,steps_json,updated_at) VALUES(?,?,?,?,?,?)", r.id(), r.partnerCode(), r.messageId(), r.revision(), encode(r.steps()), time(r.timestamp()));
    }

    public Order850Models.Run run(String id) {
        var rows = jdbc.query("SELECT * FROM edi_850_run WHERE id=?", (r, n) -> run(r), id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public List<Order850Models.Run> runs(String code) {
        return jdbc.query("SELECT * FROM edi_850_run WHERE partner_code=? ORDER BY updated_at DESC,id DESC LIMIT 100", (r, n) -> run(r), code);
    }

    public List<Order850Models.Job> related(String sourceId) {
        return jdbc.query("SELECT * FROM edi_850_job WHERE source_id=? ORDER BY id", (r, n) -> job(r), sourceId);
    }

    private String where(String partner, String status, String query, List<Object> args, java.util.Set<String> allowedPartners) {
        String w = " WHERE 1=1";
        if (partner != null && !partner.isBlank()) {
            w += " AND partner_code=?";
            args.add(partner);
        }
        if (allowedPartners != null && !allowedPartners.contains("*")) {
            String placeholders = String.join(",", java.util.Collections.nCopies(allowedPartners.size(), "?"));
            w += " AND partner_code IN (" + placeholders + ")";
            args.addAll(allowedPartners);
        }
        if (status != null && !status.isBlank()) {
            if ("PENDING".equals(status))
                w += " AND status IN ('READY','PAUSED')";
            else {
                w += " AND status=?";
                args.add(status);
            }
        }
        if (query != null && !query.isBlank()) {
            w += " AND order_id LIKE ? ESCAPE '!'";
            args.add("%" + query.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        return w;
    }

    public Page<Order850Models.Job> jobs(String partner, String status, String query, int page, int size) {
        return jobs(partner, status, query, page, size, null);
    }

    public Page<Order850Models.Job> jobs(String partner, String status, String query, int page, int size, java.util.Set<String> allowedPartners) {
        validatePage(page, size);
        if (allowedPartners != null && allowedPartners.isEmpty()) {
            return new Page<>(List.of(), 0L, page, size, Map.of());
        }
        var args = new ArrayList<Object>();
        String w = where(partner, status, query, args, allowedPartners);
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM edi_850_job" + w, Long.class, args.toArray());
        var values = new ArrayList<>(args);
        values.add(size);
        values.add((long) (page - 1) * size);
        var items = jdbc.query("SELECT * FROM edi_850_job" + w + " ORDER BY updated_at DESC,id DESC LIMIT ? OFFSET ?", (r, n) -> job(r), values.toArray());
        var countArgs = new ArrayList<Object>();
        String cw = where(partner, null, query, countArgs, allowedPartners);
        Map<String, Long> counts = new HashMap<>();
        jdbc.query("SELECT status,COUNT(*) AS n FROM edi_850_job" + cw + " GROUP BY status", r -> {
            counts.put(r.getString(1), r.getLong(2));
        }, countArgs.toArray());
        return new Page<>(items, total, page, size, counts);
    }

    /** 精确按 order_id 命中所属订单任务，避免 LIKE '%order%' 前缀重叠超过 100 条时漏判。 */
    public List<Order850Models.Job> exactOrderJobs(String partner, String orderId, java.util.Set<String> allowedPartners) {
        if (orderId == null || orderId.isBlank() || (allowedPartners != null && allowedPartners.isEmpty())) {
            return List.of();
        }
        var args = new ArrayList<Object>();
        String w = where(partner, null, null, args, allowedPartners) + " AND order_id=?";
        args.add(orderId);
        return jdbc.query("SELECT * FROM edi_850_job" + w + " ORDER BY updated_at DESC,id DESC LIMIT 100", (r, n) -> job(r), args.toArray());
    }

    public Page<Order850Models.Job> receivedJobs(String partner, long start, long end, String status, int page, int size) {
        return receivedJobs(partner, start, end, status, page, size, null);
    }

    public Page<Order850Models.Job> receivedJobs(String partner, long start, long end, String status, int page, int size, java.util.Set<String> allowedPartners) {
        validatePage(page, size);
        if (start < 0 || end < start || end - start > 31L * 86400000)
            throw new IllegalArgumentException("订单接收时间范围须为31天以内");
        if (allowedPartners != null && allowedPartners.isEmpty()) {
            return new Page<>(List.of(), 0L, page, size, Map.of());
        }
        var args = new ArrayList<Object>();
        String w = where(partner, status, null, args, allowedPartners);
        // 关联 edi_as2_event_index 时必须匹配 usage_indicator（兼容 H2 MODE=MySQL 与 MySQL 8，避免 JSON_UNQUOTE 兼容性报错），防止 T/P 同单号串单；
        // 当历史事件未写入 usageIndicator 字段时保留向后兼容。
        w += " AND EXISTS (SELECT 1 FROM edi_event_order_link l JOIN edi_as2_event_index e ON e.id=l.event_id WHERE l.order_id=edi_850_job.order_id AND e.partner_code=edi_850_job.partner_code AND e.direction='IN' AND e.event_time>=? AND e.event_time<=? AND (e.event_json LIKE CONCAT('%\"usageIndicator\":\"', edi_850_job.usage_indicator, '\"%') OR e.event_json LIKE CONCAT('%\"usageIndicator\": \"', edi_850_job.usage_indicator, '\"%') OR (e.event_json IS NOT NULL AND e.event_json NOT LIKE '%\"usageIndicator\"%')))";
        args.add(start);
        args.add(end);
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM edi_850_job" + w, Long.class, args.toArray());
        Map<String, Long> counts = new HashMap<>();
        jdbc.query("SELECT status,COUNT(*) FROM edi_850_job" + w + " GROUP BY status", rs -> {
            counts.put(rs.getString(1), rs.getLong(2));
        }, args.toArray());
        args.add(size);
        args.add((long) (page - 1) * size);
        var items = jdbc.query("SELECT * FROM edi_850_job" + w + " ORDER BY updated_at DESC,id DESC LIMIT ? OFFSET ?", (rs, n) -> job(rs), args.toArray());
        return new Page<>(items, total, page, size, counts);
    }

    /**
     * 基于不可变 (received_at, id) 的键集游标分页扫描（匹配 idx_850_job_recv_cursor），
     * 严禁用 updated_at 冒充 received_at。
     */
    public List<com.yt.ai.domain.order.adapter.repository.IOrder850Repository.ReceivedCursorItem> scanReceivedByCursor(
            long windowStartMs, long windowEndMs, Long cursorReceivedAt, String cursorId, int limit) {
        int safeLimit = Math.min(1000, Math.max(1, limit));
        StringBuilder sql = new StringBuilder(
                "SELECT * FROM edi_850_job WHERE received_at IS NOT NULL AND received_at>=? AND received_at<=?");
        List<Object> args = new ArrayList<>();
        args.add(windowStartMs);
        args.add(windowEndMs);
        if (cursorReceivedAt != null) {
            sql.append(" AND (received_at>? OR (received_at=? AND id>?))");
            args.add(cursorReceivedAt);
            args.add(cursorReceivedAt);
            args.add(cursorId == null ? "" : cursorId);
        }
        sql.append(" ORDER BY received_at ASC, id ASC LIMIT ?");
        args.add(safeLimit);
        return jdbc.query(
                sql.toString(),
                (rs, n) -> new com.yt.ai.domain.order.adapter.repository.IOrder850Repository.ReceivedCursorItem(
                        job(rs), rs.getLong("received_at")),
                args.toArray());
    }

    public long countLegacyMissingReceivedAt() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM edi_850_job WHERE received_at IS NULL", Long.class);
        return count == null ? 0L : count;
    }

    public Page<Order850Models.Source> sources(String partner, int page, int size) {
        return sources(partner, page, size, null);
    }

    public Page<Order850Models.Source> sources(String partner, int page, int size, java.util.Set<String> allowedPartners) {
        validatePage(page, size);
        if (allowedPartners != null && allowedPartners.isEmpty()) {
            return new Page<>(List.of(), 0L, page, size, Map.of());
        }
        var args = new ArrayList<Object>();
        String w = where(partner, null, null, args, allowedPartners);
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM edi_850_source" + w, Long.class, args.toArray());
        args.add(size);
        args.add((long) (page - 1) * size);
        var items = jdbc.query("SELECT id,partner_code,message_id,status,detail,updated_at FROM edi_850_source" + w + " ORDER BY updated_at DESC,id DESC LIMIT ? OFFSET ?", (r, n) -> source(r, false), args.toArray());
        return new Page<>(items, total, page, size, Map.of());
    }

    private void validatePage(int page, int size) {
        if (page < 1 || page > 1000000 || size < 1 || size > 100)
            throw new IllegalArgumentException("分页参数须为page>=1、size=1至100");
    }

    public void enqueue(String id, String partner, String message) {
        try {
            jdbc.update("INSERT INTO edi_850_inbox(id,partner_code,message_id,status,updated_at) VALUES(?,?,?,'READY',?)", id, partner, message, System.currentTimeMillis());
        } catch (DuplicateKeyException ignored) {
        }
    }


    public List<Inbox> inboxCandidates(int limit) {
        return jdbc.query("SELECT id,partner_code,message_id FROM edi_850_inbox WHERE status IN ('READY','WAITING') AND available_at<=? ORDER BY updated_at,id LIMIT ?", (r, n) -> new Inbox(r.getString(1), r.getString(2), r.getString(3)), System.currentTimeMillis(), limit);
    }

    public void wake(String partner) {
        jdbc.update("UPDATE edi_850_inbox SET available_at=0 WHERE partner_code=? AND status='WAITING'", partner);
    }

    public boolean claimInbox(String id, String owner, long lease) {
        long now = System.currentTimeMillis();
        return jdbc.update("UPDATE edi_850_inbox SET status='PROCESSING',owner=?,lease_until=?,updated_at=? WHERE id=? AND status IN ('READY','WAITING') AND available_at<=?", owner, now + lease, now, id, now) == 1;
    }

    public void finishInbox(String id, String owner, boolean waiting, String detail) {
        if (jdbc.update("UPDATE edi_850_inbox SET status=?,owner=NULL,lease_until=0,available_at=?,detail=?,updated_at=? WHERE id=? AND owner=?", waiting ? "WAITING" : "DONE", System.currentTimeMillis() + 5000, detail, System.currentTimeMillis(), id, owner) != 1)
            throw new IllegalStateException("接收任务归属已变更");
    }

    public boolean ownsInbox(String id, String owner) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM edi_850_inbox WHERE id=? AND owner=? AND lease_until>?", Long.class, id, owner, System.currentTimeMillis()) == 1;
    }

    /**
     * Must be called within the terminal transaction: the row lock fences recovery/claim.
     */
    public boolean lockInbox(String id, String owner) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Inbox ownership lock requires a transaction");
        }
        var rows = jdbc.query("SELECT status,owner,lease_until FROM edi_850_inbox WHERE id=? FOR UPDATE", (row, index) -> new InboxOwner(row.getString(1), row.getString(2), row.getLong(3)), id);
        return !rows.isEmpty() && "PROCESSING".equals(rows.get(0).status()) && owner.equals(rows.get(0).owner()) && rows.get(0).until() > System.currentTimeMillis();
    }

    private record InboxOwner(String status, String owner, long until) {
    }

    public List<Order850Models.Job> candidates(String partner, int limit) {
        return jdbc.query("SELECT * FROM edi_850_job WHERE partner_code=? AND status IN ('READY','PAUSED') ORDER BY updated_at,id LIMIT ?", (r, n) -> job(r), partner, limit);
    }





    public void recover() {
        transaction(() -> {
            recoverExpired();
            return null;
        });
    }

    private void recoverExpired() {
        long now = System.currentTimeMillis();
        jdbc.update("UPDATE edi_850_inbox SET status='READY',owner=NULL,lease_until=0,updated_at=? WHERE status='PROCESSING' AND lease_until<?", now, now);
        jdbc.update("UPDATE edi_850_job SET status='UNCONFIRMED',detail='执行租约过期，结果待核对；禁止自动重发',owner=NULL,lease_until=0,updated_at=? WHERE status='DISPATCHING' AND lease_until<?", now, now);
        // 先走 uk_850_attempt_inflight 唯一索引无锁扫描在途 attempt（稳态 0 行 0 锁），避免全表 X 锁及 job->attempt AB-BA 死锁
        List<String> inflightAttemptIds = jdbc.queryForList(
                "SELECT id FROM edi_850_attempt WHERE inflight_idempotency IS NOT NULL", String.class);
        if (inflightAttemptIds.isEmpty()) {
            return;
        }
        java.util.Set<String> activeJobOwners = new java.util.HashSet<>(jdbc.queryForList(
                "SELECT DISTINCT owner FROM edi_850_job WHERE status='DISPATCHING' AND owner IS NOT NULL", String.class));
        for (String attemptId : inflightAttemptIds) {
            if (!activeJobOwners.contains(attemptId)) {
                jdbc.update(
                        "UPDATE edi_850_attempt SET status='UNCONFIRMED',detail='执行中断或租约过期，需人工核对',finished_at=? WHERE id=? AND status='DISPATCHING' AND NOT EXISTS (SELECT 1 FROM edi_850_job j WHERE j.status='DISPATCHING' AND j.owner=?)",
                        now, attemptId, attemptId);
            }
        }
    }


    public List<Attempt> attempts(String partner, String jobId) {
        if (!jobId.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("订单任务ID无效");
        return jdbc.query("SELECT * FROM edi_850_attempt WHERE partner_code=? AND job_ids LIKE ? ORDER BY started_at DESC,id DESC LIMIT 100", (r, n) -> new Attempt(r.getString("id"), r.getString("status"), r.getString("detail"), time(r.getLong("started_at")), r.getLong("finished_at") == 0 ? null : time(r.getLong("finished_at")), r.getString("request_hash"), r.getString("idempotency_key")), partner, "%\"" + jobId + "\"%");
    }

    public void createAttempt(String owner, String partner, List<Order850Models.Job> jobs, String key, String hash) {
        try {
            jdbc.update("INSERT INTO edi_850_attempt(id,partner_code,job_ids,idempotency_key,request_hash,status,started_at) VALUES(?,?,?,?,?,'DISPATCHING',?)", owner, partner, encode(jobs.stream().map(Order850Models.Job::id).toList()), key, hash, System.currentTimeMillis());
        } catch (DuplicateKeyException conflict) {
            throw new IllegalStateException("并发在途，请等待或核对；任务未发送", conflict);
        }
    }

    public void finishAttempt(String owner, String status, String detail) {
        jdbc.update("UPDATE edi_850_attempt SET status=?,detail=?,finished_at=? WHERE id=? AND status='DISPATCHING'", status, detail, System.currentTimeMillis(), owner);
    }

    /**
     * AUD-P0-006: startup must not rewrite UNCONFIRMED. Kept as a no-op so leftover
     * callers cannot invent SYNCED. Legal transitions remain refreshResponse and resolve.
     */
    public void restoreBatchResponseDecisions() {
    }







    public String acquireSlot(String prefix, String owner, int count, long lease) {
        long now = System.currentTimeMillis();
        for (int i = 0; i < count; i++) {
            String key = prefix + ":" + i;
            try {
                jdbc.update("INSERT INTO edi_850_dispatch_slot(slot_key) VALUES(?)", key);
            } catch (DuplicateKeyException ignored) {
            }
            if (jdbc.update("UPDATE edi_850_dispatch_slot SET owner=?,lease_until=? WHERE slot_key=? AND (owner IS NULL OR lease_until<?)", owner, now + lease, key, now) == 1)
                return key;
        }
        return null;
    }

    public void releaseSlots(String owner) {
        jdbc.update("DELETE FROM edi_850_dispatch_slot WHERE owner=? AND slot_key LIKE 'as2-message:%'", owner);
        jdbc.update("UPDATE edi_850_dispatch_slot SET owner=NULL,lease_until=0 WHERE owner=?", owner);
    }







    public boolean migrated() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM edi_850_migration WHERE id='files-v1'", Long.class) > 0;
    }

    public void migrationDone() {
        try {
            jdbc.update("INSERT INTO edi_850_migration(id,completed_at) VALUES('files-v1',?)", System.currentTimeMillis());
        } catch (DuplicateKeyException ignored) {
        }
    }

    public Map<String, Object> metrics() {
        Map<String, Object> result = new LinkedHashMap<>();
        jdbc.query("SELECT status,COUNT(*) FROM edi_850_job GROUP BY status", r -> {
            result.put("jobs." + r.getString(1), r.getLong(2));
        });
        jdbc.query("SELECT status,COUNT(*) FROM edi_850_inbox GROUP BY status", r -> {
            result.put("inbox." + r.getString(1), r.getLong(2));
        });
        long oldest = jdbc.queryForObject("SELECT COALESCE(MIN(updated_at),0) FROM edi_850_job WHERE status IN ('READY','PAUSED')", Long.class);
        result.put("oldestPendingAgeMs", oldest == 0 ? 0 : System.currentTimeMillis() - oldest);
        result.put("dispatchActive", jdbc.queryForObject("SELECT COUNT(*) FROM edi_850_dispatch_slot WHERE slot_key LIKE 'global:%' AND owner IS NOT NULL AND lease_until>?", Long.class, System.currentTimeMillis()));
        result.put("finishedAttemptsLastMinute", jdbc.queryForObject("SELECT COUNT(*) FROM edi_850_attempt WHERE finished_at>=?", Long.class, System.currentTimeMillis() - 60000));
        return result;
    }

    public int claimJob(Order850Models.Job job, String owner, long lease, long now) {
        return jdbc.update("UPDATE edi_850_job SET status='DISPATCHING',owner=?,lease_until=?,detail=?,updated_at=? WHERE id=? AND status IN (?,?,?)",owner,now+lease,"已抢占任务并准备请求，不自动重发",now,job.id(),OrderJobState.READY.name(),OrderJobState.PAUSED.name(),OrderJobState.ERROR.name());
    }
    public int finishOwnedJob(String id, String owner, String status, String detail, long now) {
        return jdbc.update("UPDATE edi_850_job SET status=?,detail=?,updated_at=?,owner=NULL,lease_until=0 WHERE id=? AND owner=? AND status='DISPATCHING'",status,detail,now,id,owner);
    }

    public int[] finishOwnedJobsBatch(List<Order850Models.Job> jobs, String owner, String status, String detail, long now) {
        if (jobs == null || jobs.isEmpty()) {
            return new int[0];
        }
        // 使用 JDBC batchUpdate 按固定 owner/status 围栏批量更新，保留逐行影响数以观测归属失配；
        // 不用无差别 IN 批量更新，以便精确统计并返回失配订单 ID。
        List<Object[]> batchArgs = new ArrayList<>(jobs.size());
        for (var job : jobs) {
            batchArgs.add(new Object[] {status, detail, now, job.id(), owner});
        }
        return jdbc.batchUpdate(
                "UPDATE edi_850_job SET status=?,detail=?,updated_at=?,owner=NULL,lease_until=0 WHERE id=? AND owner=? AND status='DISPATCHING'",
                batchArgs);
    }
    public int updateResponseDecision(String partner, Order850Models.Job job, String status, String detail, long now) {
        return jdbc.update("UPDATE edi_850_job SET status=?,detail=?,updated_at=? WHERE id=? AND partner_code=? AND status=?",status,detail,now,job.id(),partner,job.status());
    }
    public int updateResolved(String id, String status, String detail, long now) {
        return jdbc.update("UPDATE edi_850_job SET status=?,detail=?,updated_at=?,owner=NULL,lease_until=0 WHERE id=? AND status='UNCONFIRMED'",status,detail,now,id);
    }
    public void ensureMigrationLock() {
        try { jdbc.update("INSERT INTO edi_850_migration(id,completed_at) VALUES('migration-lock',0)"); }
        catch (DuplicateKeyException existingLock) { /* Shared row serializes migration instances. */ }
    }
    public void lockMigration() {
        jdbc.queryForObject("SELECT completed_at FROM edi_850_migration WHERE id='migration-lock' FOR UPDATE",Long.class);
    }
}
