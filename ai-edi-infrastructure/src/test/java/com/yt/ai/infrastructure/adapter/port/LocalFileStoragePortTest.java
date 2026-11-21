package com.yt.ai.infrastructure.adapter.port;

import com.yt.ai.infrastructure.InfraTestApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.DynamicPropertyRegistry;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = InfraTestApplication.class)
@Import({LocalFileStoragePort.class,StorageSettings.class})
class LocalFileStoragePortTest {

    @TempDir
    static Path tempRoot;

    @DynamicPropertySource
    static void storageRoot(DynamicPropertyRegistry registry) {
        registry.add("edi.storage.root", () -> tempRoot.resolve("edi").toString());
    }

    @Autowired
    private LocalFileStoragePort storagePort;

    @Test
    void storeOpenSizeDelete() throws Exception {
        byte[] data = "hello edi".getBytes(StandardCharsets.UTF_8);
        String path = storagePort.store("as2/raw", "msg.as2", new ByteArrayInputStream(data));

        assertTrue(path.contains("as2/raw/"));
        assertTrue(path.endsWith("/msg.as2"));
        assertTrue(storagePort.exists(path));
        assertEquals(data.length, storagePort.size(path));

        try (InputStream in = storagePort.open(path)) {
            assertEquals("hello edi", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }

        storagePort.delete(path);
        assertFalse(storagePort.exists(path));
    }
}
