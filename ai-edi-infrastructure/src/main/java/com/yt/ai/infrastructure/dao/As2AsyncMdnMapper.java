package com.yt.ai.infrastructure.dao;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.AsyncMdnStatus;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.MdnOutboxLease;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.MdnOutboxStatus;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.MdnOutboxTask;
import com.yt.ai.domain.as2.model.As2AsyncMdnModels.PendingAsyncMdn;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** 异步 MDN 状态表与入站异步回执投递队列表 JDBC Mapper。 */
public class As2AsyncMdnMapper {

    private static final TypeReference<Map<String, List<String>>> HEADERS_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public As2AsyncMdnMapper(DataSource source, ObjectMapper json, boolean initialize) {
        this.jdbc = new JdbcTemplate(source);
        this.json = json;
        if (initialize) {
            try (var stream = getClass().getResourceAsStream("/db/as2-async-mdn.sql")) {
                if (stream == null) {
                    throw new IllegalStateException("Missing as2-async-mdn schema");
                }
                for (String statement : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!statement.isBlank()) {
                        jdbc.execute(statement);
                    }
                }
            } catch (Exception e) {
                throw new IllegalStateException("异步MDN数据库初始化失败", e);
            }
        }
    }

    public PendingAsyncMdn upsertWaiting(PendingAsyncMdn item) {
        try {
            jdbc.update(
                    "INSERT INTO edi_as2_async_mdn(id,org_id,partner_code,event_id,doc_type,job_id,message_id,expected_mic,require_signed_mdn,due_at,status,receipt_event_id,disposition,detail,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    item.id(),
                    item.orgId(),
                    item.partnerCode(),
                    item.eventId(),
                    item.docType(),
                    item.jobId(),
                    item.messageId(),
                    item.expectedMic(),
                    item.requireSignedMdn(),
                    item.dueAt(),
                    item.status().name(),
                    item.receiptEventId(),
                    item.disposition(),
                    truncate(item.detail(), 1000),
                    item.createdAt(),
                    item.updatedAt());
            return item;
        } catch (DuplicateKeyException dup) {
            return findByPartnerAndMessageId(item.partnerCode(), item.messageId()).orElseThrow(() -> dup);
        }
    }

    public Optional<PendingAsyncMdn> findByPartnerAndMessageId(String partnerCode, String messageId) {
        var rows = jdbc.query(
                "SELECT * FROM edi_as2_async_mdn WHERE partner_code=? AND message_id=?",
                this::pendingRow,
                partnerCode,
                messageId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Optional<PendingAsyncMdn> findByEventId(String eventId) {
        var rows = jdbc.query(
                "SELECT * FROM edi_as2_async_mdn WHERE event_id=? ORDER BY created_at DESC LIMIT 1",
                this::pendingRow,
                eventId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public boolean transitionStatus(
            String id,
            AsyncMdnStatus expected,
            AsyncMdnStatus next,
            String receiptEventId,
            String disposition,
            String detail,
            long updatedAt) {
        return jdbc.update(
                "UPDATE edi_as2_async_mdn SET status=?,receipt_event_id=?,disposition=?,detail=?,updated_at=? WHERE id=? AND status=?",
                next.name(),
                receiptEventId,
                disposition == null ? "" : truncate(disposition, 255),
                truncate(detail, 1000),
                updatedAt,
                id,
                expected.name()) == 1;
    }

    public List<PendingAsyncMdn> findExpiredWaiting(long now, int limit) {
        return jdbc.query(
                "SELECT * FROM edi_as2_async_mdn WHERE status='WAITING_MDN' AND due_at<=? ORDER BY due_at ASC LIMIT ?",
                this::pendingRow,
                now,
                limit);
    }

    public MdnOutboxTask enqueueOutbox(MdnOutboxTask task) {
        try {
            String headersJson = json.writeValueAsString(task.headers() == null ? Map.of() : task.headers());
            String bodyBase64 = Base64.getEncoder().encodeToString(task.body() == null ? new byte[0] : task.body());
            jdbc.update(
                    "INSERT INTO edi_as2_mdn_outbox(id,org_id,partner_code,event_id,original_message_id,callback_url,headers_json,body_base64,status,attempts,max_attempts,next_attempt_at,http_status,last_error,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    task.id(),
                    task.orgId(),
                    task.partnerCode(),
                    task.eventId(),
                    task.originalMessageId(),
                    task.callbackUrl(),
                    headersJson,
                    bodyBase64,
                    task.status().name(),
                    task.attempts(),
                    task.maxAttempts(),
                    task.nextAttemptAt(),
                    task.httpStatus(),
                    truncate(task.lastError(), 1000),
                    task.createdAt(),
                    task.updatedAt());
            return task;
        } catch (DuplicateKeyException dup) {
            Optional<MdnOutboxTask> existing = findOutboxByEventId(task.eventId());
            if (existing.isPresent()) {
                MdnOutboxTask prev = existing.get();
                if (prev.status() == MdnOutboxStatus.FAILED || prev.status() == MdnOutboxStatus.SENT) {
                    try {
                        String headersJson = json.writeValueAsString(task.headers() == null ? Map.of() : task.headers());
                        String bodyBase64 = Base64.getEncoder().encodeToString(task.body() == null ? new byte[0] : task.body());
                        jdbc.update(
                                "UPDATE edi_as2_mdn_outbox SET callback_url=?,headers_json=?,body_base64=?,status='PENDING',attempts=0,next_attempt_at=?,last_error='',owner=NULL,lease_until=NULL,updated_at=? WHERE id=?",
                                task.callbackUrl(),
                                headersJson,
                                bodyBase64,
                                task.nextAttemptAt(),
                                task.updatedAt(),
                                prev.id());
                        return findOutboxByEventId(task.eventId()).orElse(prev);
                    } catch (Exception ignored) {
                    }
                }
                return prev;
            }
            throw dup;
        } catch (Exception ex) {
            throw new IllegalStateException("序列化异步MDN回推任务失败", ex);
        }
    }

    public Optional<MdnOutboxTask> findOutboxByEventId(String eventId) {
        var rows = jdbc.query(
                "SELECT * FROM edi_as2_mdn_outbox WHERE event_id=?",
                this::outboxRow,
                eventId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public List<MdnOutboxTask> findDueOutbox(long now, int limit) {
        return jdbc.query(
                "SELECT * FROM edi_as2_mdn_outbox WHERE ((status='PENDING' AND next_attempt_at<=?) OR (status='SENDING' AND COALESCE(lease_until, next_attempt_at)<=?)) ORDER BY next_attempt_at ASC LIMIT ?",
                this::outboxRow,
                now,
                now,
                limit);
    }

    public boolean claimOutbox(String id, long now, long leaseUntil) {
        return claimOutboxWithLease(id, UUID.randomUUID().toString(), now, leaseUntil).isPresent();
    }

    public Optional<MdnOutboxLease> claimOutboxWithLease(String id, String owner, long now, long leaseUntil) {
        // 原始已签 MDN 字节不可变，允许 PENDING 到期或 SENDING 租约过期后按 generation+1 接管重投
        int updated = jdbc.update(
                "UPDATE edi_as2_mdn_outbox SET status='SENDING',owner=?,generation=generation+1,lease_until=?,next_attempt_at=?,updated_at=? WHERE id=? AND ((status='PENDING' AND next_attempt_at<=?) OR (status='SENDING' AND COALESCE(lease_until, next_attempt_at)<=?))",
                owner,
                leaseUntil,
                leaseUntil,
                now,
                id,
                now,
                now);
        if (updated != 1) {
            return Optional.empty();
        }
        var rows = jdbc.query(
                "SELECT generation,lease_until FROM edi_as2_mdn_outbox WHERE id=? AND status='SENDING' AND owner=?",
                (r, n) -> new MdnOutboxLease(id, owner, r.getLong(1), r.getLong(2)),
                id,
                owner);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public boolean renewOutboxLease(MdnOutboxLease lease, long now, long newLeaseUntil) {
        if (lease == null || lease.owner() == null) {
            return false;
        }
        return jdbc.update(
                "UPDATE edi_as2_mdn_outbox SET lease_until=?,next_attempt_at=?,updated_at=? WHERE id=? AND status='SENDING' AND owner=? AND generation=? AND lease_until>=?",
                newLeaseUntil,
                newLeaseUntil,
                now,
                lease.id(),
                lease.owner(),
                lease.generation(),
                now) == 1;
    }

    public void completeOutboxSent(String id, int httpStatus, long now) {
        jdbc.update(
                "UPDATE edi_as2_mdn_outbox SET status='SENT',owner=NULL,lease_until=NULL,attempts=attempts+1,http_status=?,last_error='',updated_at=? WHERE id=? AND status='SENDING'",
                httpStatus,
                now,
                id);
    }

    public boolean completeOutboxSentOwned(MdnOutboxLease lease, int httpStatus, long now) {
        if (lease == null || lease.owner() == null) {
            return false;
        }
        return jdbc.update(
                "UPDATE edi_as2_mdn_outbox SET status='SENT',owner=NULL,lease_until=NULL,attempts=attempts+1,http_status=?,last_error='',updated_at=? WHERE id=? AND status='SENDING' AND owner=? AND generation=? AND lease_until>=?",
                httpStatus,
                now,
                lease.id(),
                lease.owner(),
                lease.generation(),
                now) == 1;
    }

    public void failOutboxAttempt(
            String id,
            int attempts,
            int maxAttempts,
            Integer httpStatus,
            String lastError,
            long nextAttemptAt,
            long now) {
        MdnOutboxStatus next = nextFailureStatus(attempts, maxAttempts, httpStatus);
        jdbc.update(
                "UPDATE edi_as2_mdn_outbox SET status=?,owner=NULL,lease_until=NULL,attempts=?,http_status=?,last_error=?,next_attempt_at=?,updated_at=? WHERE id=? AND status='SENDING'",
                next.name(),
                attempts,
                httpStatus,
                truncate(lastError, 1000),
                nextAttemptAt,
                now,
                id);
    }

    public boolean failOutboxAttemptOwned(
            MdnOutboxLease lease,
            int attempts,
            int maxAttempts,
            Integer httpStatus,
            String lastError,
            long nextAttemptAt,
            long now) {
        if (lease == null || lease.owner() == null) {
            return false;
        }
        MdnOutboxStatus next = nextFailureStatus(attempts, maxAttempts, httpStatus);
        return jdbc.update(
                "UPDATE edi_as2_mdn_outbox SET status=?,owner=NULL,lease_until=NULL,attempts=?,http_status=?,last_error=?,next_attempt_at=?,updated_at=? WHERE id=? AND status='SENDING' AND owner=? AND generation=? AND lease_until>=?",
                next.name(),
                attempts,
                httpStatus,
                truncate(lastError, 1000),
                nextAttemptAt,
                now,
                lease.id(),
                lease.owner(),
                lease.generation(),
                now) == 1;
    }

    private static MdnOutboxStatus nextFailureStatus(int attempts, int maxAttempts, Integer httpStatus) {
        // 对端 HTTP 4xx 属于明确拒收，立即转终态 FAILED 停止重试；网络故障或 5xx 允许下一代次退避重投
        boolean explicitClientReject = httpStatus != null && httpStatus >= 400 && httpStatus < 500;
        return (explicitClientReject || attempts >= maxAttempts) ? MdnOutboxStatus.FAILED : MdnOutboxStatus.PENDING;
    }

    private PendingAsyncMdn pendingRow(ResultSet r, int n) throws SQLException {
        return new PendingAsyncMdn(
                r.getString("id"),
                r.getString("org_id"),
                r.getString("partner_code"),
                r.getString("event_id"),
                r.getString("doc_type"),
                r.getString("job_id"),
                r.getString("message_id"),
                r.getString("expected_mic"),
                r.getBoolean("require_signed_mdn"),
                r.getLong("due_at"),
                AsyncMdnStatus.valueOf(r.getString("status")),
                r.getString("receipt_event_id"),
                r.getString("disposition"),
                r.getString("detail"),
                r.getLong("created_at"),
                r.getLong("updated_at"));
    }

    private MdnOutboxTask outboxRow(ResultSet r, int n) throws SQLException {
        try {
            Map<String, List<String>> headers = json.readValue(r.getString("headers_json"), HEADERS_TYPE);
            byte[] body = Base64.getDecoder().decode(r.getString("body_base64"));
            int code = r.getInt("http_status");
            Integer httpStatus = r.wasNull() ? null : code;
            return new MdnOutboxTask(
                    r.getString("id"),
                    r.getString("org_id"),
                    r.getString("partner_code"),
                    r.getString("event_id"),
                    r.getString("original_message_id"),
                    r.getString("callback_url"),
                    headers,
                    body,
                    MdnOutboxStatus.valueOf(r.getString("status")),
                    r.getInt("attempts"),
                    r.getInt("max_attempts"),
                    r.getLong("next_attempt_at"),
                    httpStatus,
                    r.getString("last_error"),
                    r.getLong("created_at"),
                    r.getLong("updated_at"));
        } catch (Exception ex) {
            throw new SQLException("解析异步MDN队列行失败", ex);
        }
    }

    private static String truncate(String val, int maxLen) {
        if (val == null) return "";
        return val.length() <= maxLen ? val : val.substring(0, maxLen);
    }
}
