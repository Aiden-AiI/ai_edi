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
        assertEquals(ddlTables, guarded, "SchemaGuard.REQUIRED_TABLES 必须与 resources/db/*.sql 的全部表完全一致");
    }
}
