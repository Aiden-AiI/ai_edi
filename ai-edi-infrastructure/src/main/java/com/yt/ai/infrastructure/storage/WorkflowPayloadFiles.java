package com.yt.ai.infrastructure.storage;

import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Content-addressed immutable port originals; duplicate snapshots share a single durable file. */
public final class WorkflowPayloadFiles {
    public static final int MAX_BYTES = 16 * 1024 * 1024, PREVIEW_BYTES = 65536;
    private final Path root, archiveRoot;
    public WorkflowPayloadFiles(Path as2Root) { archiveRoot=as2Root.toAbsolutePath().normalize();root=archiveRoot.resolve("port-payloads"); }
    public Path path(String hash) {
        if (hash == null || !hash.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Invalid payload hash");
        Path path = root.resolve(hash.substring(0,2)).resolve(hash.substring(2,4)).resolve(hash + ".bin");
        for (Path p = path; p != null && p.startsWith(archiveRoot); p = p.getParent())
            if (Files.isSymbolicLink(p)) throw new IllegalArgumentException("Payload storage cannot contain symbolic links");
        return path;
    }
    public String put(byte[] bytes) throws IOException {
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("端口原文超过16MiB");
        String hash = As2FileStore.hash(bytes); Path target = path(hash), dir = target.getParent();
        Files.createDirectories(dir);
        if (Files.exists(target)) { verify(hash,bytes.length); return hash; }
        Path temp = Files.createTempFile(dir,".pending-",".tmp");
        try {
            if (Files.getFileStore(temp).supportsFileAttributeView("posix")) Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString("rw-------"));
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                var buffer = ByteBuffer.wrap(bytes); while (buffer.hasRemaining()) channel.write(buffer); channel.force(true);
            }
            // Same hash means same original. Concurrent publication is idempotent.
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            try (var directory = FileChannel.open(dir,StandardOpenOption.READ)) { directory.force(true); }
            return hash;
        } finally { Files.deleteIfExists(temp); }
    }
    public void verify(String hash,long expectedBytes) throws IOException {
        Path file=path(hash);
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)!=expectedBytes||expectedBytes<0||expectedBytes>MAX_BYTES)throw new IOException("Payload integrity failure");
        try {
            var digest=MessageDigest.getInstance("SHA-256");
            try(var in=open(hash)){byte[] buffer=new byte[65536];int n;while((n=in.read(buffer))!=-1)digest.update(buffer,0,n);}
            if(!HexFormat.of().formatHex(digest.digest()).equals(hash))throw new IOException("Payload checksum failure");
        }catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    public InputStream open(String hash) throws IOException {
        Path file = path(hash); if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file) > MAX_BYTES) throw new IOException("Payload limit exceeded");
        return Files.newInputStream(file);
    }
    public byte[] preview(String hash) throws IOException { try (var in = open(hash)) { return in.readNBytes(PREVIEW_BYTES); } }
}
