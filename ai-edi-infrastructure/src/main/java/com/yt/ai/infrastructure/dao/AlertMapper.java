package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.alert.model.AlertModels.AlertCategory;
import com.yt.ai.domain.alert.model.AlertModels.AlertChannel;
import com.yt.ai.domain.alert.model.AlertModels.AlertChannelType;
import com.yt.ai.domain.alert.model.AlertModels.AlertDelivery;
import com.yt.ai.domain.alert.model.AlertModels.AlertDeliveryPage;
import com.yt.ai.domain.alert.model.AlertModels.AlertRule;
import com.yt.ai.domain.alert.model.AlertModels.AlertSeverity;
import com.yt.ai.domain.alert.model.AlertModels.DeliveryStatus;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;

/** 告警通道、告警规则与投递审计 Mapper（SQL 仅限本层）。 */
public class AlertMapper {

    private final JdbcTemplate jdbc;

    public AlertMapper(DataSource source, boolean initialize) {
        this.jdbc = new JdbcTemplate(source);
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
                throw new IllegalStateException("运维告警与异常中心数据库初始化失败", e);
            }
        }
    }

    public List<AlertChannel> listChannels(String orgId) {
        return jdbc.query(
                "SELECT id,org_id,name,channel_type,enabled,config_encrypted,updated_by,updated_at FROM edi_alert_channel WHERE org_id=? ORDER BY updated_at DESC,id ASC",
                this::channelRow,
                orgId);
    }

    public Optional<AlertChannel> findChannel(String orgId, String id) {
        var rows = jdbc.query(
                "SELECT id,org_id,name,channel_type,enabled,config_encrypted,updated_by,updated_at FROM edi_alert_channel WHERE org_id=? AND id=?",
                this::channelRow,
                orgId,
                id);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public AlertChannel upsertChannel(AlertChannel ch) {
        int updated = jdbc.update(
                "UPDATE edi_alert_channel SET name=?,channel_type=?,enabled=?,config_encrypted=?,updated_by=?,updated_at=? WHERE org_id=? AND id=?",
                ch.name(),
                ch.channelType().name(),
                ch.enabled(),
                ch.configEncrypted(),
                ch.updatedBy(),
                ch.updatedAt(),
                ch.orgId(),
                ch.id());
        if (updated == 0) {
            try {
                jdbc.update(
                        "INSERT INTO edi_alert_channel(id,org_id,name,channel_type,enabled,config_encrypted,updated_by,updated_at) VALUES(?,?,?,?,?,?,?,?)",
                        ch.id(),
                        ch.orgId(),
                        ch.name(),
                        ch.channelType().name(),
                        ch.enabled(),
                        ch.configEncrypted(),
                        ch.updatedBy(),
                        ch.updatedAt());
            } catch (DuplicateKeyException race) {
                jdbc.update(
                        "UPDATE edi_alert_channel SET name=?,channel_type=?,enabled=?,config_encrypted=?,updated_by=?,updated_at=? WHERE org_id=? AND id=?",
                        ch.name(),
                        ch.channelType().name(),
                        ch.enabled(),
                        ch.configEncrypted(),
                        ch.updatedBy(),
                        ch.updatedAt(),
                        ch.orgId(),
                        ch.id());
            }
        }
        return findChannel(ch.orgId(), ch.id()).orElse(ch);
    }

    public void deleteChannel(String orgId, String id) {
        jdbc.update("DELETE FROM edi_alert_channel WHERE org_id=? AND id=?", orgId, id);
    }

    public List<AlertRule> listRules(String orgId) {
        return jdbc.query(
                "SELECT id,org_id,name,partner_code,doc_type,event_category,min_severity,channel_id,dedup_window_seconds,enabled,updated_at FROM edi_alert_rule WHERE org_id=? ORDER BY updated_at DESC,id ASC",
                this::ruleRow,
                orgId);
    }

    public Optional<AlertRule> findRule(String orgId, String id) {
        var rows = jdbc.query(
                "SELECT id,org_id,name,partner_code,doc_type,event_category,min_severity,channel_id,dedup_window_seconds,enabled,updated_at FROM edi_alert_rule WHERE org_id=? AND id=?",
                this::ruleRow,
                orgId,
                id);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public AlertRule upsertRule(AlertRule rule) {
        int updated = jdbc.update(
                "UPDATE edi_alert_rule SET name=?,partner_code=?,doc_type=?,event_category=?,min_severity=?,channel_id=?,dedup_window_seconds=?,enabled=?,updated_at=? WHERE org_id=? AND id=?",
                rule.name(),
                rule.partnerCode(),
                rule.docType(),
                rule.eventCategory().name(),
                rule.minSeverity().name(),
                rule.channelId(),
                rule.dedupWindowSeconds(),
                rule.enabled(),
                rule.updatedAt(),
                rule.orgId(),
                rule.id());
        if (updated == 0) {
            try {
                jdbc.update(
                        "INSERT INTO edi_alert_rule(id,org_id,name,partner_code,doc_type,event_category,min_severity,channel_id,dedup_window_seconds,enabled,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                        rule.id(),
                        rule.orgId(),
                        rule.name(),
                        rule.partnerCode(),
                        rule.docType(),
                        rule.eventCategory().name(),
                        rule.minSeverity().name(),
                        rule.channelId(),
                        rule.dedupWindowSeconds(),
                        rule.enabled(),
                        rule.updatedAt());
            } catch (DuplicateKeyException race) {
                jdbc.update(
                        "UPDATE edi_alert_rule SET name=?,partner_code=?,doc_type=?,event_category=?,min_severity=?,channel_id=?,dedup_window_seconds=?,enabled=?,updated_at=? WHERE org_id=? AND id=?",
                        rule.name(),
                        rule.partnerCode(),
                        rule.docType(),
                        rule.eventCategory().name(),
                        rule.minSeverity().name(),
                        rule.channelId(),
                        rule.dedupWindowSeconds(),
                        rule.enabled(),
                        rule.updatedAt(),
                        rule.orgId(),
                        rule.id());
            }
        }
        return findRule(rule.orgId(), rule.id()).orElse(rule);
    }

    public void deleteRule(String orgId, String id) {
        jdbc.update("DELETE FROM edi_alert_rule WHERE org_id=? AND id=?", orgId, id);
    }

    public Optional<AlertDelivery> findLatestSent(String orgId, String ruleId, String dedupKey) {
        var rows = jdbc.query(
                "SELECT id,org_id,rule_id,channel_id,dedup_key,severity,title,body,suppressed_count,status,error_detail,created_at FROM edi_alert_delivery WHERE org_id=? AND rule_id=? AND dedup_key=? AND status='SENT' ORDER BY created_at DESC,id DESC LIMIT 1",
                this::deliveryRow,
                orgId,
                ruleId,
                dedupKey);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public AlertDelivery insertDelivery(AlertDelivery d) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO edi_alert_delivery(org_id,rule_id,channel_id,dedup_key,severity,title,body,suppressed_count,status,error_detail,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, d.orgId());
            ps.setString(2, d.ruleId());
            ps.setString(3, d.channelId());
            ps.setString(4, d.dedupKey());
            ps.setString(5, d.severity().name());
            ps.setString(6, d.title());
            ps.setString(7, d.body());
            ps.setInt(8, d.suppressedCount());
            ps.setString(9, d.status().name());
            ps.setString(10, d.errorDetail() == null ? "" : d.errorDetail());
            ps.setLong(11, d.createdAt());
            return ps;
        }, keys);
        Number id = keys.getKey();
        return new AlertDelivery(
                id == null ? d.id() : id.longValue(),
                d.orgId(),
                d.ruleId(),
                d.channelId(),
                d.dedupKey(),
                d.severity(),
                d.title(),
                d.body(),
                d.suppressedCount(),
                d.status(),
                d.errorDetail(),
                d.createdAt());
    }

    public void incrementSuppressed(long deliveryId) {
        jdbc.update(
                "UPDATE edi_alert_delivery SET suppressed_count=suppressed_count+1 WHERE id=?",
                deliveryId);
    }

    public AlertDeliveryPage pageDeliveries(String orgId, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(100, Math.max(1, size));
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM edi_alert_delivery WHERE org_id=?", Long.class, orgId);
        var items = jdbc.query(
                "SELECT id,org_id,rule_id,channel_id,dedup_key,severity,title,body,suppressed_count,status,error_detail,created_at FROM edi_alert_delivery WHERE org_id=? ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",
                this::deliveryRow,
                orgId,
                safeSize,
                (safePage - 1) * safeSize);
        return new AlertDeliveryPage(items, total == null ? 0L : total, safePage, safeSize);
    }

    private AlertChannel channelRow(ResultSet r, int n) throws SQLException {
        return new AlertChannel(
                r.getString("id"),
                r.getString("org_id"),
                r.getString("name"),
                AlertChannelType.valueOf(r.getString("channel_type")),
                r.getBoolean("enabled"),
                r.getString("config_encrypted"),
                r.getString("updated_by"),
                r.getLong("updated_at"));
    }

    private AlertRule ruleRow(ResultSet r, int n) throws SQLException {
        return new AlertRule(
                r.getString("id"),
                r.getString("org_id"),
                r.getString("name"),
                r.getString("partner_code"),
                r.getString("doc_type"),
                AlertCategory.valueOf(r.getString("event_category")),
                AlertSeverity.valueOf(r.getString("min_severity")),
                r.getString("channel_id"),
                r.getInt("dedup_window_seconds"),
                r.getBoolean("enabled"),
                r.getLong("updated_at"));
    }

    private AlertDelivery deliveryRow(ResultSet r, int n) throws SQLException {
        return new AlertDelivery(
                r.getLong("id"),
                r.getString("org_id"),
                r.getString("rule_id"),
                r.getString("channel_id"),
                r.getString("dedup_key"),
                AlertSeverity.valueOf(r.getString("severity")),
                r.getString("title"),
                r.getString("body"),
                r.getInt("suppressed_count"),
                DeliveryStatus.valueOf(r.getString("status")),
                r.getString("error_detail"),
                r.getLong("created_at"));
    }
}
