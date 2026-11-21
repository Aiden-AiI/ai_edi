package com.yt.ai.genericworkflow.v1;
import com.yt.ai.domain.genericworkflow.WorkflowRepository;
import com.yt.ai.domain.genericworkflow.CanonicalJson;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.yt.ai.domain.genericworkflow.ArtifactStore;
import com.yt.ai.genericworkflow.GenericFileStore;
import java.nio.file.*;
import java.nio.channels.*;
import java.nio.ByteBuffer;
import java.io.*;
import java.util.*;

/** File first, fsync, atomic publish, directory fsync, then DB reference. Orphans are never auto-deleted. */
public final class DurableArtifacts implements ArtifactStore,AutoCloseable {
    private final Path root;private final FileChannel channel;private final FileLock lock;private final WorkflowRepository repository;
    public DurableArtifacts(Path root,WorkflowRepository repository)throws IOException {
        this.root=root.toAbsolutePath().normalize();this.repository=repository;Files.createDirectories(this.root);
        if(Files.isSymbolicLink(this.root))throw new IOException("Symlink root rejected");
        channel=FileChannel.open(this.root.resolve("v1-owner.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
        try{lock=channel.tryLock();if(lock==null)throw new IOException("V1 artifact root is already owned");}catch(IOException|RuntimeException e){channel.close();throw e;}
    }
    public synchronized JsonNode put(byte[] bytes,String mediaType) {
        if(bytes.length>1048576||!Set.of("application/json","application/edi-x12","application/pkcs7-mime").contains(mediaType))throw new IllegalArgumentException("Artifact budget/type rejected");
        String hash=GenericFileStore.digest(bytes);Path target=root.resolve(hash+".data");
        try {
            if(!Files.exists(target,LinkOption.NOFOLLOW_LINKS)) {
                Path temp=Files.createTempFile(root,".v1-",".tmp");
                try {
                    try(var file=FileChannel.open(temp,StandardOpenOption.WRITE)){var b=ByteBuffer.wrap(bytes);while(b.hasRemaining())file.write(b);file.force(true);}
                    Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE);
                    try(var dir=FileChannel.open(root,StandardOpenOption.READ)){dir.force(true);}
                }finally{Files.deleteIfExists(temp);}
            }
            var ref=JsonNodeFactory.instance.objectNode().put("artifactId",hash).put("mediaType",mediaType).put("size",bytes.length);
            if(!Arrays.equals(bytes,read(ref)))throw new IOException("Artifact bytes mismatch");
            repository.artifact(ref);return ref;
        }catch(IOException e){throw new UncheckedIOException(e);}
    }
    public synchronized byte[] read(JsonNode reference) {
        String id=reference.path("artifactId").asText();if(!id.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Invalid artifact identity");Path file=root.resolve(id+".data");
        try {
            if(Files.isSymbolicLink(file)||Files.size(file)>1048576)throw new IOException("Artifact integrity/size failure");
            byte[] bytes=Files.readAllBytes(file);if(!GenericFileStore.digest(bytes).equals(id))throw new IOException("Artifact digest mismatch");return bytes;
        }catch(IOException e){throw new UncheckedIOException(e);}
    }
    public void close()throws IOException{try{lock.release();}finally{channel.close();}}
}
