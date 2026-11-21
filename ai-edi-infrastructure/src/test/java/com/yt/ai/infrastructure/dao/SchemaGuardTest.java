package com.yt.ai.infrastructure.dao;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class SchemaGuardTest {
    static DriverManagerDataSource h2() {
        return new DriverManagerDataSource("jdbc:h2:mem:sg_"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
    }
    static int ediTableCount(DataSource ds) throws Exception {
        try (var c=ds.getConnection(); var tables=c.getMetaData().getTables(c.getCatalog(),null,null,new String[]{"TABLE"})) {
            int n=0; while(tables.next()) if(tables.getString("TABLE_NAME").toLowerCase(Locale.ROOT).startsWith("edi_")) n++; return n;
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
        for (String table:SchemaGuard.REQUIRED_TABLES) jdbc.execute("CREATE TABLE "+table+" (id VARCHAR(64) PRIMARY KEY)");
        int before=ediTableCount(ds);
        SchemaGuard.verify(ds);
        assertEquals(before,ediTableCount(ds));
        assertEquals(SchemaGuard.REQUIRED_TABLES.size(),before);
    }
}
