package com.yt.ai.infrastructure.dao;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.ops.model.P2AiModels.RiskGateRecord;
import com.yt.ai.domain.ops.model.P2AiModels.RiskStatus;
import com.yt.ai.domain.ops.model.P2AiModels.RiskViolation;
import com.yt.ai.domain.ops.model.P2AiModels.SkuMapping;
import com.yt.ai.domain.ops.model.P2AiModels.SkuMappingStatus;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** P2-3 850 风控闸门与 SKU 智能匹配 JDBC Mapper（兼容 H2 MySQL 模式与 MySQL 8）。 */
public class P2AiMapper {

    private static final TypeReference<List<RiskViolation>> VIOLATIONS_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public P2AiMapper(DataSource source, ObjectMapper json, boolean initialize) {
        this.jdbc = new JdbcTemplate(source);
        this.json = json;
        if (initialize) {
            try (var stream = getClass().getResourceAsStream("/db/p2-ai.sql")) {
                if (stream == null) {
                    throw new IllegalStateException("Missing p2-ai schema");
                }
                for (String statement : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!statement.isBlank()) {
                        jdbc.execute(statement);
                    }
                }
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to initialize p2-ai schema", ex);
            }
        }
    }

    public SkuMapping upsertSkuMapping(SkuMapping m) {
        int updated = jdbc.update(
                "UPDATE edi_sku_mapping SET upc=?, internal_sku=?, item_name=?, status=?, confidence=?, confirmed_by=?, updated_at=? "
                        + "WHERE org_id=? AND partner_code=? AND external_sku=?",
                m.upc(),
                m.internalSku(),
                m.itemName(),
                m.status().name(),
                m.confidence(),
                m.confirmedBy(),
                m.updatedAt(),
                m.orgId(),
                m.partnerCode(),
                m.externalSku());
        if (updated == 0) {
            try {
                jdbc.update(
                        "INSERT INTO edi_sku_mapping (org_id, partner_code, external_sku, upc, internal_sku, item_name, status, confidence, confirmed_by, updated_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        m.orgId(),
                        m.partnerCode(),
                        m.externalSku(),
                        m.upc(),
                        m.internalSku(),
                        m.itemName(),
                        m.status().name(),
                        m.confidence(),
                        m.confirmedBy(),
                        m.updatedAt());
            } catch (DuplicateKeyException ignored) {
                jdbc.update(
                        "UPDATE edi_sku_mapping SET upc=?, internal_sku=?, item_name=?, status=?, confidence=?, confirmed_by=?, updated_at=? "
                                + "WHERE org_id=? AND partner_code=? AND external_sku=?",
                        m.upc(),
                        m.internalSku(),
                        m.itemName(),
                        m.status().name(),
                        m.confidence(),
                        m.confirmedBy(),
                        m.updatedAt(),
                        m.orgId(),
                        m.partnerCode(),
                        m.externalSku());
            }
        }
        return findSkuMapping(m.orgId(), m.partnerCode(), m.externalSku()).orElse(m);
    }

    public Optional<SkuMapping> findSkuMapping(String orgId, String partnerCode, String externalSku) {
        List<SkuMapping> rows = jdbc.query(
                "SELECT * FROM edi_sku_mapping WHERE org_id=? AND partner_code=? AND external_sku=?",
                this::mapSku,
                orgId,
                partnerCode,
                externalSku);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public List<SkuMapping> listSkuMappings(
            String orgId, String partnerCode, SkuMappingStatus status, Set<String> allowedPartners, int limit) {
        if (allowedPartners != null && allowedPartners.isEmpty()) {
            return List.of();
        }
        var args = new ArrayList<Object>();
        StringBuilder sql = new StringBuilder("SELECT * FROM edi_sku_mapping WHERE org_id=?");
        args.add(orgId);
        appendPartnerFilters(sql, args, partnerCode, allowedPartners);
        if (status != null) {
            sql.append(" AND status=?");
            args.add(status.name());
        }
        sql.append(" ORDER BY updated_at DESC, partner_code ASC, external_sku ASC LIMIT ?");
        args.add(Math.min(Math.max(1, limit), 500));
        return jdbc.query(sql.toString(), this::mapSku, args.toArray());
    }

    public boolean hasConfirmedSkuCatalog(String orgId, String partnerCode) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM edi_sku_mapping WHERE org_id=? AND partner_code=? AND status='CONFIRMED'",
                Integer.class,
                orgId,
                partnerCode);
        return count != null && count > 0;
    }

    public RiskGateRecord saveRiskGate(RiskGateRecord r) {
        String violJson = writeViolations(r.violations());
        int updated = jdbc.update(
                "UPDATE edi_order850_risk_gate SET partner_code=?, order_id=?, status=?, violations_json=?, ai_explanation=?, "
                        + "decided_by=?, decided_note=?, created_at=?, decided_at=? WHERE org_id=? AND job_id=?",
                r.partnerCode(),
                r.orderId(),
                r.status().name(),
                violJson,
                r.aiExplanation(),
                r.decidedBy(),
                r.decidedNote(),
                r.createdAt(),
                r.decidedAt(),
                r.orgId(),
                r.jobId());
        if (updated == 0) {
            jdbc.update(
                    "INSERT INTO edi_order850_risk_gate (id, org_id, job_id, partner_code, order_id, status, violations_json, ai_explanation, decided_by, decided_note, created_at, decided_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    r.id(),
                    r.orgId(),
                    r.jobId(),
                    r.partnerCode(),
                    r.orderId(),
                    r.status().name(),
                    violJson,
                    r.aiExplanation(),
                    r.decidedBy(),
                    r.decidedNote(),
                    r.createdAt(),
                    r.decidedAt());
        }
        return findRiskGateByJob(r.orgId(), r.jobId()).orElse(r);
    }

    public Optional<RiskGateRecord> findRiskGateByJob(String orgId, String jobId) {
        List<RiskGateRecord> rows = jdbc.query(
                "SELECT * FROM edi_order850_risk_gate WHERE org_id=? AND job_id=? ORDER BY created_at DESC LIMIT 1",
                this::mapRisk,
                orgId,
                jobId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public List<RiskGateRecord> listRiskGates(
            String orgId, String partnerCode, RiskStatus status, Set<String> allowedPartners, int limit) {
        if (allowedPartners != null && allowedPartners.isEmpty()) {
            return List.of();
        }
        var args = new ArrayList<Object>();
        StringBuilder sql = new StringBuilder("SELECT * FROM edi_order850_risk_gate WHERE org_id=?");
        args.add(orgId);
        appendPartnerFilters(sql, args, partnerCode, allowedPartners);
        if (status != null) {
            sql.append(" AND status=?");
            args.add(status.name());
        }
        sql.append(" ORDER BY created_at DESC LIMIT ?");
        args.add(Math.min(Math.max(1, limit), 200));
        return jdbc.query(sql.toString(), this::mapRisk, args.toArray());
    }

    public Optional<RiskGateRecord> decideRiskGate(
            String orgId, String jobId, RiskStatus status, String decidedBy, String note, long decidedAt) {
        int updated = jdbc.update(
                "UPDATE edi_order850_risk_gate SET status=?, decided_by=?, decided_note=?, decided_at=? WHERE org_id=? AND job_id=?",
                status.name(),
                decidedBy,
                note,
                decidedAt,
                orgId,
                jobId);
        if (updated == 0) {
            return Optional.empty();
        }
        return findRiskGateByJob(orgId, jobId);
    }

    private static void appendPartnerFilters(
            StringBuilder sql, List<Object> args, String partnerCode, Set<String> allowedPartners) {
        if (partnerCode != null && !partnerCode.isBlank()) {
            sql.append(" AND partner_code=?");
            args.add(partnerCode.trim());
        }
        if (allowedPartners != null && !allowedPartners.contains("*")) {
            sql.append(" AND partner_code IN (")
                    .append(String.join(",", Collections.nCopies(allowedPartners.size(), "?")))
                    .append(")");
            args.addAll(allowedPartners);
        }
    }

    private SkuMapping mapSku(ResultSet rs, int rowNum) throws SQLException {
        return new SkuMapping(
                rs.getString("org_id"),
                rs.getString("partner_code"),
                rs.getString("external_sku"),
                rs.getString("upc"),
                rs.getString("internal_sku"),
                rs.getString("item_name"),
                SkuMappingStatus.valueOf(rs.getString("status")),
                rs.getDouble("confidence"),
                rs.getString("confirmed_by"),
                rs.getLong("updated_at"));
    }

    private RiskGateRecord mapRisk(ResultSet rs, int rowNum) throws SQLException {
        long decidedAtRaw = rs.getLong("decided_at");
        Long decidedAt = rs.wasNull() ? null : decidedAtRaw;
        return new RiskGateRecord(
                rs.getString("id"),
                rs.getString("org_id"),
                rs.getString("job_id"),
                rs.getString("partner_code"),
                rs.getString("order_id"),
                RiskStatus.valueOf(rs.getString("status")),
                readViolations(rs.getString("violations_json")),
                rs.getString("ai_explanation"),
                rs.getString("decided_by"),
                rs.getString("decided_note"),
                rs.getLong("created_at"),
                decidedAt);
    }

    private String writeViolations(List<RiskViolation> list) {
        try {
            return json.writeValueAsString(list == null ? List.of() : list);
        } catch (Exception e) {
            return "[]";
        }
    }

    private List<RiskViolation> readViolations(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try {
            return json.readValue(raw, VIOLATIONS_TYPE);
        } catch (Exception e) {
            return List.of();
        }
    }
}
