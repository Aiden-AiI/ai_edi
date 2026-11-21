package com.yt.ai.config;

import com.yt.ai.infrastructure.adapter.port.StorageSettings;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.*;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.*;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class EdiSettingsServiceTest {
    @TempDir Path temporary;
    private Path root() throws Exception { return temporary.toRealPath(); }
    private Path config() throws Exception { return root().resolve("config/settings.properties"); }
    private EdiSettingsService service(Map<String, Object> external) throws Exception {
        var env = new StandardEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        var args = new HashMap<String, Object>(external); args.put("EDI_RUNTIME_CONFIG_FILE", config().toString());
        env.getPropertySources().addFirst(new MapPropertySource("commandLineArgs", args));
        var as2 = new As2Settings(); as2.setDataDir(Files.createDirectories(root().resolve("as2")).toString());
        var storage = new StorageSettings(); storage.setRoot(Files.createDirectories(root().resolve("edi")).toString());
        return new EdiSettingsService(as2, storage, new OrderWorkerSettings(), env);
    }
    private EdiSettingsService.Values concurrency(EdiSettingsService.Values v, int count) {
        return new EdiSettingsService.Values(v.as2DataDir(), v.storageRoot(), count, 12, 3, 100, 180000, 2000);
    }
    @Test void savesForNextStartupAndDoesNotChangeRunningSettings() throws Exception {
        var service = service(Map.of()); var before = service.view();
        var desired = concurrency(before.active(), 16);
        var saved = service.save(new EdiSettingsService.Save(desired, before.revision(), false));
        assertEquals(before.active(), saved.active()); assertEquals(desired, saved.saved()); assertTrue(saved.restartRequired());
        assertEquals(8, service.view().active().receiveConcurrency());
        assertEquals(8, EdiRuntimeConfiguration.read(config()).size());
        try (var context = new SpringApplicationBuilderForTest().run("--EDI_RUNTIME_CONFIG_FILE=" + config())) {
            var as2 = context.getBean(As2Settings.class); var storage = context.getBean(StorageSettings.class); var worker = context.getBean(OrderWorkerSettings.class);
            assertEquals(desired.as2DataDir(), as2.getDataDir()); assertEquals(desired.storageRoot(), storage.getRoot());
            assertEquals(16, as2.getReceiveConcurrency()); assertEquals(12, worker.getConcurrency().getGlobal());
            assertEquals(3, worker.getConcurrency().getPerPartner()); assertEquals(100, worker.getConcurrency().getQueueCapacity());
            assertEquals(180000, worker.getLeaseMs()); assertEquals("2000", context.getEnvironment().getProperty("edi.order850.poll-ms"));
        }
    }
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({As2Settings.class, StorageSettings.class, OrderWorkerSettings.class})
    static class BootSettings {}
    private static class SpringApplicationBuilderForTest {
        ConfigurableApplicationContext run(String... args) {
            var app = new SpringApplication(BootSettings.class); app.setWebApplicationType(WebApplicationType.NONE); app.setBannerMode(Banner.Mode.OFF);
            return app.run(args);
        }
    }
    @Test void rejectsStaleRevisionWithoutOverwritingSavedFile() throws Exception {
        var service = service(Map.of()); var first = service.view();
        service.save(new EdiSettingsService.Save(concurrency(first.active(), 16), first.revision(), false));
        byte[] saved = Files.readAllBytes(config());
        var error = assertThrows(ResponseStatusException.class, () -> service.save(new EdiSettingsService.Save(concurrency(first.active(), 12), first.revision(), false)));
        assertEquals(409, error.getStatusCode().value()); assertArrayEquals(saved, Files.readAllBytes(config()));
    }
    @Test void validatesStorageAndRequiresMigrationAcknowledgement() throws Exception {
        var service = service(Map.of()); var current = service.view(); var v = current.active();
        var changed = new EdiSettingsService.Values(Files.createDirectory(root().resolve("new-as2")).toString(), v.storageRoot(), 8, 8, 2, 64, 120000, 1000);
        assertThrows(IllegalArgumentException.class, () -> service.save(new EdiSettingsService.Save(changed, "NONE", false)));
        assertFalse(Files.exists(config()));
        assertEquals(changed, service.save(new EdiSettingsService.Save(changed, "NONE", true)).saved());
        try (var children = Files.list(root().resolve("new-as2"))) { assertEquals(0, children.count()); }
        var nested = new EdiSettingsService.Values(changed.as2DataDir(), changed.as2DataDir(), 8, 8, 2, 64, 120000, 1000);
        assertThrows(IllegalArgumentException.class, () -> service.check(nested));
        var missing = new EdiSettingsService.Values(root().resolve("missing").toString(), v.storageRoot(), 8, 8, 2, 64, 120000, 1000);
        assertThrows(IllegalArgumentException.class, () -> service.check(missing));
    }
    @Test void externalAliasesRemainAuthoritativeAfterReload() throws Exception {
        var service = service(Map.of()); var current = service.view();
        service.save(new EdiSettingsService.Save(concurrency(current.active(), 16), current.revision(), false));
        try (var context = new SpringApplicationBuilderForTest().run("--EDI_RUNTIME_CONFIG_FILE=" + config(), "--EDI_AS2_RECEIVE_CONCURRENCY=4", "--edi.order850.concurrency.global=6")) {
            assertEquals(4, context.getBean(As2Settings.class).getReceiveConcurrency());
            assertEquals(6, context.getBean(OrderWorkerSettings.class).getConcurrency().getGlobal());
        }
        var locked = service(Map.of("EDI_AS2_RECEIVE_CONCURRENCY", "8"));
        assertTrue(locked.view().externallyManaged().contains("edi.as2.receive-concurrency"));
        assertEquals(8, locked.view().saved().receiveConcurrency());
        assertThrows(IllegalArgumentException.class, () -> locked.save(new EdiSettingsService.Save(concurrency(locked.view().active(), 16), locked.view().revision(), false)));
    }
    @Test void excludesSecretsAndRejectsSymlinksAndInvalidLimits() throws Exception {
        var service = service(Map.of()); var v = service.view().active();
        var bad = new EdiSettingsService.Values(v.as2DataDir(), v.storageRoot(), 65, 8, 2, 64, 120000, 1000);
        assertThrows(IllegalArgumentException.class, () -> service.check(bad));
        var link = Files.createSymbolicLink(root().resolve("link"), Path.of(v.as2DataDir()));
        var linked = new EdiSettingsService.Values(link.toString(), v.storageRoot(), 8, 8, 2, 64, 120000, 1000);
        assertThrows(IOException.class, () -> service.check(linked));
        Files.createDirectories(config().getParent()); Files.writeString(config(), "edi.as2.admin-token=secret\n");
        assertThrows(IOException.class, () -> service.view());
    }
}
