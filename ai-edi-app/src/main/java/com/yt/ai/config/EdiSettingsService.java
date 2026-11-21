package com.yt.ai.config;

import com.yt.ai.infrastructure.adapter.port.StorageSettings;
import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
public class EdiSettingsService {
    public record Values(String as2DataDir, String storageRoot, int receiveConcurrency, int orderGlobalConcurrency,
                         int orderPerPartnerConcurrency, int orderQueueCapacity, long orderLeaseMs, long orderPollMs) {
        public Properties properties() {
            var p = new Properties();
            p.setProperty("edi.as2.data-dir", as2DataDir); p.setProperty("edi.storage.root", storageRoot);
            p.setProperty("edi.as2.receive-concurrency", "" + receiveConcurrency);
            p.setProperty("edi.order850.concurrency.global", "" + orderGlobalConcurrency);
            p.setProperty("edi.order850.concurrency.per-partner", "" + orderPerPartnerConcurrency);
            p.setProperty("edi.order850.concurrency.queue-capacity", "" + orderQueueCapacity);
            p.setProperty("edi.order850.lease-ms", "" + orderLeaseMs); p.setProperty("edi.order850.poll-ms", "" + orderPollMs);
            return p;
        }
    }
    public record View(Values active, Values saved, String revision, boolean restartRequired, String configFile, Set<String> externallyManaged) {}
    public record Save(Values values, String revision, boolean storageMigrationConfirmed) {}
    public record DirectoryCheck(String path, String type, long totalBytes, long usableBytes) {}
    public record Checks(DirectoryCheck as2, DirectoryCheck edi) {}
    private static final Logger log = LoggerFactory.getLogger(EdiSettingsService.class);
    private final Values active;
    private final Path configFile;
    private final Set<String> external;
    public EdiSettingsService(As2Settings as2, StorageSettings storage, OrderWorkerSettings worker, ConfigurableEnvironment env) {
        var c = worker.getConcurrency();
        active = new Values(absolute(as2.getDataDir()), absolute(storage.getRoot()), as2.getReceiveConcurrency(), c.getGlobal(),
                c.getPerPartner(), c.getQueueCapacity(), worker.getLeaseMs(), env.getProperty("edi.order850.poll-ms", Long.class, 1000L));
        configFile = EdiRuntimeConfiguration.file(env); external = EdiRuntimeConfiguration.externalKeys(env);
    }
    private static String absolute(String value) { return Path.of(value).toAbsolutePath().normalize().toString(); }
    public synchronized View view() throws IOException {
        var snapshot = EdiRuntimeConfiguration.snapshot(configFile);
        var v = merge(snapshot.properties());
        return new View(active, v, snapshot.revision(), !active.equals(v), configFile.toString(), external);
    }
    private Values merge(Properties saved) {
        var p = active.properties(); p.putAll(saved);
        external.forEach(key -> p.setProperty(key, active.properties().getProperty(key)));
        return new Values(p.getProperty("edi.as2.data-dir"), p.getProperty("edi.storage.root"), Integer.parseInt(p.getProperty("edi.as2.receive-concurrency")),
                Integer.parseInt(p.getProperty("edi.order850.concurrency.global")), Integer.parseInt(p.getProperty("edi.order850.concurrency.per-partner")),
                Integer.parseInt(p.getProperty("edi.order850.concurrency.queue-capacity")), Long.parseLong(p.getProperty("edi.order850.lease-ms")), Long.parseLong(p.getProperty("edi.order850.poll-ms")));
    }
    private String revision() throws IOException {
        return EdiRuntimeConfiguration.snapshot(configFile).revision();
    }
    private Values validated(Values v) throws IOException {
        if (v == null) throw new IllegalArgumentException("EDI配置不能为空");
        Path a = directory(v.as2DataDir()), b = directory(v.storageRoot());
        if (a.startsWith(b) || b.startsWith(a)) throw new IllegalArgumentException("两个存储目录必须独立，不能相同或互相包含");
        if (configFile.startsWith(a) || configFile.startsWith(b) || configFile.startsWith(Path.of(active.as2DataDir())) || configFile.startsWith(Path.of(active.storageRoot()))) throw new IllegalArgumentException("设置文件必须位于业务存储目录之外");
        if (v.receiveConcurrency() < 1 || v.receiveConcurrency() > 64) throw new IllegalArgumentException("AS2接收并发须为1至64");
        OrderWorkerSettings.validate(v.orderGlobalConcurrency(), v.orderPerPartnerConcurrency(), v.orderQueueCapacity(), v.orderLeaseMs());
        if (v.orderPollMs() < 100 || v.orderPollMs() > 60000) throw new IllegalArgumentException("订单轮询间隔须为100至60000毫秒");
        return new Values(a.toString(), b.toString(), v.receiveConcurrency(), v.orderGlobalConcurrency(), v.orderPerPartnerConcurrency(), v.orderQueueCapacity(), v.orderLeaseMs(), v.orderPollMs());
    }
    private static Path directory(String value) throws IOException {
        if (value == null || value.isBlank() || value.length() > 4096 || value.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("请输入有效的绝对存储路径");
        Path p = Path.of(value);
        if (!p.isAbsolute()) throw new IllegalArgumentException("存储目录必须是应用可见的绝对路径");
        p = p.normalize(); EdiRuntimeConfiguration.noSymlinks(p);
        if (p.getParent() == null || !Files.isDirectory(p)) throw new IllegalArgumentException("存储目录不可用，请检查路径");
        return p;
    }
    public synchronized Checks check(Values values) throws IOException {
        var v = validated(values);
        return new Checks(probe(Path.of(v.as2DataDir())), probe(Path.of(v.storageRoot())));
    }
    private static DirectoryCheck probe(Path root) throws IOException {
        Path temp = Files.createTempFile(root, ".edi-storage-check-", ".tmp"), moved = temp.resolveSibling(temp.getFileName() + ".moved");
        try {
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE); var lock = channel.tryLock()) {
                if (lock == null) throw new IOException("存储目录不支持所需文件锁");
                channel.write(ByteBuffer.wrap(new byte[]{69, 68, 73})); channel.force(true);
            }
            Files.move(temp, moved, StandardCopyOption.ATOMIC_MOVE);
            if (!Arrays.equals(Files.readAllBytes(moved), new byte[]{69, 68, 73})) throw new IOException("存储读写校验失败");
            try (var directory = FileChannel.open(root, StandardOpenOption.READ)) { directory.force(true); }
            var fs = Files.getFileStore(root);
            return new DirectoryCheck(root.toString(), fs.type(), fs.getTotalSpace(), fs.getUsableSpace());
        } finally { Files.deleteIfExists(temp); Files.deleteIfExists(moved); }
    }
    public synchronized View save(Save request) throws IOException {
        if (request == null) throw new IllegalArgumentException("保存请求不能为空");
        Values values = validated(request.values());
        var properties = values.properties(); var current = active.properties();
        for (String key : external) if (!Objects.equals(properties.getProperty(key), current.getProperty(key)))
            throw new IllegalArgumentException("该参数由部署环境管理，请先移除对应环境变量或启动参数：" + key);
        boolean storageChanged = !values.as2DataDir().equals(active.as2DataDir()) || !values.storageRoot().equals(active.storageRoot());
        if (storageChanged && !request.storageMigrationConfirmed()) throw new IllegalArgumentException("修改存储目录须确认重启前完成历史文件、身份与回执迁移");
        EdiRuntimeConfiguration.noSymlinks(configFile);
        Files.createDirectories(configFile.getParent());
        Path lease = configFile.resolveSibling(configFile.getFileName() + ".lock");
        EdiRuntimeConfiguration.noSymlinks(lease);
        try (var channel = FileChannel.open(lease, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            FileLock lock;
            try { lock = channel.tryLock(); } catch (OverlappingFileLockException busy) { lock = null; }
            if (lock == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "配置正在保存，请刷新后重试");
            try (var held = lock) {
                EdiRuntimeConfiguration.read(configFile);
                if (!Objects.equals(request.revision(), revision())) throw new ResponseStatusException(HttpStatus.CONFLICT, "配置已被其他管理员修改，请刷新后重试");
                check(values);
                Path temp = Files.createTempFile(configFile.getParent(), ".edi-settings-", ".tmp");
                try {
                    if (Files.getFileStore(temp).supportsFileAttributeView("posix")) Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString("rw-------"));
                    var bytes = new ByteArrayOutputStream(); properties.store(bytes, "EDI settings: applied on next startup; contains no secrets");
                    try (var out = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                        var buffer = ByteBuffer.wrap(bytes.toByteArray()); while (buffer.hasRemaining()) out.write(buffer); out.force(true);
                    }
                    Files.move(temp, configFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    try (var dir = FileChannel.open(configFile.getParent(), StandardOpenOption.READ)) { dir.force(true); }
                } finally { Files.deleteIfExists(temp); }
                log.info("EDI runtime settings saved revision={} storageChanged={} activation=NEXT_STARTUP", revision(), storageChanged);
                return view();
            }
        }
    }
}
