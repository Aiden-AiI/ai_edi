package com.yt.ai.infrastructure.dao;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.sql.DataSource;

/** Read-only startup check. Never CREATE/ALTER; missing tables or critical columns fail closed. */
public final class SchemaGuard {
    /**
     * 全量应用活跃表清单（与 ai-edi-infrastructure/src/main/resources/db/*.sql 的 74 张表严格对齐）。
     */
    public static final List<String> REQUIRED_TABLES = List.of(
            "edi_846_imap_channel",
            "edi_846_imap_cursor",
            "edi_846_imap_quarantine",
            "edi_850_attempt",
            "edi_850_dispatch_slot",
            "edi_850_inbox",
            "edi_850_job",
            "edi_850_migration",
            "edi_850_run",
            "edi_850_source",
            "edi_ai_agent_execution_slot",
            "edi_ai_archive_digest",
            "edi_ai_incident_playbook",
            "edi_ai_record",
            "edi_ai_record_archive",
            "edi_ai_usage_daily",
            "edi_alert_channel",
            "edi_alert_delivery",
            "edi_alert_rule",
            "edi_archive_control",
            "edi_archive_scan",
            "edi_as2_async_mdn",
            "edi_as2_event_history",
            "edi_as2_event_index",
            "edi_as2_event_type",
            "edi_as2_event_type_history",
            "edi_as2_inbound_dedup",
            "edi_as2_index_bootstrap",
            "edi_as2_mdn_outbox",
            "edi_audit_log",
            "edi_auth_invite",
            "edi_auth_session",
            "edi_auth_user",
            "edi_data_governance_policy",
            "edi_doc_reconcile_issue",
            "edi_doc_reconcile_report",
            "edi_event_order_link",
            "edi_event_order_link_history",
            "edi_exception_case",
            "edi_inventory846_artifact",
            "edi_inventory846_config",
            "edi_inventory846_file_link",
            "edi_inventory846_gate_config",
            "edi_inventory846_gate_record",
            "edi_inventory846_job",
            "edi_invoice810_attempt",
            "edi_invoice810_config",
            "edi_invoice810_job",
            "edi_invoice810_workflow",
            "edi_metrics_rollup",
            "edi_order850_risk_gate",
            "edi_order855_attempt",
            "edi_order855_config",
            "edi_order855_job",
            "edi_order855_workflow",
            "edi_order856_attempt",
            "edi_order856_config",
            "edi_order856_job",
            "edi_order856_workflow",
            "edi_partner_guide",
            "edi_rbac_user_role",
            "edi_replay_audit",
            "edi_sku_mapping",
            "edi_workflow_design",
            "edi_workflow_history_state",
            "edi_workflow_mapping",
            "edi_workflow_port_execution_link",
            "edi_workflow_port_log",
            "edi_workflow_port_log_history",
            "edi_workflow_port_payload",
            "edi_workflow_webhook",
            "edi_x12_ack_expected",
            "edi_x12_ack_task",
            "edi_x12_config");

    /**
     * 关键演进字段强校验（防止存量库漏跑增量 ALTER 脚本导致运行时 SQL 崩溃或幂等/租约失效）。
     */
    public static final Map<String, List<String>> REQUIRED_COLUMNS = requiredColumnsMap();

    private static Map<String, List<String>> requiredColumnsMap() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        map.put("edi_850_attempt", List.of("inflight_idempotency"));
        map.put("edi_inventory846_job", List.of("owner", "lease_until", "fencing_token"));
        return Map.copyOf(map);
    }

    public SchemaGuard(DataSource source, boolean enabled) {
        if (enabled)
            verify(source);
    }

    public static void verify(DataSource source) {
        List<String> missingTables = new ArrayList<>();
        List<String> missingColumns = new ArrayList<>();
        try (var connection = source.getConnection()) {
            var metadata = connection.getMetaData();
            String catalog = connection.getCatalog();
            for (String table : REQUIRED_TABLES) {
                if (!exists(metadata, catalog, table)) {
                    missingTables.add(table);
                }
            }
            for (var entry : REQUIRED_COLUMNS.entrySet()) {
                String table = entry.getKey();
                if (missingTables.contains(table)) {
                    continue;
                }
                for (String column : entry.getValue()) {
                    if (!columnExists(metadata, catalog, table, column)) {
                        missingColumns.add(table + "." + column);
                    }
                }
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("无法核验数据库表结构", failure);
        }
        if (!missingTables.isEmpty()) {
            throw new IllegalStateException("数据库缺少必要表: " + String.join(", ", missingTables)
                    + "；生产禁止运行时建表，请先执行 scripts/apply-mysql-schema.sh 或 docs/dev-ops/mysql/sql/");
        }
        if (!missingColumns.isEmpty()) {
            throw new IllegalStateException("数据库缺少必要字段: " + String.join(", ", missingColumns)
                    + "；生产禁止运行时变更表结构，请先执行 scripts/apply-mysql-schema.sh 或 docs/dev-ops/mysql/sql/upgrade-p0.sql");
        }
    }

    private static boolean exists(java.sql.DatabaseMetaData metadata, String catalog, String table) throws SQLException {
        String[] candidates = identifierCandidates(metadata, table);
        for (String name : candidates) {
            try (var tables = metadata.getTables(catalog, null, name, new String[] { "TABLE", "BASE TABLE" })) {
                while (tables.next()) {
                    // 精确比对表名，避免 JDBC 元数据查询将下划线 '_' 当作 SQL LIKE 单字符通配符误匹配
                    if (table.equalsIgnoreCase(tables.getString("TABLE_NAME"))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean columnExists(
            java.sql.DatabaseMetaData metadata, String catalog, String table, String column) throws SQLException {
        String[] tableCandidates = identifierCandidates(metadata, table);
        String[] columnCandidates = identifierCandidates(metadata, column);
        for (String t : tableCandidates) {
            for (String c : columnCandidates) {
                try (var cols = metadata.getColumns(catalog, null, t, c)) {
                    while (cols.next()) {
                        if (table.equalsIgnoreCase(cols.getString("TABLE_NAME"))
                                && column.equalsIgnoreCase(cols.getString("COLUMN_NAME"))) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static String[] identifierCandidates(java.sql.DatabaseMetaData metadata, String identifier) throws SQLException {
        return metadata.storesUpperCaseIdentifiers()
                ? new String[] { identifier.toUpperCase(Locale.ROOT) }
                : new String[] { identifier, identifier.toLowerCase(Locale.ROOT) };
    }
}
