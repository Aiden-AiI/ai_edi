package com.yt.ai.infrastructure.adapter.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.as2.adapter.repository.IAs2ExchangeRepository;
import com.yt.ai.infrastructure.storage.ShardedJsonLayout;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** Atomic private file archive on the configured persistent AS2 volume. */
public class As2ExchangeRepository implements IAs2ExchangeRepository {
    private final As2FileStore files;
    public As2ExchangeRepository(Path directory, ObjectMapper json) { files = new As2FileStore(directory, json); }
    private String id(String id) {
        if (id == null || !id.matches("[a-zA-Z0-9-]{1,64}")) throw new IllegalArgumentException("通信ID无效");
        return id;
    }
    public OriginalPayload incoming(String eventId) throws Exception { return files.read("inbox/" + id(eventId) + ".json", OriginalPayload.class); }
    public LegacyReceipt legacyReceipt(String eventId) throws Exception { return files.read("receipts/" + id(eventId) + ".json", LegacyReceipt.class); }
    public List<GeneratedAck> generatedAcks(String sourceEventId) throws Exception {
        String source = id(sourceEventId);
        Path dir = files.root().resolve("x12-ack");

        if (Files.isSymbolicLink(dir)) throw new IllegalArgumentException("通信存档不能使用符号链接");
        var result = new ArrayList<GeneratedAck>();
        try (var paths = ShardedJsonLayout.ackFiles(files.root(),source)) {
            for (String name : paths.map(p -> p.getFileName().toString()).filter(n -> n.matches(source + "-[a-f0-9]{64}\\.json")).limit(100).toList()) {
                String encoded = files.read("x12-ack/" + name, String.class);
                if (encoded != null) result.add(new GeneratedAck(name.substring(0,name.length()-5), Base64.getDecoder().decode(encoded)));
            }
        }
        return result;
    }
    public void saveOutbound(Outbound value) throws Exception {
        files.write("exchanges/outbound/" + id(value.eventId()) + ".json", value);
        if (value.sourceEventId() != null)
            files.write("exchanges/replies/" + id(value.sourceEventId()) + "/" + id(value.eventId()) + ".json", value.eventId());
    }
    public Outbound outbound(String eventId) throws Exception { return files.read("exchanges/outbound/" + id(eventId) + ".json", Outbound.class); }
    public List<String> replies(String sourceEventId) throws Exception {
        Path dir = files.root().resolve("exchanges/replies/" + id(sourceEventId));

        if (Files.isSymbolicLink(dir)) throw new IllegalArgumentException("通信存档不能使用符号链接");
        try (var paths = files.files("exchanges/replies/" + id(sourceEventId))) {
            return paths.map(p -> p.getFileName().toString()).filter(n -> n.matches("[a-zA-Z0-9-]{1,64}\\.json"))
                    .map(n -> n.substring(0, n.length()-5)).sorted().limit(100).toList();
        }
    }
    public void linkReceivedAck(String outboundEventId, String inboundEventId) throws Exception {
        files.write("exchanges/received-acks/" + id(outboundEventId) + "/" + id(inboundEventId) + ".json", inboundEventId);
    }
    public List<String> receivedAcks(String outboundEventId) throws Exception {
        Path dir=files.root().resolve("exchanges/received-acks/" + id(outboundEventId));

        if(Files.isSymbolicLink(dir))throw new IllegalArgumentException("通信存档不能使用符号链接");
        try(var paths=files.files("exchanges/received-acks/" + id(outboundEventId))) {
            return paths.map(p->p.getFileName().toString()).filter(n->n.matches("[a-zA-Z0-9-]{1,64}\\.json"))
                    .map(n->n.substring(0,n.length()-5)).sorted().limit(100).toList();
        }
    }
    public void saveMdn(Mdn value) throws Exception { files.write("exchanges/mdn/" + id(value.eventId()) + ".json", value); }
    public Mdn mdn(String eventId) throws Exception { return files.read("exchanges/mdn/" + id(eventId) + ".json", Mdn.class); }
}
