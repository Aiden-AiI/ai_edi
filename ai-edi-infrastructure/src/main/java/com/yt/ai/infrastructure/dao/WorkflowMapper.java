package com.yt.ai.infrastructure.dao;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.workflow.model.WorkflowGraph;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository.Design;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.dao.DuplicateKeyException;
import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.Callable;

public class WorkflowMapper {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    public WorkflowMapper(DataSource source, ObjectMapper json, boolean initialize) {
        this.jdbc = new JdbcTemplate(source); this.json = json;
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        if (initialize) try (var stream = getClass().getResourceAsStream("/db/workflow.sql")) {
            if (stream == null) throw new IllegalStateException("Missing workflow schema");
            for (String statement : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) if (!statement.isBlank()) jdbc.execute(statement);
        } catch (Exception e) { throw new IllegalStateException("工作流数据库初始化失败", e); }
    }
    public Design get(String partner, String code) {
        var rows = jdbc.query("SELECT * FROM edi_workflow_design WHERE partner_code=? AND workflow_code=?", this::row, partner, code);
        return rows.isEmpty() ? null : rows.get(0);
    }
    public List<Design> list(String partner) {
        return jdbc.query("SELECT * FROM edi_workflow_design WHERE partner_code=? ORDER BY workflow_code", this::row, partner);
    }
    public boolean upgrade(String partner, String code, int revision, WorkflowGraph draft, WorkflowGraph published) {
        return jdbc.update("UPDATE edi_workflow_design SET draft_json=?,published_json=?,revision=revision+1,updated_at=? WHERE partner_code=? AND workflow_code=? AND revision=?", encode(draft), published == null ? null : encode(published), System.currentTimeMillis(), partner, code, revision) == 1;
    }
    public boolean save(String partner, String code, int revision, WorkflowGraph graph) {
        String body = encode(graph);
        if (revision == 0) {
            try { jdbc.update("INSERT INTO edi_workflow_design(partner_code,workflow_code,revision,draft_json,updated_at) VALUES(?,?,1,?,?)", partner, code, body, System.currentTimeMillis()); return true; }
            catch (DuplicateKeyException e) { return false; }
        }
        return jdbc.update("UPDATE edi_workflow_design SET draft_json=?,revision=revision+1,updated_at=? WHERE partner_code=? AND workflow_code=? AND revision=?", body, System.currentTimeMillis(), partner, code, revision) == 1;
    }
    public boolean publish(String partner, String code, int revision, Callable<Void> activate) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            // UPDATE locks the CAS-selected row until activation and snapshot commit.
            if (jdbc.update("UPDATE edi_workflow_design SET published_json=draft_json,revision=revision+1,updated_at=? WHERE partner_code=? AND workflow_code=? AND revision=?", System.currentTimeMillis(), partner, code, revision) != 1) return false;
            try { activate.call(); } catch (RuntimeException e) { throw e; } catch (Exception e) { throw new IllegalStateException("工作流发布失败", e); }
            return true;
        }));
    }
    private String encode(WorkflowGraph value) {
        try { return json.writeValueAsString(value); } catch (Exception e) { throw new IllegalArgumentException("工作流序列化失败", e); }
    }
    private WorkflowGraph decode(String value) {
        if (value == null) return null;
        try { return json.readValue(value, WorkflowGraph.class); } catch (Exception e) { throw new IllegalStateException("工作流数据损坏", e); }
    }
    private Design row(ResultSet r, int index) throws SQLException {
        return new Design(r.getString("workflow_code"), r.getInt("revision"), decode(r.getString("draft_json")), decode(r.getString("published_json")));
    }
}
