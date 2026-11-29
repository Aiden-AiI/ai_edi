package com.yt.ai.infrastructure.dao;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.sql.DataSource;

/** Read-only startup check. Never CREATE/ALTER; missing tables fail closed. */
public final class SchemaGuard {
    public static final List<String> REQUIRED_TABLES = List.of(
            "edi_850_job", "edi_850_attempt", "edi_850_inbox",
            "edi_order855_job", "edi_order856_job", "edi_inventory846_job",
            "edi_workflow_webhook", "edi_workflow_design",
            "edi_rbac_user_role", "edi_audit_log", "edi_ai_usage_daily",
            "edi_alert_channel", "edi_alert_rule", "edi_alert_delivery",
            "edi_exception_case", "edi_replay_audit",
            "edi_inventory846_gate_config", "edi_inventory846_gate_record",
            "edi_data_governance_policy", "edi_partner_guide",
            "edi_as2_async_mdn", "edi_as2_mdn_outbox",
            "edi_invoice810_config", "edi_invoice810_workflow", "edi_invoice810_job", "edi_invoice810_attempt",
            "edi_846_imap_channel", "edi_846_imap_cursor", "edi_846_imap_quarantine",
            "edi_doc_reconcile_issue", "edi_doc_reconcile_report",
            "edi_auth_user", "edi_auth_invite", "edi_auth_session",
            "edi_as2_inbound_dedup", "edi_ai_incident_playbook",
            "edi_metrics_rollup",
            "edi_sku_mapping", "edi_order850_risk_gate");

    public SchemaGuard(DataSource source, boolean enabled) {
        if (enabled)
            verify(source);
    }

    public static void verify(DataSource source) {
        List<String> missing = new ArrayList<>();
        try (var connection = source.getConnection()) {
            var metadata = connection.getMetaData();
            String catalog = connection.getCatalog();
            for (String table : REQUIRED_TABLES)
                if (!exists(metadata, catalog, table))
                    missing.add(table);
        } catch (SQLException failure) {
            throw new IllegalStateException("无法核验数据库表结构", failure);
        }
        if (!missing.isEmpty())
            throw new IllegalStateException("数据库缺少必要表: " + String.join(", ", missing) + "；生产禁止运行时建表，请先执行 docs/dev-ops/mysql/sql/");
    }

    private static boolean exists(java.sql.DatabaseMetaData metadata, String catalog, String table) throws SQLException {
        String[] candidates = metadata.storesUpperCaseIdentifiers()
                ? new String[] { table.toUpperCase(Locale.ROOT) }
                : new String[] { table, table.toLowerCase(Locale.ROOT) };
        for (String name : candidates) {
            try (var tables = metadata.getTables(catalog, null, name, new String[] { "TABLE", "BASE TABLE" })) {
                if (tables.next())
                    return true;
            }
        }
        return false;
    }
}
