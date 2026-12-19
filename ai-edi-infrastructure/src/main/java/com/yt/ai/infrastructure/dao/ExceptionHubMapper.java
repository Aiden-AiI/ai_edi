package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.ops.model.OpsModels.ExceptionCase;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionPage;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionQuery;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.ops.model.OpsModels.ReplayAudit;
import com.yt.ai.domain.ops.model.OpsModels.ReplayInsertResult;
import com.yt.ai.domain.ops.model.OpsModels.ReplayStatus;
import com.yt.ai.domain.ops.model.OpsModels.UpsertOutcome;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.support.TransactionTemplate;

/** 统一异常中心与安全重放幂等审计 Mapper（SQL 仅限本层）。 */
public class ExceptionHubMapper {

    private static final int MAX_CASE_TEXT_LEN = 512;
    private static final int MAX_REPLAY_DETAIL_LEN = 1000;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public ExceptionHubMapper(DataSource source, boolean initialize) {
        this.jdbc = new JdbcTemplate(source);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        if (initialize) {
            try (var stream = getClass().getResourceAsStream("/db/ops-foundation.sql")) {
                if (stream == null) {
                    throw new IllegalStateException("Missing ops-foundation schema");
                }
                for (String statement : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!statement.isBlank()) {
                        jdbc.execute(statement);
                    }
                }
            } catch (Exception e) {
                throw new IllegalStateException("运维异常与重放数据库初始化失败", e);
            }
        }
    }

    public UpsertOutcome upsertOpen(ExceptionCase candidate) {
        var existing = findBySourceKey(
                candidate.orgId(), candidate.sourceStage(), candidate.sourceRefId(), candidate.errorCode());
        if (existing.isPresent()) {
            return updateExisting(existing.get(), candidate);
        }
        try {
            jdbc.update(
                    "INSERT INTO edi_exception_case(id,org_id,partner_code,doc_type,source_stage,source_ref_id,order_number,error_code,severity,summary,status,assignee,resolution_note,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    candidate.id(),
                    candidate.orgId(),
                    candidate.partnerCode(),
                    candidate.docType(),
                    candidate.sourceStage(),
                    candidate.sourceRefId(),
                    candidate.orderNumber(),
                    candidate.errorCode(),
                    candidate.severity(),
                    clamp(candidate.summary(), MAX_CASE_TEXT_LEN),
                    ExceptionStatus.OPEN.name(),
                    clamp(candidate.assignee(), 128),
                    clamp(candidate.resolutionNote(), MAX_CASE_TEXT_LEN),
                    candidate.createdAt(),
                    candidate.updatedAt());
            return new UpsertOutcome(find(candidate.orgId(), candidate.id()).orElse(candidate), true);
        } catch (DuplicateKeyException race) {
            var current = findBySourceKey(
                            candidate.orgId(), candidate.sourceStage(), candidate.sourceRefId(), candidate.errorCode())
                    .orElseThrow(() -> race);
            return updateExisting(current, candidate);
        }
    }

    private UpsertOutcome updateExisting(ExceptionCase current, ExceptionCase candidate) {
        boolean reopened = current.status() == ExceptionStatus.RESOLVED || current.status() == ExceptionStatus.IGNORED;
        ExceptionStatus nextStatus = reopened ? ExceptionStatus.OPEN : current.status();
        jdbc.update(
                "UPDATE edi_exception_case SET order_number=?,severity=?,summary=?,status=?,updated_at=? WHERE org_id=? AND id=?",
                candidate.orderNumber().isBlank() ? current.orderNumber() : candidate.orderNumber(),
                candidate.severity(),
                clamp(candidate.summary(), MAX_CASE_TEXT_LEN),
                nextStatus.name(),
                candidate.updatedAt(),
                current.orgId(),
                current.id());
        var updated = find(current.orgId(), current.id()).orElse(current);
        return new UpsertOutcome(updated, reopened);
    }

    public Optional<ExceptionCase> find(String orgId, String id) {
        var rows = jdbc.query(
                "SELECT id,org_id,partner_code,doc_type,source_stage,source_ref_id,order_number,error_code,severity,summary,status,assignee,resolution_note,created_at,updated_at FROM edi_exception_case WHERE org_id=? AND id=?",
                this::caseRow,
                orgId,
                id);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private Optional<ExceptionCase> findBySourceKey(
            String orgId, String sourceStage, String sourceRefId, String errorCode) {
        var rows = jdbc.query(
                "SELECT id,org_id,partner_code,doc_type,source_stage,source_ref_id,order_number,error_code,severity,summary,status,assignee,resolution_note,created_at,updated_at FROM edi_exception_case WHERE org_id=? AND source_stage=? AND source_ref_id=? AND error_code=?",
                this::caseRow,
                orgId,
                sourceStage,
                sourceRefId,
                errorCode);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public ExceptionPage page(ExceptionQuery q) {
        var clauses = new ArrayList<String>();
        var args = new ArrayList<Object>();
        clauses.add("org_id=?");
        args.add(q.orgId());
        if (q.partner() != null && !q.partner().isBlank()) {
            clauses.add("partner_code=?");
            args.add(q.partner().trim());
        }
        if (q.allowedPartners() != null
                && !q.allowedPartners().isEmpty()
                && !q.allowedPartners().contains("*")) {
            String placeholders = String.join(",", Collections.nCopies(q.allowedPartners().size(), "?"));
            clauses.add("partner_code IN (" + placeholders + ")");
            args.addAll(q.allowedPartners());
        }
        if (q.docType() != null && !q.docType().isBlank()) {
            clauses.add("doc_type=?");
            args.add(q.docType().trim());
        }
        if (q.status() != null) {
            clauses.add("status=?");
            args.add(q.status().name());
        }
        if (q.errorCode() != null && !q.errorCode().isBlank()) {
            clauses.add("error_code=?");
            args.add(q.errorCode().trim());
        }
        String where = " WHERE " + String.join(" AND ", clauses);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM edi_exception_case" + where, Long.class, args.toArray());
        var pageArgs = new ArrayList<Object>(args);
        pageArgs.add(q.size());
        pageArgs.add((q.page() - 1) * q.size());
        var rows = jdbc.query(
                "SELECT id,org_id,partner_code,doc_type,source_stage,source_ref_id,order_number,error_code,severity,summary,status,assignee,resolution_note,created_at,updated_at FROM edi_exception_case"
                        + where
                        + " ORDER BY updated_at DESC,id DESC LIMIT ? OFFSET ?",
                this::caseRow,
                pageArgs.toArray());
        return new ExceptionPage(rows, total == null ? 0L : total, q.page(), q.size());
    }

    public Optional<ExceptionCase> updateCase(
            String orgId, String id, ExceptionStatus status, String assignee, String resolutionNote, long updatedAt) {
        int updated = jdbc.update(
                "UPDATE edi_exception_case SET status=?,assignee=?,resolution_note=?,updated_at=? WHERE org_id=? AND id=?",
                status.name(),
                clamp(assignee, 128),
                clamp(resolutionNote, MAX_CASE_TEXT_LEN),
                updatedAt,
                orgId,
                id);
        return updated == 0 ? Optional.empty() : find(orgId, id);
    }

    public ReplayInsertResult tryInsertAcceptedReplay(ReplayAudit audit) {
        // 先检查同幂等键是否已存在（已闭环异常单上的重放重试仍返回历史幂等结果）
        var preExisting = findReplayByIdempotency(audit.orgId(), audit.idempotencyKey());
        if (preExisting.isPresent()) {
            return new ReplayInsertResult(preExisting.get(), false);
        }
        // 在极短 DB 事务内对异常单行加 FOR UPDATE 锁，跨实例原子阻断：
        // 1) 已 RESOLVED/IGNORED 异常单的二次重放；
        // 2) 不同 idempotencyKey 并发双击/在途重复投递；
        // 3) AS2_TX 已成功或已 UNCONFIRMED 的重复发送。
        return tx.execute(txStatus -> {
            var statuses = jdbc.queryForList(
                    "SELECT status FROM edi_exception_case WHERE org_id=? AND id=? FOR UPDATE",
                    String.class,
                    audit.orgId(),
                    audit.exceptionId());
            var existing = findReplayByIdempotency(audit.orgId(), audit.idempotencyKey());
            if (existing.isPresent()) {
                return new ReplayInsertResult(existing.get(), false);
            }
            if (!statuses.isEmpty()) {
                String caseStatus = statuses.get(0);
                if (ExceptionStatus.RESOLVED.name().equals(caseStatus)
                        || ExceptionStatus.IGNORED.name().equals(caseStatus)) {
                    throw new IllegalStateException("异常单已处于终态（" + caseStatus + "），禁止再次重放");
                }
            }
            Integer activeCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM edi_replay_audit WHERE org_id=? AND ("
                            + "exception_id=? OR (partner_code=? AND source_stage=? AND source_ref_id=?)"
                            + ") AND status IN ('ACCEPTED','DISPATCHED')",
                    Integer.class,
                    audit.orgId(),
                    audit.exceptionId(),
                    audit.partnerCode(),
                    audit.sourceStage(),
                    audit.sourceRefId());
            if (activeCount != null && activeCount > 0) {
                throw new IllegalStateException("该异常单或关联单据已有在途重放任务，请等待当前投递终态结果");
            }
            if ("AS2_TX".equalsIgnoreCase(audit.sourceStage())) {
                Integer terminalBlock = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM edi_replay_audit WHERE org_id=? AND exception_id=?"
                                + " AND (status='SUCCEEDED' OR (status='FAILED' AND ("
                                + "result_detail LIKE '%UNCONFIRMED%' OR result_detail LIKE '%MDN_TIMEOUT%'"
                                + " OR result_detail LIKE '%MDN_NEGATIVE%' OR result_detail LIKE '%送达状态不明%'"
                                + ")))",
                        Integer.class,
                        audit.orgId(),
                        audit.exceptionId());
                if (terminalBlock != null && terminalBlock > 0) {
                    throw new IllegalStateException("该 AS2 异常已成功重放或处于送达不明/异步MDN失败(UNCONFIRMED)，请人工核对回执，禁止重复重发");
                }
            }
            try {
                var keys = new GeneratedKeyHolder();
                jdbc.update(con -> {
                    PreparedStatement ps = con.prepareStatement(
                            "INSERT INTO edi_replay_audit(org_id,idempotency_key,exception_id,partner_code,source_stage,source_ref_id,operator_account,confirm_reason,status,result_detail,created_at,completed_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                            Statement.RETURN_GENERATED_KEYS);
                    ps.setString(1, audit.orgId());
                    ps.setString(2, audit.idempotencyKey());
                    ps.setString(3, audit.exceptionId());
                    ps.setString(4, audit.partnerCode());
                    ps.setString(5, audit.sourceStage());
                    ps.setString(6, audit.sourceRefId());
                    ps.setString(7, audit.operatorAccount());
                    ps.setString(8, clamp(audit.confirmReason(), MAX_CASE_TEXT_LEN));
                    ps.setString(9, ReplayStatus.ACCEPTED.name());
                    ps.setString(10, clamp(audit.resultDetail(), MAX_REPLAY_DETAIL_LEN));
                    ps.setLong(11, audit.createdAt());
                    ps.setObject(12, null);
                    return ps;
                }, keys);
                Number key = keys.getKey();
                var inserted = new ReplayAudit(
                        key == null ? audit.id() : key.longValue(),
                        audit.orgId(),
                        audit.idempotencyKey(),
                        audit.exceptionId(),
                        audit.partnerCode(),
                        audit.sourceStage(),
                        audit.sourceRefId(),
                        audit.operatorAccount(),
                        audit.confirmReason(),
                        ReplayStatus.ACCEPTED,
                        audit.resultDetail(),
                        audit.createdAt(),
                        null);
                return new ReplayInsertResult(inserted, true);
            } catch (DuplicateKeyException conflict) {
                var dup = findReplayByIdempotency(audit.orgId(), audit.idempotencyKey())
                        .orElseThrow(() -> conflict);
                return new ReplayInsertResult(dup, false);
            }
        });
    }

    public Optional<ReplayAudit> findReplayByIdempotency(String orgId, String idempotencyKey) {
        var rows = jdbc.query(
                "SELECT id,org_id,idempotency_key,exception_id,partner_code,source_stage,source_ref_id,operator_account,confirm_reason,status,result_detail,created_at,completed_at FROM edi_replay_audit WHERE org_id=? AND idempotency_key=?",
                this::replayRow,
                orgId,
                idempotencyKey);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public boolean markReplayDispatched(
            long replayId,
            String orgId,
            String exceptionId,
            String operatorAccount,
            String resolutionNote,
            String resultDetail,
            long now) {
        // 单事务内原子执行 ACCEPTED->DISPATCHED 与 OPEN->IN_PROGRESS，彻底消除后台回调先达时的 TOCTOU 覆盖
        return Boolean.TRUE.equals(tx.execute(txStatus -> {
            int updated = jdbc.update(
                    "UPDATE edi_replay_audit SET status=?,result_detail=?,completed_at=NULL WHERE id=? AND status=?",
                    ReplayStatus.DISPATCHED.name(),
                    clamp(resultDetail, MAX_REPLAY_DETAIL_LEN),
                    replayId,
                    ReplayStatus.ACCEPTED.name());
            if (updated != 1) {
                return false;
            }
            jdbc.update(
                    "UPDATE edi_exception_case SET status=?,assignee=CASE WHEN assignee='' THEN ? ELSE assignee END,"
                            + "resolution_note=?,updated_at=? WHERE org_id=? AND id=? AND status=?",
                    ExceptionStatus.IN_PROGRESS.name(),
                    clamp(operatorAccount, 128),
                    clamp(resolutionNote, MAX_CASE_TEXT_LEN),
                    now,
                    orgId,
                    exceptionId,
                    ExceptionStatus.OPEN.name());
            return true;
        }));
    }

    public void completeReplay(long replayId, ReplayStatus status, String resultDetail, long completedAt) {
        jdbc.update(
                "UPDATE edi_replay_audit SET status=?,result_detail=?,completed_at=? WHERE id=? AND status IN ('ACCEPTED','DISPATCHED')",
                status.name(),
                clamp(resultDetail, MAX_REPLAY_DETAIL_LEN),
                completedAt,
                replayId);
    }

    public List<String> finalizeDispatchedReplays(
            String orgId,
            String partnerCode,
            List<String> sourceStages,
            String sourceRefId,
            ReplayStatus terminalStatus,
            String resultDetail,
            long completedAt) {
        if (partnerCode == null || partnerCode.isBlank()
                || sourceStages == null || sourceStages.isEmpty()
                || sourceRefId == null || sourceRefId.isBlank()) {
            return List.of();
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(sourceStages.size(), "?"));
        var queryArgs = new ArrayList<Object>();
        queryArgs.add(orgId);
        queryArgs.add(partnerCode.trim());
        queryArgs.add(sourceRefId.trim());
        queryArgs.addAll(sourceStages);
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM edi_replay_audit WHERE org_id=? AND partner_code=? AND source_ref_id=? AND source_stage IN ("
                        + placeholders
                        + ") AND status IN ('ACCEPTED','DISPATCHED')",
                Long.class,
                queryArgs.toArray());
        if (ids.isEmpty()) {
            return List.of();
        }
        String idPlaceholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        var updateArgs = new ArrayList<Object>();
        updateArgs.add(terminalStatus.name());
        updateArgs.add(clamp(resultDetail, MAX_REPLAY_DETAIL_LEN));
        updateArgs.add(completedAt);
        updateArgs.addAll(ids);
        int updated = jdbc.update(
                "UPDATE edi_replay_audit SET status=?,result_detail=?,completed_at=? WHERE id IN ("
                        + idPlaceholders
                        + ") AND status IN ('ACCEPTED','DISPATCHED')",
                updateArgs.toArray());
        if (updated <= 0) {
            return List.of();
        }
        var excArgs = new ArrayList<Object>(ids);
        return jdbc.queryForList(
                "SELECT DISTINCT exception_id FROM edi_replay_audit WHERE id IN (" + idPlaceholders + ")",
                String.class,
                excArgs.toArray());
    }

    private static String clamp(String val, int maxLen) {
        if (val == null) {
            return "";
        }
        return val.length() <= maxLen ? val : val.substring(0, maxLen);
    }

    public List<ReplayAudit> listReplays(String orgId, String exceptionId) {
        return jdbc.query(
                "SELECT id,org_id,idempotency_key,exception_id,partner_code,source_stage,source_ref_id,operator_account,confirm_reason,status,result_detail,created_at,completed_at FROM edi_replay_audit WHERE org_id=? AND exception_id=? ORDER BY created_at DESC,id DESC",
                this::replayRow,
                orgId,
                exceptionId);
    }

    private ExceptionCase caseRow(ResultSet r, int n) throws SQLException {
        return new ExceptionCase(
                r.getString("id"),
                r.getString("org_id"),
                r.getString("partner_code"),
                r.getString("doc_type"),
                r.getString("source_stage"),
                r.getString("source_ref_id"),
                r.getString("order_number"),
                r.getString("error_code"),
                r.getString("severity"),
                r.getString("summary"),
                ExceptionStatus.valueOf(r.getString("status")),
                r.getString("assignee"),
                r.getString("resolution_note"),
                r.getLong("created_at"),
                r.getLong("updated_at"));
    }

    private ReplayAudit replayRow(ResultSet r, int n) throws SQLException {
        long completed = r.getLong("completed_at");
        Long completedAt = r.wasNull() ? null : completed;
        return new ReplayAudit(
                r.getLong("id"),
                r.getString("org_id"),
                r.getString("idempotency_key"),
                r.getString("exception_id"),
                r.getString("partner_code"),
                r.getString("source_stage"),
                r.getString("source_ref_id"),
                r.getString("operator_account"),
                r.getString("confirm_reason"),
                ReplayStatus.valueOf(r.getString("status")),
                r.getString("result_detail"),
                r.getLong("created_at"),
                completedAt);
    }
}
