package com.yt.ai.infrastructure.dao;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.workflow.webhook.IWebhookRepository.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DuplicateKeyException;
import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class WebhookMapper {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public WebhookMapper(DataSource source, ObjectMapper json, boolean initialize) {
        jdbc = new JdbcTemplate(source); this.json = json;
        if (initialize) try (var input = getClass().getResourceAsStream("/db/workflow-webhook.sql")) {
            if (input == null) throw new IllegalStateException("Missing webhook schema");
            for (String statement : new String(input.readAllBytes(), StandardCharsets.UTF_8).split(";"))
                if (!statement.isBlank()) jdbc.execute(statement);
        } catch (Exception e) { throw new IllegalStateException("Webhook配置表初始化失败", e); }
    }
    public Security get(Key key) {
        var rows = jdbc.query("SELECT * FROM edi_workflow_webhook WHERE partner_code=? AND workflow_code=? AND node_id=?", (r,n) -> {
            try { return new Security(r.getBoolean("authentication_required"),r.getBoolean("ip_restricted"),List.of(json.readValue(r.getString("allowed_ips"),String[].class)),r.getString("token_hash"),r.getBoolean("legacy_token"),r.getString("public_base_url")); }
            catch (Exception e) { throw new IllegalStateException("Webhook配置无法读取", e); }
        },key.partner(),key.workflow(),key.node());
        return rows.isEmpty() ? null : rows.get(0);
    }
    public boolean hasOtherNode(Key key) { return jdbc.queryForObject("SELECT COUNT(*) FROM edi_workflow_webhook WHERE partner_code=? AND workflow_code=? AND node_id<>?",Integer.class,key.partner(),key.workflow(),key.node())>0; }
    public void save(Key key, Security value) {
        String ips;
        try { ips = json.writeValueAsString(value.allowedIps()); }
        catch (Exception e) { throw new IllegalArgumentException("IP配置无法保存", e); }
        Object[] args = {value.authenticationRequired(),value.ipRestricted(),ips,value.tokenHash(),value.legacyToken(),value.publicBaseUrl(),key.partner(),key.workflow(),key.node()};
        String update = "UPDATE edi_workflow_webhook SET authentication_required=?,ip_restricted=?,allowed_ips=?,token_hash=?,legacy_token=?,public_base_url=? WHERE partner_code=? AND workflow_code=? AND node_id=?";
        if (jdbc.update(update,args) == 0) try {
            jdbc.update("INSERT INTO edi_workflow_webhook(authentication_required,ip_restricted,allowed_ips,token_hash,legacy_token,public_base_url,partner_code,workflow_code,node_id) VALUES(?,?,?,?,?,?,?,?,?)",args);
        } catch (DuplicateKeyException e) { jdbc.update(update,args); }
    }
}
