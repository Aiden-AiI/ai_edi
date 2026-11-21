package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.order.model.Order850Models.Job;
import com.yt.ai.domain.order.model.Order850Models.Run;
import com.yt.ai.domain.order.model.Order850Models.Source;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/**
 * Bounded, resumable file migration and startup queue repair; never dispatches orders.
 */
final class OrderLegacyMigration implements AutoCloseable {
    private static final int REPAIR_BATCH=2000;
    private Stream<Path> scan;
    private Iterator<Path> scanCursor;
    private boolean queueBootstrapped;

    private final As2FileStore store;

    private final ObjectMapper json;

    private final Order850Database database;

    OrderLegacyMigration(As2FileStore store, ObjectMapper json, Order850Database database) {
        this.store = store;
        this.json = json;
        this.database = database;
        try { var state=store.read("queue-bootstrap.json",Map.class); queueBootstrapped=state!=null&&Integer.valueOf(1).equals(state.get("version")); }
        catch(IOException e){throw new UncheckedIOException(e);}
    }

    void migrate(boolean importLegacyFiles) throws Exception {
        if (importLegacyFiles)
            migrateLegacyFiles();
        repairQueue();
    }

    synchronized void repairQueue() throws Exception {
        try {
            if(scanCursor==null){scan=store.files(queueBootstrapped?"queue-pending":"inbox");scanCursor=scan.iterator();}
            int count=0;
            while(count++<REPAIR_BATCH&&scanCursor.hasNext()) {
                String id=scanCursor.next().getFileName().toString().replaceFirst("\\.json$","");
                var event=store.read("events/"+id+".json",As2Runtime.Event.class);
                // Keep unpublished intents: removing one could race a receiver publishing its receipt.
                if(event==null||store.read("receipts/"+id+".json",As2Runtime.StoredReceipt.class)==null)continue;
                var source=database.source(id);
                if(source==null||Set.of("WAITING_CONFIG","WAITING_WORKFLOW","PROCESSING_ERROR").contains(source.status()))database.enqueue(id,event.partnerCode(),event.messageId());
                store.queued(id);
            }
            if(!scanCursor.hasNext()) {
                close();
                if(!queueBootstrapped){store.write("queue-bootstrap.json",Map.of("version",1));queueBootstrapped=true;}
            }
        } catch(Exception failure){close();throw failure;}
    }

    private void migrateLegacyFiles() throws Exception {
        if (database.migrated())
            return;
        for (String directory : List.of("order850/jobs", "order850/sources", "order850/runs")) {
            if (!migrateLegacyDirectory(directory))
                return;
        }
        database.migrateBatch(() -> {
            database.migrationDone();
            return null;
        });
    }

    private boolean migrateLegacyDirectory(String directory) throws Exception {
        Path folder = store.root().resolve(directory);
        if (!Files.exists(folder))
            return true;
        List<Runnable> pending = new ArrayList<>();
        long preparedBytes = 0;
        try (var files = Files.newDirectoryStream(folder, "*.json")) {
            for (Path file : files) {
                preparedBytes += Files.size(file);
                pending.add(prepareLegacyWrite(directory, file.getFileName().toString()));
                if (pending.size() >= 100 || preparedBytes >= 16L * 1024 * 1024) {
                    if (!commitLegacyBatch(pending))
                        return false;
                    pending.clear();
                    preparedBytes = 0;
                }
            }
        }
        return pending.isEmpty() || commitLegacyBatch(pending);
    }

    private boolean commitLegacyBatch(List<Runnable> prepared) {
        var batch = List.copyOf(prepared);
        return database.migrateBatch(() -> {
            batch.forEach(Runnable::run);
            return null;
        });
    }

    private Runnable prepareLegacyWrite(String directory, String filename) throws Exception {
        String path = directory + "/" + filename;
        return switch(directory) {
            case "order850/jobs" ->
                {
                    var original = store.read(path, Job.class);
                    var job = "DISPATCHING".equals(original.status()) ? new Job(original.id(), original.sourceId(), original.partnerCode(), original.orderId(), original.usageIndicator(), original.payloadHash(), original.body(), "UNCONFIRMED", "历史执行状态待核对，禁止自动重发", original.timestamp()) : original;
                    String body = json.writeValueAsString(job.body());
                    yield () -> database.insertJob(job, body);
                }
            case "order850/sources" ->
                {
                    var source = store.read(path, Source.class);
                    yield () -> {
                        if (database.source(source.id()) == null)
                            database.source(source);
                    };
                }
            case "order850/runs" ->
                {
                    var run = store.read(path, Run.class);
                    yield () -> {
                        if (database.run(run.id()) == null)
                            database.run(run);
                    };
                }
            default ->
                throw new IllegalArgumentException("Unknown legacy storage directory");
        };
    }

    @Override public synchronized void close() {
        if(scan!=null)scan.close();scan=null;scanCursor=null;
    }
}
