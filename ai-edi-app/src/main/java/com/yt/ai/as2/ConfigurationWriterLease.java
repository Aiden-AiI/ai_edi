package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.config.As2Settings;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** The current file-backed configuration requires one writer per persistent data directory. */
@Component
public final class ConfigurationWriterLease implements AutoCloseable {
    private final As2FileStore.Lease lease;
    private final AtomicBoolean released = new AtomicBoolean();

    @Autowired
    public ConfigurationWriterLease(As2Settings settings, ObjectMapper json) throws IOException {
        if (settings.isClusterMode()) {
            this.lease = null;
            return;
        }
        lease = new As2FileStore(Path.of(settings.getDataDir()), json).tryLease("config-writer.json");
        if (lease == null) {
            throw new IllegalStateException("EDI data directory already has an active writer; this release requires one management instance per data directory");
        }
    }
    public ConfigurationWriterLease(String directory, ObjectMapper json) throws IOException {
        lease = new As2FileStore(Path.of(directory), json).tryLease("config-writer.json");
        if (lease == null) {
            throw new IllegalStateException("EDI data directory already has an active writer; this release requires one management instance per data directory");
        }
    }
    @Override @PreDestroy public void close() throws IOException { if(released.compareAndSet(false,true) && lease != null) lease.close(); }
}
