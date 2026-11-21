package com.yt.ai.infrastructure.adapter.port;

import com.yt.ai.domain.storage.adapter.port.IFileStoragePort;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 本地目录文件存储。数据库只保存相对路径，读写全程走流，不把整文件读入内存。
 */
@Component
public class LocalFileStoragePort implements IFileStoragePort {

    private static final int BUFFER_SIZE = 8192;
    private static final DateTimeFormatter DATE_DIR = DateTimeFormatter.BASIC_ISO_DATE;

    private final Path root;

    @Autowired
    public LocalFileStoragePort(StorageSettings settings){this(settings.getRoot());}
    public LocalFileStoragePort(String rootDir) {
        this.root = Path.of(rootDir).toAbsolutePath().normalize();
    }

    @Override
    public String store(String category, String fileName, InputStream content) throws IOException {
        String relative = relativePath(category, fileName);
        Path dest = resolveSafe(relative);
        Files.createDirectories(dest.getParent());
        try (InputStream in = content; OutputStream out = Files.newOutputStream(dest)) {
            copy(in, out);
        }
        return relative;
    }

    @Override
    public Path createTempFile(String prefix) throws IOException {
        Path tmpDir = root.resolve("tmp");
        Files.createDirectories(tmpDir);
        String safePrefix = (prefix == null || prefix.length() < 3) ? "edi" : prefix;
        return Files.createTempFile(tmpDir, safePrefix, ".tmp");
    }

    @Override
    public String commit(String category, String fileName, Path tempFile) throws IOException {
        String relative = relativePath(category, fileName);
        Path dest = resolveSafe(relative);
        Files.createDirectories(dest.getParent());
        Files.move(tempFile, dest, StandardCopyOption.REPLACE_EXISTING);
        return relative;
    }

    @Override
    public InputStream open(String path) throws IOException {
        return Files.newInputStream(resolveSafe(path));
    }

    @Override
    public long size(String path) throws IOException {
        return Files.size(resolveSafe(path));
    }

    @Override
    public boolean exists(String path) {
        try {
            return Files.exists(resolveSafe(path));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @Override
    public void delete(String path) throws IOException {
        Files.deleteIfExists(resolveSafe(path));
    }

    private String relativePath(String category, String fileName) {
        String date = LocalDate.now().format(DATE_DIR);
        String cat = normalizeCategory(category);
        String name = Path.of(fileName).getFileName().toString();
        return cat + "/" + date + "/" + name;
    }

    private static String normalizeCategory(String category) {
        String cat = category == null ? "" : category.replace('\\', '/');
        while (cat.startsWith("/")) {
            cat = cat.substring(1);
        }
        while (cat.endsWith("/")) {
            cat = cat.substring(0, cat.length() - 1);
        }
        return cat;
    }

    private Path resolveSafe(String relative) {
        String normalized = relative == null ? "" : relative.replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        Path resolved = root.resolve(normalized).normalize();
        if (!resolved.startsWith(root)) {
            throw new IllegalArgumentException("路径超出存储根目录: " + relative);
        }
        return resolved;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[BUFFER_SIZE];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
    }
}
