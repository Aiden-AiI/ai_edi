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
            "edi_data_governance_policy", "edi_partner_guide");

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
