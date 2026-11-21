package com.yt.ai.domain.ai.model;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Length-prefixed SHA-256 over the archived identity, metadata and exact stored JSON. */
public final class ArchiveDigest {
    private ArchiveDigest() {}
    public static String sha256(String kind,String id,String partner,long updatedAt,String documentJson,long archivedAt,String batchId) {
        try {
            var digest=MessageDigest.getInstance("SHA-256");
            add(digest,kind);add(digest,id);add(digest,partner);
            digest.update(ByteBuffer.allocate(Long.BYTES).putLong(updatedAt).array());
            add(digest,documentJson);
            digest.update(ByteBuffer.allocate(Long.BYTES).putLong(archivedAt).array());
            add(digest,batchId);
            return HexFormat.of().formatHex(digest.digest());
        } catch(NoSuchAlgorithmException unavailable) { throw new IllegalStateException("SHA-256 unavailable",unavailable); }
    }
    private static void add(MessageDigest digest,String value) {
        byte[] bytes=value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }
}
