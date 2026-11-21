package com.yt.ai.as2;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;
class HttpPresetServiceTest {
    @TempDir Path dir;
    HttpPresetService.Preset draft(String name,String url){return new HttpPresetService.Preset("untrusted-id",name,url,"POST","ARRAY","HEADER","token",15000,"JSON_FIELDS",true);}
    @Test void persistsSharedShortcutsAndUpdatesNamesWithoutChangingBuiltins()throws Exception {
        var service=new HttpPresetService(new ObjectMapper(),dir.toString());
        assertEquals("OBJECT",service.list().get(0).bodyMode());assertEquals("ARRAY",service.list().get(1).bodyMode());
        var first=service.save(draft("OMS测试","https://example.com/orders"));assertFalse(first.builtin());assertNotEquals("untrusted-id",first.id());
        var updated=service.save(draft("OMS测试","https://example.com/new"));assertEquals(first.id(),updated.id());
        var fresh=new HttpPresetService(new ObjectMapper(),dir.toString());assertEquals(3,fresh.list().size());assertEquals("https://example.com/new",fresh.list().get(2).url());
        assertThrows(IllegalArgumentException.class,()->service.save(draft("单条订单同步","https://example.com/new")));
        assertFalse(Files.readString(dir.resolve("http-presets.json")).contains("secret"));
    }
    @Test void rejectsInvalidUrlAndNameWithoutWriting()throws Exception {
        var service=new HttpPresetService(new ObjectMapper(),dir.toString());
        assertThrows(IllegalArgumentException.class,()->service.save(draft("", "https://example.com")));
        assertThrows(IllegalArgumentException.class,()->service.save(draft("unsafe", "https://user:password@example.com")));
        assertThrows(IllegalArgumentException.class,()->service.save(draft("unsafe", "file:///tmp/secret")));
        assertEquals(2,service.list().size());
    }
}
