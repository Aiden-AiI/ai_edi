package com.yt.ai.genericworkflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.yt.ai.domain.genericworkflow.*;
import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Single-process TEST store. No production queue, leases, or distributed claims. */
public final class GenericFileStore implements ArtifactStore,SchemaRegistry,AutoCloseable {
    private final Path root;private final ObjectMapper json;private final FileChannel lockChannel;private final FileLock lock;
    public GenericFileStore(Path root,ObjectMapper json) throws IOException {
        this.root=root.toAbsolutePath().normalize();this.json=json;
        Files.createDirectories(this.root);lockChannel=FileChannel.open(this.root.resolve("runtime.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
        try{lock=lockChannel.tryLock();if(lock==null)throw new IOException("Generic test store already in use");}catch(IOException|RuntimeException error){lockChannel.close();throw error;}
        try {
        for(String directory:List.of("schemas","drafts","revisions","executions","artifacts"))Files.createDirectories(this.root.resolve(directory));
        try(var files=Files.list(this.root.resolve("executions"))) {
            for(var file:files.filter(p->p.getFileName().toString().endsWith(".json")).toList()) {
                var record=(ObjectNode)json.readTree(Files.readAllBytes(file));if("RUNNING".equals(record.path("status").asText())) {
                    record.put("status","UNCONFIRMED");record.put("error","Interrupted test execution; manual reconciliation required; no automatic retry");
                    for(var node:record.path("nodes"))if("RUNNING".equals(node.path("status").asText()))((ObjectNode)node).put("status","UNCONFIRMED");
                    write("executions",file.getFileName().toString().replace(".json",""),record);
                }
            }
        }
        } catch(IOException|RuntimeException error){close();throw error;}
    }
    public static String safe(String id){if(id==null||!id.matches("[A-Za-z0-9_-]{1,128}"))throw new IllegalArgumentException("Invalid storage identifier");return id;}
    public static String digest(byte[] content){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private Path file(String directory,String id){return root.resolve(directory).resolve(safe(id)+".json");}
    public synchronized JsonNode load(String directory,String id) {
        try{var p=file(directory,id);return Files.exists(p)?json.readTree(Files.readAllBytes(p)):null;}catch(IOException e){throw new UncheckedIOException(e);}
    }
    public synchronized void write(String directory,String id,JsonNode value) {
        try{atomic(file(directory,id),json.writeValueAsBytes(value));}catch(IOException e){throw new UncheckedIOException(e);}
    }
    private static void atomic(Path target,byte[] content) throws IOException {
        Path temp=Files.createTempFile(target.getParent(),".write-",".tmp");
        try{Files.write(temp,content);Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}finally{Files.deleteIfExists(temp);}
    }
    public synchronized List<JsonNode> list(String directory) {
        try(var stream=Files.list(root.resolve(directory))){var out=new ArrayList<JsonNode>();for(var file:stream.filter(p->p.getFileName().toString().endsWith(".json")).sorted().toList())out.add(json.readTree(Files.readAllBytes(file)));return List.copyOf(out);}catch(IOException e){throw new UncheckedIOException(e);}
    }
    public synchronized void register(String id,int revision,JsonNode document) {
        if(!safe(id).matches("[A-Za-z0-9_-]{1,64}")||revision<1)throw new IllegalArgumentException("Invalid schema identity");
        if("JSON".equals(document.path("kind").asText())){JsonRules.fields(document,Set.of("kind","schema","description"));JsonRules.schema(document.path("schema"));}
        else EdiSchema.validateDefinition(document);
        String key=id+"-"+revision;var existing=load("schemas",key);if(existing!=null&&!existing.equals(document))throw new IllegalArgumentException("Schema revision is immutable");if(existing==null)write("schemas",key,document);
    }
    @Override public synchronized JsonNode get(String id,int revision){if(revision<1)throw new IllegalArgumentException("Schema revision invalid");var schema=load("schemas",safe(id)+"-"+revision);if(schema==null)throw new IllegalArgumentException("Schema revision not found");return schema;}
    @Override public synchronized JsonNode put(byte[] content,String mediaType) {
        if(content.length>1024*1024 || !Set.of("application/json","application/edi-x12").contains(mediaType))throw new IllegalArgumentException("Artifact exceeds test limits or unsupported type");
        String id=digest(content);Path path=root.resolve("artifacts").resolve(id+".data");try{if(!Files.exists(path))atomic(path,content);}catch(IOException e){throw new UncheckedIOException(e);}
        return json.createObjectNode().put("artifactId",id).put("mediaType",mediaType).put("size",content.length);
    }
    @Override public synchronized byte[] read(JsonNode reference) {
        String id=reference.path("artifactId").asText();if(!id.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Invalid artifact reference");
        try{byte[] bytes=Files.readAllBytes(root.resolve("artifacts").resolve(id+".data"));if(bytes.length>1024*1024||!digest(bytes).equals(id))throw new IOException("Artifact integrity error");return bytes;}catch(IOException e){throw new UncheckedIOException(e);}
    }
    public synchronized long nextControl() {
        var stored=load("drafts","test-control-counter");long next=stored==null?1:stored.path("next").asLong();if(next<1||next>999999999)throw new IllegalStateException("Test control range exhausted");write("drafts","test-control-counter",json.createObjectNode().put("next",next+1));return next;
    }
    @Override public void close() throws IOException {try{lock.release();}finally{lockChannel.close();}}
}
