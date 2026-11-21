package com.yt.ai.infrastructure.storage;

import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository.Artifact;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Immutable artifacts on shared durable disk; SQL contains only metadata and bounded previews. */
public class Inventory846Files {
    public static final long MAX_OUTPUT = 2L * 1024 * 1024 * 1024 - 1;
    private final Path root;
    private final IInventory846Repository repository;

    public Inventory846Files(Path dataDirectory, IInventory846Repository repository)
            throws IOException {
        root = dataDirectory.toAbsolutePath().normalize().resolve("inventory846");
        Files.createDirectories(root);
        this.repository = repository;
    }

    public interface Generator {
        void write(OutputStream output) throws Exception;
    }

    public Artifact receive(
            String partner, String job, String filename, InputStream input, long limit)
            throws Exception {
        return generate(
                partner,
                job,
                "CSV",
                filename,
                limit,
                output -> {
                    byte[] buffer = new byte[65536];
                    int count;
                    while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                });
    }

    public Artifact generate(
            String partner,
            String job,
            String stage,
            String filename,
            long limit,
            Generator generator)
            throws Exception {
        String id = UUID.randomUUID().toString();
        Path bucket = root.resolve("v2").resolve(id.substring(0, 2)).resolve(id.substring(2, 4));
        Files.createDirectories(bucket);
        Path target = bucket.resolve(id + ".bin"), temporary = bucket.resolve(id + ".part");
        var digest = MessageDigest.getInstance("SHA-256");
        try {
            try (var out =
                    new BufferedOutputStream(
                            new DigestOutputStream(
                                    new LimitedOutputStream(
                                            Files.newOutputStream(
                                                    temporary, StandardOpenOption.CREATE_NEW),
                                            limit),
                                    digest),
                            65536)) {
                generator.write(out);
            }
            long bytes = Files.size(temporary);
            if (bytes == 0) throw new IllegalArgumentException("库存文件为空");
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) { channel.force(true); }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            try (var directory = FileChannel.open(bucket, StandardOpenOption.READ)) { directory.force(true); }
            return new Artifact(
                    id,
                    partner,
                    job,
                    stage,
                    root.relativize(target).toString().replace('\\', '/'),
                    filename,
                    bytes,
                    HexFormat.of().formatHex(digest.digest()));
        } catch (Exception e) {
            Files.deleteIfExists(temporary);
            Files.deleteIfExists(target);
            throw e;
        }
    }

    public void save(Artifact artifact) {
        repository.artifact(artifact);
    }

    public InputStream open(Artifact artifact) throws IOException {
        return new BufferedInputStream(Files.newInputStream(path(artifact)), 65536);
    }

    public Path path(Artifact artifact) {
        if (artifact == null || !artifact.relativePath().matches("(?:v2/[a-f0-9]{2}/[a-f0-9]{2}/)?[a-f0-9-]{36}\\.bin"))
            throw new IllegalArgumentException("文件存档路径无效");
        Path path = root.resolve(artifact.relativePath()).normalize();
        if (!path.startsWith(root)) throw new IllegalArgumentException("文件路径越界");
        for (Path p = path; p != null && p.startsWith(root); p = p.getParent())
            if (Files.isSymbolicLink(p)) throw new IllegalArgumentException("文件存档不能使用符号链接");
        return path;
    }

    public byte[] preview(Artifact artifact) throws IOException {
        try (var in = open(artifact)) {
            return in.readNBytes(65536);
        }
    }

    public void delete(Artifact artifact) throws IOException {
        Files.deleteIfExists(path(artifact));
    }

    public long usableSpace() throws IOException {
        return Files.getFileStore(root).getUsableSpace();
    }

    private static final class LimitedOutputStream extends FilterOutputStream {
        private final long limit;
        private long bytes;

        LimitedOutputStream(OutputStream out, long limit) {
            super(out);
            this.limit = limit;
        }

        public void write(int value) throws IOException {
            if (++bytes > limit) throw new FileLimitException();
            out.write(value);
        }

        public void write(byte[] data, int offset, int count) throws IOException {
            if (count > limit - bytes) throw new FileLimitException();
            bytes += count;
            out.write(data, offset, count);
        }
    }

    public static final class FileLimitException extends IOException {
        public FileLimitException() {
            super("文件超过配置的大小限制");
        }
    }
}
