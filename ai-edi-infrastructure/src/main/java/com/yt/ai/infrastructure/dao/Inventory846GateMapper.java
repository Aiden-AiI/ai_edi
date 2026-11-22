package com.yt.ai.infrastructure.dao;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateBaseline;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateMode;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GatePolicyConfig;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateRecord;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateStatus;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateViolation;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** 846 发送前质量闸门配置与评估记录 Mapper（SQL 严格收敛在本类）。 */
public class Inventory846GateMapper {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public Inventory846GateMapper(DataSource source, ObjectMapper json, boolean initialize) {
        this.jdbc = new JdbcTemplate(source);
        this.json = json;
        if (initialize) {
            try (var stream = getClass().getResourceAsStream("/db/ops-foundation.sql")) {
                if (stream == null) {
                    throw new IllegalStateException("Missing ops-foundation schema");
                }
                for (String statement :
                        new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!statement.isBlank()) {
                        jdbc.execute(statement);
                    }
                }
            } catch (Exception e) {
                throw new IllegalStateException("846 质量闸门数据库初始化失败", e);
            }
        }
    }

    public GatePolicyConfig getConfig(String orgId, String partnerCode) {
        var rows =
                jdbc.query(
                        "SELECT org_id,partner_code,mode,sku_drop_pct,qty_change_pct,zero_ratio_pct,updated_by,updated_at"
                                + " FROM edi_inventory846_gate_config WHERE org_id=? AND partner_code=?",
                        this::configRow,
                        orgId,
                        partnerCode);
        return rows.isEmpty() ? GatePolicyConfig.defaults(orgId, partnerCode) : rows.get(0);
    }

    public GatePolicyConfig saveConfig(GatePolicyConfig config) {
        int updated =
                jdbc.update(
                        "UPDATE edi_inventory846_gate_config SET mode=?,sku_drop_pct=?,qty_change_pct=?,zero_ratio_pct=?,updated_by=?,updated_at=?"
                                + " WHERE org_id=? AND partner_code=?",
                        config.mode().name(),
                        config.skuDropPct(),
                        config.qtyChangePct(),
                        config.zeroRatioPct(),
                        config.updatedBy(),
                        config.updatedAt(),
                        config.orgId(),
                        config.partnerCode());
        if (updated == 0) {
            try {
                jdbc.update(
                        "INSERT INTO edi_inventory846_gate_config(org_id,partner_code,mode,sku_drop_pct,qty_change_pct,zero_ratio_pct,updated_by,updated_at)"
                                + " VALUES(?,?,?,?,?,?,?,?)",
                        config.orgId(),
                        config.partnerCode(),
                        config.mode().name(),
                        config.skuDropPct(),
                        config.qtyChangePct(),
                        config.zeroRatioPct(),
                        config.updatedBy(),
                        config.updatedAt());
            } catch (DuplicateKeyException race) {
                jdbc.update(
                        "UPDATE edi_inventory846_gate_config SET mode=?,sku_drop_pct=?,qty_change_pct=?,zero_ratio_pct=?,updated_by=?,updated_at=?"
                                + " WHERE org_id=? AND partner_code=?",
                        config.mode().name(),
                        config.skuDropPct(),
                        config.qtyChangePct(),
                        config.zeroRatioPct(),
                        config.updatedBy(),
                        config.updatedAt(),
                        config.orgId(),
                        config.partnerCode());
            }
        }
        return getConfig(config.orgId(), config.partnerCode());
    }

    public Optional<GateBaseline> findLatestBaseline(
            String orgId, String partnerCode, String excludeBatchId) {
        var rows =
                jdbc.query(
                        "SELECT r.batch_id,r.sku_count,r.total_qty,r.zero_sku_ratio,r.created_at"
                                + " FROM edi_inventory846_gate_record r"
                                + " JOIN edi_inventory846_job j ON j.id=r.batch_id"
                                + " WHERE r.org_id=? AND r.partner_code=? AND r.batch_id<>?"
                                + " AND j.status IN ('SENT','MDN_VERIFIED')"
                                + " ORDER BY r.created_at DESC LIMIT 1",
                        (rs, i) ->
                                new GateBaseline(
                                        rs.getString("batch_id"),
                                        rs.getInt("sku_count"),
                                        rs.getLong("total_qty"),
                                        rs.getDouble("zero_sku_ratio"),
                                        rs.getLong("created_at")),
                        orgId,
                        partnerCode,
                        excludeBatchId == null ? "" : excludeBatchId);
        return rows.stream().findFirst();
    }

    public GateRecord saveRecord(GateRecord record) {
        String violationsJson = encodeViolations(record.violations());
        int updated =
                jdbc.update(
                        "UPDATE edi_inventory846_gate_record SET mode=?,status=?,sku_count=?,prev_sku_count=?,total_qty=?,prev_total_qty=?,"
                                + "zero_sku_count=?,zero_sku_ratio=?,violations_json=?,decided_by=?,decision_note=?,decided_at=?"
                                + " WHERE org_id=? AND batch_id=?",
                        record.mode().name(),
                        record.status().name(),
                        record.skuCount(),
                        record.prevSkuCount(),
                        record.totalQty(),
                        record.prevTotalQty(),
                        record.zeroSkuCount(),
                        record.zeroSkuRatio(),
                        violationsJson,
                        record.decidedBy(),
                        record.decisionNote(),
                        record.decidedAt(),
                        record.orgId(),
                        record.batchId());
        if (updated == 0) {
            try {
                jdbc.update(
                        "INSERT INTO edi_inventory846_gate_record(id,org_id,partner_code,batch_id,mode,status,sku_count,prev_sku_count,"
                                + "total_qty,prev_total_qty,zero_sku_count,zero_sku_ratio,violations_json,decided_by,decision_note,created_at,decided_at)"
                                + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        record.id(),
                        record.orgId(),
                        record.partnerCode(),
                        record.batchId(),
                        record.mode().name(),
                        record.status().name(),
                        record.skuCount(),
                        record.prevSkuCount(),
                        record.totalQty(),
                        record.prevTotalQty(),
                        record.zeroSkuCount(),
                        record.zeroSkuRatio(),
                        violationsJson,
                        record.decidedBy(),
                        record.decisionNote(),
                        record.createdAt(),
                        record.decidedAt());
            } catch (DuplicateKeyException race) {
                jdbc.update(
                        "UPDATE edi_inventory846_gate_record SET mode=?,status=?,sku_count=?,prev_sku_count=?,total_qty=?,prev_total_qty=?,"
                                + "zero_sku_count=?,zero_sku_ratio=?,violations_json=?,decided_by=?,decision_note=?,decided_at=?"
                                + " WHERE org_id=? AND batch_id=?",
                        record.mode().name(),
                        record.status().name(),
                        record.skuCount(),
                        record.prevSkuCount(),
                        record.totalQty(),
                        record.prevTotalQty(),
                        record.zeroSkuCount(),
                        record.zeroSkuRatio(),
                        violationsJson,
                        record.decidedBy(),
                        record.decisionNote(),
                        record.decidedAt(),
                        record.orgId(),
                        record.batchId());
            }
        }
        return findByBatchId(record.orgId(), record.batchId()).orElse(record);
    }

    public Optional<GateRecord> findByBatchId(String orgId, String batchId) {
        var rows =
                jdbc.query(
                        "SELECT id,org_id,partner_code,batch_id,mode,status,sku_count,prev_sku_count,total_qty,prev_total_qty,"
                                + "zero_sku_count,zero_sku_ratio,violations_json,decided_by,decision_note,created_at,decided_at"
                                + " FROM edi_inventory846_gate_record WHERE org_id=? AND batch_id=?",
                        this::recordRow,
                        orgId,
                        batchId);
        return rows.stream().findFirst();
    }

    public Map<String, GateRecord> findByBatchIds(String orgId, List<String> batchIds) {
        if (batchIds == null || batchIds.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(batchIds.size(), "?"));
        List<Object> params = new ArrayList<>(batchIds.size() + 1);
        params.add(orgId);
        params.addAll(batchIds);
        var rows =
                jdbc.query(
                        "SELECT id,org_id,partner_code,batch_id,mode,status,sku_count,prev_sku_count,total_qty,prev_total_qty,"
                                + "zero_sku_count,zero_sku_ratio,violations_json,decided_by,decision_note,created_at,decided_at"
                                + " FROM edi_inventory846_gate_record WHERE org_id=? AND batch_id IN ("
                                + placeholders
                                + ")",
                        this::recordRow,
                        params.toArray());
        var out = new LinkedHashMap<String, GateRecord>();
        for (var row : rows) {
            out.put(row.batchId(), row);
        }
        return out;
    }

    public Optional<GateRecord> decide(
            String orgId,
            String batchId,
            GateStatus expectedCurrentStatus,
            GateStatus targetStatus,
            String decidedBy,
            String note,
            long decidedAt) {
        int updated =
                jdbc.update(
                        "UPDATE edi_inventory846_gate_record SET status=?,decided_by=?,decision_note=?,decided_at=?"
                                + " WHERE org_id=? AND batch_id=? AND status=?",
                        targetStatus.name(),
                        decidedBy,
                        note,
                        decidedAt,
                        orgId,
                        batchId,
                        expectedCurrentStatus.name());
        return updated == 1 ? findByBatchId(orgId, batchId) : Optional.empty();
    }

    private GatePolicyConfig configRow(ResultSet rs, int rowNum) throws SQLException {
        return new GatePolicyConfig(
                rs.getString("org_id"),
                rs.getString("partner_code"),
                GateMode.valueOf(rs.getString("mode")),
                rs.getDouble("sku_drop_pct"),
                rs.getDouble("qty_change_pct"),
                rs.getDouble("zero_ratio_pct"),
                rs.getString("updated_by"),
                rs.getLong("updated_at"));
    }

    private GateRecord recordRow(ResultSet rs, int rowNum) throws SQLException {
        int prevSkuRaw = rs.getInt("prev_sku_count");
        Integer prevSku = rs.wasNull() ? null : prevSkuRaw;
        long prevQtyRaw = rs.getLong("prev_total_qty");
        Long prevQty = rs.wasNull() ? null : prevQtyRaw;
        long decidedAtRaw = rs.getLong("decided_at");
        Long decidedAt = rs.wasNull() ? null : decidedAtRaw;
        return new GateRecord(
                rs.getString("id"),
                rs.getString("org_id"),
                rs.getString("partner_code"),
                rs.getString("batch_id"),
                GateMode.valueOf(rs.getString("mode")),
                GateStatus.valueOf(rs.getString("status")),
                rs.getInt("sku_count"),
                prevSku,
                rs.getLong("total_qty"),
                prevQty,
                rs.getInt("zero_sku_count"),
                rs.getDouble("zero_sku_ratio"),
                decodeViolations(rs.getString("violations_json")),
                rs.getString("decided_by"),
                rs.getString("decision_note"),
                rs.getLong("created_at"),
                decidedAt);
    }

    private String encodeViolations(List<GateViolation> violations) {
        try {
            return json.writeValueAsString(violations == null ? List.of() : violations);
        } catch (Exception e) {
            throw new IllegalStateException("846 闸门违例明细序列化失败", e);
        }
    }

    private List<GateViolation> decodeViolations(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return json.readValue(raw, new TypeReference<List<GateViolation>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }
}
