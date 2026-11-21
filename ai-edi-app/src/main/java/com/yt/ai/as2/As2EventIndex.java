package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.types.observability.TechnicalFailure;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;

/** Database projection of durable AS2 files. List queries never read the file store. */
@Slf4j
final class As2EventIndex implements AutoCloseable {
    private static final int REPAIR_BATCH = 2000;
    private final IEventIndexRepository repository;
    private final ObjectMapper json;
    private final As2FileStore files;
    private final AtomicLong failures = new AtomicLong();
    private final Object readiness = new Object();
    private volatile boolean complete;
    private volatile String error = "事件索引正在回填，请稍后重试";
    private Stream<Path> directory;
    private final String archiveKey;
    private boolean bootstrapped;
    private Iterator<Path> cursor;
    private long cycleFailures;

    As2EventIndex(IEventIndexRepository repository, ObjectMapper json, As2FileStore files) {
        this.repository=repository;
        this.json=json;
        this.files=files;
        archiveKey = As2FileStore.hash(files.root().toString().getBytes(StandardCharsets.UTF_8));
        bootstrapped = repository.bootstrapped(archiveKey);
        try { complete = bootstrapped && !pending(); if (complete) error = ""; }
        catch (IOException e) { error = "事件索引待修复"; }

    }

    boolean complete() { return complete; }
    String error() { return error; }

    void failed() {
        synchronized (readiness) {
            failures.incrementAndGet();
            complete = false;
            error = "事件索引待修复，请稍后重试；原始报文仍保留";
        }
    }

    void index(As2Runtime.Event event, As2Runtime.MessageMetadata metadata) {
        write(event, metadata, null, false);
    }

    // expected is read before the source file: a concurrent live update must win.
    boolean indexHistorical(As2Runtime.Event event, As2Runtime.MessageMetadata metadata, String expected) {
        return write(event, metadata, expected, true);
    }

    private boolean write(As2Runtime.Event event, As2Runtime.MessageMetadata metadata,
            String expected, boolean historical) {
        var meta = metadata == null ? new As2Runtime.MessageMetadata(List.of(), List.of()) : metadata;
        String types = "," + String.join(",", meta.docTypes()) + ",";
        long time = Instant.parse(event.timestamp()).toEpochMilli();
        String document = document(event, meta);
        var entry = new IEventIndexRepository.Entry(event.id(),event.partnerCode(),event.direction(),event.messageId(),event.payloadHash(),event.status(),time,types,document);
        boolean saved = repository.save(entry,meta.orderNumbers(),expected,historical);
        if (saved) try { files.indexed(event.id(), event); }
        catch (IOException e) { throw new UncheckedIOException(e); }
        return saved;
    }

    private String document(As2Runtime.Event event, As2Runtime.MessageMetadata metadata) {
        ObjectNode value = json.valueToTree(event);
        value.set("_metadata", json.valueToTree(metadata));
        String search = (String.valueOf(event.messageId()) + " " + event.detail() + " "
                + String.join(" ", metadata.orderNumbers())).toLowerCase(Locale.ROOT);
        // Hex preserves exact literal Unicode substring matching across JSON escaping and DB collations.
        value.put("_searchHex", HexFormat.of().formatHex(search.getBytes(StandardCharsets.UTF_8)));
        try { return json.writeValueAsString(value); }
        catch (Exception ex) { throw new IllegalStateException("Cannot encode event index", ex); }
    }

    As2Runtime.Event decodeEvent(String document) {
        try {
            ObjectNode value = (ObjectNode) json.readTree(document);
            value.remove(List.of("_metadata", "_searchHex"));
            return json.treeToValue(value, As2Runtime.Event.class);
        } catch (Exception ex) { throw new IllegalStateException("Cannot decode event index", ex); }
    }

    private As2Runtime.EventView decodeView(String document) {
        try {
            var value = json.readTree(document);
            if (!value.has("_metadata") || !value.has("_searchHex"))
                throw new IllegalStateException("事件索引格式待回填，请稍后重试");
            return new As2Runtime.EventView(decodeEvent(document),
                    json.treeToValue(value.get("_metadata"), As2Runtime.MessageMetadata.class));
        } catch (Exception ex) { throw new IllegalStateException("事件索引读取失败，请核对索引修复状态", ex); }
    }

    As2Runtime.EventPage page(String partner, String direction, String type, String query,
            String status, int page, int size) {
        if (!complete) throw new IllegalStateException(error);
        long observedFailures = failures.get();
        var result=repository.page(new IEventIndexRepository.Query(partner,direction,type,query,status,page,size));
        if (!complete || failures.get() != observedFailures) throw new IllegalStateException(error);
        return new As2Runtime.EventPage(result.documents().stream().map(this::decodeView).toList(),result.total(),page,size);
    }

    As2Runtime.EventCursorPage cursorPage(IEventIndexRepository.CursorQuery query) {
        if(!complete)throw new IllegalStateException(error);
        long observed=failures.get(); var page=repository.cursorPage(query);
        if(!complete||observed!=failures.get())throw new IllegalStateException(error);
        return new As2Runtime.EventCursorPage(page.documents().stream().map(this::decodeView).toList(),page.nextCursor(),page.hasMore(),page.since(),page.until());
    }
    synchronized void requestRebuild() {
        closeCursor(); repository.bootstrapState(archiveKey, false);
        bootstrapped = false; complete = false; error = "事件索引正在回填，请稍后重试";
    }
    private boolean pending() throws IOException {
        try (var paths = files.files("index-pending")) { return paths.findAny().isPresent(); }
    }
    synchronized void repair() {
        try {
            long observed = failures.get();
            if (!bootstrapped) {
                if (cursor == null) { cycleFailures = observed; directory = files.files("events"); cursor = directory.iterator(); }
                int count = 0;
                while (count++ < REPAIR_BATCH && cursor.hasNext()) {
                    Path path = cursor.next();
                    String id = path.getFileName().toString().replaceFirst("\\.json$", "");
                    String expected = current(id);
                    var event = files.read("events/" + id + ".json", As2Runtime.Event.class);
                    if (event == null) throw new IllegalStateException("Missing event file");
                    indexHistorical(event, metadata(event, null, expected), expected);
                }
                if (cursor.hasNext()) return;
                var legacy = repository.legacy(REPAIR_BATCH);
                for (var row : legacy) {
                    var event = decodeEvent(row.documentJson());
                    indexHistorical(event, metadata(event, row.docTypes(), row.documentJson()), row.documentJson());
                }
                if (!legacy.isEmpty()) return;
                closeCursor();
                if (failures.get() != cycleFailures) return;
                repository.bootstrapState(archiveKey, true); bootstrapped = true;
            }
            // Replay only unfinished projections. Completed archives are never enumerated on restart.
            try (var paths = files.files("index-pending")) {
                var iterator = paths.iterator(); int count = 0;
                while (count++ < REPAIR_BATCH && iterator.hasNext()) {
                    String filename = iterator.next().getFileName().toString();
                    var intent = files.read("index-pending/" + filename, Map.class);
                    if (intent == null) continue;
                    Object rawId=intent.get("eventId");
                    if (!(rawId instanceof String) || !rawId.toString().matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalStateException("Invalid pending event");
                    String id=rawId.toString();
                    String expected = current(id);
                    var event = files.read("events/" + id + ".json", As2Runtime.Event.class);
                    if (event != null) indexHistorical(event, metadata(event, null, expected), expected);
                    // An unpublished intent cannot have acknowledged a durable event. New revisions use independent markers.
                    files.removePending(filename);
                }
            }
            synchronized (readiness) {
                complete = failures.get() == observed && !pending();
                error = complete ? "" : "事件索引待修复，请稍后重试";
            }
        } catch (Exception ex) {
            log.warn("EDI_FAILURE stage=event-index-repair evidence={}", TechnicalFailure.capture(ex));
            failed(); error = "事件索引回填失败，请检查数据库及文件存储"; closeCursor();
        }
    }

    private String current(String id) { return repository.current(id); }

    private As2Runtime.MessageMetadata metadata(As2Runtime.Event event, String fallbackTypes, String expected) throws Exception {
        var saved = files.read("metadata/" + event.id() + ".json", As2Runtime.MessageMetadata.class);
        if (saved != null) return saved;
        var payload = "IN".equals(event.direction())
                ? files.read("inbox/" + event.id() + ".json", As2Runtime.StoredPayload.class) : null;
        if (payload != null) {
            var meta = As2Runtime.classify(payload.payload());
            files.write("metadata/" + event.id() + ".json", meta);
            return meta;
        }
        if (expected != null) {
            var prior = json.readTree(expected).get("_metadata");
            if (prior != null) return json.treeToValue(prior, As2Runtime.MessageMetadata.class);
            if (fallbackTypes == null) {
                fallbackTypes = repository.docTypes(event.id());
            }
        }
        var types = fallbackTypes == null ? List.<String>of() : Arrays.stream(fallbackTypes.split(",")).filter(s -> !s.isEmpty()).toList();
        var orders = repository.orderNumbers(event.id());
        return new As2Runtime.MessageMetadata(types, orders);
    }

    private void closeCursor() {
        try { if (directory != null) directory.close(); }
        catch (Exception ignored) { /* The next scan opens a fresh directory. */ }
        directory = null; cursor = null;
    }

    @Override public synchronized void close() { closeCursor(); }
}
