package com.yt.ai.infrastructure.storage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Stable logical names, bounded directory fan-out, and read compatibility with flat archives. */
public final class ShardedJsonLayout {
    private static final List<String> CATEGORIES = List.of("exchanges/received-acks", "exchanges/outbound", "exchanges/replies", "exchanges/mdn", "order850/maps", "order850/requests", "order850/responses", "x12-ack", "metadata", "receipts", "events", "inbox");
    private ShardedJsonLayout() {}
    private static String category(String name) { return CATEGORIES.stream().filter(c -> name.startsWith(c + "/")).findFirst().orElse(null); }
    private static String digest(String key) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    public static Path sharded(Path root, String name) {
        String category = category(name);
        if (category == null) return root.resolve(name);
        String suffix = name.substring(category.length() + 1);
        String key = suffix.contains("/") ? suffix.substring(0, suffix.lastIndexOf('/')) : suffix;
        if(category.equals("x12-ack") && suffix.matches("[A-Za-z0-9_-]+-[a-f0-9]{64}\\.json")) key=suffix.substring(0,suffix.length()-70);
        String hash = digest(key);
        return root.resolve(category).resolve(".v2").resolve(hash.substring(0, 2)).resolve(hash.substring(2, 4)).resolve(suffix);
    }
    public static Path resolve(Path root, String name) { Path legacy = root.resolve(name); return Files.exists(legacy, LinkOption.NOFOLLOW_LINKS) ? legacy : sharded(root, name); }
    /** Streaming enumeration for explicit migrations/repair only; never use this for a page query. */
    public static Stream<Path> files(Path root, String directory) throws IOException {
        String category = CATEGORIES.stream().filter(c -> directory.equals(c) || directory.startsWith(c + "/")).findFirst().orElse(null);
        Path legacy = root.resolve(directory);
        if (category == null || category.equals(directory)) return walk(legacy);
        Path modern = sharded(root, directory + "/placeholder.json").getParent();
        Stream<Path> old=walk(legacy);
        try { return Stream.concat(old, walk(modern)); }
        catch(IOException | RuntimeException failure){old.close();throw failure;}
    }
    public static Stream<Path> ackFiles(Path root,String source) throws IOException {
        String hash=digest(source);Path modern=root.resolve("x12-ack/.v2").resolve(hash.substring(0,2)).resolve(hash.substring(2,4));
        Path legacy=root.resolve("x12-ack");
        if(Files.isSymbolicLink(legacy))throw new IOException("Archive directories cannot be symbolic links");
        Stream<Path> old=Files.exists(legacy)?Files.list(legacy).filter(p->Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)):Stream.empty();
        try{return Stream.concat(old,walk(modern)).filter(p->p.getFileName().toString().matches(Pattern.quote(source)+"-[a-f0-9]{64}\\.json"));}
        catch(IOException | RuntimeException failure){old.close();throw failure;}
    }
    private static Stream<Path> walk(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return Stream.empty();
        if (Files.isSymbolicLink(directory)) throw new IOException("Archive directories cannot be symbolic links");
        return Files.walk(directory, 7).peek(p -> { if(Files.isSymbolicLink(p))throw new IllegalArgumentException("Archive cannot contain symbolic links"); }).filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) && p.getFileName().toString().matches("[A-Za-z0-9_-]+\\.json"));
    }
}
