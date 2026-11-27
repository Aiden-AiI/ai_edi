package com.yt.ai.infrastructure.storage;

import com.yt.ai.domain.storage.BlobStoragePort;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;

/** 基于本地文件系统的 {@link BlobStoragePort} 实现，保证原子写入与路径遍历防护。 */
public class LocalFsBlobStore implements BlobStoragePort {

    private final Path root;

    public LocalFsBlobStore(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public BlobStat put(String key, InputStream data, long contentLength) throws IOException {
        Path target = resolveSafe(key);
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), ".blob-", ".tmp");
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long bytes;
            try (DigestInputStream din = new DigestInputStream(data, md);
                    OutputStream out = Files.newOutputStream(tmp)) {
                bytes = din.transferTo(out);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return new BlobStat(key, bytes, HexFormat.of().formatHex(md.digest()));
        } catch (IOException ioe) {
            throw ioe;
        } catch (Exception ex) {
            throw new IOException("写入对象存储失败: " + key, ex);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Override
    public InputStream open(String key) throws IOException {
        Path target = resolveSafe(key);
        return Files.newInputStream(target);
    }

    @Override
    public boolean exists(String key) {
        return Files.isRegularFile(resolveSafe(key));
    }

    @Override
    public boolean delete(String key) throws IOException {
        return Files.deleteIfExists(resolveSafe(key));
    }

    @Override
    public Optional<BlobStat> stat(String key) throws IOException {
        Path target = resolveSafe(key);
        if (!Files.isRegularFile(target)) {
            return Optional.empty();
        }
        try (InputStream in = Files.newInputStream(target)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
                total += n;
            }
            return Optional.of(new BlobStat(key, total, HexFormat.of().formatHex(md.digest())));
        } catch (IOException ioe) {
            throw ioe;
        } catch (Exception ex) {
            throw new IOException("计算对象摘要失败: " + key, ex);
        }
    }

    private Path resolveSafe(String key) {
        if (key == null || key.isBlank() || key.contains("..") || key.startsWith("/") || key.contains("\\")) {
            throw new IllegalArgumentException("非法对象存储键: " + key);
        }
        Path resolved = root.resolve(key).normalize();
        if (!resolved.startsWith(root)) {
            throw new IllegalArgumentException("对象存储路径越界: " + key);
        }
        return resolved;
    }
}
