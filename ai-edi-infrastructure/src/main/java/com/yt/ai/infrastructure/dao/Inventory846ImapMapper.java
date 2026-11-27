package com.yt.ai.infrastructure.dao;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.ImapChannel;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.ImapCursor;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.ImapQuarantineRecord;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.QuarantinePage;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.QuarantineReason;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.QuarantineStatus;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.SslMode;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.SubjectRouteRule;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** 846 IMAP 邮箱通道、UID 游标与隔离区表 JDBC Mapper。 */
public class Inventory846ImapMapper {

    private static final TypeReference<List<SubjectRouteRule>> RULES_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public Inventory846ImapMapper(DataSource source, ObjectMapper json, boolean initialize) {
        this.jdbc = new JdbcTemplate(source);
        this.json = json;
        if (initialize) {
            try (var stream = getClass().getResourceAsStream("/db/inventory846-imap.sql")) {
                if (stream == null) {
                    throw new IllegalStateException("Missing inventory846-imap schema");
                }
                for (String statement : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!statement.isBlank()) {
                        jdbc.execute(statement);
                    }
                }
            } catch (Exception e) {
                throw new IllegalStateException("846 IMAP 数据库初始化失败", e);
            }
        }
    }

    public List<ImapChannel> listChannels(String orgId) {
        return jdbc.query(
                "SELECT * FROM edi_846_imap_channel WHERE org_id=? ORDER BY updated_at DESC,id ASC",
                this::channelRow,
                orgId);
    }

    public Optional<ImapChannel> findChannel(String orgId, String id) {
        var rows = jdbc.query(
                "SELECT * FROM edi_846_imap_channel WHERE org_id=? AND id=?",
                this::channelRow,
                orgId,
                id);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public ImapChannel upsertChannel(ImapChannel ch) {
        String sendersCsv = ch.allowedSenders() == null ? "" : String.join(",", ch.allowedSenders());
        String extsCsv = ch.allowedExtensions() == null ? ".csv" : String.join(",", ch.allowedExtensions());
        String rulesJson;
        try {
            rulesJson = json.writeValueAsString(ch.subjectRules() == null ? List.of() : ch.subjectRules());
        } catch (Exception e) {
            throw new IllegalStateException("序列化IMAP主题路由规则失败", e);
        }
        int updated = jdbc.update(
                "UPDATE edi_846_imap_channel SET name=?,host=?,port=?,ssl_mode=?,username=?,encrypted_password=?,folder=?,poll_interval_seconds=?,allowed_senders=?,allowed_extensions=?,max_attachment_bytes=?,subject_rules_json=?,enabled=?,updated_by=?,updated_at=? WHERE org_id=? AND id=?",
                ch.name(),
                ch.host(),
                ch.port(),
                ch.sslMode().name(),
                ch.username(),
                ch.encryptedPassword(),
                ch.folder(),
                ch.pollIntervalSeconds(),
                sendersCsv,
                extsCsv,
                ch.maxAttachmentBytes(),
                rulesJson,
                ch.enabled(),
                ch.updatedBy(),
                ch.updatedAt(),
                ch.orgId(),
                ch.id());
        if (updated == 0) {
            jdbc.update(
                    "INSERT INTO edi_846_imap_channel(id,org_id,name,host,port,ssl_mode,username,encrypted_password,folder,poll_interval_seconds,allowed_senders,allowed_extensions,max_attachment_bytes,subject_rules_json,enabled,updated_by,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    ch.id(),
                    ch.orgId(),
                    ch.name(),
                    ch.host(),
                    ch.port(),
                    ch.sslMode().name(),
                    ch.username(),
                    ch.encryptedPassword(),
                    ch.folder(),
                    ch.pollIntervalSeconds(),
                    sendersCsv,
                    extsCsv,
                    ch.maxAttachmentBytes(),
                    rulesJson,
                    ch.enabled(),
                    ch.updatedBy(),
                    ch.updatedAt());
        }
        return findChannel(ch.orgId(), ch.id()).orElse(ch);
    }

    public void deleteChannel(String orgId, String id) {
        jdbc.update("DELETE FROM edi_846_imap_channel WHERE org_id=? AND id=?", orgId, id);
        jdbc.update("DELETE FROM edi_846_imap_cursor WHERE channel_id=?", id);
    }

    public Optional<ImapCursor> findCursor(String channelId, String folder) {
        var rows = jdbc.query(
                "SELECT * FROM edi_846_imap_cursor WHERE channel_id=? AND folder=?",
                (r, n) -> new ImapCursor(
                        r.getString("channel_id"),
                        r.getString("folder"),
                        r.getLong("uid_validity"),
                        r.getLong("last_uid"),
                        r.getLong("updated_at")),
                channelId,
                folder);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public void upsertCursor(ImapCursor c) {
        int updated = jdbc.update(
                "UPDATE edi_846_imap_cursor SET uid_validity=?,last_uid=?,updated_at=? WHERE channel_id=? AND folder=?",
                c.uidValidity(),
                c.lastUid(),
                c.updatedAt(),
                c.channelId(),
                c.folder());
        if (updated == 0) {
            try {
                jdbc.update(
                        "INSERT INTO edi_846_imap_cursor(channel_id,folder,uid_validity,last_uid,updated_at) VALUES(?,?,?,?,?)",
                        c.channelId(),
                        c.folder(),
                        c.uidValidity(),
                        c.lastUid(),
                        c.updatedAt());
            } catch (DuplicateKeyException dup) {
                jdbc.update(
                        "UPDATE edi_846_imap_cursor SET uid_validity=?,last_uid=?,updated_at=? WHERE channel_id=? AND folder=?",
                        c.uidValidity(),
                        c.lastUid(),
                        c.updatedAt(),
                        c.channelId(),
                        c.folder());
            }
        }
    }

    public ImapQuarantineRecord upsertQuarantine(ImapQuarantineRecord q) {
        String matchedStr = q.matchedPartners() == null ? "" : String.join(",", q.matchedPartners());
        try {
            jdbc.update(
                    "INSERT INTO edi_846_imap_quarantine(id,org_id,channel_id,folder,uid_validity,mail_uid,attachment_index,sender,subject,attachment_name,attachment_bytes,staged_path,reason_code,matched_partners,detail,status,assigned_partner,inventory_job_id,handled_by,handled_note,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    q.id(),
                    q.orgId(),
                    q.channelId(),
                    q.folder(),
                    q.uidValidity(),
                    q.mailUid(),
                    q.attachmentIndex(),
                    truncate(q.sender(), 255),
                    truncate(q.subject(), 512),
                    truncate(q.attachmentName(), 255),
                    q.attachmentBytes(),
                    truncate(q.stagedPath(), 512),
                    q.reasonCode().name(),
                    truncate(matchedStr, 512),
                    truncate(q.detail(), 1000),
                    q.status().name(),
                    truncate(q.assignedPartner(), 128),
                    truncate(q.inventoryJobId(), 64),
                    truncate(q.handledBy(), 128),
                    truncate(q.handledNote(), 512),
                    q.createdAt(),
                    q.updatedAt());
            return q;
        } catch (DuplicateKeyException dup) {
            var existing = jdbc.query(
                    "SELECT * FROM edi_846_imap_quarantine WHERE channel_id=? AND folder=? AND uid_validity=? AND mail_uid=? AND attachment_index=?",
                    this::quarantineRow,
                    q.channelId(),
                    q.folder(),
                    q.uidValidity(),
                    q.mailUid(),
                    q.attachmentIndex());
            if (!existing.isEmpty()) {
                return existing.get(0);
            }
            throw dup;
        }
    }

    public Optional<ImapQuarantineRecord> findQuarantine(String orgId, String id) {
        var rows = jdbc.query(
                "SELECT * FROM edi_846_imap_quarantine WHERE org_id=? AND id=?",
                this::quarantineRow,
                orgId,
                id);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public QuarantinePage pageQuarantine(String orgId, QuarantineStatus status, int page, int size) {
        var clauses = new ArrayList<String>();
        var args = new ArrayList<Object>();
        clauses.add("org_id=?");
        args.add(orgId);
        if (status != null) {
            clauses.add("status=?");
            args.add(status.name());
        }
        String where = " WHERE " + String.join(" AND ", clauses);
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM edi_846_imap_quarantine" + where, Long.class, args.toArray());
        var pageArgs = new ArrayList<Object>(args);
        pageArgs.add(size);
        pageArgs.add((page - 1) * size);
        var rows = jdbc.query(
                "SELECT * FROM edi_846_imap_quarantine" + where + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",
                this::quarantineRow,
                pageArgs.toArray());
        return new QuarantinePage(rows, total == null ? 0L : total, page, size);
    }

    public Optional<ImapQuarantineRecord> resolveQuarantine(
            String orgId,
            String id,
            QuarantineStatus status,
            String assignedPartner,
            String inventoryJobId,
            String stagedPath,
            String handledBy,
            String handledNote,
            long updatedAt) {
        int updated = jdbc.update(
                "UPDATE edi_846_imap_quarantine SET status=?,assigned_partner=?,inventory_job_id=?,staged_path=?,handled_by=?,handled_note=?,updated_at=? WHERE org_id=? AND id=? AND status='OPEN'",
                status.name(),
                truncate(assignedPartner, 128),
                truncate(inventoryJobId, 64),
                truncate(stagedPath, 512),
                truncate(handledBy, 128),
                truncate(handledNote, 512),
                updatedAt,
                orgId,
                id);
        return updated == 0 ? Optional.empty() : findQuarantine(orgId, id);
    }

    private ImapChannel channelRow(ResultSet r, int n) throws SQLException {
        try {
            List<SubjectRouteRule> rules = json.readValue(r.getString("subject_rules_json"), RULES_TYPE);
            return new ImapChannel(
                    r.getString("id"),
                    r.getString("org_id"),
                    r.getString("name"),
                    r.getString("host"),
                    r.getInt("port"),
                    SslMode.valueOf(r.getString("ssl_mode")),
                    r.getString("username"),
                    r.getString("encrypted_password"),
                    r.getString("folder"),
                    r.getInt("poll_interval_seconds"),
                    splitCsv(r.getString("allowed_senders")),
                    splitCsv(r.getString("allowed_extensions")),
                    r.getLong("max_attachment_bytes"),
                    rules,
                    r.getBoolean("enabled"),
                    r.getString("updated_by"),
                    r.getLong("updated_at"));
        } catch (Exception e) {
            throw new SQLException("解析IMAP通道配置失败", e);
        }
    }

    private ImapQuarantineRecord quarantineRow(ResultSet r, int n) throws SQLException {
        return new ImapQuarantineRecord(
                r.getString("id"),
                r.getString("org_id"),
                r.getString("channel_id"),
                r.getString("folder"),
                r.getLong("uid_validity"),
                r.getLong("mail_uid"),
                r.getInt("attachment_index"),
                r.getString("sender"),
                r.getString("subject"),
                r.getString("attachment_name"),
                r.getLong("attachment_bytes"),
                r.getString("staged_path"),
                QuarantineReason.valueOf(r.getString("reason_code")),
                splitCsv(r.getString("matched_partners")),
                r.getString("detail"),
                QuarantineStatus.valueOf(r.getString("status")),
                r.getString("assigned_partner"),
                r.getString("inventory_job_id"),
                r.getString("handled_by"),
                r.getString("handled_note"),
                r.getLong("created_at"),
                r.getLong("updated_at"));
    }

    private static List<String> splitCsv(String val) {
        if (val == null || val.isBlank()) {
            return List.of();
        }
        return Arrays.stream(val.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    private static String truncate(String val, int maxLen) {
        if (val == null) return "";
        return val.length() <= maxLen ? val : val.substring(0, maxLen);
    }
}
