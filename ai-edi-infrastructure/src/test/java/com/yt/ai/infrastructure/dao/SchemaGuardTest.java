package com.yt.ai.infrastructure.dao;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class SchemaGuardTest {
    private static final Pattern CREATE_TABLE_PATTERN =
            Pattern.compile("CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?`?([a-zA-Z0-9_]+)`?\\s*\\(", Pattern.CASE_INSENSITIVE);

    static DriverManagerDataSource h2() {
        return new DriverManagerDataSource("jdbc:h2:mem:sg_"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
    }
    static int ediTableCount(DataSource ds) throws Exception {
        try (var c=ds.getConnection(); var tables=c.getMetaData().getTables(c.getCatalog(),null,null,new String[]{"TABLE"})) {
            int n=0; while(tables.next()) if(tables.getString("TABLE_NAME").toLowerCase(Locale.ROOT).startsWith("edi_")) n++; return n;
        }
    }

    private static void createRequiredTables(JdbcTemplate jdbc, boolean includeRequiredColumns) {
        for (String table : SchemaGuard.REQUIRED_TABLES) {
            StringBuilder cols = new StringBuilder("id VARCHAR(64) PRIMARY KEY");
            if (includeRequiredColumns) {
                for (String col : SchemaGuard.REQUIRED_COLUMNS.getOrDefault(table, List.of())) {
                    cols.append(", ").append(col).append(" VARCHAR(64)");
                }
            }
            jdbc.execute("CREATE TABLE " + table + " (" + cols + ")");
        }
    }

    @Test void missingTablesFailClosedWithoutCreatingAnything() throws Exception {
        var ds=h2();
        new Order850Mapper(ds,new ObjectMapper(),false);
        var failure=assertThrows(IllegalStateException.class,()->SchemaGuard.verify(ds));
        assertTrue(failure.getMessage().contains("缺少必要表"));
        assertFalse(failure.getMessage().toLowerCase(Locale.ROOT).contains("create"));
        assertEquals(0,ediTableCount(ds));
    }

    @Test void completeSchemaPassesWithoutAddingTables() throws Exception {
        var ds=h2();
        var jdbc=new JdbcTemplate(ds);
        createRequiredTables(jdbc, true);
        int before=ediTableCount(ds);
        SchemaGuard.verify(ds);
        assertEquals(before,ediTableCount(ds));
        assertEquals(SchemaGuard.REQUIRED_TABLES.size(),before);
    }

    @Test void missingCriticalColumnsFailClosed() throws Exception {
        var ds = h2();
        var jdbc = new JdbcTemplate(ds);
        createRequiredTables(jdbc, false);
        var failure = assertThrows(IllegalStateException.class, () -> SchemaGuard.verify(ds));
        assertTrue(failure.getMessage().contains("缺少必要字段"));
        assertTrue(failure.getMessage().contains("edi_inventory846_job.lease_until"));
        assertTrue(failure.getMessage().contains("edi_850_attempt.inflight_idempotency"));
        assertTrue(failure.getMessage().contains("edi_850_job.received_at"));
        assertTrue(failure.getMessage().contains("edi_schema_migration.checksum_sha256"));
    }

    @Test void missing850ReceivedAtFailsClosed() {
        var ds = h2();
        var jdbc = new JdbcTemplate(ds);
        createRequiredTables(jdbc, true);
        jdbc.execute("ALTER TABLE edi_850_job DROP COLUMN received_at");
        var failure = assertThrows(IllegalStateException.class, () -> SchemaGuard.verify(ds));
        assertTrue(failure.getMessage().contains("缺少必要字段"));
        assertTrue(failure.getMessage().contains("edi_850_job.received_at"));
    }

    @Test void runningOrFailedMigrationRowFailsClosed() {
        var ds = h2();
        var jdbc = new JdbcTemplate(ds);
        createRequiredTables(jdbc, true);
        // 空台账兼容 H2 与未初始化台账记录的存量环境
        assertDoesNotThrow(() -> SchemaGuard.verify(ds));

        jdbc.update("INSERT INTO edi_schema_migration(id, version, checksum_sha256, status) VALUES('1', 'ma1-foundation', 'abc', 'APPLIED')");
        assertDoesNotThrow(() -> SchemaGuard.verify(ds));

        jdbc.update("INSERT INTO edi_schema_migration(id, version, checksum_sha256, status) VALUES('2', 'upgrade-ma1', 'def', 'RUNNING')");
        var runningFailure = assertThrows(IllegalStateException.class, () -> SchemaGuard.verify(ds));
        assertTrue(runningFailure.getMessage().contains("upgrade-ma1"));
        assertTrue(runningFailure.getMessage().contains("RUNNING"));

        jdbc.update("UPDATE edi_schema_migration SET status='FAILED' WHERE version='upgrade-ma1'");
        var failedFailure = assertThrows(IllegalStateException.class, () -> SchemaGuard.verify(ds));
        assertTrue(failedFailure.getMessage().contains("upgrade-ma1"));
        assertTrue(failedFailure.getMessage().contains("FAILED"));
    }

    @Test void ma1FoundationDdlExecutesCleanlyOnH2MySqlMode() throws Exception {
        var ds = h2();
        var jdbc = new JdbcTemplate(ds);
        String sqlText = Files.readString(Path.of("src/main/resources/db/ma1-foundation.sql"));
        for (String raw : sqlText.split(";")) {
            String stmt = raw.lines()
                    .filter(line -> !line.stripLeading().startsWith("--"))
                    .reduce("", (a, b) -> a + "\n" + b)
                    .trim();
            if (!stmt.isEmpty()) {
                jdbc.execute(stmt);
            }
        }
        // 验证幂等重跑以及 4 张新表均成功创建
        for (String raw : sqlText.split(";")) {
            String stmt = raw.lines()
                    .filter(line -> !line.stripLeading().startsWith("--"))
                    .reduce("", (a, b) -> a + "\n" + b)
                    .trim();
            if (!stmt.isEmpty()) {
                jdbc.execute(stmt);
            }
        }
        assertEquals(4, ediTableCount(ds));
    }

    @Test void requiredTablesCoverAllResourceDdlTables() throws Exception {
        Path dbDir = Path.of("src/main/resources/db");
        Set<String> ddlTables = new TreeSet<>();
        try (var stream = Files.list(dbDir)) {
            for (Path sql : stream.filter(p -> p.toString().endsWith(".sql")).toList()) {
                Matcher matcher = CREATE_TABLE_PATTERN.matcher(Files.readString(sql));
                while (matcher.find()) {
                    ddlTables.add(matcher.group(1).toLowerCase(Locale.ROOT));
                }
            }
        }
        Set<String> guarded = new TreeSet<>();
        for (String table : SchemaGuard.REQUIRED_TABLES) {
            guarded.add(table.toLowerCase(Locale.ROOT));
        }
        assertEquals(78, SchemaGuard.REQUIRED_TABLES.size(), "MA1 后全量活跃表数量应为 78");
        assertEquals(ddlTables, guarded, "SchemaGuard.REQUIRED_TABLES 必须与 resources/db/*.sql 的全部表完全一致");
    }
}
