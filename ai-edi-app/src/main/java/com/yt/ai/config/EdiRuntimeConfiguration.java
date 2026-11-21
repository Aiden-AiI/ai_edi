package com.yt.ai.config;

import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.springframework.core.env.*;

/** Only non-secret, restart-scoped settings may be written by the management UI. */
public final class EdiRuntimeConfiguration {
    public static final String SOURCE = "ediRuntimeSettings";
    public static final Map<String, String> KEYS;
    static {
        var keys = new LinkedHashMap<String, String>();
        keys.put("edi.as2.data-dir", "EDI_AS2_DATA_DIR");
        keys.put("edi.storage.root", "EDI_STORAGE_ROOT");
        keys.put("edi.as2.receive-concurrency", "EDI_AS2_RECEIVE_CONCURRENCY");
        keys.put("edi.order850.concurrency.global", "EDI_ORDER850_GLOBAL_CONCURRENCY");
        keys.put("edi.order850.concurrency.per-partner", "EDI_ORDER850_PARTNER_CONCURRENCY");
        keys.put("edi.order850.concurrency.queue-capacity", "EDI_ORDER850_QUEUE_CAPACITY");
        keys.put("edi.order850.lease-ms", "EDI_ORDER850_LEASE_MS");
        keys.put("edi.order850.poll-ms", "EDI_ORDER850_POLL_MS");
        KEYS = Collections.unmodifiableMap(keys);
    }
    private EdiRuntimeConfiguration() {}
    public static Path file(Environment environment) {
        return Path.of(environment.getProperty("EDI_RUNTIME_CONFIG_FILE", "./config/edi-runtime.properties")).toAbsolutePath().normalize();
    }
    public record Snapshot(Properties properties, String revision) {}
    public static Properties read(Path file) throws IOException { return snapshot(file).properties(); }
    public static Snapshot snapshot(Path file) throws IOException {
        var properties = new Properties();
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return new Snapshot(properties, "NONE");
        noSymlinks(file);
        if (!Files.isRegularFile(file)) throw new IOException("EDI设置文件无效");
        byte[] bytes;
        try (var input = Files.newInputStream(file)) { bytes = input.readNBytes(65537); }
        if (bytes.length > 65536) throw new IOException("EDI设置文件超过64KiB");
        properties.load(new ByteArrayInputStream(bytes));
        if (!KEYS.keySet().containsAll(properties.stringPropertyNames())) throw new IOException("EDI设置文件包含不支持的配置项");
        return new Snapshot(properties, As2FileStore.hash(bytes));
    }
    public static void noSymlinks(Path path) throws IOException {
        for (Path p = path; p != null; p = p.getParent())
            if (Files.isSymbolicLink(p)) throw new IOException("EDI配置和存储路径不能包含符号链接");
    }
    public static Set<String> externalKeys(ConfigurableEnvironment environment) {
        var result = new LinkedHashSet<String>();
        for (var source : environment.getPropertySources()) {
            String name = source.getName();
            // Boot's aggregate source includes application files; inspect real external sources instead.
            if (name.equals("configurationProperties")) continue;
            if (name.equals(SOURCE) || name.startsWith("Config resource")) break;
            if (!Set.of("commandLineArgs", StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME, StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, "spring.application.json").contains(name)) continue;
            KEYS.forEach((key, alias) -> {
                if (source.getProperty(key) != null || source.getProperty(alias) != null) result.add(key);
            });
        }
        return result;
    }
}
