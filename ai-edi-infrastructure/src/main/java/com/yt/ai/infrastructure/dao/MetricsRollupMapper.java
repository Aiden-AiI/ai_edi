package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.ops.adapter.repository.IMetricsRollupRepository.RollupRow;
import com.yt.ai.domain.ops.adapter.repository.IMetricsRollupRepository.TrendBucket;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** P2 运营 SLA 时序聚合 JDBC Mapper。 */
public class MetricsRollupMapper {

    private static final Set<String> SUCCESS_STATUSES =
            Set.of("RECEIVED", "MDN_VERIFIED", "SENT_NO_MDN", "SENT", "COMPLETED");
    private static final Set<String> UNCONFIRMED_STATUSES =
            Set.of("UNCONFIRMED", "WAITING_MDN");
    private static final Set<String> FAILED_STATUSES =
            Set.of("SEND_FAILED", "MDN_NEGATIVE", "RECEIVE_FAILED", "RECEIVE_REJECTED", "ERROR", "FAILED");

    private final JdbcTemplate jdbc;

    public MetricsRollupMapper(DataSource source, boolean initialize) {
        this.jdbc = new JdbcTemplate(source);
        if (initialize) {
            try (var stream = getClass().getResourceAsStream("/db/p2-observability.sql")) {
                if (stream == null) {
                    throw new IllegalStateException("Missing p2-observability schema");
                }
                for (String statement : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!statement.isBlank()) {
                        jdbc.execute(statement);
                    }
                }
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to initialize p2-observability schema", ex);
            }
        }
    }

    public void upsert(RollupRow r) {
        int updated = jdbc.update(
                "UPDATE edi_metrics_rollup SET total_count=?, success_count=?, failed_count=?, unconfirmed_count=?, updated_at=? "
                        + "WHERE granularity=? AND bucket_start=? AND partner_code=? AND doc_type=? AND direction=?",
                r.totalCount(),
                r.successCount(),
                r.failedCount(),
                r.unconfirmedCount(),
                r.updatedAt(),
                r.granularity(),
                r.bucketStart(),
                r.partnerCode(),
                r.docType(),
                r.direction());
        if (updated == 0) {
            try {
                jdbc.update(
                        "INSERT INTO edi_metrics_rollup (granularity, bucket_start, partner_code, doc_type, direction, "
                                + "total_count, success_count, failed_count, unconfirmed_count, updated_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        r.granularity(),
                        r.bucketStart(),
                        r.partnerCode(),
                        r.docType(),
                        r.direction(),
                        r.totalCount(),
                        r.successCount(),
                        r.failedCount(),
                        r.unconfirmedCount(),
                        r.updatedAt());
            } catch (DuplicateKeyException ignored) {
                jdbc.update(
                        "UPDATE edi_metrics_rollup SET total_count=?, success_count=?, failed_count=?, unconfirmed_count=?, updated_at=? "
                                + "WHERE granularity=? AND bucket_start=? AND partner_code=? AND doc_type=? AND direction=?",
                        r.totalCount(),
                        r.successCount(),
                        r.failedCount(),
                        r.unconfirmedCount(),
                        r.updatedAt(),
                        r.granularity(),
                        r.bucketStart(),
                        r.partnerCode(),
                        r.docType(),
                        r.direction());
            }
        }
    }

    public int rollupFromEventIndex(String granularity, long bucketMs, long sinceMs, long untilMs, long nowMs) {
        record Key(long bucket, String partner, String docType, String direction) {}
        Map<Key, long[]> counts = new LinkedHashMap<>();
        jdbc.query(
                "SELECT partner_code, doc_types, direction, status, event_time FROM edi_as2_event_index "
                        + "WHERE event_time >= ? AND event_time <= ?",
                rs -> {
                    String partner = Objects.toString(rs.getString("partner_code"), "");
                    String docType = primaryDocType(rs.getString("doc_types"));
                    String direction = Objects.toString(rs.getString("direction"), "IN");
                    String status = Objects.toString(rs.getString("status"), "");
                    long eventTime = rs.getLong("event_time");
                    long bucketStart = Math.floorDiv(eventTime, bucketMs) * bucketMs;
                    long[] acc = counts.computeIfAbsent(new Key(bucketStart, partner, docType, direction), k -> new long[4]);
                    acc[0]++;
                    if (SUCCESS_STATUSES.contains(status)) acc[1]++;
                    else if (FAILED_STATUSES.contains(status)) acc[2]++;
                    else if (UNCONFIRMED_STATUSES.contains(status)) acc[3]++;
                },
                sinceMs,
                untilMs);
        for (var entry : counts.entrySet()) {
            Key k = entry.getKey();
            long[] acc = entry.getValue();
            upsert(new RollupRow(granularity, k.bucket(), k.partner(), k.docType(), k.direction(),
                    acc[0], acc[1], acc[2], acc[3], nowMs));
        }
        return counts.size();
    }

    public List<TrendBucket> queryTrends(
            String granularity, long sinceMs, long untilMs, String partnerCode, Set<String> allowedPartners) {
        if (allowedPartners != null && allowedPartners.isEmpty()) {
            return List.of();
        }
        var args = new ArrayList<Object>();
        StringBuilder sql = new StringBuilder(
                "SELECT bucket_start, SUM(total_count) AS total_cnt, SUM(success_count) AS ok_cnt, "
                        + "SUM(failed_count) AS fail_cnt, SUM(unconfirmed_count) AS unc_cnt "
                        + "FROM edi_metrics_rollup WHERE granularity=? AND bucket_start>=? AND bucket_start<=?");
        args.add(granularity);
        args.add(sinceMs);
        args.add(untilMs);
        if (partnerCode != null && !partnerCode.isBlank()) {
            sql.append(" AND partner_code=?");
            args.add(partnerCode.trim());
        }
        if (allowedPartners != null && !allowedPartners.contains("*")) {
            String placeholders = String.join(",", Collections.nCopies(allowedPartners.size(), "?"));
            sql.append(" AND partner_code IN (").append(placeholders).append(")");
            args.addAll(allowedPartners);
        }
        sql.append(" GROUP BY bucket_start ORDER BY bucket_start ASC");
        return jdbc.query(
                sql.toString(),
                (rs, n) -> new TrendBucket(
                        rs.getLong("bucket_start"),
                        rs.getLong("total_cnt"),
                        rs.getLong("ok_cnt"),
                        rs.getLong("fail_cnt"),
                        rs.getLong("unc_cnt")),
                args.toArray());
    }

    private static String primaryDocType(String raw) {
        if (raw == null || raw.isBlank()) return "OTHER";
        for (String part : raw.split(",")) {
            String t = part.trim();
            if (t.matches("[0-9]{3}")) return t;
        }
        return "OTHER";
    }
}
