package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class ConfigurationWriterLeaseTest {
    @TempDir Path directory;
    @Test void competingManagementWriterIsRejectedAndDirectoryCanBeReopenedAfterClose() throws Exception {
        var json=new ObjectMapper();
        try (var first=new ConfigurationWriterLease(directory.toString(),json)) {
            var error=assertThrows(IllegalStateException.class,()->new ConfigurationWriterLease(directory.toString(),json));
            assertTrue(error.getMessage().contains("one management instance"));
        }
        try (var reopened=new ConfigurationWriterLease(directory.toString(),json)) { assertNotNull(reopened); }
    }
    @Test void independentDirectoriesCanRunTogether() throws Exception {
        try (var first=new ConfigurationWriterLease(directory.resolve("first").toString(),new ObjectMapper());
             var second=new ConfigurationWriterLease(directory.resolve("second").toString(),new ObjectMapper())) {
            assertNotNull(first);assertNotNull(second);
        }
    }
}
