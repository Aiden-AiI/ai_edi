package com.yt.ai.infrastructure.dao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 幂等运维命令表 {@code edi_ops_command} 与待办乐观锁 CAS 更新 JDBC Mapper（SQL 严格收敛在本层）。
 * 建表 DDL 由 {@link Ma1FoundationMapper} 与生产迁移脚本负责，本类不执行任何 DDL。
 */
public class OpsCommandMapper {

    private static final String SELECT_COLUMNS =
            "id, org_id, command_type, idempotency_key, request_hash, work_item_id, "
                    + "actor_account, status, result_code, result_json, created_at, finished_at";

    public record CommandRow(
            String id,
            String orgId,
            String commandType,
            String idempotencyKey,
            String requestHash,
            String workItemId,
            String actorAccount,
            String status,
            String resultCode,
            String resultJson,
            long createdAt,
            Long finishedAt) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public OpsCommandMapper(DataSource source) {
        this.jdbc = new JdbcTemplate(source);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(source));
    }

    /** 在同一 DataSource 短事务内执行命令认领、版本校验与业务状态迁移；严禁包含任何网络调用。 */
    public <T> T inTransaction(Callable<T> action) {
        return tx.execute(txStatus -> {
            try {
                return action.call();
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new IllegalStateException("命令事务执行失败", ex);
            }
        });
    }

    /**
     * 原子认领幂等命令（PENDING）。依赖唯一索引 {@code uk_ops_cmd_idem(org_id, command_type, idempotency_key)}。
     * 返回 {@code false} 表示存在并发同幂等键冲突。
     */
    public boolean insertPending(CommandRow row) {
        try {
            jdbc.update(
                    "INSERT INTO edi_ops_command ("
                            + "id, org_id, command_type, idempotency_key, request_hash, work_item_id, "
                            + "actor_account, status, result_code, result_json, created_at, finished_at"
                            + ") VALUES (?,?,?,?,?,?,?,'PENDING',NULL,NULL,?,NULL)",
                    ps -> {
                        ps.setString(1, row.id());
                        ps.setString(2, row.orgId());
                        ps.setString(3, row.commandType());
                        ps.setString(4, row.idempotencyKey());
                        ps.setString(5, row.requestHash());
                        ps.setString(6, row.workItemId());
                        ps.setString(7, row.actorAccount());
                        ps.setLong(8, row.createdAt());
                    });
            return true;
        } catch (DuplicateKeyException dup) {
            return false;
        }
    }

    public Optional<CommandRow> findByIdempotency(String orgId, String commandType, String idempotencyKey) {
        if (orgId == null || orgId.isBlank()
                || commandType == null || commandType.isBlank()
                || idempotencyKey == null || idempotencyKey.isBlank()) {
            return Optional.empty();
        }
        List<CommandRow> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS
                        + " FROM edi_ops_command WHERE org_id=? AND command_type=? AND idempotency_key=?",
                this::mapRow,
                orgId.trim(),
                commandType.trim(),
                idempotencyKey.trim());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public int completeSucceeded(
            String orgId, String id, String resultCode, String resultJson, long finishedAt) {
        return jdbc.update(
                "UPDATE edi_ops_command SET status='SUCCEEDED', result_code=?, result_json=?, finished_at=? "
                        + "WHERE org_id=? AND id=? AND status='PENDING'",
                ps -> {
                    setNullableString(ps, 1, resultCode);
                    setNullableString(ps, 2, resultJson);
                    ps.setLong(3, finishedAt);
                    ps.setString(4, orgId);
                    ps.setString(5, id);
                });
    }

    public int completeFailed(
            String orgId, String id, String resultCode, String resultJson, long finishedAt) {
        return jdbc.update(
                "UPDATE edi_ops_command SET status='FAILED', result_code=?, result_json=?, finished_at=? "
                        + "WHERE org_id=? AND id=? AND status='PENDING'",
                ps -> {
                    setNullableString(ps, 1, resultCode);
                    setNullableString(ps, 2, resultJson);
                    ps.setLong(3, finishedAt);
                    ps.setString(4, orgId);
                    ps.setString(5, id);
                });
    }

    /**
     * 基于 {@code source_version} 的乐观锁 CAS 更新，原子推进待办状态并递增版本号。
     * 返回 0 表示并发已被修改或待办不存在，调用方必须回滚并返回 412。
     */
    public int casUpdateWorkItem(
            String orgId,
            String workItemId,
            long expectedSourceVersion,
            String nextStatus,
            String assignee,
            Long dueAt,
            long updatedAt) {
        return jdbc.update(
                "UPDATE edi_ops_work_item "
                        + "SET status=?, assignee=?, due_at=?, source_version=source_version+1, updated_at=? "
                        + "WHERE org_id=? AND work_item_id=? AND source_version=? AND status IN ('OPEN','IN_PROGRESS')",
                ps -> {
                    ps.setString(1, nextStatus);
                    setNullableString(ps, 2, assignee);
                    setNullableLong(ps, 3, dueAt);
                    ps.setLong(4, updatedAt);
                    ps.setString(5, orgId);
                    ps.setString(6, workItemId);
                    ps.setLong(7, expectedSourceVersion);
                });
    }

    private CommandRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        long finishedRaw = rs.getLong("finished_at");
        Long finishedAt = rs.wasNull() ? null : finishedRaw;
        return new CommandRow(
                rs.getString("id"),
                rs.getString("org_id"),
                rs.getString("command_type"),
                rs.getString("idempotency_key"),
                rs.getString("request_hash"),
                rs.getString("work_item_id"),
                rs.getString("actor_account"),
                rs.getString("status"),
                rs.getString("result_code"),
                rs.getString("result_json"),
                rs.getLong("created_at"),
                finishedAt);
    }

    private static void setNullableString(PreparedStatement ps, int index, String val) throws SQLException {
        if (val == null) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, val);
        }
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long val) throws SQLException {
        if (val == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, val);
        }
    }
}
