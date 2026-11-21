package com.yt.ai.infrastructure.dao;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DuplicateKeyException;
import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;

/** SQL and optimistic version control for common MAP port configurations. */
public class WorkflowMappingMapper {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public WorkflowMappingMapper(DataSource source, ObjectMapper json, boolean initialize) {
        jdbc = new JdbcTemplate(source); this.json = json;
        if (initialize) try (var stream = getClass().getResourceAsStream("/db/workflow-mapping.sql")) {
            if (stream == null) throw new IllegalStateException("Missing mapping schema");
            for (String sql : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) if (!sql.isBlank()) jdbc.execute(sql);
        } catch (Exception e) { throw new IllegalStateException("MAP数据库初始化失败", e); }
    }
    public OrderMappingEngine.Config get(String partner, String workflow) {
        var rows = jdbc.query("SELECT config_json FROM edi_workflow_mapping WHERE partner_code=? AND workflow_code=?", (r, n) -> decode(r.getString(1)), partner, workflow);
        return rows.isEmpty() ? null : rows.get(0);
    }
    public boolean save(String partner, String workflow, OrderMappingEngine.Config c) {
        var saved = new OrderMappingEngine.Config(c.revision() + 1, c.rules(), c.template(), c.detailPath(), c.sourceTemplate(), c.sourceName(), c.targetName(), c.sourceLoop(), c.outputFormat(), c.targetXmlTemplate(), c.loops());
        String body;
        try { body = json.writeValueAsString(saved); } catch (Exception e) { throw new IllegalArgumentException("MAP配置序列化失败", e); }
        if (jdbc.update("UPDATE edi_workflow_mapping SET revision=revision+1,config_json=?,updated_at=? WHERE partner_code=? AND workflow_code=? AND revision=?", body, System.currentTimeMillis(), partner, workflow, c.revision()) == 1) return true;
        if (c.revision() == 0) try {
            jdbc.update("INSERT INTO edi_workflow_mapping(partner_code,workflow_code,revision,config_json,updated_at) VALUES(?,?,1,?,?)", partner, workflow, body, System.currentTimeMillis());
            return true;
        } catch (DuplicateKeyException e) { return false; }
        return false;
    }
    public OrderMappingEngine.Config initialize(String partner, String workflow, OrderMappingEngine.Config c) {
        String body;
        try { body = json.writeValueAsString(c); } catch (Exception e) { throw new IllegalArgumentException("MAP配置序列化失败", e); }
        try { jdbc.update("INSERT INTO edi_workflow_mapping(partner_code,workflow_code,revision,config_json,updated_at) VALUES(?,?,?,?,?)", partner, workflow, c.revision(), body, System.currentTimeMillis()); }
        catch (DuplicateKeyException ignored) { /* Database configuration wins over old files. */ }
        return get(partner, workflow);
    }
    private OrderMappingEngine.Config decode(String body) {
        try { return json.readValue(body, OrderMappingEngine.Config.class); }
        catch (Exception e) { throw new IllegalStateException("MAP配置数据损坏", e); }
    }
}
