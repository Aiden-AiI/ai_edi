package com.yt.ai.infrastructure.dao;

import java.nio.charset.StandardCharsets;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * M-A1 基础表初始化器（仅在 schema-init-enabled=true 的本地开发/H2 测试环境运行）。
 * 生产环境强制 schema-init-enabled=false，所有建表与迁移统一由 scripts/apply-mysql-schema.sh 执行。
 */
public class Ma1FoundationMapper {

    public Ma1FoundationMapper(DataSource source, boolean initialize) {
        if (!initialize) {
            return;
        }
        JdbcTemplate jdbc = new JdbcTemplate(source);
        try (var stream = getClass().getResourceAsStream("/db/ma1-foundation.sql")) {
            if (stream == null) {
                throw new IllegalStateException("Missing ma1-foundation schema");
            }
            for (String raw : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                // 剔除行首注释避免部分 JDBC 驱动将纯注释段视作空语句报错。
                String statement = raw.lines()
                        .filter(line -> !line.stripLeading().startsWith("--"))
                        .reduce("", (a, b) -> a + "\n" + b)
                        .trim();
                if (!statement.isEmpty()) {
                    jdbc.execute(statement);
                }
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to initialize ma1-foundation schema", ex);
        }
    }
}
