package com.yt.ai.infrastructure.dao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 统一待办投影表 {@code edi_ops_work_item} JDBC Mapper（SQL 严格收敛在本层）。
 * 建表 DDL 由 {@link Ma1FoundationMapper} 与生产迁移脚本负责，本类不执行任何 DDL。
 */
public class OpsWorkItemMapper {

    /** 游标与排序共用的无截止时间哨兵值（与 MySQL 8 / H2 BIGINT 最大值一致）。 */
    public static final long DUE_AT_MAX = 9223372036854775807L;

    private static final int MAX_SUMMARY_LEN = 512;
    private static final int MAX_ID_LEN = 64;
    private static final int MAX_REF_LEN = 128;
    private static final int MAX_DOC_TYPE_LEN = 16;
    private static final int MAX_ENV_LEN = 16;
    private static final int MAX_SOURCE_TYPE_LEN = 32;
    private static final int MAX_STATUS_LEN = 24;
    private static final int LOOKUP_CHUNK_SIZE = 100;
    private static final int BATCH_WRITE_SIZE = 500;
    private static final int MAX_IN_PARTNERS = 1000;

    private static final String SELECT_COLUMNS =
            "work_item_id, org_id, partner_code, environment, source_type, source_id, "
                    + "business_ref, doc_type, risk_rank, status, assignee, due_at, "
                    + "first_seen_at, last_evidence_at, source_version, summary, updated_at";

    private static final String INSERT_SQL =
            "INSERT INTO edi_ops_work_item ("
                    + "work_item_id, org_id, partner_code, environment, source_type, source_id, "
                    + "business_ref, doc_type, risk_rank, status, assignee, due_at, "
                    + "first_seen_at, last_evidence_at, source_version, summary, updated_at"
                    + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";

    // 更新时保留既有 work_item_id、最早 first_seen_at 与单调递增 source_version，避免重跑重建破坏稳定游标与历史时间。
    private static final String UPDATE_BY_SOURCE_SQL =
            "UPDATE edi_ops_work_item SET "
                    + "partner_code=?, environment=?, business_ref=?, doc_type=?, risk_rank=?, "
                    + "status=?, assignee=?, due_at=?, "
                    + "first_seen_at=CASE WHEN first_seen_at <= ? THEN first_seen_at ELSE ? END, "
                    + "last_evidence_at=?, "
                    + "source_version=CASE WHEN source_version >= ? THEN source_version ELSE ? END, "
                    + "summary=?, updated_at=? "
                    + "WHERE org_id=? AND source_type=? AND source_id=?";

    public record WorkItemRow(
            String workItemId,
            String orgId,
            String partnerCode,
            String environment,
            String sourceType,
            String sourceId,
            String businessRef,
            String docType,
            int riskRank,
            String status,
            String assignee,
            Long dueAt,
            long firstSeenAt,
            Long lastEvidenceAt,
            long sourceVersion,
            String summary,
            long updatedAt) {}

    public record Cursor(int riskRank, long dueAtOrMax, long firstSeenAt, String workItemId) {}

    public record WorkItemCountsRow(long open, long inProgress, long mine, long unclaimed, long expiring) {
        public static final WorkItemCountsRow ZERO = new WorkItemCountsRow(0L, 0L, 0L, 0L, 0L);
    }

    private record SourceKey(String orgId, String sourceType, String sourceId) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public OpsWorkItemMapper(DataSource source) {
        this.jdbc = new JdbcTemplate(source);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(source));
    }

    /** 幂等写入单条投影记录（兼容 MySQL 8 与 H2 MODE=MySQL）。 */
    public WorkItemRow upsert(WorkItemRow row) {
        WorkItemRow normalized = normalize(row);
        int updated = updateBySource(normalized);
        if (updated == 0) {
            try {
                insertRow(normalized);
            } catch (DuplicateKeyException race) {
                // 并发按 uk_ops_wi_source 插入冲突时回退到更新路径，保持唯一来源语义。
                updateBySource(normalized);
            }
        }
        return findBySource(normalized.orgId(), normalized.sourceType(), normalized.sourceId())
                .orElse(normalized);
    }

    /** 批量幂等写入投影记录：先内存去重再分批查询拆分 INSERT/UPDATE，避免逐条 N+1 往返。 */
    public int upsertBatch(List<WorkItemRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return 0;
        }
        Map<SourceKey, WorkItemRow> deduped = new LinkedHashMap<>();
        for (WorkItemRow raw : rows) {
            WorkItemRow row = normalize(raw);
            SourceKey key = new SourceKey(row.orgId(), row.sourceType(), row.sourceId());
            deduped.merge(key, row, OpsWorkItemMapper::pickNewer);
        }
        if (deduped.isEmpty()) {
            return 0;
        }
        Map<String, List<WorkItemRow>> byOrg = new LinkedHashMap<>();
        for (WorkItemRow row : deduped.values()) {
            byOrg.computeIfAbsent(row.orgId(), ignored -> new ArrayList<>()).add(row);
        }
        Integer affected = tx.execute(txStatus -> {
            int count = 0;
            for (var entry : byOrg.entrySet()) {
                String orgId = entry.getKey();
                List<WorkItemRow> orgRows = entry.getValue();
                Map<SourceKey, String> existingIds = loadExistingIds(orgId, orgRows);
                List<WorkItemRow> toUpdate = new ArrayList<>();
                List<WorkItemRow> toInsert = new ArrayList<>();
                for (WorkItemRow row : orgRows) {
                    SourceKey key = new SourceKey(row.orgId(), row.sourceType(), row.sourceId());
                    if (existingIds.containsKey(key)) {
                        toUpdate.add(row);
                    } else {
                        toInsert.add(row);
                    }
                }
                count += batchUpdate(toUpdate);
                count += batchInsertWithRaceFallback(toInsert);
            }
            return count;
        });
        return affected == null ? 0 : affected;
    }

    public List<WorkItemRow> list(
            Set<String> allowedPartners,
            String partner,
            String sourceType,
            List<String> statuses,
            String view,
            String assignee,
            long expiringBeforeMs,
            Cursor cursor,
            int limit) {
        return list("default", allowedPartners, partner, sourceType, statuses, view, assignee, expiringBeforeMs, cursor, limit);
    }

    /** 严格按伙伴权限与复合稳定键执行游标分页；allowedPartners 非空且为空集合时 fail-closed 返回空。 */
    public List<WorkItemRow> list(
            String orgId,
            Set<String> allowedPartners,
            String partner,
            String sourceType,
            List<String> statuses,
            String view,
            String assignee,
            long expiringBeforeMs,
            Cursor cursor,
            int limit) {
        if (statuses == null || statuses.isEmpty()) {
            return List.of();
        }
        int safeLimit = Math.min(101, Math.max(1, limit));
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        if (!appendScopeWhere(where, args, orgId, allowedPartners, partner)) {
            return List.of();
        }
        if (sourceType != null && !sourceType.isBlank()) {
            where.append(" AND source_type=?");
            args.add(sourceType.trim().toUpperCase(Locale.ROOT));
        }
        where.append(" AND status IN (").append(placeholders(statuses.size())).append(")");
        args.addAll(statuses);

        String normalizedView = view == null || view.isBlank() ? "all" : view.trim().toLowerCase(Locale.ROOT);
        switch (normalizedView) {
            case "all" -> {
                // 全量视图不追加归属/到期条件。
            }
            case "mine" -> {
                if (assignee == null || assignee.isBlank()) {
                    return List.of();
                }
                where.append(" AND assignee=?");
                args.add(assignee.trim());
            }
            case "unclaimed" -> where.append(" AND (assignee IS NULL OR assignee='')");
            case "expiring" -> {
                where.append(" AND due_at IS NOT NULL AND due_at <= ?");
                args.add(expiringBeforeMs);
            }
            default -> throw new IllegalArgumentException("不支持的待办视图: " + normalizedView);
        }

        if (cursor != null) {
            // 与 ORDER BY 复合键严格一致，保证 risk_rank / due_at / first_seen_at 并列时零重复、零漏行。
            where.append(" AND (risk_rank > ?")
                    .append(" OR (risk_rank = ? AND COALESCE(due_at, ")
                    .append(DUE_AT_MAX)
                    .append(") > ?)")
                    .append(" OR (risk_rank = ? AND COALESCE(due_at, ")
                    .append(DUE_AT_MAX)
                    .append(") = ? AND first_seen_at > ?)")
                    .append(" OR (risk_rank = ? AND COALESCE(due_at, ")
                    .append(DUE_AT_MAX)
                    .append(") = ? AND first_seen_at = ? AND work_item_id > ?))");
            args.add(cursor.riskRank());
            args.add(cursor.riskRank());
            args.add(cursor.dueAtOrMax());
            args.add(cursor.riskRank());
            args.add(cursor.dueAtOrMax());
            args.add(cursor.firstSeenAt());
            args.add(cursor.riskRank());
            args.add(cursor.dueAtOrMax());
            args.add(cursor.firstSeenAt());
            args.add(cursor.workItemId());
        }

        String sql = "SELECT "
                + SELECT_COLUMNS
                + " FROM edi_ops_work_item"
                + where
                + " ORDER BY risk_rank ASC, COALESCE(due_at, "
                + DUE_AT_MAX
                + ") ASC, first_seen_at ASC, work_item_id ASC LIMIT ?";
        args.add(safeLimit);
        return jdbc.query(sql, this::mapRow, args.toArray());
    }

    public WorkItemCountsRow counts(
            Set<String> allowedPartners, String partner, String assignee, long expiringBeforeMs) {
        return counts("default", allowedPartners, partner, assignee, expiringBeforeMs);
    }

    /** 单条聚合 SQL 计算各视图计数，严格遵循 allowedPartners 隔离。 */
    public WorkItemCountsRow counts(
            String orgId, Set<String> allowedPartners, String partner, String assignee, long expiringBeforeMs) {
        StringBuilder where = new StringBuilder();
        List<Object> scopeArgs = new ArrayList<>();
        if (!appendScopeWhere(where, scopeArgs, orgId, allowedPartners, partner)) {
            return WorkItemCountsRow.ZERO;
        }
        String cleanAssignee = assignee == null ? "" : assignee.trim();
        List<Object> args = new ArrayList<>();
        args.add(cleanAssignee);
        args.add(cleanAssignee);
        args.add(expiringBeforeMs);
        args.addAll(scopeArgs);

        String sql = "SELECT"
                + " COALESCE(SUM(CASE WHEN status = 'OPEN' THEN 1 ELSE 0 END), 0) AS open_cnt,"
                + " COALESCE(SUM(CASE WHEN status = 'IN_PROGRESS' THEN 1 ELSE 0 END), 0) AS in_progress_cnt,"
                + " COALESCE(SUM(CASE WHEN ? <> '' AND status IN ('OPEN','IN_PROGRESS') AND assignee = ? THEN 1 ELSE 0 END), 0) AS mine_cnt,"
                + " COALESCE(SUM(CASE WHEN status IN ('OPEN','IN_PROGRESS') AND (assignee IS NULL OR assignee = '') THEN 1 ELSE 0 END), 0) AS unclaimed_cnt,"
                + " COALESCE(SUM(CASE WHEN status IN ('OPEN','IN_PROGRESS') AND due_at IS NOT NULL AND due_at <= ? THEN 1 ELSE 0 END), 0) AS expiring_cnt"
                + " FROM edi_ops_work_item"
                + where;
        List<WorkItemCountsRow> rows = jdbc.query(
                sql,
                (rs, rowNum) -> new WorkItemCountsRow(
                        rs.getLong("open_cnt"),
                        rs.getLong("in_progress_cnt"),
                        rs.getLong("mine_cnt"),
                        rs.getLong("unclaimed_cnt"),
                        rs.getLong("expiring_cnt")),
                args.toArray());
        return rows.isEmpty() ? WorkItemCountsRow.ZERO : rows.get(0);
    }

    public Optional<WorkItemRow> findById(String orgId, String workItemId) {
        if (orgId == null || orgId.isBlank() || workItemId == null || workItemId.isBlank()) {
            return Optional.empty();
        }
        List<WorkItemRow> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM edi_ops_work_item WHERE org_id=? AND work_item_id=?",
                this::mapRow,
                orgId.trim(),
                workItemId.trim());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Optional<WorkItemRow> findBySource(String orgId, String sourceType, String sourceId) {
        if (orgId == null || orgId.isBlank()
                || sourceType == null || sourceType.isBlank()
                || sourceId == null || sourceId.isBlank()) {
            return Optional.empty();
        }
        List<WorkItemRow> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM edi_ops_work_item WHERE org_id=? AND source_type=? AND source_id=?",
                this::mapRow,
                orgId.trim(),
                sourceType.trim().toUpperCase(Locale.ROOT),
                sourceId.trim());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private boolean appendScopeWhere(
            StringBuilder where,
            List<Object> args,
            String orgId,
            Set<String> allowedPartners,
            String partner) {
        String cleanOrg = orgId == null || orgId.isBlank() ? "default" : orgId.trim();
        where.append(" WHERE org_id=?");
        args.add(cleanOrg);

        String cleanPartner = partner == null ? "" : partner.trim();
        if (allowedPartners != null && !allowedPartners.contains("*")) {
            if (allowedPartners.isEmpty()) {
                return false;
            }
            if (allowedPartners.size() > MAX_IN_PARTNERS) {
                throw new IllegalArgumentException("授权伙伴范围超过上限");
            }
            if (!cleanPartner.isEmpty() && !allowedPartners.contains(cleanPartner)) {
                return false;
            }
            where.append(" AND partner_code IN (").append(placeholders(allowedPartners.size())).append(")");
            args.addAll(allowedPartners);
        }
        if (!cleanPartner.isEmpty()) {
            where.append(" AND partner_code=?");
            args.add(cleanPartner);
        }
        return true;
    }

    private Map<SourceKey, String> loadExistingIds(String orgId, List<WorkItemRow> rows) {
        Map<SourceKey, String> found = new HashMap<>();
        for (int i = 0; i < rows.size(); i += LOOKUP_CHUNK_SIZE) {
            List<WorkItemRow> chunk = rows.subList(i, Math.min(i + LOOKUP_CHUNK_SIZE, rows.size()));
            List<Object> params = new ArrayList<>();
            params.add(orgId);
            StringBuilder cond = new StringBuilder();
            for (int j = 0; j < chunk.size(); j++) {
                if (j > 0) {
                    cond.append(" OR ");
                }
                cond.append("(source_type=? AND source_id=?)");
                params.add(chunk.get(j).sourceType());
                params.add(chunk.get(j).sourceId());
            }
            jdbc.query(
                    "SELECT source_type, source_id, work_item_id FROM edi_ops_work_item WHERE org_id=? AND (" + cond + ")",
                    rs -> {
                        found.put(
                                new SourceKey(orgId, rs.getString("source_type"), rs.getString("source_id")),
                                rs.getString("work_item_id"));
                    },
                    params.toArray());
        }
        return found;
    }

    private int batchUpdate(List<WorkItemRow> rows) {
        int total = 0;
        for (int i = 0; i < rows.size(); i += BATCH_WRITE_SIZE) {
            List<WorkItemRow> chunk = rows.subList(i, Math.min(i + BATCH_WRITE_SIZE, rows.size()));
            int[] res = jdbc.batchUpdate(UPDATE_BY_SOURCE_SQL, new BatchPreparedStatementSetter() {
                @Override
                public void setValues(PreparedStatement ps, int idx) throws SQLException {
                    bindUpdate(ps, chunk.get(idx));
                }

                @Override
                public int getBatchSize() {
                    return chunk.size();
                }
            });
            for (int r : res) {
                if (r > 0) {
                    total += r;
                }
            }
        }
        return total;
    }

    private int batchInsertWithRaceFallback(List<WorkItemRow> rows) {
        int total = 0;
        for (int i = 0; i < rows.size(); i += BATCH_WRITE_SIZE) {
            List<WorkItemRow> chunk = rows.subList(i, Math.min(i + BATCH_WRITE_SIZE, rows.size()));
            try {
                int[] res = jdbc.batchUpdate(INSERT_SQL, new BatchPreparedStatementSetter() {
                    @Override
                    public void setValues(PreparedStatement ps, int idx) throws SQLException {
                        bindInsert(ps, chunk.get(idx));
                    }

                    @Override
                    public int getBatchSize() {
                        return chunk.size();
                    }
                });
                for (int r : res) {
                    if (r > 0) {
                        total += r;
                    }
                }
            } catch (DuplicateKeyException race) {
                // 仅在极端并发唯一键冲突时退化到单行幂等 upsert，正常路径始终走批处理。
                for (WorkItemRow row : chunk) {
                    upsert(row);
                    total++;
                }
            }
        }
        return total;
    }

    private int updateBySource(WorkItemRow row) {
        return jdbc.update(UPDATE_BY_SOURCE_SQL, ps -> bindUpdate(ps, row));
    }

    private void insertRow(WorkItemRow row) {
        jdbc.update(INSERT_SQL, ps -> bindInsert(ps, row));
    }

    private static void bindInsert(PreparedStatement ps, WorkItemRow row) throws SQLException {
        ps.setString(1, row.workItemId());
        ps.setString(2, row.orgId());
        ps.setString(3, row.partnerCode());
        ps.setString(4, row.environment());
        ps.setString(5, row.sourceType());
        ps.setString(6, row.sourceId());
        setNullableString(ps, 7, row.businessRef());
        setNullableString(ps, 8, row.docType());
        ps.setInt(9, row.riskRank());
        ps.setString(10, row.status());
        setNullableString(ps, 11, row.assignee());
        setNullableLong(ps, 12, row.dueAt());
        ps.setLong(13, row.firstSeenAt());
        setNullableLong(ps, 14, row.lastEvidenceAt());
        ps.setLong(15, row.sourceVersion());
        ps.setString(16, row.summary());
        ps.setLong(17, row.updatedAt());
    }

    private static void bindUpdate(PreparedStatement ps, WorkItemRow row) throws SQLException {
        ps.setString(1, row.partnerCode());
        ps.setString(2, row.environment());
        setNullableString(ps, 3, row.businessRef());
        setNullableString(ps, 4, row.docType());
        ps.setInt(5, row.riskRank());
        ps.setString(6, row.status());
        setNullableString(ps, 7, row.assignee());
        setNullableLong(ps, 8, row.dueAt());
        ps.setLong(9, row.firstSeenAt());
        ps.setLong(10, row.firstSeenAt());
        setNullableLong(ps, 11, row.lastEvidenceAt());
        ps.setLong(12, row.sourceVersion());
        ps.setLong(13, row.sourceVersion());
        ps.setString(14, row.summary());
        ps.setLong(15, row.updatedAt());
        ps.setString(16, row.orgId());
        ps.setString(17, row.sourceType());
        ps.setString(18, row.sourceId());
    }

    private WorkItemRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        long dueRaw = rs.getLong("due_at");
        Long dueAt = rs.wasNull() ? null : dueRaw;
        long evRaw = rs.getLong("last_evidence_at");
        Long lastEvidenceAt = rs.wasNull() ? null : evRaw;
        return new WorkItemRow(
                rs.getString("work_item_id"),
                rs.getString("org_id"),
                rs.getString("partner_code"),
                rs.getString("environment"),
                rs.getString("source_type"),
                rs.getString("source_id"),
                rs.getString("business_ref"),
                rs.getString("doc_type"),
                rs.getInt("risk_rank"),
                rs.getString("status"),
                rs.getString("assignee"),
                dueAt,
                rs.getLong("first_seen_at"),
                lastEvidenceAt,
                rs.getLong("source_version"),
                rs.getString("summary"),
                rs.getLong("updated_at"));
    }

    private static WorkItemRow pickNewer(WorkItemRow a, WorkItemRow b) {
        if (b.sourceVersion() > a.sourceVersion()) {
            return b;
        }
        if (b.sourceVersion() == a.sourceVersion() && b.updatedAt() >= a.updatedAt()) {
            return b;
        }
        return a;
    }

    private static WorkItemRow normalize(WorkItemRow row) {
        if (row == null) {
            throw new IllegalArgumentException("work item row must not be null");
        }
        String orgId = clampNonBlank(row.orgId(), "default", MAX_ID_LEN);
        String partner = clampNonBlank(row.partnerCode(), "UNKNOWN", MAX_ID_LEN);
        String env = clampNonBlank(row.environment(), "P", MAX_ENV_LEN).toUpperCase(Locale.ROOT);
        String sourceType = clampNonBlank(row.sourceType(), "EXCEPTION", MAX_SOURCE_TYPE_LEN).toUpperCase(Locale.ROOT);
        String sourceId = clampNonBlank(row.sourceId(), "", MAX_REF_LEN);
        if (sourceId.isEmpty()) {
            throw new IllegalArgumentException("sourceId must not be blank");
        }
        String workItemId = clampNonBlank(row.workItemId(), "", MAX_ID_LEN);
        if (workItemId.isEmpty()) {
            throw new IllegalArgumentException("workItemId must not be blank");
        }
        String status = clampNonBlank(row.status(), "OPEN", MAX_STATUS_LEN).toUpperCase(Locale.ROOT);
        String summary = clampNonBlank(row.summary(), sourceType, MAX_SUMMARY_LEN);
        return new WorkItemRow(
                workItemId,
                orgId,
                partner,
                env,
                sourceType,
                sourceId,
                clampNullable(row.businessRef(), MAX_REF_LEN),
                clampNullable(row.docType(), MAX_DOC_TYPE_LEN),
                Math.max(0, Math.min(127, row.riskRank())),
                status,
                clampNullable(row.assignee(), MAX_ID_LEN),
                row.dueAt(),
                row.firstSeenAt(),
                row.lastEvidenceAt(),
                Math.max(0L, row.sourceVersion()),
                summary,
                row.updatedAt());
    }

    private static void setNullableString(PreparedStatement ps, int index, String val) throws SQLException {
        if (val == null) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, val);
        }
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long val) throws SQLException {
        if (val == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, val);
        }
    }

    private static String clampNonBlank(String val, String fallback, int maxLen) {
        String clean = val == null ? "" : val.trim();
        if (clean.isEmpty()) {
            clean = fallback;
        }
        return clean.length() <= maxLen ? clean : clean.substring(0, maxLen);
    }

    private static String clampNullable(String val, int maxLen) {
        if (val == null) {
            return null;
        }
        String clean = val.trim();
        if (clean.isEmpty()) {
            return null;
        }
        return clean.length() <= maxLen ? clean : clean.substring(0, maxLen);
    }

    private static String placeholders(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }
}
