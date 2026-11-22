package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.governance.model.RbacModels.AuditLogEntry;
import com.yt.ai.domain.governance.model.RbacModels.AuditLogPage;
import com.yt.ai.domain.governance.model.RbacModels.AuditLogQuery;
import com.yt.ai.domain.governance.model.RbacModels.UserRoleBinding;
import com.yt.ai.domain.governance.service.RbacPolicy;
import com.yt.ai.types.enums.RbacRole;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** RBAC 角色绑定与管理台操作审计日志 JDBC Mapper（SQL 仅限本层）。 */
public class GovernanceMapper {

    private final JdbcTemplate jdbc;

    public GovernanceMapper(DataSource source, boolean initialize) {
        this.jdbc = new JdbcTemplate(source);
        if (initialize) {
            try (var stream = getClass().getResourceAsStream("/db/governance.sql")) {
                if (stream == null) {
                    throw new IllegalStateException("Missing governance schema");
                }
                for (String statement : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!statement.isBlank()) {
                        jdbc.execute(statement);
                    }
                }
            } catch (Exception e) {
                throw new IllegalStateException("治理与审计数据库初始化失败", e);
            }
        }
    }

    public Optional<UserRoleBinding> findRole(String orgId, String account) {
        var rows = jdbc.query(
                "SELECT org_id,account,role_code,partner_scope,updated_by,updated_at FROM edi_rbac_user_role WHERE org_id=? AND account=?",
                this::roleRow,
                orgId,
                account);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public List<UserRoleBinding> listRoles(String orgId) {
        return jdbc.query(
                "SELECT org_id,account,role_code,partner_scope,updated_by,updated_at FROM edi_rbac_user_role WHERE org_id=? ORDER BY updated_at DESC,account ASC",
                this::roleRow,
                orgId);
    }

    public UserRoleBinding upsertRole(UserRoleBinding binding) {
        String scope = RbacPolicy.formatScopeColumn(binding.partnerScopes());
        int updated = jdbc.update(
                "UPDATE edi_rbac_user_role SET role_code=?,partner_scope=?,updated_by=?,updated_at=? WHERE org_id=? AND account=?",
                binding.role().name(),
                scope,
                binding.updatedBy(),
                binding.updatedAt(),
                binding.orgId(),
                binding.account());
        if (updated == 0) {
            try {
                jdbc.update(
                        "INSERT INTO edi_rbac_user_role(org_id,account,role_code,partner_scope,updated_by,updated_at) VALUES(?,?,?,?,?,?)",
                        binding.orgId(),
                        binding.account(),
                        binding.role().name(),
                        scope,
                        binding.updatedBy(),
                        binding.updatedAt());
            } catch (DuplicateKeyException race) {
                jdbc.update(
                        "UPDATE edi_rbac_user_role SET role_code=?,partner_scope=?,updated_by=?,updated_at=? WHERE org_id=? AND account=?",
                        binding.role().name(),
                        scope,
                        binding.updatedBy(),
                        binding.updatedAt(),
                        binding.orgId(),
                        binding.account());
            }
        }
        return findRole(binding.orgId(), binding.account()).orElse(binding);
    }

    public void deleteRole(String orgId, String account) {
        jdbc.update("DELETE FROM edi_rbac_user_role WHERE org_id=? AND account=?", orgId, account);
    }

    public void appendAudit(AuditLogEntry entry) {
        jdbc.update(
                "INSERT INTO edi_audit_log(org_id,actor_account,actor_role,action,resource_type,resource_id,partner_code,before_summary,after_summary,result,trace_id,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                entry.orgId(),
                entry.actorAccount(),
                entry.actorRole(),
                entry.action(),
                entry.resourceType(),
                entry.resourceId(),
                entry.partnerCode(),
                entry.beforeSummary(),
                entry.afterSummary(),
                entry.result(),
                entry.traceId(),
                entry.createdAt());
    }

    public AuditLogPage pageAudit(AuditLogQuery q) {
        var clauses = new ArrayList<String>();
        var args = new ArrayList<Object>();
        clauses.add("org_id=?");
        args.add(q.orgId());
        if (q.actor() != null && !q.actor().isBlank()) {
            clauses.add("actor_account=?");
            args.add(q.actor().trim());
        }
        if (q.partner() != null && !q.partner().isBlank()) {
            clauses.add("partner_code=?");
            args.add(q.partner().trim());
        }
        if (q.action() != null && !q.action().isBlank()) {
            clauses.add("action=?");
            args.add(q.action().trim());
        }
        if (q.from() != null) {
            clauses.add("created_at>=?");
            args.add(q.from());
        }
        if (q.to() != null) {
            clauses.add("created_at<=?");
            args.add(q.to());
        }
        String where = " WHERE " + String.join(" AND ", clauses);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM edi_audit_log" + where, Long.class, args.toArray());
        var pageArgs = new ArrayList<Object>(args);
        pageArgs.add(q.size());
        pageArgs.add((q.page() - 1) * q.size());
        var rows = jdbc.query(
                "SELECT id,org_id,actor_account,actor_role,action,resource_type,resource_id,partner_code,before_summary,after_summary,result,trace_id,created_at FROM edi_audit_log"
                        + where
                        + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",
                this::auditRow,
                pageArgs.toArray());
        return new AuditLogPage(rows, total == null ? 0L : total, q.page(), q.size());
    }

    private UserRoleBinding roleRow(ResultSet r, int n) throws SQLException {
        return new UserRoleBinding(
                r.getString("org_id"),
                r.getString("account"),
                RbacRole.valueOf(r.getString("role_code")),
                List.copyOf(RbacPolicy.parseScopeColumn(r.getString("partner_scope"))),
                r.getString("updated_by"),
                r.getLong("updated_at"));
    }

    private AuditLogEntry auditRow(ResultSet r, int n) throws SQLException {
        return new AuditLogEntry(
                r.getLong("id"),
                r.getString("org_id"),
                r.getString("actor_account"),
                r.getString("actor_role"),
                r.getString("action"),
                r.getString("resource_type"),
                r.getString("resource_id"),
                r.getString("partner_code"),
                r.getString("before_summary"),
                r.getString("after_summary"),
                r.getString("result"),
                r.getString("trace_id"),
                r.getLong("created_at"));
    }
}
