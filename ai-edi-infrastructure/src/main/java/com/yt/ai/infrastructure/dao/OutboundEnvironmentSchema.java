package com.yt.ai.infrastructure.dao;

import java.sql.SQLException;
import java.util.*;
import javax.sql.DataSource;

/** Read-only startup guard. Existing queues need an explicit, reviewed migration; no destructive startup DDL. */
final class OutboundEnvironmentSchema {
    private OutboundEnvironmentSchema() {}
    static void requireMigrated(DataSource source,String table,String identity) {
        try (var connection=source.getConnection()) {
            var metadata=connection.getMetaData();
            String name=metadata.storesUpperCaseIdentifiers()?table.toUpperCase(Locale.ROOT):table;
            boolean exists=false;
            try(var columns=metadata.getColumns(connection.getCatalog(),null,name,null)) {
                while(columns.next()) { exists=true; }
            }
            if(!exists) return; // schema-init=false still retains its existing absent-schema contract
            var indexes=new HashMap<String,TreeMap<Integer,String>>();
            try(var rows=metadata.getIndexInfo(connection.getCatalog(),null,name,true,false)) {
                while(rows.next()) {
                    String index=rows.getString("INDEX_NAME"), column=rows.getString("COLUMN_NAME");
                    if(index!=null && column!=null) indexes.computeIfAbsent(index,key->new TreeMap<>()).put(rows.getInt("ORDINAL_POSITION"),column.toLowerCase(Locale.ROOT));
                }
            }
            var expected=List.of("partner_code","environment",identity);
            if(indexes.values().stream().noneMatch(columns->new ArrayList<>(columns.values()).equals(expected))
                    || indexes.values().stream().anyMatch(columns->new ArrayList<>(columns.values()).equals(List.of("partner_code",identity))))
                throw new IllegalStateException("855/856环境隔离迁移未完成；请先执行预检查与受控迁移，禁止沿用旧唯一键");
        } catch(SQLException failure) { throw new IllegalStateException("无法核验855/856环境隔离数据库结构",failure); }
    }
}
