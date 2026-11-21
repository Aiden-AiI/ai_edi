package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class As2FileLeaseTest {
    @TempDir Path directory;
    @Test void independentStoresExcludeSameSourceButAllowOtherSourcesAndRelease() throws Exception {
        var first = new As2FileStore(directory, new ObjectMapper());
        var second = new As2FileStore(directory, new ObjectMapper());
        try (var held = first.tryLease("order850/locks/source.json")) {
            assertNotNull(held);
            assertNull(second.tryLease("order850/locks/source.json"));
            try (var other = second.tryLease("order850/locks/other.json")) { assertNotNull(other); }
        }
        try (var recovered = second.tryLease("order850/locks/source.json")) { assertNotNull(recovered); }
    }
    @Test void pathTraversalIsRejected() {
        var files = new As2FileStore(directory, new ObjectMapper());
        assertThrows(IllegalArgumentException.class, () -> files.tryLease("../escape.json"));
    }
}
