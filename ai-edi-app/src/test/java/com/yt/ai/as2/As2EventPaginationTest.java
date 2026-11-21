package com.yt.ai.as2;

import com.fasterxml.jackson.core.TreeNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.domain.translation.service.X12TestMessageGenerator;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.HexFormat;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;

class As2EventPaginationTest {
    @TempDir Path dir;
    final ObjectMapper json = new ObjectMapper();
    As2FileStore files;
    As2Runtime runtime;
    AiEvidenceRepository repository;
    DataSource ds;

    @BeforeEach void setup() {
        files = new As2FileStore(dir, json);
        ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var database = PersistenceTestSupport.orderDatabase(ds, json);
        repository = PersistenceTestSupport.evidence(ds, json, database, dir.toString());
        repository.repair();
        var helper = new Order850RuntimeTest();
        var partner = helper.partner();
        partner.setAs2Id("PEER_AS2"); partner.setSelfAs2Id("SELF_AS2");
        runtime = new As2Runtime(helper.partners(partner), json, dir.toString(), "test-password-long");
        runtime.attachEvidence(repository);
    }

    @AfterEach void close() { repository.close(); }

    void save(String id, String partner, String direction, String message, String status,
            long time, String detail, List<String> types, List<String> orders) throws Exception {
        files.write("events/" + id + ".json", new As2Runtime.Event(id, partner, direction,
                message, status, Instant.ofEpochMilli(time).toString(), detail, "hash", 1));
        var meta = new As2Runtime.MessageMetadata(types, orders);
        files.write("metadata/" + id + ".json", meta);
        repository.index(files.read("events/" + id + ".json", As2Runtime.Event.class), meta);
    }

    As2Runtime.EventPage page(String direction, String type, String query, String status, int page, int size) throws Exception {
        return runtime.eventsPage("TEST", direction, type, query, status, page, size);
    }

    @Test void filtersPartnerDirectionStatusAndExactDocumentType() throws Exception {
        save("a", "TEST", "IN", "m1", "RECEIVED", 1, "detail", List.of("850", "997"), List.of("ORDER1"));
        save("b", "TEST", "OUT", "m2", "MDN_VERIFIED", 2, "detail", List.of("850"), List.of("ORDER2"));
        save("c", "OTHER", "IN", "m3", "RECEIVED", 3, "detail", List.of("850"), List.of());
        save("d", "TEST", "IN", "m4", "DUPLICATE_RECEIVED", 4, "detail", List.of("860"), List.of());
        assertEquals(3, page(null, null, null, null, 1, 20).total());
        assertEquals(List.of("a"), page("IN", "850", null, "RECEIVED", 1, 20).items().stream().map(v -> v.event().id()).toList());
        assertEquals(1, page(null, "997", null, null, 1, 20).total());
        assertEquals(0, page(null, "855", null, null, 1, 20).total());
        assertEquals(0, page(null, null, null, "received", 1, 20).total());
    }

    @Test void searchPreservesLiteralCaseInsensitiveSubstringAndMetadataOrder() throws Exception {
        save("a", "TEST", "IN", null, "RECEIVED", 1, "Failure_%\"\\ 中文É", List.of("850"), List.of("SECOND", "FIRST"));
        for (String query : List.of(" NULL ", "failure_%", "\"\\", "中文", "é", "second first"))
            assertEquals(1, page(null, null, query, null, 1, 20).total(), query);
        assertEquals(0, page(null, null, "e", null, 1, 20).items().stream().filter(v -> !v.event().detail().contains("e") && !v.metadata().orderNumbers().toString().contains("E")).count());
        assertEquals(0, page(null, null, "' OR 1=1 --", null, 1, 20).total());
        assertEquals(List.of("SECOND", "FIRST"), page(null, null, null, null, 1, 20).items().get(0).metadata().orderNumbers());
    }

    @Test void everyDuplicateReceiptRemainsVisibleAndPagesDoNotOverlap() throws Exception {
        for (int i = 0; i < 125; i++) save("event-" + i, "TEST", "IN", "same-message",
                i == 0 ? "RECEIVED" : "DUPLICATE_RECEIVED", i, "same-content", List.of("850"), List.of("ORDER"));
        var first = page(null, null, null, null, 1, 50);
        var second = page(null, null, null, null, 2, 50);
        var third = page(null, null, null, null, 3, 50);
        assertEquals(125, first.total());
        var ids = new HashSet<String>();
        for (var p : List.of(first, second, third)) for (var item : p.items()) assertTrue(ids.add(item.event().id()));
        assertEquals(125, ids.size());
        assertEquals(25, third.items().size());
        assertTrue(page(null, null, null, null, 1000000, 100).items().isEmpty());
        assertEquals(124, page(null, null, null, "DUPLICATE_RECEIVED", 1, 20).total());
    }

    @Test void rejectsInvalidFiltersBeforeQuery() {
        assertThrows(IllegalArgumentException.class, () -> page("SIDE", null, null, null, 1, 20));
        assertThrows(IllegalArgumentException.class, () -> page(null, "85", null, null, 1, 20));
        assertThrows(IllegalArgumentException.class, () -> page(null, null, "x".repeat(257), null, 1, 20));
        assertThrows(IllegalArgumentException.class, () -> page(null, null, null, null, 0, 20));
    }
    @Test void readyPageUsesDatabaseEvenWhenArchiveAndMetadataCannotBeRead() throws Exception {
        save("a", "TEST", "IN", "m", "RECEIVED", 1, "DB detail", List.of("850"), List.of("O"));
        Files.writeString(files.pathForRead("events/a.json"), "corrupt archive");
        Files.delete(files.pathForRead("metadata/a.json"));
        var p = page(null, "850", "DB detail", null, 1, 20);
        assertEquals(1, p.total());
        assertEquals(List.of("O"), p.items().get(0).metadata().orderNumbers());
        assertFalse(json.writeValueAsString(p).contains("_searchHex"));
        assertFalse(json.writeValueAsString(p).contains("_metadata"));
    }

    @Test void equalTimestampsHaveStableIdTieBreaker() throws Exception {
        for (String id : List.of("a", "c", "b")) save(id, "TEST", "IN", "m", "RECEIVED", 1, "", List.of(), List.of());
        assertEquals(List.of("c", "b"), page(null, null, null, null, 1, 2).items().stream().map(v -> v.event().id()).toList());
        assertEquals("a", page(null, null, null, null, 2, 2).items().get(0).event().id());
    }

    @Test void repairsLegacyDatabaseOnlyRowWithoutArchive() throws Exception {
        var jdbc = new JdbcTemplate(ds);
        var event = new As2Runtime.Event("legacy", "TEST", "IN", "m", "RECEIVED", Instant.ofEpochMilli(1).toString(), "old detail", "h", 1);
        jdbc.update("INSERT INTO edi_as2_event_index VALUES(?,?,?,?,?,?,?,?,?)", "legacy", "TEST", "IN", "m", "h", "RECEIVED", 1L, ",850,", json.writeValueAsString(event));
        jdbc.update("INSERT INTO edi_event_order_link VALUES(?,?,?)", "legacy", "TEST", "OLD_ORDER");
        repository.requestIndexRebuild();
        assertThrows(IllegalStateException.class, () -> page(null, null, null, null, 1, 20));
        repository.repair(); repository.repair();
        var p = page(null, "850", "old_order", null, 1, 20);
        assertEquals(1, p.total());
        assertEquals(List.of("OLD_ORDER"), p.items().get(0).metadata().orderNumbers());
    }

    @Test void historyRepairCannotOverwriteNewLiveStatusOrMetadata() throws Exception {
        var index = PersistenceTestSupport.eventIndex(ds, json, files);
        var old = new As2Runtime.Event("race", "TEST", "OUT", "m", "SENDING", Instant.ofEpochMilli(1).toString(), "old", "h", 1);
        var meta = new As2Runtime.MessageMetadata(List.of("850"), List.of("OLD"));
        index.index(old, meta);
        String expected = new JdbcTemplate(ds).queryForObject("SELECT event_json FROM edi_as2_event_index WHERE id='race'", String.class);
        var current = new As2Runtime.Event("race", "TEST", "OUT", "m", "MDN_VERIFIED", old.timestamp(), "new", "h", 1);
        index.index(current, new As2Runtime.MessageMetadata(List.of("997"), List.of("NEW")));
        assertFalse(index.indexHistorical(old, meta, expected));
        index.repair();
        var p = index.page("TEST", null, "997", "NEW", null, 1, 20);
        assertEquals("MDN_VERIFIED", p.items().get(0).event().status());
        assertEquals(List.of("NEW"), p.items().get(0).metadata().orderNumbers());
        assertEquals(0, index.page("TEST", null, null, "OLD", null, 1, 20).total());
        index.close();
    }

    @Test void historicalMissingMetadataIsRecoveredFromOriginalX12() throws Exception {
        var helper = new Order850RuntimeTest();
        var raw = X12TestMessageGenerator.generate(helper.partner(), X12TestMessageGenerator.Direction.INBOUND).content().getBytes(StandardCharsets.UTF_8);
        files.write("events/history.json", new As2Runtime.Event("history", "TEST", "IN", "m", "RECEIVED", Instant.ofEpochMilli(1).toString(), "", "h", raw.length));
        files.write("inbox/history.json", new As2Runtime.StoredPayload("m", "h", raw, true, true));
        repository.indexFailed(); repository.repair();
        var p = page(null, "850", null, null, 1, 20);
        assertEquals(1, p.total());
        assertFalse(p.items().get(0).metadata().orderNumbers().isEmpty());
        assertTrue(Files.exists(files.pathForRead("metadata/history.json")));
    }

    @Test void corruptedFileIsVisibleAsRepairFailureAndRecoversAfterCorrection() throws Exception {
        Files.createDirectories(dir.resolve("events"));
        Files.writeString(dir.resolve("events/broken.json"), "invalid json");
        repository.requestIndexRebuild(); repository.repair();
        var error = assertThrows(IllegalStateException.class, () -> page(null, null, null, null, 1, 20));
        assertTrue(error.getMessage().contains("回填失败"));
        files.write("events/broken.json", new As2Runtime.Event("broken", "TEST", "IN", "m", "RECEIVED", Instant.ofEpochMilli(1).toString(), "recovered", "h", 1));
        repository.repair();
        assertEquals(1, page(null, null, "recovered", null, 1, 20).total());
    }

    @Test void historicalRepairIsBoundedAndNeverReportsPartialIndexAsAnEmptyPage() throws Exception {
        for (int i = 0; i < 2001; i++) files.write("events/batch-" + i + ".json",
                new As2Runtime.Event("batch-" + i, "TEST", "IN", "m", "RECEIVED", Instant.ofEpochMilli(i).toString(), "", "h", 1));
        repository.indexFailed(); repository.repair();
        assertThrows(IllegalStateException.class, () -> page(null, null, null, null, 1, 20));
        var jdbc = new JdbcTemplate(ds);
        assertEquals(2000, jdbc.queryForObject("SELECT COUNT(*) FROM edi_as2_event_index", Integer.class));
        repository.repair();
        assertEquals(2001, page(null, null, null, null, 1, 20).total());
    }

    @Test void missingArchiveMetadataDoesNotEraseExistingDatabaseProjection() throws Exception {
        save("a", "TEST", "OUT", "m", "MDN_VERIFIED", 1, "", List.of("997"), List.of("SECOND", "FIRST"));
        Files.delete(files.pathForRead("metadata/a.json"));
        repository.repair();
        var p = page(null, "997", "second first", null, 1, 20);
        assertEquals(1, p.total());
        assertEquals(List.of("SECOND", "FIRST"), p.items().get(0).metadata().orderNumbers());
    }

    @Test void tenThousandRowsDecodeOnlyTheRequestedPage() throws Exception {
        var jdbc = new JdbcTemplate(ds);
        var batch = new ArrayList<Object[]>();
        for (int i = 0; i < 10000; i++) {
            String id = "db-" + i;
            var event = new As2Runtime.Event(id, "TEST", "IN", "m", "RECEIVED", Instant.ofEpochMilli(i).toString(), "detail", "h", 1);
            ObjectNode value = json.valueToTree(event);
            value.set("_metadata", json.valueToTree(new As2Runtime.MessageMetadata(List.of("850"), List.of("O"))));
            value.put("_searchHex", HexFormat.of().formatHex("m detail O".toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)));
            batch.add(new Object[]{id, "TEST", "IN", "m", "h", "RECEIVED", (long)i, ",850,", json.writeValueAsString(value)});
        }
        jdbc.batchUpdate("INSERT INTO edi_as2_event_index VALUES(?,?,?,?,?,?,?,?,?)", batch);
        var mapper = Mockito.spy(json);
        try (var index = PersistenceTestSupport.eventIndex(ds, mapper, files)) {
            index.repair();
            Mockito.clearInvocations(mapper);
            long started = System.nanoTime();
            var p = index.page("TEST", null, null, null, null, 1, 20);
            double firstMs = (System.nanoTime() - started) / 1000000.0;
            assertEquals(10000, p.total());
            assertEquals(20, p.items().size());
            Mockito.verify(mapper, Mockito.times(20)).treeToValue(ArgumentMatchers.any(TreeNode.class), ArgumentMatchers.eq(As2Runtime.Event.class));
            started = System.nanoTime();
            for (int i = 0; i < 20; i++) assertEquals(10000, index.page("TEST", null, null, null, null, i + 1, 20).total());
            double averageMs = (System.nanoTime() - started) / 20000000.0;
            System.out.printf(Locale.ROOT, "EVENT_PAGE_PROBE rows=10000 size=20 firstMs=%.3f averageMs=%.3f samples=20%n", firstMs, averageMs);
        }
    }

    @Test void databaseIndexFailureKeepsReceiptFileAndRepairsAfterDatabaseRecovery() throws Exception {
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("ALTER TABLE edi_as2_event_index RENAME TO temporarily_unavailable");
        try {
            runtime.recordReceiveFailure(Map.of("AS2-From", List.of("PEER_AS2"),
                    "AS2-To", List.of("SELF_AS2"), "Message-ID", List.of("receipt-during-outage")),
                    "RECEIVE_REJECTED", "durable failure receipt", 1);
            assertThrows(IllegalStateException.class, () -> page(null, null, null, null, 1, 20));
            try (var paths = files.files("events")) { assertEquals(1, paths.count()); }
        } finally {
            jdbc.execute("ALTER TABLE temporarily_unavailable RENAME TO edi_as2_event_index");
        }
        repository.repair();
        var p = page("IN", null, "receipt-during-outage", "RECEIVE_REJECTED", 1, 20);
        assertEquals(1, p.total());
        assertEquals("durable failure receipt", p.items().get(0).event().detail());
    }

}
