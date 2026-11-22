package com.yt.ai.infrastructure.dao;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.governance.model.DataGovernanceModels.AiOutboundMode;
import com.yt.ai.domain.governance.model.DataGovernanceModels.DataGovernancePolicy;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** 数据治理策略 Mapper（SQL 严格收敛在本类）。 */
public class DataGovernanceMapper {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public DataGovernanceMapper(DataSource source, ObjectMapper json, boolean initialize) {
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
                throw new IllegalStateException("数据治理策略数据库初始化失败", e);
            }
        }
    }

    public Optional<DataGovernancePolicy> find(String orgId) {
        var rows =
                jdbc.query(
                        "SELECT org_id,revision,hot_retention_days,cold_archive_days,audit_retention_days,"
                                + "ai_outbound_mode,mask_email,mask_phone,mask_tax_id,mask_bank_account,"
                                + "allow_raw_payload_to_ai,allow_external_web_search,allowed_ai_fields_json,updated_by,updated_at"
                                + " FROM edi_data_governance_policy WHERE org_id=?",
                        this::row,
                        orgId);
        return rows.stream().findFirst();
    }

    public boolean save(DataGovernancePolicy next, int expectedRevision) {
        String fieldsJson = encodeFields(next.allowedAiFields());
        int updated =
                jdbc.update(
                        "UPDATE edi_data_governance_policy SET revision=?,hot_retention_days=?,cold_archive_days=?,"
                                + "audit_retention_days=?,ai_outbound_mode=?,mask_email=?,mask_phone=?,mask_tax_id=?,"
                                + "mask_bank_account=?,allow_raw_payload_to_ai=?,allow_external_web_search=?,"
                                + "allowed_ai_fields_json=?,updated_by=?,updated_at=? WHERE org_id=? AND revision=?",
                        next.revision(),
                        next.hotRetentionDays(),
                        next.coldArchiveDays(),
                        next.auditRetentionDays(),
                        next.aiOutboundMode().name(),
                        next.maskEmail(),
                        next.maskPhone(),
                        next.maskTaxId(),
                        next.maskBankAccount(),
                        next.allowRawPayloadToAi(),
                        next.allowExternalWebSearch(),
                        fieldsJson,
                        next.updatedBy(),
                        next.updatedAt(),
                        next.orgId(),
                        expectedRevision);
        if (updated == 1) {
            return true;
        }
        if (find(next.orgId()).isPresent() || expectedRevision != 1) {
            return false;
        }
        try {
            jdbc.update(
                    "INSERT INTO edi_data_governance_policy(org_id,revision,hot_retention_days,cold_archive_days,"
                            + "audit_retention_days,ai_outbound_mode,mask_email,mask_phone,mask_tax_id,"
                            + "mask_bank_account,allow_raw_payload_to_ai,allow_external_web_search,"
                            + "allowed_ai_fields_json,updated_by,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    next.orgId(),
                    next.revision(),
                    next.hotRetentionDays(),
                    next.coldArchiveDays(),
                    next.auditRetentionDays(),
                    next.aiOutboundMode().name(),
                    next.maskEmail(),
                    next.maskPhone(),
                    next.maskTaxId(),
                    next.maskBankAccount(),
                    next.allowRawPayloadToAi(),
                    next.allowExternalWebSearch(),
                    fieldsJson,
                    next.updatedBy(),
                    next.updatedAt());
            return true;
        } catch (DuplicateKeyException race) {
            return false;
        }
    }

    private DataGovernancePolicy row(ResultSet rs, int rowNum) throws SQLException {
        return new DataGovernancePolicy(
                rs.getString("org_id"),
                rs.getInt("revision"),
                rs.getInt("hot_retention_days"),
                rs.getInt("cold_archive_days"),
                rs.getInt("audit_retention_days"),
                AiOutboundMode.valueOf(rs.getString("ai_outbound_mode")),
                rs.getBoolean("mask_email"),
                rs.getBoolean("mask_phone"),
                rs.getBoolean("mask_tax_id"),
                rs.getBoolean("mask_bank_account"),
                rs.getBoolean("allow_raw_payload_to_ai"),
                rs.getBoolean("allow_external_web_search"),
                decodeFields(rs.getString("allowed_ai_fields_json")),
                rs.getString("updated_by"),
                rs.getLong("updated_at"));
    }

    private String encodeFields(List<String> fields) {
        try {
            return json.writeValueAsString(fields);
        } catch (Exception e) {
            throw new IllegalStateException("白名单字段序列化失败", e);
        }
    }

    private List<String> decodeFields(String raw) {
        if (raw == null || raw.isBlank()) {
            return DataGovernancePolicy.defaultAllowedAiFields();
        }
        try {
            return json.readValue(raw, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return DataGovernancePolicy.defaultAllowedAiFields();
        }
    }
}
