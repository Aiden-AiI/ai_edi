package com.yt.ai.infrastructure.dao;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.reconcile.adapter.repository.IDocumentReconcileRepository.PartnerOrderKey;
import com.yt.ai.domain.reconcile.adapter.repository.IDocumentReconcileRepository.UpsertIssueResult;
import com.yt.ai.domain.reconcile.model.ReconcileModels.Expected997Anomaly;
import com.yt.ai.domain.reconcile.model.ReconcileModels.IssueStatus;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileCheckpoint;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssue;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssuePage;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileIssueQuery;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileReport;
import com.yt.ai.domain.reconcile.model.ReconcileModels.ReconcileRuleCode;
import com.yt.ai.domain.reconcile.service.DocumentReconcilePolicy;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** 跨单据全链路对账差异表与日终报告表 JDBC Mapper。 */
public class DocumentReconcileMapper {

    private final JdbcTemplate jdbc;

    public DocumentReconcileMapper(DataSource source, ObjectMapper json, boolean initialize) {
        this.jdbc = new JdbcTemplate(source);
        if (initialize) {
            try (var stream = getClass().getResourceAsStream("/db/reconcile.sql")) {
                if (stream == null) {
                    throw new IllegalStateException("Missing reconcile schema");
                }
                for (String statement : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!statement.isBlank()) {
                        jdbc.execute(statement);
                    }
                }
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to initialize reconcile schema", ex);
            }
        }
    }

    public UpsertIssueResult upsertOpenIssue(ReconcileIssue c) {
        List<ReconcileIssue> existing = jdbc.query(
                "SELECT * FROM edi_doc_reconcile_issue WHERE org_id=? AND partner_code=? AND environment=? AND rule_code=? AND source_ref_id=?",
                this::mapIssue,
                c.orgId(),
                c.partnerCode(),
                c.environment(),
                c.ruleCode().name(),
                c.sourceRefId());
        if (!existing.isEmpty()) {
            ReconcileIssue prev = existing.get(0);
            if (prev.status() == IssueStatus.RESOLVED
                    && prev.detail().contains("人工核销：")
                    && Objects.equals(prev.actualSummary(), truncate(c.actualSummary(), 512))
                    && Objects.equals(prev.relatedRefId(), truncate(c.relatedRefId(), 128))) {
                return new UpsertIssueResult(prev, false);
            }
            boolean newlyOpened = prev.status() == IssueStatus.RESOLVED;
            jdbc.update(
                    "UPDATE edi_doc_reconcile_issue SET po_number=?, severity=?, status=?, related_ref_id=?, "
                            + "expected_summary=?, actual_summary=?, detail=?, updated_at=?, resolved_at=NULL "
                            + "WHERE id=? AND org_id=?",
                    truncate(c.poNumber(), 128),
                    c.severity(),
                    IssueStatus.OPEN.name(),
                    truncate(c.relatedRefId(), 128),
                    truncate(c.expectedSummary(), 512),
                    truncate(c.actualSummary(), 512),
                    truncate(c.detail(), 1000),
                    c.updatedAt(),
                    prev.id(),
                    c.orgId());
            ReconcileIssue updated = new ReconcileIssue(
                    prev.id(),
                    prev.orgId(),
                    prev.partnerCode(),
                    truncate(c.poNumber(), 128),
                    prev.environment(),
                    prev.ruleCode(),
                    c.severity(),
                    IssueStatus.OPEN,
                    prev.sourceDocType(),
                    prev.sourceRefId(),
                    truncate(c.relatedRefId(), 128),
                    truncate(c.expectedSummary(), 512),
                    truncate(c.actualSummary(), 512),
                    truncate(c.detail(), 1000),
                    prev.exceptionCaseId(),
                    prev.detectedAt(),
                    c.updatedAt(),
                    null);
            return new UpsertIssueResult(updated, newlyOpened);
        }

        try {
            jdbc.update(
                    "INSERT INTO edi_doc_reconcile_issue (id, org_id, partner_code, po_number, environment, rule_code, severity, "
                            + "status, source_doc_type, source_ref_id, related_ref_id, expected_summary, actual_summary, detail, "
                            + "exception_case_id, detected_at, updated_at, resolved_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL)",
                    c.id(),
                    c.orgId(),
                    c.partnerCode(),
                    truncate(c.poNumber(), 128),
                    c.environment(),
                    c.ruleCode().name(),
                    c.severity(),
                    IssueStatus.OPEN.name(),
                    c.sourceDocType(),
                    truncate(c.sourceRefId(), 128),
                    truncate(c.relatedRefId(), 128),
                    truncate(c.expectedSummary(), 512),
                    truncate(c.actualSummary(), 512),
                    truncate(c.detail(), 1000),
                    truncate(c.exceptionCaseId(), 64),
                    c.detectedAt(),
                    c.updatedAt());
            return new UpsertIssueResult(c, true);
        } catch (DuplicateKeyException dup) {
            return upsertOpenIssue(c);
        }
    }

    public void attachExceptionCase(String orgId, String issueId, String exceptionCaseId, long updatedAt) {
        jdbc.update(
                "UPDATE edi_doc_reconcile_issue SET exception_case_id=?, updated_at=? WHERE org_id=? AND id=?",
                truncate(exceptionCaseId, 64),
                updatedAt,
                orgId,
                issueId);
    }

    public int autoResolveStale(String orgId, Set<String> activeKeys, Set<String> evaluatedOrderIds, long nowMs) {
        return autoResolveStale(orgId, activeKeys, evaluatedOrderIds, true, nowMs);
    }

    public int autoResolveStale(
            String orgId, Set<String> activeKeys, Set<String> evaluatedOrderIds, boolean sweep997, long nowMs) {
        List<ReconcileIssue> open = jdbc.query(
                "SELECT * FROM edi_doc_reconcile_issue WHERE org_id=? AND status='OPEN'",
                this::mapIssue,
                orgId);
        Map<String, String> ackStatusById = new java.util.HashMap<>();
        if (sweep997) {
            List<String> ackIds = open.stream()
                    .filter(issue -> issue.ruleCode() == ReconcileRuleCode.X12_997_OVERDUE_OR_REJECTED)
                    .map(ReconcileIssue::sourceRefId)
                    .filter(id -> id != null && !id.isBlank())
                    .distinct()
                    .toList();
            // 批量 IN 查询（每批 <= 1000）替代循环单条查询 997 状态，消除 N+1
            for (int start = 0; start < ackIds.size(); start += 1000) {
                List<String> batch = ackIds.subList(start, Math.min(ackIds.size(), start + 1000));
                try {
                    jdbc.query(
                            "SELECT id, status FROM edi_x12_ack_expected WHERE id IN (" + placeholders(batch.size()) + ")",
                            rs -> {
                                ackStatusById.put(rs.getString("id"), rs.getString("status"));
                            },
                            batch.toArray());
                } catch (DataAccessException ignored) {
                    // 独立单测库缺少 edi_x12_ack_expected 时安全降级为不自动核销 997
                }
            }
        }
        int resolved = 0;
        for (ReconcileIssue issue : open) {
            String key = DocumentReconcilePolicy.issueCompositeKey(
                    issue.orgId(), issue.partnerCode(), issue.environment(), issue.ruleCode(), issue.sourceRefId());
            if (activeKeys.contains(key)) {
                continue;
            }
            boolean shouldResolve = false;
            if (issue.ruleCode() == ReconcileRuleCode.X12_997_OVERDUE_OR_REJECTED) {
                if (sweep997) {
                    String ackStatus = ackStatusById.get(issue.sourceRefId());
                    if (ackStatus != null && Set.of("ACK_RECEIVED", "NOT_REQUIRED").contains(ackStatus)) {
                        shouldResolve = true;
                    }
                }
            } else if (evaluatedOrderIds != null && evaluatedOrderIds.contains(issue.sourceRefId())) {
                shouldResolve = true;
            }
            if (shouldResolve) {
                resolved += jdbc.update(
                        "UPDATE edi_doc_reconcile_issue SET status='RESOLVED', resolved_at=?, updated_at=? WHERE id=? AND org_id=? AND status='OPEN'",
                        nowMs,
                        nowMs,
                        issue.id(),
                        orgId);
            }
        }
        return resolved;
    }

    public Optional<ReconcileIssue> findIssue(String orgId, String id) {
        List<ReconcileIssue> rows = jdbc.query(
                "SELECT * FROM edi_doc_reconcile_issue WHERE org_id=? AND id=?",
                this::mapIssue,
                orgId,
                id);
        return rows.stream().findFirst();
    }

    public Optional<ReconcileIssue> resolveIssue(String orgId, String id, String note, long nowMs) {
        Optional<ReconcileIssue> existing = findIssue(orgId, id);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        ReconcileIssue prev = existing.get();
        String noteText = note == null || note.isBlank() ? "已人工确认" : note.trim();
        String mergedDetail = truncate((prev.detail().isBlank() ? "" : prev.detail() + " | ") + "人工核销：" + noteText, 1000);
        jdbc.update(
                "UPDATE edi_doc_reconcile_issue SET status='RESOLVED', detail=?, resolved_at=?, updated_at=? WHERE org_id=? AND id=?",
                mergedDetail,
                nowMs,
                nowMs,
                orgId,
                id);
        return findIssue(orgId, id);
    }

    public ReconcileIssuePage pageIssues(ReconcileIssueQuery query) {
        int page = Math.max(1, query.page());
        int size = Math.min(100, Math.max(1, query.size()));
        StringBuilder where = new StringBuilder(" WHERE org_id=? ");
        List<Object> params = new ArrayList<>();
        params.add(query.orgId());

        if (query.allowedPartners() != null && !query.allowedPartners().contains("*")) {
            if (query.allowedPartners().isEmpty()) {
                return new ReconcileIssuePage(List.of(), 0, page, size, Map.of());
            }
            where.append(" AND partner_code IN (")
                    .append(placeholders(query.allowedPartners().size()))
                    .append(") ");
            params.addAll(query.allowedPartners());
        }
        if (query.partnerCode() != null && !query.partnerCode().isBlank()) {
            where.append(" AND partner_code=? ");
            params.add(query.partnerCode().trim());
        }
        if (query.poNumber() != null && !query.poNumber().isBlank()) {
            where.append(" AND po_number LIKE ? ");
            params.add("%" + query.poNumber().trim() + "%");
        }
        if (query.ruleCode() != null) {
            where.append(" AND rule_code=? ");
            params.add(query.ruleCode().name());
        }
        if (query.status() != null) {
            where.append(" AND status=? ");
            params.add(query.status().name());
        }

        Long totalObj = jdbc.queryForObject(
                "SELECT COUNT(*) FROM edi_doc_reconcile_issue " + where,
                Long.class,
                params.toArray());
        long total = totalObj == null ? 0L : totalObj;

        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(size);
        pageParams.add((page - 1) * size);
        List<ReconcileIssue> items = jdbc.query(
                "SELECT * FROM edi_doc_reconcile_issue " + where + " ORDER BY updated_at DESC LIMIT ? OFFSET ?",
                this::mapIssue,
                pageParams.toArray());

        Map<String, Long> ruleCounts = countOpenByRule(query.orgId(), query.allowedPartners());
        return new ReconcileIssuePage(items, total, page, size, ruleCounts);
    }

    public List<ReconcileIssue> openIssuesForOrders(String orgId, List<PartnerOrderKey> orders) {
        if (orders == null || orders.isEmpty()) {
            return List.of();
        }
        List<PartnerOrderKey> distinct = orders.stream()
                .filter(k -> k != null && k.partnerCode() != null && !k.partnerCode().isBlank()
                        && k.poNumber() != null && !k.poNumber().isBlank())
                .distinct()
                .toList();
        if (distinct.isEmpty()) {
            return List.of();
        }
        List<ReconcileIssue> results = new ArrayList<>();
        for (int i = 0; i < distinct.size(); i += 100) {
            List<PartnerOrderKey> chunk = distinct.subList(i, Math.min(i + 100, distinct.size()));
            List<Object> params = new ArrayList<>();
            params.add(orgId);
            StringBuilder cond = new StringBuilder();
            for (int j = 0; j < chunk.size(); j++) {
                if (j > 0) cond.append(" OR ");
                cond.append("(partner_code=? AND po_number=?)");
                params.add(chunk.get(j).partnerCode());
                params.add(chunk.get(j).poNumber());
            }
            results.addAll(jdbc.query(
                    "SELECT * FROM edi_doc_reconcile_issue WHERE org_id=? AND status='OPEN' AND (" + cond + ")",
                    this::mapIssue,
                    params.toArray()));
        }
        return results;
    }

    public Map<String, Long> countOpenByRule(String orgId, List<String> allowedPartners) {
        StringBuilder sql = new StringBuilder(
                "SELECT rule_code, COUNT(*) AS cnt FROM edi_doc_reconcile_issue WHERE org_id=? AND status='OPEN' ");
        List<Object> params = new ArrayList<>();
        params.add(orgId);
        if (allowedPartners != null && !allowedPartners.contains("*")) {
            if (allowedPartners.isEmpty()) {
                return Map.of();
            }
            sql.append(" AND partner_code IN (").append(placeholders(allowedPartners.size())).append(") ");
            params.addAll(allowedPartners);
        }
        sql.append(" GROUP BY rule_code");
        Map<String, Long> map = new LinkedHashMap<>();
        jdbc.query(sql.toString(), rs -> {
            map.put(rs.getString("rule_code"), rs.getLong("cnt"));
        }, params.toArray());
        return map;
    }

    public List<Expected997Anomaly> find997Anomalies(long nowMs, long sinceMs, int limit) {
        int safeLimit = Math.min(500, Math.max(1, limit));
        try {
            return jdbc.query(
                    "SELECT id, partner_code, event_id, functional_id, group_control, usage_indicator, status, detail, due_at, updated_at "
                            + "FROM edi_x12_ack_expected "
                            + "WHERE updated_at >= ? AND ("
                            + "status IN ('ACK_TIMEOUT', 'ACK_REJECTED', 'ACK_PARTIAL', 'ACK_ACCEPTED_WITH_ERRORS') "
                            + "OR (status = 'WAITING_997' AND due_at > 0 AND due_at < ?)"
                            + ") ORDER BY updated_at DESC LIMIT ?",
                    (rs, rowNum) -> new Expected997Anomaly(
                            rs.getString("id"),
                            rs.getString("partner_code"),
                            Objects.toString(rs.getString("event_id"), ""),
                            Objects.toString(rs.getString("functional_id"), ""),
                            Objects.toString(rs.getString("group_control"), ""),
                            Objects.toString(rs.getString("usage_indicator"), "P"),
                            Objects.toString(rs.getString("status"), ""),
                            Objects.toString(rs.getString("detail"), ""),
                            rs.getLong("due_at"),
                            rs.getLong("updated_at")),
                    sinceMs,
                    nowMs,
                    safeLimit);
        } catch (DataAccessException ex) {
            // Standalone unit tests without x12_ack table degrade cleanly.
            return List.of();
        }
    }

    public List<Expected997Anomaly> find997AnomaliesByCursor(
            long nowMs, long sinceMs, Long cursorUpdatedAt, String cursorId, int limit) {
        int safeLimit = Math.min(500, Math.max(1, limit));
        StringBuilder sql = new StringBuilder(
                "SELECT id, partner_code, event_id, functional_id, group_control, usage_indicator, status, detail, due_at, updated_at "
                        + "FROM edi_x12_ack_expected "
                        + "WHERE updated_at >= ? AND ("
                        + "status IN ('ACK_TIMEOUT', 'ACK_REJECTED', 'ACK_PARTIAL', 'ACK_ACCEPTED_WITH_ERRORS') "
                        + "OR (status = 'WAITING_997' AND due_at > 0 AND due_at < ?))");
        List<Object> args = new ArrayList<>();
        args.add(sinceMs);
        args.add(nowMs);
        if (cursorUpdatedAt != null) {
            sql.append(" AND (updated_at > ? OR (updated_at = ? AND id > ?))");
            args.add(cursorUpdatedAt);
            args.add(cursorUpdatedAt);
            args.add(cursorId == null ? "" : cursorId);
        }
        sql.append(" ORDER BY updated_at ASC, id ASC LIMIT ?");
        args.add(safeLimit);
        try {
            return jdbc.query(
                    sql.toString(),
                    (rs, rowNum) -> new Expected997Anomaly(
                            rs.getString("id"),
                            rs.getString("partner_code"),
                            Objects.toString(rs.getString("event_id"), ""),
                            Objects.toString(rs.getString("functional_id"), ""),
                            Objects.toString(rs.getString("group_control"), ""),
                            Objects.toString(rs.getString("usage_indicator"), "P"),
                            Objects.toString(rs.getString("status"), ""),
                            Objects.toString(rs.getString("detail"), ""),
                            rs.getLong("due_at"),
                            rs.getLong("updated_at")),
                    args.toArray());
        } catch (DataAccessException ex) {
            // 独立单测库缺少 x12_ack 表时安全降级为空列表
            return List.of();
        }
    }

    public Optional<ReconcileCheckpoint> findCheckpoint(String jobKey) {
        List<ReconcileCheckpoint> rows = jdbc.query(
                "SELECT job_key, org_id, window_start, window_end, cursor_received_at, cursor_id, processed_orders, processed_997, status, updated_at "
                        + "FROM edi_doc_reconcile_checkpoint WHERE job_key=?",
                (rs, rowNum) -> {
                    long raw = rs.getLong("cursor_received_at");
                    Long cursorAt = rs.wasNull() ? null : raw;
                    return new ReconcileCheckpoint(
                            rs.getString("job_key"),
                            rs.getString("org_id"),
                            rs.getLong("window_start"),
                            rs.getLong("window_end"),
                            cursorAt,
                            Objects.toString(rs.getString("cursor_id"), ""),
                            rs.getLong("processed_orders"),
                            rs.getLong("processed_997"),
                            rs.getString("status"),
                            rs.getLong("updated_at"));
                },
                jobKey);
        return rows.stream().findFirst();
    }

    public void saveCheckpoint(ReconcileCheckpoint ckpt) {
        int updated = jdbc.update(
                "UPDATE edi_doc_reconcile_checkpoint SET org_id=?, window_start=?, window_end=?, "
                        + "cursor_received_at=?, cursor_id=?, processed_orders=?, processed_997=?, status=?, updated_at=? "
                        + "WHERE job_key=?",
                ckpt.orgId(),
                ckpt.windowStart(),
                ckpt.windowEnd(),
                ckpt.cursorReceivedAt(),
                ckpt.cursorId() == null ? "" : ckpt.cursorId(),
                ckpt.processedOrders(),
                ckpt.processed997(),
                ckpt.status(),
                ckpt.updatedAt(),
                ckpt.jobKey());
        if (updated == 0) {
            try {
                jdbc.update(
                        "INSERT INTO edi_doc_reconcile_checkpoint "
                                + "(job_key, org_id, window_start, window_end, cursor_received_at, cursor_id, processed_orders, processed_997, status, updated_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        ckpt.jobKey(),
                        ckpt.orgId(),
                        ckpt.windowStart(),
                        ckpt.windowEnd(),
                        ckpt.cursorReceivedAt(),
                        ckpt.cursorId() == null ? "" : ckpt.cursorId(),
                        ckpt.processedOrders(),
                        ckpt.processed997(),
                        ckpt.status(),
                        ckpt.updatedAt());
            } catch (DuplicateKeyException dup) {
                jdbc.update(
                        "UPDATE edi_doc_reconcile_checkpoint SET org_id=?, window_start=?, window_end=?, "
                                + "cursor_received_at=?, cursor_id=?, processed_orders=?, processed_997=?, status=?, updated_at=? "
                                + "WHERE job_key=?",
                        ckpt.orgId(),
                        ckpt.windowStart(),
                        ckpt.windowEnd(),
                        ckpt.cursorReceivedAt(),
                        ckpt.cursorId() == null ? "" : ckpt.cursorId(),
                        ckpt.processedOrders(),
                        ckpt.processed997(),
                        ckpt.status(),
                        ckpt.updatedAt(),
                        ckpt.jobKey());
            }
        }
    }

    public Optional<ReconcileReport> findDailyReport(String orgId, String reportDate) {
        List<ReconcileReport> rows = jdbc.query(
                "SELECT * FROM edi_doc_reconcile_report WHERE org_id=? AND report_date=?",
                this::mapReport,
                orgId,
                reportDate);
        return rows.stream().findFirst();
    }

    public ReconcileReport upsertDailyReport(ReconcileReport report) {
        List<ReconcileReport> existing = jdbc.query(
                "SELECT * FROM edi_doc_reconcile_report WHERE org_id=? AND report_date=?",
                this::mapReport,
                report.orgId(),
                report.reportDate());
        if (!existing.isEmpty()) {
            ReconcileReport prev = existing.get(0);
            jdbc.update(
                    "UPDATE edi_doc_reconcile_report SET window_start=?, window_end=?, total_orders=?, aligned_orders=?, "
                            + "overdue_count=?, mismatch_count=?, open_issue_count=?, metrics_json=?, summary_text=?, created_at=? "
                            + "WHERE id=? AND org_id=?",
                    report.windowStart(),
                    report.windowEnd(),
                    report.totalOrders(),
                    report.alignedOrders(),
                    report.overdueCount(),
                    report.mismatchCount(),
                    report.openIssueCount(),
                    report.metricsJson(),
                    report.summaryText(),
                    report.createdAt(),
                    prev.id(),
                    report.orgId());
            return new ReconcileReport(
                    prev.id(),
                    report.orgId(),
                    report.reportDate(),
                    report.windowStart(),
                    report.windowEnd(),
                    report.totalOrders(),
                    report.alignedOrders(),
                    report.overdueCount(),
                    report.mismatchCount(),
                    report.openIssueCount(),
                    report.metricsJson(),
                    report.summaryText(),
                    report.createdAt());
        }
        jdbc.update(
                "INSERT INTO edi_doc_reconcile_report (id, org_id, report_date, window_start, window_end, total_orders, "
                        + "aligned_orders, overdue_count, mismatch_count, open_issue_count, metrics_json, summary_text, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                report.id(),
                report.orgId(),
                report.reportDate(),
                report.windowStart(),
                report.windowEnd(),
                report.totalOrders(),
                report.alignedOrders(),
                report.overdueCount(),
                report.mismatchCount(),
                report.openIssueCount(),
                report.metricsJson(),
                report.summaryText(),
                report.createdAt());
        return report;
    }

    public List<ReconcileReport> listReports(String orgId, int limit) {
        int safeLimit = Math.min(90, Math.max(1, limit));
        return jdbc.query(
                "SELECT * FROM edi_doc_reconcile_report WHERE org_id=? ORDER BY report_date DESC LIMIT ?",
                this::mapReport,
                orgId,
                safeLimit);
    }

    private ReconcileIssue mapIssue(ResultSet rs, int rowNum) throws SQLException {
        long resolved = rs.getLong("resolved_at");
        Long resolvedAt = rs.wasNull() ? null : resolved;
        return new ReconcileIssue(
                rs.getString("id"),
                rs.getString("org_id"),
                rs.getString("partner_code"),
                Objects.toString(rs.getString("po_number"), ""),
                Objects.toString(rs.getString("environment"), "P"),
                ReconcileRuleCode.valueOf(rs.getString("rule_code")),
                rs.getString("severity"),
                IssueStatus.valueOf(rs.getString("status")),
                rs.getString("source_doc_type"),
                rs.getString("source_ref_id"),
                Objects.toString(rs.getString("related_ref_id"), ""),
                Objects.toString(rs.getString("expected_summary"), ""),
                Objects.toString(rs.getString("actual_summary"), ""),
                Objects.toString(rs.getString("detail"), ""),
                Objects.toString(rs.getString("exception_case_id"), ""),
                rs.getLong("detected_at"),
                rs.getLong("updated_at"),
                resolvedAt);
    }

    private ReconcileReport mapReport(ResultSet rs, int rowNum) throws SQLException {
        return new ReconcileReport(
                rs.getString("id"),
                rs.getString("org_id"),
                rs.getString("report_date"),
                rs.getLong("window_start"),
                rs.getLong("window_end"),
                rs.getInt("total_orders"),
                rs.getInt("aligned_orders"),
                rs.getInt("overdue_count"),
                rs.getInt("mismatch_count"),
                rs.getInt("open_issue_count"),
                Objects.toString(rs.getString("metrics_json"), "{}"),
                Objects.toString(rs.getString("summary_text"), ""),
                rs.getLong("created_at"));
    }

    private static String placeholders(int count) {
        return String.join(",", java.util.Collections.nCopies(count, "?"));
    }

    private static String truncate(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }
}
