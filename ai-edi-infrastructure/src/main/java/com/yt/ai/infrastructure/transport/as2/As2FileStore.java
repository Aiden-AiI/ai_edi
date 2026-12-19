package com.yt.ai.infrastructure.transport.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.infrastructure.storage.ShardedJsonLayout;
import com.yt.ai.infrastructure.storage.WorkflowPayloadFiles;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static java.nio.file.StandardOpenOption.*;

/** Single-process durable store for the first AS2 interoperability stage. Mount on persistent disk. */
public final class As2FileStore {
    /**
     * 按目标路径分段加锁。此前所有读写共用同一把监视器锁，8 个接收线程被迫串行，
     * 一封报文要写 inbox/metadata/events/index-pending/queue-pending/receipts 5 次以上，
     * 每次都带临时文件 + force(true) + 原子改名 + 目录 force，容量天花板完全由这把锁决定。
     * 按路径分段后，不同报文/不同文件可并行，同一文件仍然互斥。
     */
    private static final int LOCK_STRIPES = 64;
    private final java.util.concurrent.locks.ReentrantLock[] locks;
    private final Path root;
    private final ObjectMapper json;
    private final WorkflowPayloadFiles payloads;
    public As2FileStore(Path root, ObjectMapper json) {
        this.root=root.toAbsolutePath().normalize();
        this.json=json;
        this.payloads=new WorkflowPayloadFiles(this.root);
        this.locks=new java.util.concurrent.locks.ReentrantLock[LOCK_STRIPES];
        for(int i=0;i<locks.length;i++)locks[i]=new java.util.concurrent.locks.ReentrantLock();
    }
    private java.util.concurrent.locks.ReentrantLock lockFor(String name) {
        return locks[Math.floorMod(name.hashCode(),locks.length)];
    }
    public Path root() { return root; }
    public static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    public <T> T read(String name, Class<T> type) throws IOException {
        var lock=lockFor(name); lock.lock();
        try { return readLocked(name,type); } finally { lock.unlock(); }
    }
    private <T> T readLocked(String name, Class<T> type) throws IOException {
        Path file=path(name); if(!Files.exists(file))return null;
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)>64L*1024*1024)throw new IOException("Archive JSON exceeds 64MiB");
        byte[] document=Files.readAllBytes(file);
        if(!rawArchive(name))return json.readValue(document,type);
        var tree=json.readTree(document);
        if(name.startsWith("x12-ack/") && tree.isObject() && tree.has("_ackArtifact")) {
            byte[] bytes;
            try(var in=payloads.open(tree.get("_ackArtifact").asText())){bytes=in.readNBytes(WorkflowPayloadFiles.MAX_BYTES+1);}
            if(bytes.length>WorkflowPayloadFiles.MAX_BYTES||!hash(bytes).equals(tree.get("_ackArtifact").asText()))throw new IOException("Artifact integrity failure");
            return json.treeToValue(json.getNodeFactory().textNode(Base64.getEncoder().encodeToString(bytes)),type);
        }
        if(!name.startsWith("x12-ack/") && tree.isObject() && tree.has("_artifactReferences")) {
            var refs=tree.get("_artifactReferences");
            if(!refs.isObject()||refs.size()>2)throw new IOException("Invalid artifact references");
            var fields=refs.fields();
            while(fields.hasNext()) {
                var reference=fields.next();
                if(!Set.of("payload","body").contains(reference.getKey()))throw new IOException("Invalid artifact field");
                byte[] bytes;
                try(var in=payloads.open(reference.getValue().asText())){bytes=in.readNBytes(WorkflowPayloadFiles.MAX_BYTES+1);}
                if(bytes.length>WorkflowPayloadFiles.MAX_BYTES||!hash(bytes).equals(reference.getValue().asText()))throw new IOException("Artifact integrity failure");
                ((ObjectNode)tree).put(reference.getKey(),bytes);
            }
            ((ObjectNode)tree).remove("_artifactReferences");
        }
        return json.treeToValue(tree,type);
    }
    private static boolean rawArchive(String name) {
        return List.of("inbox/","receipts/","exchanges/outbound/","exchanges/mdn/","x12-ack/").stream().anyMatch(name::startsWith);
    }
    public void write(String name,Object value) throws IOException {
        var document=rawArchive(name)?json.valueToTree(value):null;
        if(List.of("inbox/","receipts/","exchanges/outbound/","exchanges/mdn/").stream().anyMatch(name::startsWith) && document.isObject()) {
            var refs=json.createObjectNode();
            for(String field:List.of("payload","body")) if(document.has(field)&&document.get(field).isBinary()) {
                refs.put(field,payloads.put(document.get(field).binaryValue())); ((ObjectNode)document).remove(field);
            }
            if(!refs.isEmpty())((ObjectNode)document).set("_artifactReferences",refs);
        }
        if(name.startsWith("x12-ack/") && name.substring(8).matches("[A-Za-z0-9_-]+-[a-f0-9]{64}\\.json") && document.isTextual()) {
            var ref=json.createObjectNode(); ref.put("_ackArtifact",payloads.put(Base64.getDecoder().decode(document.asText())));document=ref;
        }
        byte[] bytes = json.writeValueAsBytes(document==null?value:document);
        if (name.startsWith("events/") && name.substring(7).matches("[A-Za-z0-9_-]+\\.json")) {
            String id = name.substring(7, name.length() - 5);
            write("index-pending/" + id + "-" + hash(bytes) + ".json", Map.of("eventId", id));
        }
        if(name.startsWith("receipts/") && name.substring(9).matches("[A-Za-z0-9_-]+\\.json")) {
            String id=name.substring(9,name.length()-5);
            write("queue-pending/"+id+".json",Map.of("eventId",id));
        }
        writeBytes(name, bytes);
    }
    public void queued(String id) throws IOException {
        if(!id.matches("[A-Za-z0-9_-]{1,64}"))throw new IllegalArgumentException("Invalid queued event");
        String name="queue-pending/"+id+".json";
        var lock=lockFor(name); lock.lock();
        try { Files.deleteIfExists(path(name)); } finally { lock.unlock(); }
    }
    public void indexed(String id, Object event) throws IOException {
        String name="index-pending/" + id + "-" + hash(json.writeValueAsBytes(event)) + ".json";
        var lock=lockFor(name); lock.lock();
        try { Files.deleteIfExists(path(name)); } finally { lock.unlock(); }
    }
    public void removePending(String filename) throws IOException {
        if (!filename.matches("[A-Za-z0-9_-]+\\.json")) throw new IllegalArgumentException("Invalid pending name");
        String name="index-pending/" + filename;
        var lock=lockFor(name); lock.lock();
        try { Files.deleteIfExists(path(name)); } finally { lock.unlock(); }
    }
    private void writeBytes(String name, byte[] bytes) throws IOException {
        var lock=lockFor(name); lock.lock();
        try { writeBytesLocked(name, bytes); } finally { lock.unlock(); }
    }
    private void writeBytesLocked(String name, byte[] bytes) throws IOException {
        Path dest=path(name),dir=dest.getParent();
        Files.createDirectories(dir); privatePermissions(root,true); privatePermissions(dir,true);
        Path temp=Files.createTempFile(dir,".pending-",".json"); privatePermissions(temp,false);
        try {
            try(var channel=FileChannel.open(temp,WRITE)) {
                var buffer=ByteBuffer.wrap(bytes); while(buffer.hasRemaining())channel.write(buffer); channel.force(true);
            }
            Files.move(temp,dest,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            try(var directory=FileChannel.open(dir,READ)) { directory.force(true); }
        } finally { Files.deleteIfExists(temp); }
    }
    /** Cross-instance exclusion for a file-backed preparation/publication operation. */
    public Lease tryLease(String name) throws IOException {
        Path file = path(name);
        Files.createDirectories(file.getParent());
        privatePermissions(root, true);
        privatePermissions(file.getParent(), true);
        FileChannel channel = FileChannel.open(file, CREATE, WRITE);
        try {
            privatePermissions(file, false);
            FileLock lock;
            try { lock = channel.tryLock(); }
            catch (OverlappingFileLockException busy) { channel.close(); return null; }
            if (lock == null) { channel.close(); return null; }
            return new Lease(channel, lock);
        } catch (IOException | RuntimeException failure) {
            channel.close();
            throw failure;
        }
    }
    public static final class Lease implements AutoCloseable {
        private final FileChannel channel;
        private final FileLock lock;
        private Lease(FileChannel channel, FileLock lock) { this.channel=channel; this.lock=lock; }
        @Override public void close() throws IOException {
            try { lock.release(); } finally { channel.close(); }
        }
    }
    public Path pathForRead(String name) { return path(name); }
    /** 安全原子写入大文件入站载荷至 inbox-large/{key}.x12（严格单段键名、禁符号链接、0700/0600 权限、原子替换）。 */
    public Path writeLargeInbound(String key, Path sourceFile) throws IOException {
        Path dest = largeInboundPath(key);
        Path dir = dest.getParent();
        var lock = lockFor("inbox-large/" + key + ".x12");
        lock.lock();
        try {
            Files.createDirectories(dir);
            privatePermissions(root, true);
            privatePermissions(dir, true);
            Path temp = Files.createTempFile(dir, ".pending-", ".x12");
            privatePermissions(temp, false);
            try {
                Files.copy(sourceFile, temp, StandardCopyOption.REPLACE_EXISTING);
                try (var channel = FileChannel.open(temp, WRITE)) {
                    channel.force(true);
                }
                privatePermissions(temp, false);
                try {
                    Files.move(temp, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException fallback) {
                    Files.move(temp, dest, StandardCopyOption.REPLACE_EXISTING);
                }
                try (var directory = FileChannel.open(dir, READ)) {
                    directory.force(true);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
            return dest;
        } finally {
            lock.unlock();
        }
    }

    /** 校验并返回已落盘的大文件入站路径（拒绝非法键名、路径穿越与符号链接）。 */
    public java.util.Optional<Path> resolveLargeInbound(String key) throws IOException {
        Path file = largeInboundPath(key);
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return java.util.Optional.empty();
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("大文件入站路径须为普通文件");
        }
        return java.util.Optional.of(file);
    }

    private Path largeInboundPath(String key) {
        if (key == null || !key.matches("[A-Za-z0-9_-]{1,128}")) {
            throw new IllegalArgumentException("大文件入站键名无效");
        }
        Path dir = root.resolve("inbox-large").normalize();
        Path file = dir.resolve(key + ".x12").normalize();
        if (!dir.startsWith(root) || !file.startsWith(dir)) {
            throw new IllegalArgumentException("大文件入站路径越界");
        }
        for (Path p = file; p != null && p.startsWith(root); p = p.getParent()) {
            if (Files.isSymbolicLink(p)) {
                throw new IllegalArgumentException("AS2 storage cannot contain symbolic links");
            }
        }
        return file;
    }

    public Stream<Path> files(String directory) throws IOException {
        if (!directory.matches("[a-zA-Z0-9_/-]+")) throw new IllegalArgumentException("Invalid archive directory");
        return ShardedJsonLayout.files(root, directory);
    }
    private Path path(String name) {
        if(!name.matches("[a-zA-Z0-9_/-]+\\.json"))throw new IllegalArgumentException("Invalid storage name");
        Path path=ShardedJsonLayout.resolve(root,name).normalize(); if(!path.startsWith(root))throw new IllegalArgumentException("Invalid storage path");
        for(Path p=path;p!=null && p.startsWith(root);p=p.getParent())
            if(Files.isSymbolicLink(p))throw new IllegalArgumentException("AS2 storage cannot contain symbolic links");
        return path;
    }
    private static void privatePermissions(Path path,boolean dir)throws IOException {
        if(Files.getFileStore(path).supportsFileAttributeView("posix"))
            Files.setPosixFilePermissions(path,PosixFilePermissions.fromString(dir?"rwx------":"rw-------"));
    }
}
