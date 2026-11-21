package com.yt.ai.infrastructure.dao;
import java.sql.SQLException;
import java.util.Locale;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
/** Idempotent additive indexes for existing MySQL and H2 installations. */
public final class SchemaIndexes {
    private SchemaIndexes(){}
    public static void execute(DataSource source,JdbcTemplate jdbc,String statement) throws SQLException {
        String sql=statement.trim();
        if(!sql.startsWith("CREATE INDEX IF NOT EXISTS ")){jdbc.execute(sql);return;}
        String[] parts=sql.split("\\s+");String index=parts[5],table=parts[7].split("\\(")[0];
        if(exists(source,table,index))return;
        try{jdbc.execute(sql.replace("CREATE INDEX IF NOT EXISTS ","CREATE INDEX "));}
        catch(DataAccessException race){if(!exists(source,table,index))throw race;}
    }
    private static boolean exists(DataSource source,String table,String index) throws SQLException {
        try(var c=source.getConnection()) {
            var metadata=c.getMetaData();
            if(metadata.storesUpperCaseIdentifiers())table=table.toUpperCase(Locale.ROOT);
            else if(metadata.storesLowerCaseIdentifiers())table=table.toLowerCase(Locale.ROOT);
            try(var rows=metadata.getIndexInfo(c.getCatalog(),null,table,false,false)) {
                while(rows.next())if(index.equalsIgnoreCase(rows.getString("INDEX_NAME")))return true;return false;
            }
        }
    }
}
