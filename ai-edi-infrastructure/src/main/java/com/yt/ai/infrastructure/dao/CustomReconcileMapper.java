package com.yt.ai.infrastructure.dao;

import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * M-B4 自定义业务对账 6 张基线表 JDBC Mapper（SQL 严格收敛在本层）。
 * 建表 DDL 仅在 {@code initialize=true} 的本地开发/H2 测试环境执行；生产环境由 scripts/apply-mysql-schema.sh 管理。
 */
public class CustomReconcileMapper {

    private static final int LOOKUP_CHUNK_SIZE = 100;
    private static final int BATCH_WRITE_SIZE = 500;
    private static final int MAX_IN_PARTNERS = 1000;

    public record SchemeRow(
            String id,
            String orgId,
            String partnerCode,
            String environment,
            String name,
            String datasetType,
            boolean enabled,
            int activeVersion,
            String createdBy,
            long createdAt,
            long updatedAt) {}

    public record SchemeVersionRow(
            String id,
            String schemeId,
            String orgId,
            int version,
            String status,
            String contentHash,
            String accountBindingIdsJson,
            String timeField,
            int overlapMinutes,
            String connectionRefJson,
            String externalQueryJson,
            String paginationTrustTier,
            String keyRulesJson,
            String fieldRulesJson,
            String createdBy,
            long createdAt,
            Long publishedAt) {}

    public record RunRow(
            String id,
            String orgId,
            String schemeId,
            int schemeVersion,
            String partnerCode,
            String environment,
            String accountCode,
            long windowStart,
            long windowEnd,
            String timeField,
            String runKey,
            int revision,
            String status,
            String completenessStatus,
            long localCount,
            long externalCount,
            long matchedCount,
            long diffCount,
            long legacyGapCount,
            boolean missingOrderAllowed,
            String errorSummary,
            String startedBy,
            long startedAt,
            Long finishedAt,
            long updatedAt) {}

    public record CheckpointRow(
            String id,
            String runId,
            String side,
            String cursorToken,
            int pageNum,
            String snapshotToken,
            long fetchedCount,
            String lastKey,
            String status,
            long updatedAt) {}

    public record StagedRecordRow(
            String id,
            String runId,
            String orgId,
            String side,
            String accountCode,
            String sourceRecordId,
            String bizKey,
            Long recordTime,
            String contentHash,
            String normalizedJson,
            String rawSummaryJson,
            long expiresAt,
            long createdAt) {}

    public record DiffRow(
            String id,
            String runId,
            String orgId,
            String partnerCode,
            String environment,
            String accountCode,
            String bizKey,
            String diffType,
            String severity,
            String status,
            long version,
            String localSnapshotJson,
            String externalSnapshotJson,
            String fieldDiffsJson,
            String exceptionCaseId,
            String note,
            String resolvedBy,
            Long resolvedAt,
            long createdAt,
            long updatedAt) {}

    public record AccountBindingRow(
            String id,
            String partnerCode,
            String usageIndicator,
            String localAccountCode,
            String externalSystem,
            String externalAccountCode,
            String poUniquenessScope,
            boolean enabled) {}

    public record LocalOrder850Row(
            String id,
            String partnerCode,
            String usageIndicator,
            String accountCode,
            String orderId,
            String status,
            long recordTime,
            String bodyJson) {}

    public record LocalGapCounts(long nullTimeCount, long blankAccountCount) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public CustomReconcileMapper(DataSource source, boolean initialize) {
        this.jdbc = new JdbcTemplate(source);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        if (!initialize) {
            return;
        }
        try (var stream = getClass().getResourceAsStream("/db/custom-reconcile.sql")) {
            if (stream == null) {
                throw new IllegalStateException("Missing custom-reconcile schema");
            }
            for (String raw : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                String statement = raw.lines()
                        .filter(line -> !line.stripLeading().startsWith("--"))
                        .reduce("", (a, b) -> a + "\n" + b)
                        .trim();
                if (!statement.isEmpty()) {
                    jdbc.execute(statement);
                }
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to initialize custom-reconcile schema", ex);
        }
    }

    public <T> T inTransaction(Callable<T> action) {
        return tx.execute(status -> {
            try {
                return action.call();
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new IllegalStateException("自定义对账事务执行失败", ex);
            }
        });
    }

    // ---------- 方案与不可变版本 ----------

    public void insertScheme(SchemeRow row) {
        jdbc.update(
                "INSERT INTO edi_reconcile_scheme("
                        + "id,org_id,partner_code,environment,name,dataset_type,enabled,active_version,created_by,created_at,updated_at"
                        + ") VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                row.id(), row.orgId(), row.partnerCode(), row.environment(), row.name(), row.datasetType(),
                row.enabled() ? 1 : 0, row.activeVersion(), row.createdBy(), row.createdAt(), row.updatedAt());
    }

    public Optional<SchemeRow> findScheme(String orgId, String id) {
        var rows = jdbc.query(
                "SELECT id,org_id,partner_code,environment,name,dataset_type,enabled,active_version,created_by,created_at,updated_at "
                        + "FROM edi_reconcile_scheme WHERE org_id=? AND id=?",
                this::mapScheme,
                orgId,
                id);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public List<SchemeRow> listSchemes(String orgId, Set<String> allowedPartners, String partner) {
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        if (!appendScopeWhere(where, args, orgId, allowedPartners, partner)) {
            return List.of();
        }
        return jdbc.query(
                "SELECT id,org_id,partner_code,environment,name,dataset_type,enabled,active_version,created_by,created_at,updated_at "
                        + "FROM edi_reconcile_scheme"
                        + where
                        + " ORDER BY updated_at DESC, id DESC LIMIT 200",
                this::mapScheme,
                args.toArray());
    }

    public int maxVersion(String orgId, String schemeId) {
        Integer max = jdbc.queryForObject(
                "SELECT COALESCE(MAX(version), 0) FROM edi_reconcile_scheme_version WHERE org_id=? AND scheme_id=?",
                Integer.class,
                orgId,
                schemeId);
        return max == null ? 0 : max;
    }

    /** CR-MB4-003：单次分组聚合查询多个方案的最新版本号，消除 listSchemes 中的 N+1 循环查询。 */
    public Map<String, Integer> maxVersionsBatch(String orgId, List<String> schemeIds) {
        if (schemeIds == null || schemeIds.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> result = new LinkedHashMap<>();
        List<String> distinct = schemeIds.stream()
                .filter(s -> s != null && !s.isBlank())
                .distinct()
                .toList();
        for (int i = 0; i < distinct.size(); i += BATCH_WRITE_SIZE) {
            List<String> chunk = distinct.subList(i, Math.min(i + BATCH_WRITE_SIZE, distinct.size()));
            List<Object> args = new ArrayList<>();
            args.add(orgId);
            args.addAll(chunk);
            jdbc.query(
                    "SELECT scheme_id, COALESCE(MAX(version), 0) AS max_ver "
                            + "FROM edi_reconcile_scheme_version WHERE org_id=? AND scheme_id IN ("
                            + placeholders(chunk.size())
                            + ") GROUP BY scheme_id",
                    rs -> {
                        result.put(rs.getString("scheme_id"), rs.getInt("max_ver"));
                    },
                    args.toArray());
        }
        return result;
    }

    public void insertVersion(SchemeVersionRow row) {
        jdbc.update(
                "INSERT INTO edi_reconcile_scheme_version("
                        + "id,scheme_id,org_id,version,status,content_hash,account_binding_ids_json,time_field,overlap_minutes,"
                        + "connection_ref_json,external_query_json,pagination_trust_tier,key_rules_json,field_rules_json,"
                        + "created_by,created_at,published_at"
                        + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                ps -> {
                    ps.setString(1, row.id());
                    ps.setString(2, row.schemeId());
                    ps.setString(3, row.orgId());
                    ps.setInt(4, row.version());
                    ps.setString(5, row.status());
                    ps.setString(6, row.contentHash());
                    ps.setString(7, row.accountBindingIdsJson());
                    ps.setString(8, row.timeField());
                    ps.setInt(9, row.overlapMinutes());
                    ps.setString(10, row.connectionRefJson());
                    ps.setString(11, row.externalQueryJson());
                    ps.setString(12, row.paginationTrustTier());
                    ps.setString(13, row.keyRulesJson());
                    ps.setString(14, row.fieldRulesJson());
                    ps.setString(15, row.createdBy());
                    ps.setLong(16, row.createdAt());
                    setNullableLong(ps, 17, row.publishedAt());
                });
    }

    public Optional<SchemeVersionRow> findVersion(String orgId, String schemeId, int version) {
        var rows = jdbc.query(
                "SELECT id,scheme_id,org_id,version,status,content_hash,account_binding_ids_json,time_field,overlap_minutes,"
                        + "connection_ref_json,external_query_json,pagination_trust_tier,key_rules_json,field_rules_json,"
                        + "created_by,created_at,published_at "
                        + "FROM edi_reconcile_scheme_version WHERE org_id=? AND scheme_id=? AND version=?",
                this::mapVersion,
                orgId,
                schemeId,
                version);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public List<SchemeVersionRow> listVersions(String orgId, String schemeId) {
        return jdbc.query(
                "SELECT id,scheme_id,org_id,version,status,content_hash,account_binding_ids_json,time_field,overlap_minutes,"
                        + "connection_ref_json,external_query_json,pagination_trust_tier,key_rules_json,field_rules_json,"
                        + "created_by,created_at,published_at "
                        + "FROM edi_reconcile_scheme_version WHERE org_id=? AND scheme_id=? ORDER BY version DESC",
                this::mapVersion,
                orgId,
                schemeId);
    }

    /** 原子发布不可变版本：仅 DRAFT 可转为 PUBLISHED，既有已发布版本自动归档。 */
    public boolean publishVersion(String orgId, String schemeId, int version, long publishedAt) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            int updated = jdbc.update(
                    "UPDATE edi_reconcile_scheme_version SET status='PUBLISHED', published_at=? "
                            + "WHERE org_id=? AND scheme_id=? AND version=? AND status='DRAFT'",
                    publishedAt, orgId, schemeId, version);
            if (updated != 1) {
                return false;
            }
            jdbc.update(
                    "UPDATE edi_reconcile_scheme_version SET status='ARCHIVED' "
                            + "WHERE org_id=? AND scheme_id=? AND version<>? AND status='PUBLISHED'",
                    orgId, schemeId, version);
            jdbc.update(
                    "UPDATE edi_reconcile_scheme SET active_version=?, updated_at=? WHERE org_id=? AND id=?",
                    version, publishedAt, orgId, schemeId);
            return true;
        }));
    }

    // ---------- 对账运行、检查点与暂存 ----------

    public void insertRun(RunRow row) {
        jdbc.update(
                "INSERT INTO edi_reconcile_run("
                        + "id,org_id,scheme_id,scheme_version,partner_code,environment,account_code,window_start,window_end,"
                        + "time_field,run_key,revision,status,completeness_status,local_count,external_count,matched_count,"
                        + "diff_count,legacy_gap_count,missing_order_allowed,error_summary,started_by,started_at,finished_at,updated_at"
                        + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                ps -> {
                    ps.setString(1, row.id());
                    ps.setString(2, row.orgId());
                    ps.setString(3, row.schemeId());
                    ps.setInt(4, row.schemeVersion());
                    ps.setString(5, row.partnerCode());
                    ps.setString(6, row.environment());
                    ps.setString(7, row.accountCode());
                    ps.setLong(8, row.windowStart());
                    ps.setLong(9, row.windowEnd());
                    ps.setString(10, row.timeField());
                    ps.setString(11, row.runKey());
                    ps.setInt(12, row.revision());
                    ps.setString(13, row.status());
                    ps.setString(14, row.completenessStatus());
                    ps.setLong(15, row.localCount());
                    ps.setLong(16, row.externalCount());
                    ps.setLong(17, row.matchedCount());
                    ps.setLong(18, row.diffCount());
                    ps.setLong(19, row.legacyGapCount());
                    ps.setInt(20, row.missingOrderAllowed() ? 1 : 0);
                    ps.setString(21, clamp(row.errorSummary(), 512));
                    ps.setString(22, row.startedBy());
                    ps.setLong(23, row.startedAt());
                    setNullableLong(ps, 24, row.finishedAt());
                    ps.setLong(25, row.updatedAt());
                });
    }

    public Optional<RunRow> findRun(String orgId, String runId) {
        var rows = jdbc.query(
                "SELECT id,org_id,scheme_id,scheme_version,partner_code,environment,account_code,window_start,window_end,"
                        + "time_field,run_key,revision,status,completeness_status,local_count,external_count,matched_count,"
                        + "diff_count,legacy_gap_count,missing_order_allowed,error_summary,started_by,started_at,finished_at,updated_at "
                        + "FROM edi_reconcile_run WHERE org_id=? AND id=?",
                this::mapRun,
                orgId,
                runId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Optional<RunRow> findActiveRunByKey(String orgId, String runKey) {
        var rows = jdbc.query(
                "SELECT id,org_id,scheme_id,scheme_version,partner_code,environment,account_code,window_start,window_end,"
                        + "time_field,run_key,revision,status,completeness_status,local_count,external_count,matched_count,"
                        + "diff_count,legacy_gap_count,missing_order_allowed,error_summary,started_by,started_at,finished_at,updated_at "
                        + "FROM edi_reconcile_run WHERE org_id=? AND run_key=? AND status IN ('RUNNING','PAUSED') "
                        + "ORDER BY started_at DESC LIMIT 1",
                this::mapRun,
                orgId,
                runKey);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** CR-MB4-002：CAS 抢占续跑权，防止并发续跑同一 runId 或续跑已被隔离的混入运行。 */
    public int casClaimResumeRun(String orgId, String runId, long updatedAt) {
        return jdbc.update(
                "UPDATE edi_reconcile_run SET status='RUNNING', updated_at=? "
                        + "WHERE org_id=? AND id=? AND status IN ('INCOMPLETE','PAUSED','FAILED') "
                        + "AND completeness_status<>'UNAUTHORIZED_MIXED_DATA'",
                updatedAt, orgId, runId);
    }

    public int maxRevisionByRunKey(String orgId, String runKey) {
        Integer max = jdbc.queryForObject(
                "SELECT COALESCE(MAX(revision), 0) FROM edi_reconcile_run WHERE org_id=? AND run_key=?",
                Integer.class,
                orgId,
                runKey);
        return max == null ? 0 : max;
    }

    public List<RunRow> listRuns(
            String orgId, Set<String> allowedPartners, String schemeId, String partner, int limit) {
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        if (!appendScopeWhere(where, args, orgId, allowedPartners, partner)) {
            return List.of();
        }
        if (schemeId != null && !schemeId.isBlank()) {
            where.append(" AND scheme_id=?");
            args.add(schemeId.trim());
        }
        int safeLimit = Math.min(200, Math.max(1, limit));
        args.add(safeLimit);
        return jdbc.query(
                "SELECT id,org_id,scheme_id,scheme_version,partner_code,environment,account_code,window_start,window_end,"
                        + "time_field,run_key,revision,status,completeness_status,local_count,external_count,matched_count,"
                        + "diff_count,legacy_gap_count,missing_order_allowed,error_summary,started_by,started_at,finished_at,updated_at "
                        + "FROM edi_reconcile_run"
                        + where
                        + " ORDER BY started_at DESC, id DESC LIMIT ?",
                this::mapRun,
                args.toArray());
    }

    public void updateRunProgress(
            String orgId,
            String runId,
            String status,
            String completenessStatus,
            long localCount,
            long externalCount,
            long matchedCount,
            long diffCount,
            long legacyGapCount,
            boolean missingOrderAllowed,
            String errorSummary,
            Long finishedAt,
            long updatedAt) {
        jdbc.update(
                "UPDATE edi_reconcile_run SET status=?, completeness_status=?, local_count=?, external_count=?, "
                        + "matched_count=?, diff_count=?, legacy_gap_count=?, missing_order_allowed=?, error_summary=?, "
                        + "finished_at=?, updated_at=? WHERE org_id=? AND id=?",
                ps -> {
                    ps.setString(1, status);
                    ps.setString(2, completenessStatus);
                    ps.setLong(3, localCount);
                    ps.setLong(4, externalCount);
                    ps.setLong(5, matchedCount);
                    ps.setLong(6, diffCount);
                    ps.setLong(7, legacyGapCount);
                    ps.setInt(8, missingOrderAllowed ? 1 : 0);
                    ps.setString(9, clamp(errorSummary, 512));
                    setNullableLong(ps, 10, finishedAt);
                    ps.setLong(11, updatedAt);
                    ps.setString(12, orgId);
                    ps.setString(13, runId);
                });
    }

    public Optional<CheckpointRow> findCheckpoint(String runId, String side) {
        var rows = jdbc.query(
                "SELECT id,run_id,side,cursor_token,page_num,snapshot_token,fetched_count,last_key,status,updated_at "
                        + "FROM edi_reconcile_checkpoint WHERE run_id=? AND side=?",
                this::mapCheckpoint,
                runId,
                side);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public void upsertCheckpoint(CheckpointRow cp) {
        int updated = jdbc.update(
                "UPDATE edi_reconcile_checkpoint SET cursor_token=?, page_num=?, snapshot_token=?, fetched_count=?, "
                        + "last_key=?, status=?, updated_at=? WHERE run_id=? AND side=?",
                ps -> {
                    setNullableString(ps, 1, cp.cursorToken());
                    ps.setInt(2, cp.pageNum());
                    setNullableString(ps, 3, cp.snapshotToken());
                    ps.setLong(4, cp.fetchedCount());
                    setNullableString(ps, 5, cp.lastKey());
                    ps.setString(6, cp.status());
                    ps.setLong(7, cp.updatedAt());
                    ps.setString(8, cp.runId());
                    ps.setString(9, cp.side());
                });
        if (updated == 0) {
            try {
                jdbc.update(
                        "INSERT INTO edi_reconcile_checkpoint("
                                + "id,run_id,side,cursor_token,page_num,snapshot_token,fetched_count,last_key,status,updated_at"
                                + ") VALUES (?,?,?,?,?,?,?,?,?,?)",
                        ps -> {
                            ps.setString(1, cp.id());
                            ps.setString(2, cp.runId());
                            ps.setString(3, cp.side());
                            setNullableString(ps, 4, cp.cursorToken());
                            ps.setInt(5, cp.pageNum());
                            setNullableString(ps, 6, cp.snapshotToken());
                            ps.setLong(7, cp.fetchedCount());
                            setNullableString(ps, 8, cp.lastKey());
                            ps.setString(9, cp.status());
                            ps.setLong(10, cp.updatedAt());
                        });
            } catch (DuplicateKeyException race) {
                jdbc.update(
                        "UPDATE edi_reconcile_checkpoint SET cursor_token=?, page_num=?, snapshot_token=?, fetched_count=?, "
                                + "last_key=?, status=?, updated_at=? WHERE run_id=? AND side=?",
                        ps -> {
                            setNullableString(ps, 1, cp.cursorToken());
                            ps.setInt(2, cp.pageNum());
                            setNullableString(ps, 3, cp.snapshotToken());
                            ps.setLong(4, cp.fetchedCount());
                            setNullableString(ps, 5, cp.lastKey());
                            ps.setString(6, cp.status());
                            ps.setLong(7, cp.updatedAt());
                            ps.setString(8, cp.runId());
                            ps.setString(9, cp.side());
                        });
            }
        }
    }

    /**
     * 在同一个短 DB 事务内幂等写入暂存批数据并推进检查点。
     * 按 uk_rec_stage_src(run_id, side, source_record_id) 过滤重读页/重叠窗口记录，
     * 绝不按 biz_key 去重，从而完整保留同 PO 多候选记录。
     */
    public int saveStagedBatchAndCheckpoint(List<StagedRecordRow> records, CheckpointRow cp) {
        Integer inserted = tx.execute(status -> {
            int added = 0;
            if (records != null && !records.isEmpty()) {
                Map<String, StagedRecordRow> deduped = new LinkedHashMap<>();
                for (StagedRecordRow row : records) {
                    deduped.putIfAbsent(row.runId() + "|" + row.side() + "|" + row.sourceRecordId(), row);
                }
                List<StagedRecordRow> unique = new ArrayList<>(deduped.values());
                Set<String> existingSourceIds = loadExistingStagedSourceIds(cp.runId(), cp.side(), unique);
                List<StagedRecordRow> toInsert = unique.stream()
                        .filter(r -> !existingSourceIds.contains(r.sourceRecordId()))
                        .toList();
                added = batchInsertStaged(toInsert);
            }
            upsertCheckpoint(cp);
            return added;
        });
        return inserted == null ? 0 : inserted;
    }

    public long countStaged(String runId, String side) {
        Long cnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM edi_reconcile_staged_record WHERE run_id=? AND side=?",
                Long.class,
                runId,
                side);
        return cnt == null ? 0L : cnt;
    }

    /** 按 (biz_key, side, source_record_id) 有界游标分块读取暂存记录，避免整窗装入 JVM HashMap。 */
    public List<StagedRecordRow> readStagedChunkByKey(
            String runId, String afterBizKey, String afterSide, String afterSourceId, int limit) {
        int safeLimit = Math.min(500, Math.max(1, limit));
        if (afterBizKey == null) {
            return jdbc.query(
                    "SELECT id,run_id,org_id,side,account_code,source_record_id,biz_key,record_time,"
                            + "content_hash,normalized_json,raw_summary_json,expires_at,created_at "
                            + "FROM edi_reconcile_staged_record WHERE run_id=? "
                            + "ORDER BY biz_key ASC, side ASC, source_record_id ASC LIMIT ?",
                    this::mapStaged,
                    runId,
                    safeLimit);
        }
        return jdbc.query(
                "SELECT id,run_id,org_id,side,account_code,source_record_id,biz_key,record_time,"
                        + "content_hash,normalized_json,raw_summary_json,expires_at,created_at "
                        + "FROM edi_reconcile_staged_record WHERE run_id=? AND ("
                        + "biz_key > ? "
                        + "OR (biz_key = ? AND side > ?) "
                        + "OR (biz_key = ? AND side = ? AND source_record_id > ?)) "
                        + "ORDER BY biz_key ASC, side ASC, source_record_id ASC LIMIT ?",
                this::mapStaged,
                runId,
                afterBizKey,
                afterBizKey,
                afterSide,
                afterBizKey,
                afterSide,
                afterSourceId,
                safeLimit);
    }

    public int deleteOpenDiffsForRun(String orgId, String runId) {
        return jdbc.update(
                "DELETE FROM edi_reconcile_diff WHERE org_id=? AND run_id=? AND status='OPEN'",
                orgId,
                runId);
    }

    public int insertDiffsBatch(List<DiffRow> diffs) {
        if (diffs == null || diffs.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (int i = 0; i < diffs.size(); i += BATCH_WRITE_SIZE) {
            List<DiffRow> chunk = diffs.subList(i, Math.min(i + BATCH_WRITE_SIZE, diffs.size()));
            int[] res = jdbc.batchUpdate(
                    "INSERT INTO edi_reconcile_diff("
                            + "id,run_id,org_id,partner_code,environment,account_code,biz_key,diff_type,severity,"
                            + "status,version,local_snapshot_json,external_snapshot_json,field_diffs_json,"
                            + "exception_case_id,note,resolved_by,resolved_at,created_at,updated_at"
                            + ") VALUES (?,?,?,?,?,?,?,?,?,?,1,?,?,?,?,?,?,?,?,?)",
                    new BatchPreparedStatementSetter() {
                        @Override
                        public void setValues(PreparedStatement ps, int idx) throws SQLException {
                            DiffRow d = chunk.get(idx);
                            ps.setString(1, d.id());
                            ps.setString(2, d.runId());
                            ps.setString(3, d.orgId());
                            ps.setString(4, d.partnerCode());
                            ps.setString(5, d.environment());
                            ps.setString(6, d.accountCode());
                            ps.setString(7, d.bizKey());
                            ps.setString(8, d.diffType());
                            ps.setString(9, d.severity());
                            ps.setString(10, d.status());
                            setNullableString(ps, 11, d.localSnapshotJson());
                            setNullableString(ps, 12, d.externalSnapshotJson());
                            ps.setString(13, d.fieldDiffsJson());
                            setNullableString(ps, 14, d.exceptionCaseId());
                            setNullableString(ps, 15, clampNullable(d.note(), 512));
                            setNullableString(ps, 16, d.resolvedBy());
                            setNullableLong(ps, 17, d.resolvedAt());
                            ps.setLong(18, d.createdAt());
                            ps.setLong(19, d.updatedAt());
                        }

                        @Override
                        public int getBatchSize() {
                            return chunk.size();
                        }
                    });
            for (int r : res) {
                if (r > 0) total += r;
            }
        }
        return total;
    }

    public List<DiffRow> listDiffs(
            String orgId, Set<String> allowedPartners, String runId, String status, String diffType, int limit) {
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        if (!appendScopeWhere(where, args, orgId, allowedPartners, null)) {
            return List.of();
        }
        if (runId != null && !runId.isBlank()) {
            where.append(" AND run_id=?");
            args.add(runId.trim());
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND status=?");
            args.add(status.trim().toUpperCase(Locale.ROOT));
        }
        if (diffType != null && !diffType.isBlank()) {
            where.append(" AND diff_type=?");
            args.add(diffType.trim().toUpperCase(Locale.ROOT));
        }
        int safeLimit = Math.min(500, Math.max(1, limit));
        args.add(safeLimit);
        return jdbc.query(
                "SELECT id,run_id,org_id,partner_code,environment,account_code,biz_key,diff_type,severity,"
                        + "status,version,local_snapshot_json,external_snapshot_json,field_diffs_json,"
                        + "exception_case_id,note,resolved_by,resolved_at,created_at,updated_at "
                        + "FROM edi_reconcile_diff"
                        + where
                        + " ORDER BY biz_key ASC, id ASC LIMIT ?",
                this::mapDiff,
                args.toArray());
    }

    public Optional<DiffRow> findDiff(String orgId, String runId, String diffId) {
        var rows = jdbc.query(
                "SELECT id,run_id,org_id,partner_code,environment,account_code,biz_key,diff_type,severity,"
                        + "status,version,local_snapshot_json,external_snapshot_json,field_diffs_json,"
                        + "exception_case_id,note,resolved_by,resolved_at,created_at,updated_at "
                        + "FROM edi_reconcile_diff WHERE org_id=? AND run_id=? AND id=?",
                this::mapDiff,
                orgId,
                runId,
                diffId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 乐观锁 CAS 处置差异记录；绝不修改 edi_850_job 交付状态。 */
    public int casResolveDiff(
            String orgId,
            String runId,
            String diffId,
            long expectedVersion,
            String nextStatus,
            String exceptionCaseId,
            String note,
            String resolvedBy,
            long now) {
        return jdbc.update(
                "UPDATE edi_reconcile_diff SET status=?, version=version+1, exception_case_id=?, note=?, "
                        + "resolved_by=?, resolved_at=?, updated_at=? "
                        + "WHERE org_id=? AND run_id=? AND id=? AND status='OPEN' AND version=?",
                ps -> {
                    ps.setString(1, nextStatus);
                    setNullableString(ps, 2, exceptionCaseId);
                    setNullableString(ps, 3, clampNullable(note, 512));
                    ps.setString(4, resolvedBy);
                    ps.setLong(5, now);
                    ps.setLong(6, now);
                    ps.setString(7, orgId);
                    ps.setString(8, runId);
                    ps.setString(9, diffId);
                    ps.setLong(10, expectedVersion);
                });
    }

    // ---------- 伙伴账号绑定与本地 850 不可变时间窗读取 ----------

    public List<AccountBindingRow> findAccountBindings(String orgId, String partnerCode, String usageIndicator) {
        return jdbc.query(
                "SELECT id,partner_code,usage_indicator,local_account_code,external_system,external_account_code,"
                        + "po_uniqueness_scope,enabled "
                        + "FROM edi_partner_account_binding "
                        + "WHERE org_id=? AND partner_code=? AND usage_indicator=? AND enabled=1",
                (rs, rowNum) -> new AccountBindingRow(
                        rs.getString("id"),
                        rs.getString("partner_code"),
                        rs.getString("usage_indicator"),
                        rs.getString("local_account_code"),
                        rs.getString("external_system"),
                        rs.getString("external_account_code"),
                        rs.getString("po_uniqueness_scope"),
                        rs.getInt("enabled") == 1),
                orgId,
                partnerCode,
                usageIndicator);
    }

    /** 严格按配置的不可变业务时间列筛选（received_at / business_created_at / oms_created_at），严禁回退 updated_at。 */
    public List<LocalOrder850Row> scanLocal850Chunk(
            String partnerCode,
            String usageIndicator,
            String accountCode,
            String timeField,
            long windowStart,
            long windowEnd,
            Long afterTime,
            String afterId,
            int limit) {
        String col = resolveTimeColumn(timeField);
        int safeLimit = Math.min(500, Math.max(1, limit));
        StringBuilder sql = new StringBuilder(
                "SELECT id,partner_code,usage_indicator,account_code,order_id,status,"
                        + col
                        + " AS rec_time,body_json FROM edi_850_job "
                        + "WHERE partner_code=? AND usage_indicator=? AND "
                        + col
                        + " IS NOT NULL AND "
                        + col
                        + " >= ? AND "
                        + col
                        + " <= ?");
        List<Object> args = new ArrayList<>();
        args.add(partnerCode);
        args.add(usageIndicator);
        args.add(windowStart);
        args.add(windowEnd);
        if (accountCode != null && !accountCode.isBlank()) {
            sql.append(" AND account_code=?");
            args.add(accountCode.trim());
        }
        if (afterTime != null && afterId != null) {
            sql.append(" AND (").append(col).append(" > ? OR (").append(col).append(" = ? AND id > ?))");
            args.add(afterTime);
            args.add(afterTime);
            args.add(afterId);
        }
        sql.append(" ORDER BY ").append(col).append(" ASC, id ASC LIMIT ?");
        args.add(safeLimit);
        return jdbc.query(
                sql.toString(),
                (rs, rowNum) -> new LocalOrder850Row(
                        rs.getString("id"),
                        rs.getString("partner_code"),
                        rs.getString("usage_indicator"),
                        rs.getString("account_code"),
                        rs.getString("order_id"),
                        rs.getString("status"),
                        rs.getLong("rec_time"),
                        rs.getString("body_json")),
                args.toArray());
    }

    public LocalGapCounts countLocal850Gaps(String partnerCode, String usageIndicator, String timeField) {
        String col = resolveTimeColumn(timeField);
        var rows = jdbc.query(
                "SELECT"
                        + " COALESCE(SUM(CASE WHEN " + col + " IS NULL THEN 1 ELSE 0 END), 0) AS null_time,"
                        + " COALESCE(SUM(CASE WHEN account_code IS NULL OR account_code = '' THEN 1 ELSE 0 END), 0) AS blank_acc"
                        + " FROM edi_850_job WHERE partner_code=? AND usage_indicator=?",
                (rs, rowNum) -> new LocalGapCounts(rs.getLong("null_time"), rs.getLong("blank_acc")),
                partnerCode,
                usageIndicator);
        return rows.isEmpty() ? new LocalGapCounts(0L, 0L) : rows.get(0);
    }

    private static String resolveTimeColumn(String timeField) {
        if (timeField == null) {
            throw new IllegalArgumentException("时间字段不能为空");
        }
        return switch (timeField.trim().toUpperCase(Locale.ROOT)) {
            case "RECEIVED_AT" -> "received_at";
            case "BUSINESS_CREATED_AT" -> "business_created_at";
            case "OMS_CREATED_AT" -> "oms_created_at";
            default -> throw new IllegalArgumentException("不支持的对账时间字段: " + timeField);
        };
    }

    private Set<String> loadExistingStagedSourceIds(String runId, String side, List<StagedRecordRow> rows) {
        Set<String> found = new HashSet<>();
        for (int i = 0; i < rows.size(); i += LOOKUP_CHUNK_SIZE) {
            List<StagedRecordRow> chunk = rows.subList(i, Math.min(i + LOOKUP_CHUNK_SIZE, rows.size()));
            List<Object> args = new ArrayList<>();
            args.add(runId);
            args.add(side);
            for (StagedRecordRow r : chunk) {
                args.add(r.sourceRecordId());
            }
            found.addAll(jdbc.queryForList(
                    "SELECT source_record_id FROM edi_reconcile_staged_record "
                            + "WHERE run_id=? AND side=? AND source_record_id IN ("
                            + placeholders(chunk.size())
                            + ")",
                    String.class,
                    args.toArray()));
        }
        return found;
    }

    private int batchInsertStaged(List<StagedRecordRow> rows) {
        if (rows.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (int i = 0; i < rows.size(); i += BATCH_WRITE_SIZE) {
            List<StagedRecordRow> chunk = rows.subList(i, Math.min(i + BATCH_WRITE_SIZE, rows.size()));
            try {
                int[] res = jdbc.batchUpdate(
                        "INSERT INTO edi_reconcile_staged_record("
                                + "id,run_id,org_id,side,account_code,source_record_id,biz_key,record_time,"
                                + "content_hash,normalized_json,raw_summary_json,expires_at,created_at"
                                + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        new BatchPreparedStatementSetter() {
                            @Override
                            public void setValues(PreparedStatement ps, int idx) throws SQLException {
                                StagedRecordRow r = chunk.get(idx);
                                ps.setString(1, r.id());
                                ps.setString(2, r.runId());
                                ps.setString(3, r.orgId());
                                ps.setString(4, r.side());
                                ps.setString(5, r.accountCode());
                                ps.setString(6, r.sourceRecordId());
                                ps.setString(7, r.bizKey());
                                setNullableLong(ps, 8, r.recordTime());
                                ps.setString(9, r.contentHash());
                                ps.setString(10, r.normalizedJson());
                                setNullableString(ps, 11, r.rawSummaryJson());
                                ps.setLong(12, r.expiresAt());
                                ps.setLong(13, r.createdAt());
                            }

                            @Override
                            public int getBatchSize() {
                                return chunk.size();
                            }
                        });
                for (int r : res) {
                    if (r > 0) total += r;
                }
            } catch (DuplicateKeyException race) {
                for (StagedRecordRow r : chunk) {
                    try {
                        total += jdbc.update(
                                "INSERT INTO edi_reconcile_staged_record("
                                        + "id,run_id,org_id,side,account_code,source_record_id,biz_key,record_time,"
                                        + "content_hash,normalized_json,raw_summary_json,expires_at,created_at"
                                        + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                                r.id(), r.runId(), r.orgId(), r.side(), r.accountCode(), r.sourceRecordId(),
                                r.bizKey(), r.recordTime(), r.contentHash(), r.normalizedJson(),
                                r.rawSummaryJson(), r.expiresAt(), r.createdAt());
                    } catch (DuplicateKeyException ignored) {
                        // 并发重复源记录按 uk_rec_stage_src 幂等跳过。
                    }
                }
            }
        }
        return total;
    }

    private boolean appendScopeWhere(
            StringBuilder where, List<Object> args, String orgId, Set<String> allowedPartners, String partner) {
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

    private SchemeRow mapScheme(ResultSet rs, int rowNum) throws SQLException {
        return new SchemeRow(
                rs.getString("id"),
                rs.getString("org_id"),
                rs.getString("partner_code"),
                rs.getString("environment"),
                rs.getString("name"),
                rs.getString("dataset_type"),
                rs.getInt("enabled") == 1,
                rs.getInt("active_version"),
                rs.getString("created_by"),
                rs.getLong("created_at"),
                rs.getLong("updated_at"));
    }

    private SchemeVersionRow mapVersion(ResultSet rs, int rowNum) throws SQLException {
        long pubRaw = rs.getLong("published_at");
        Long publishedAt = rs.wasNull() ? null : pubRaw;
        return new SchemeVersionRow(
                rs.getString("id"),
                rs.getString("scheme_id"),
                rs.getString("org_id"),
                rs.getInt("version"),
                rs.getString("status"),
                rs.getString("content_hash"),
                rs.getString("account_binding_ids_json"),
                rs.getString("time_field"),
                rs.getInt("overlap_minutes"),
                rs.getString("connection_ref_json"),
                rs.getString("external_query_json"),
                rs.getString("pagination_trust_tier"),
                rs.getString("key_rules_json"),
                rs.getString("field_rules_json"),
                rs.getString("created_by"),
                rs.getLong("created_at"),
                publishedAt);
    }

    private RunRow mapRun(ResultSet rs, int rowNum) throws SQLException {
        long finRaw = rs.getLong("finished_at");
        Long finishedAt = rs.wasNull() ? null : finRaw;
        return new RunRow(
                rs.getString("id"),
                rs.getString("org_id"),
                rs.getString("scheme_id"),
                rs.getInt("scheme_version"),
                rs.getString("partner_code"),
                rs.getString("environment"),
                rs.getString("account_code"),
                rs.getLong("window_start"),
                rs.getLong("window_end"),
                rs.getString("time_field"),
                rs.getString("run_key"),
                rs.getInt("revision"),
                rs.getString("status"),
                rs.getString("completeness_status"),
                rs.getLong("local_count"),
                rs.getLong("external_count"),
                rs.getLong("matched_count"),
                rs.getLong("diff_count"),
                rs.getLong("legacy_gap_count"),
                rs.getInt("missing_order_allowed") == 1,
                rs.getString("error_summary"),
                rs.getString("started_by"),
                rs.getLong("started_at"),
                finishedAt,
                rs.getLong("updated_at"));
    }

    private CheckpointRow mapCheckpoint(ResultSet rs, int rowNum) throws SQLException {
        return new CheckpointRow(
                rs.getString("id"),
                rs.getString("run_id"),
                rs.getString("side"),
                rs.getString("cursor_token"),
                rs.getInt("page_num"),
                rs.getString("snapshot_token"),
                rs.getLong("fetched_count"),
                rs.getString("last_key"),
                rs.getString("status"),
                rs.getLong("updated_at"));
    }

    private StagedRecordRow mapStaged(ResultSet rs, int rowNum) throws SQLException {
        long rtRaw = rs.getLong("record_time");
        Long recordTime = rs.wasNull() ? null : rtRaw;
        return new StagedRecordRow(
                rs.getString("id"),
                rs.getString("run_id"),
                rs.getString("org_id"),
                rs.getString("side"),
                rs.getString("account_code"),
                rs.getString("source_record_id"),
                rs.getString("biz_key"),
                recordTime,
                rs.getString("content_hash"),
                rs.getString("normalized_json"),
                rs.getString("raw_summary_json"),
                rs.getLong("expires_at"),
                rs.getLong("created_at"));
    }

    private DiffRow mapDiff(ResultSet rs, int rowNum) throws SQLException {
        long resRaw = rs.getLong("resolved_at");
        Long resolvedAt = rs.wasNull() ? null : resRaw;
        return new DiffRow(
                rs.getString("id"),
                rs.getString("run_id"),
                rs.getString("org_id"),
                rs.getString("partner_code"),
                rs.getString("environment"),
                rs.getString("account_code"),
                rs.getString("biz_key"),
                rs.getString("diff_type"),
                rs.getString("severity"),
                rs.getString("status"),
                rs.getLong("version"),
                rs.getString("local_snapshot_json"),
                rs.getString("external_snapshot_json"),
                rs.getString("field_diffs_json"),
                rs.getString("exception_case_id"),
                rs.getString("note"),
                rs.getString("resolved_by"),
                resolvedAt,
                rs.getLong("created_at"),
                rs.getLong("updated_at"));
    }

    private static void setNullableString(PreparedStatement ps, int index, String val) throws SQLException {
        if (val == null) ps.setNull(index, Types.VARCHAR);
        else ps.setString(index, val);
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long val) throws SQLException {
        if (val == null) ps.setNull(index, Types.BIGINT);
        else ps.setLong(index, val);
    }

    private static String clamp(String val, int maxLen) {
        if (val == null) return "";
        return val.length() <= maxLen ? val : val.substring(0, maxLen);
    }

    private static String clampNullable(String val, int maxLen) {
        if (val == null) return null;
        String clean = val.trim();
        if (clean.isEmpty()) return null;
        return clean.length() <= maxLen ? clean : clean.substring(0, maxLen);
    }

    private static String placeholders(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }
}
