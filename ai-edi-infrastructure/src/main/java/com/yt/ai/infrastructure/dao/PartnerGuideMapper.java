package com.yt.ai.infrastructure.dao;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec.ElementRule;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec.ViolationAction;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** 伙伴级 X12 实施指南 Mapper（SQL 严格收敛在本类）。 */
public class PartnerGuideMapper {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public PartnerGuideMapper(DataSource source, ObjectMapper json, boolean initialize) {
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
                throw new IllegalStateException("伙伴实施指南数据库初始化失败", e);
            }
        }
    }

    public List<PartnerGuideSpec> listByPartner(String orgId, String partnerCode) {
        return jdbc.query(
                "SELECT org_id,partner_code,doc_type,direction,version,locked,on_violation,"
                        + "required_segments_json,element_rules_json,updated_by,updated_at "
                        + "FROM edi_partner_guide WHERE org_id=? AND partner_code=? "
                        + "ORDER BY doc_type ASC, direction ASC",
                this::row,
                orgId,
                partnerCode);
    }

    public Optional<PartnerGuideSpec> find(
            String orgId, String partnerCode, String docType, String direction) {
        var rows =
                jdbc.query(
                        "SELECT org_id,partner_code,doc_type,direction,version,locked,on_violation,"
                                + "required_segments_json,element_rules_json,updated_by,updated_at "
                                + "FROM edi_partner_guide WHERE org_id=? AND partner_code=? AND doc_type=? AND direction=?",
                        this::row,
                        orgId,
                        partnerCode,
                        docType,
                        direction);
        return rows.stream().findFirst();
    }

    public boolean save(PartnerGuideSpec spec, int expectedVersion) {
        String reqJson = encode(spec.requiredSegments());
        String rulesJson = encode(spec.elementRules());
        int updated =
                jdbc.update(
                        "UPDATE edi_partner_guide SET version=?,locked=?,on_violation=?,"
                                + "required_segments_json=?,element_rules_json=?,updated_by=?,updated_at=? "
                                + "WHERE org_id=? AND partner_code=? AND doc_type=? AND direction=? AND version=?",
                        spec.version(),
                        spec.locked(),
                        spec.onViolation().name(),
                        reqJson,
                        rulesJson,
                        spec.updatedBy(),
                        spec.updatedAt(),
                        spec.orgId(),
                        spec.partnerCode(),
                        spec.docType(),
                        spec.direction(),
                        expectedVersion);
        if (updated == 1) {
            return true;
        }
        if (find(spec.orgId(), spec.partnerCode(), spec.docType(), spec.direction()).isPresent()
                || (expectedVersion != 0 && expectedVersion != 1)) {
            return false;
        }
        try {
            jdbc.update(
                    "INSERT INTO edi_partner_guide(org_id,partner_code,doc_type,direction,version,"
                            + "locked,on_violation,required_segments_json,element_rules_json,"
                            + "updated_by,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                    spec.orgId(),
                    spec.partnerCode(),
                    spec.docType(),
                    spec.direction(),
                    spec.version(),
                    spec.locked(),
                    spec.onViolation().name(),
                    reqJson,
                    rulesJson,
                    spec.updatedBy(),
                    spec.updatedAt());
            return true;
        } catch (DuplicateKeyException conflict) {
            return false;
        }
    }

    private PartnerGuideSpec row(ResultSet rs, int rowNum) throws SQLException {
        return new PartnerGuideSpec(
                rs.getString("org_id"),
                rs.getString("partner_code"),
                rs.getString("doc_type"),
                rs.getString("direction"),
                rs.getInt("version"),
                rs.getBoolean("locked"),
                parseAction(rs.getString("on_violation")),
                decodeRequiredSegments(rs.getString("required_segments_json")),
                decodeRules(rs.getString("element_rules_json")),
                rs.getString("updated_by"),
                rs.getLong("updated_at"));
    }

    private static ViolationAction parseAction(String raw) {
        if (raw == null || raw.isBlank()) {
            return ViolationAction.REJECT;
        }
        try {
            return ViolationAction.valueOf(raw.trim());
        } catch (IllegalArgumentException ignored) {
            return ViolationAction.REJECT;
        }
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("实施指南规则序列化失败", e);
        }
    }

    private List<String> decodeRequiredSegments(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return json.readValue(raw, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private List<ElementRule> decodeRules(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return json.readValue(raw, new TypeReference<List<ElementRule>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }
}
