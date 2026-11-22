package com.yt.ai.infrastructure.dao;

import com.yt.ai.domain.ai.adapter.repository.IAiUsageRepository.DailyCapabilityUsage;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** AI 每日 Token 用量统计 Mapper（SQL 仅限本层）。 */
public class AiUsageMapper {

    private final JdbcTemplate jdbc;

    public AiUsageMapper(DataSource source, boolean initialize) {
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
                throw new IllegalStateException("AI用量统计数据库初始化失败", e);
            }
        }
    }

    public void recordUsage(
            String usageDate,
            String orgId,
            String providerId,
            String capabilityId,
            long promptTokens,
            long completionTokens,
            long now) {
        long safePrompt = Math.max(0L, promptTokens);
        long safeCompletion = Math.max(0L, completionTokens);
        int updated = jdbc.update(
                "UPDATE edi_ai_usage_daily SET prompt_tokens=prompt_tokens+?,completion_tokens=completion_tokens+?,request_count=request_count+1,updated_at=? WHERE usage_date=? AND org_id=? AND provider_id=? AND capability_id=?",
                safePrompt,
                safeCompletion,
                now,
                usageDate,
                orgId,
                providerId,
                capabilityId);
        if (updated == 0) {
            try {
                jdbc.update(
                        "INSERT INTO edi_ai_usage_daily(usage_date,org_id,provider_id,capability_id,prompt_tokens,completion_tokens,request_count,updated_at) VALUES(?,?,?,?,?,?,1,?)",
                        usageDate,
                        orgId,
                        providerId,
                        capabilityId,
                        safePrompt,
                        safeCompletion,
                        now);
            } catch (DuplicateKeyException race) {
                jdbc.update(
                        "UPDATE edi_ai_usage_daily SET prompt_tokens=prompt_tokens+?,completion_tokens=completion_tokens+?,request_count=request_count+1,updated_at=? WHERE usage_date=? AND org_id=? AND provider_id=? AND capability_id=?",
                        safePrompt,
                        safeCompletion,
                        now,
                        usageDate,
                        orgId,
                        providerId,
                        capabilityId);
            }
        }
    }

    public long dailyTotalTokens(String usageDate, String orgId) {
        Long total = jdbc.queryForObject(
                "SELECT COALESCE(SUM(prompt_tokens + completion_tokens), 0) FROM edi_ai_usage_daily WHERE usage_date=? AND org_id=?",
                Long.class,
                usageDate,
                orgId);
        return total == null ? 0L : total;
    }

    public List<DailyCapabilityUsage> dailyBreakdown(String usageDate, String orgId) {
        return jdbc.query(
                "SELECT usage_date,org_id,provider_id,capability_id,prompt_tokens,completion_tokens,request_count,updated_at FROM edi_ai_usage_daily WHERE usage_date=? AND org_id=? ORDER BY (prompt_tokens+completion_tokens) DESC,capability_id ASC",
                this::row,
                usageDate,
                orgId);
    }

    private DailyCapabilityUsage row(ResultSet r, int n) throws SQLException {
        return new DailyCapabilityUsage(
                r.getString("usage_date"),
                r.getString("org_id"),
                r.getString("provider_id"),
                r.getString("capability_id"),
                r.getLong("prompt_tokens"),
                r.getLong("completion_tokens"),
                r.getLong("request_count"),
                r.getLong("updated_at"));
    }
}
