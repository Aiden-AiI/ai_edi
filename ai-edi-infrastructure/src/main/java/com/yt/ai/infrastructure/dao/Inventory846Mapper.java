package com.yt.ai.infrastructure.dao;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository.*;
import com.yt.ai.domain.inventory846.service.Inventory846Profile;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Inventory SQL and CAS task transitions are confined to the mapper. */
public class Inventory846Mapper {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    public Inventory846Mapper(DataSource source, ObjectMapper json, boolean initialize) {
        jdbc = new JdbcTemplate(source);
        this.json = json;
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        if (initialize)
            try (var input = getClass().getResourceAsStream("/db/inventory846.sql")) {
                for (String sql :
                        new String(input.readAllBytes(), StandardCharsets.UTF_8).split(";"))
                    if (!sql.isBlank()) jdbc.execute(sql);
            } catch (Exception e) {
                throw new IllegalStateException("846 schema initialization failed", e);
            }
    }

    private String encode(Configuration value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public Configuration configuration(String p) {
        var rows =
                jdbc.queryForList(
                        "SELECT document_json FROM edi_inventory846_config WHERE partner_code=?",
                        String.class,
                        p);
        if (rows.isEmpty()) return Configuration.empty();
        try {
            return json.readValue(rows.get(0), Configuration.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public void attach(String p) {
        try {
            jdbc.update(
                    "INSERT INTO edi_inventory846_config(partner_code,document_json) VALUES(?,?)",
                    p,
                    encode(
                            new Configuration(
                                    true,
                                    true,
                                    1,
                                    false,
                                    false,
                                    Inventory846Profile
                                            .sample())));
        } catch (DuplicateKeyException ignored) {
        }
    }

    public boolean configure(String p, int revision, Configuration value) {
        var old = configuration(p);
        if (old.revision() != revision) return false;
        return jdbc.update(
                        "UPDATE edi_inventory846_config SET document_json=? WHERE partner_code=?"
                            + " AND document_json=?",
                        encode(value),
                        p,
                        encode(old))
                == 1;
    }

    public Job createOrGet(Job j) {
        try {
            jdbc.update(
                    "INSERT INTO"
                        + " edi_inventory846_job(id,partner_code,request_key,filename,sha256,body_bytes,status,item_count,detail,event_id,created_at,updated_at,snapshot_json)"
                        + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    j.id(),
                    j.partner(),
                    j.requestKey(),
                    j.filename(),
                    j.sha256(),
                    j.bytes(),
                    j.status(),
                    j.items(),
                    j.detail(),
                    j.eventId(),
                    j.createdAt(),
                    j.updatedAt(),
                    j.snapshot());
            return j;
        } catch (DuplicateKeyException e) {
            var rows =
                    jdbc.query(
                            "SELECT * FROM edi_inventory846_job WHERE partner_code=? AND"
                                + " request_key=?",
                            this::job,
                            j.partner(),
                            j.requestKey());
            if (rows.isEmpty()) throw e;
            return rows.get(0);
        }
    }

    private Job job(ResultSet s, int n) throws SQLException {
        return new Job(
                s.getString("id"),
                s.getString("partner_code"),
                s.getString("filename"),
                s.getString("request_key"),
                s.getString("sha256"),
                s.getLong("body_bytes"),
                s.getString("status"),
                s.getLong("item_count"),
                s.getString("detail"),
                s.getString("event_id"),
                s.getLong("created_at"),
                s.getLong("updated_at"),
                s.getString("snapshot_json"));
    }

    public Job get(String p, String id) {
        var rows =
                jdbc.query(
                        "SELECT * FROM edi_inventory846_job WHERE partner_code=? AND id=?",
                        this::job,
                        p,
                        id);
        if (rows.isEmpty()) throw new NoSuchElementException("库存任务不存在");
        return rows.get(0);
    }

    public Job forEvent(String p, String event) {
        var rows =
                jdbc.query(
                        "SELECT * FROM edi_inventory846_job WHERE partner_code=? AND event_id=?",
                        this::job,
                        p,
                        event);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Page page(String p, String search, int page, int size) {
        return page(p, search, page, size, null);
    }

    public Page page(String p, String search, int page, int size, java.util.Set<String> allowedPartners) {
        if (allowedPartners != null && allowedPartners.isEmpty()) {
            return new Page(List.of(), 0L, page, size);
        }
        var args = new ArrayList<Object>();
        StringBuilder where = new StringBuilder(
                " WHERE (filename LIKE ? ESCAPE '!' OR request_key LIKE ? ESCAPE '!' OR id LIKE ? ESCAPE '!')");
        String term = "%" + search.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        args.add(term);
        args.add(term);
        args.add(term);
        if (p != null && !p.isBlank()) {
            where.append(" AND partner_code=?");
            args.add(p);
        }
        if (allowedPartners != null && !allowedPartners.contains("*")) {
            String placeholders = String.join(",", java.util.Collections.nCopies(allowedPartners.size(), "?"));
            where.append(" AND partner_code IN (").append(placeholders).append(")");
            args.addAll(allowedPartners);
        }
        long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM edi_inventory846_job" + where, Long.class, args.toArray());
        var rowArgs = new ArrayList<>(args);
        rowArgs.add(size);
        rowArgs.add((page - 1) * size);
        return new Page(
                jdbc.query(
                        "SELECT * FROM edi_inventory846_job"
                                + where
                                + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",
                        this::job,
                        rowArgs.toArray()),
                count,
                page,
                size);
    }

    public List<Job> pending() {
        return jdbc.query(
                "SELECT * FROM edi_inventory846_job WHERE status IN ('RECEIVED','QUEUED') ORDER BY"
                    + " created_at LIMIT 8",
                this::job);
    }

    public boolean transition(
            String id, String from, String to, long items, String detail, String event) {
        return jdbc.update(
                        "UPDATE edi_inventory846_job SET"
                            + " status=?,item_count=?,detail=?,event_id=?,updated_at=? WHERE id=?"
                            + " AND status=?",
                        to,
                        items,
                        detail,
                        event,
                        System.currentTimeMillis(),
                        id,
                        from)
                == 1;
    }

    public OptionalLong claimWithLease(
            String id,
            String from,
            String to,
            String owner,
            long now,
            long leaseUntil,
            long items,
            String detail,
            String event) {
        return tx.execute(status -> {
            int updated = jdbc.update(
                    "UPDATE edi_inventory846_job SET"
                            + " status=?,item_count=?,detail=?,event_id=?,owner=?,lease_until=?,"
                            + "fencing_token=fencing_token+1,updated_at=?"
                            + " WHERE id=? AND status=? AND (lease_until IS NULL OR lease_until<=?)",
                    to,
                    items,
                    detail,
                    event,
                    owner,
                    leaseUntil,
                    now,
                    id,
                    from,
                    now);
            if (updated != 1) {
                return OptionalLong.empty();
            }
            Long token = jdbc.queryForObject(
                    "SELECT fencing_token FROM edi_inventory846_job WHERE id=? AND owner=?",
                    Long.class,
                    id,
                    owner);
            return token == null ? OptionalLong.empty() : OptionalLong.of(token);
        });
    }

    public boolean renewLease(String id, String owner, long fencingToken, long now, long newLeaseUntil) {
        return jdbc.update(
                        "UPDATE edi_inventory846_job SET lease_until=?,updated_at=?"
                                + " WHERE id=? AND owner=? AND fencing_token=?"
                                + " AND status IN ('PROCESSING','SENDING') AND lease_until>?",
                        newLeaseUntil,
                        now,
                        id,
                        owner,
                        fencingToken,
                        now)
                == 1;
    }

    public boolean finishOwned(
            String id,
            String owner,
            long fencingToken,
            String from,
            String to,
            long items,
            String detail,
            String event) {
        return jdbc.update(
                        "UPDATE edi_inventory846_job SET"
                                + " status=?,item_count=?,detail=?,event_id=?,owner=NULL,lease_until=NULL,updated_at=?"
                                + " WHERE id=? AND status=? AND owner=? AND fencing_token=?",
                        to,
                        items,
                        detail,
                        event,
                        System.currentTimeMillis(),
                        id,
                        from,
                        owner,
                        fencingToken)
                == 1;
    }

    public boolean completeAsyncMdn(String partner, String eventId, String toStatus, String detail) {
        return jdbc.update(
                        "UPDATE edi_inventory846_job SET"
                                + " status=?,detail=?,owner=NULL,lease_until=NULL,updated_at=?"
                                + " WHERE partner_code=? AND event_id=? AND status='WAITING_MDN'",
                        toStatus,
                        detail,
                        System.currentTimeMillis(),
                        partner,
                        eventId)
                > 0;
    }

    public void recover() {
        recoverAndReport(System.currentTimeMillis());
    }

    public void recover(long now) {
        recoverAndReport(now);
    }

    public List<ExpiredJob> recoverAndReport(long now) {
        // 仅回收无租约（历史旧数据/测试）或租约已过期的任务，绝不误杀存活兄弟节点在途任务
        return tx.execute(status -> {
            List<ExpiredJob> recovered = new ArrayList<>();
            var procRows = jdbc.query(
                    "SELECT id,partner_code FROM edi_inventory846_job WHERE status='PROCESSING' AND (lease_until IS NULL OR lease_until<=?)",
                    (rs, n) -> new ExpiredJob(rs.getString("id"), rs.getString("partner_code"), "PROCESSING"),
                    now);
            for (ExpiredJob row : procRows) {
                if (jdbc.update(
                                "UPDATE edi_inventory846_job SET"
                                        + " status='ERROR',detail='转换租约过期或因服务重启中断；原文件已保留，请重新转换',"
                                        + "owner=NULL,lease_until=NULL,updated_at=? WHERE"
                                        + " id=? AND status='PROCESSING' AND (lease_until IS NULL OR lease_until<=?)",
                                now,
                                row.id(),
                                now)
                        == 1) {
                    recovered.add(row);
                }
            }
            var sendRows = jdbc.query(
                    "SELECT id,partner_code FROM edi_inventory846_job WHERE status='SENDING' AND (lease_until IS NULL OR lease_until<=?)",
                    (rs, n) -> new ExpiredJob(rs.getString("id"), rs.getString("partner_code"), "SENDING"),
                    now);
            for (ExpiredJob row : sendRows) {
                if (jdbc.update(
                                "UPDATE edi_inventory846_job SET"
                                        + " status='UNCONFIRMED',detail='发送租约过期或因服务重启中断，请核对MDN与997后处理；禁止自动重发',"
                                        + "owner=NULL,lease_until=NULL,updated_at=?"
                                        + " WHERE id=? AND status='SENDING' AND (lease_until IS NULL OR lease_until<=?)",
                                now,
                                row.id(),
                                now)
                        == 1) {
                    recovered.add(row);
                }
            }
            return List.copyOf(recovered);
        });
    }

    public void artifact(Artifact a) {
        jdbc.update(
                "INSERT INTO"
                    + " edi_inventory846_artifact(id,partner_code,job_id,stage,relative_path,filename,body_bytes,sha256)"
                    + " VALUES(?,?,?,?,?,?,?,?)",
                a.id(),
                a.partner(),
                a.job(),
                a.stage(),
                a.relativePath(),
                a.filename(),
                a.bytes(),
                a.sha256());
    }

    private Artifact artifactRow(ResultSet s, int n) throws SQLException {
        return new Artifact(
                s.getString("id"),
                s.getString("partner_code"),
                s.getString("job_id"),
                s.getString("stage"),
                s.getString("relative_path"),
                s.getString("filename"),
                s.getLong("body_bytes"),
                s.getString("sha256"));
    }

    public Artifact artifact(String p, String job, String stage) {
        var rows =
                jdbc.query(
                        "SELECT * FROM edi_inventory846_artifact WHERE partner_code=? AND job_id=?"
                            + " AND stage=?",
                        this::artifactRow,
                        p,
                        job,
                        stage);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Artifact artifact(String id) {
        var rows =
                jdbc.query(
                        "SELECT * FROM edi_inventory846_artifact WHERE id=?",
                        this::artifactRow,
                        id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public void link(String log, String artifact) {
        try {
            jdbc.update(
                    "INSERT INTO edi_inventory846_file_link(log_id,artifact_id) VALUES(?,?)",
                    log,
                    artifact);
        } catch (DuplicateKeyException ignored) {
        }
    }

    public Artifact forLog(String log) {
        var rows =
                jdbc.query(
                        "SELECT a.* FROM edi_inventory846_artifact a JOIN"
                            + " edi_inventory846_file_link l ON l.artifact_id=a.id WHERE"
                            + " l.log_id=?",
                        this::artifactRow,
                        log);
        return rows.isEmpty() ? null : rows.get(0);
    }
}
