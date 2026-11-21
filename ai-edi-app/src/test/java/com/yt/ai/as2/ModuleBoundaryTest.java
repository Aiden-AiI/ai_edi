package com.yt.ai.as2;

import com.yt.ai.domain.order.model.Order850Models;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ModuleBoundaryTest {
    @Test void stableOrderTypesRemainSourceCompatibleWithoutDatabaseDependingOnRuntime() throws Exception {
        assertSame(Order850Models.Job.class,Order850Runtime.Job.class);
        assertSame(Order850Models.Configuration.class,Order850Runtime.Configuration.class);
        Path root=repository();
        String database=Files.readString(root.resolve("ai-edi-app/src/main/java/com/yt/ai/as2/Order850Database.java"));
        assertFalse(database.contains("Order850Runtime"));
    }
    @Test void lowerModulesCannotImportCompositionOrDeliveryImplementations() throws Exception {
        var forbidden=Map.of(
                "ai-edi-api",List.of("domain","cases","infrastructure","trigger","as2","config"),
                "ai-edi-types",List.of("domain","cases","infrastructure","trigger","as2","config"),
                "ai-edi-domain",List.of("cases","infrastructure","trigger","as2","config"),
                "ai-edi-case",List.of("infrastructure","trigger","as2","config"),
                "ai-edi-infrastructure",List.of("cases","trigger","as2","config"),
                "ai-edi-trigger",List.of("infrastructure","as2","config"));
        Path root=repository();
        for(var module:forbidden.entrySet())try(var files=Files.walk(root.resolve(module.getKey()+"/src/main/java"))){
            for(Path file:files.filter(p->p.toString().endsWith(".java")).toList()){
                String source=Files.readString(file);
                for(String target:module.getValue())assertFalse(source.matches("(?s).*\\bcom\\.yt\\.ai\\."+target+"\\..*"),file+" depends upward on "+target);
            }
        }
    }
    private Path repository(){
        Path path=Path.of("").toAbsolutePath();
        while(path!=null&&!Files.isDirectory(path.resolve("ai-edi-app")))path=path.getParent();
        assertNotNull(path,"repository sources required for architecture gate");return path;
    }
}
