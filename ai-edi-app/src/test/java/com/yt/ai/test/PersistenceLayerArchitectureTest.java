package com.yt.ai.test;

import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;

/** Prevent database statements and persistence implementation dependencies from returning to business code. */
class PersistenceLayerArchitectureTest {
    @Test void databaseStatementsAndJdbcBelongToInfrastructureMapperLayer() throws Exception {
        var root=Path.of("..").toAbsolutePath().normalize();
        var sql=Pattern.compile("\"\\s*(SELECT\\s|INSERT\\s+INTO\\s|UPDATE\\s+[^\"]*SET\\s|DELETE\\s+FROM\\s|CREATE\\s+TABLE\\s|ALTER\\s+TABLE\\s)",Pattern.CASE_INSENSITIVE);
        for(String module:new String[]{"ai-edi-app","ai-edi-domain","ai-edi-trigger","ai-edi-infrastructure"}) {
            try(var files=Files.walk(root.resolve(module+"/src/main/java"))) {
                for(var file:files.filter(p->p.toString().endsWith(".java")).toList()) {
                    String source=Files.readString(file);
                    boolean mapper=file.toString().contains("/infrastructure/dao/");
                    if(!mapper) {
                        assertFalse(source.contains("JdbcTemplate"),file+" must not access JDBC directly");
                        assertFalse(sql.matcher(source).find(),file+" must not contain SQL statements");
                    }
                    if(module.equals("ai-edi-domain")) {
                        assertFalse(source.contains("import com.yt.ai.infrastructure."),file+" must depend on repository ports");
                        assertFalse(source.contains("import com.yt.ai.as2."),file+" must not depend on application runtime");
                    }
                    if(module.equals("ai-edi-infrastructure")) assertFalse(source.contains("import com.yt.ai.as2."),file+" must not depend on application runtime");
                    if(module.equals("ai-edi-app") && file.toString().contains("/as2/")) {
                        assertFalse(source.contains("com.yt.ai.infrastructure.dao."),file+" must receive domain ports instead of Mappers");
                        assertFalse(source.contains("com.yt.ai.infrastructure.adapter.repository."),file+" must not construct persistence adapters");
                    }
                }
            }
        }
    }
}
