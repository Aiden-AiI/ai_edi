package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.translation.adapter.repository.IControlNumberRepository;
import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.service.ack.FunctionalAck997Builder;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository;
import com.yt.ai.domain.x12.service.FunctionalAckPolicy;
import com.yt.ai.infrastructure.translation.StaediTranslationService;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import com.yt.ai.types.enums.EdiEnum;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.dao.DataAccessResourceFailureException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Runtime/CAS contract tests with a deterministic repository model, not MySQL verification. */
class X12AckCasTest {
    @TempDir Path directory;
    final Order850RuntimeTest fixtures = new Order850RuntimeTest();
    final ObjectMapper json = new ObjectMapper();
    final AtomicReference<IX12ProtocolRepository.Expected> persisted = new AtomicReference<>();
    final Map<String, String> audits = new ConcurrentHashMap<>();
    final Map<String, String> details = new ConcurrentHashMap<>();
    IX12ProtocolRepository repository;
    X12Runtime runtime;
    StaediTranslationService translation;
    As2FileStore store;
    As2Runtime as2;
    X12Interchange outbound;

    @BeforeEach void setUp() {
        repository = mock(IX12ProtocolRepository.class);
        as2 = mock(As2Runtime.class);
        var numbers = mock(IControlNumberRepository.class);
        var sequence = new AtomicLong();
        when(numbers.next(anyString(), any(), any())).thenAnswer(call -> sequence.incrementAndGet());
        translation = new StaediTranslationService(numbers);
        store = new As2FileStore(directory, json);
        runtime = new X12Runtime(fixtures.partners(fixtures.partner()), repository, json, as2,
                translation, mock(Order850Database.class), mock(X12ProtocolStore.class), directory.toString());
        selectOutbound(EdiEnum.DocType.PO_850);
        when(repository.expected(anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(call -> List.of(persisted.get()));
        when(repository.forEvents(anyList())).thenAnswer(call -> List.of(persisted.get()));
        when(repository.acknowledge(anyString(), anyString(), anyString(), anyLong())).thenAnswer(call -> {
            synchronized (persisted) {
                var old = persisted.get();
                if (!Set.of("WAITING_997", "ACK_TIMEOUT").contains(old.status())) return 0;
                persisted.set(withState(old, call.getArgument(1), call.getArgument(2)));
                return 1;
            }
        });
        doAnswer(call -> {
            audits.put(call.getArgument(0), call.getArgument(1));
            details.put(call.getArgument(0), call.getArgument(2));
            return null;
        }).when(repository).finish(anyString(), anyString(), anyString(), anyLong());
    }

    @AfterEach void close() { runtime.close(); }

    void selectOutbound(EdiEnum.DocType type) {
        outbound = translation.wrapOutbound(fixtures.partner(), type, List.of(X12Segment.of("REF", "IA", "fixture")));
        var group = outbound.groups().get(0);
        String transactions = json.valueToTree(group.transactions().stream()
                .map(t -> new FunctionalAckPolicy.Transaction(t.transactionSetCode(), t.controlNumber()))
                .toList()).toString();
        persisted.set(new IX12ProtocolRepository.Expected("expected", "TEST", "outbound-event",
                group.functionalId(), group.controlNumber(), "T", "WAITING_997", "Awaiting 997", 0, 1, transactions));
    }

    static IX12ProtocolRepository.Expected withState(IX12ProtocolRepository.Expected old, String state, String detail) {
        return new IX12ProtocolRepository.Expected(old.id(), old.partner(), old.event(), old.functionalId(),
                old.groupControl(), old.usage(), state, detail, old.dueAt(), old.updatedAt() + 1, old.transactionsJson());
    }

    String receive(String outcome) throws Exception {
        var peer = fixtures.partner();
        peer.setSelfIsaId("PEER"); peer.setIsaId("SELF");
        peer.setSelfGsId("PEER"); peer.setGsId("SELF");
        var ack = translation.wrapOutbound(peer, EdiEnum.DocType.FUNCTIONAL_ACK_997,
                FunctionalAck997Builder.build(outbound, List.of()));
        var bytes = new ByteArrayOutputStream();
        translation.writeTo(ack, bytes);
        String wire = bytes.toString(StandardCharsets.UTF_8);
        if (!outcome.equals("A")) {
            wire = wire.replace("AK5*A", "AK5*" + outcome)
                    .replace("AK9*A*1*1*1", "AK9*" + outcome + "*1*1*" + (outcome.equals("E") ? "1" : "0"));
        }
        byte[] payload = wire.getBytes(StandardCharsets.UTF_8);
        String source = As2FileStore.hash(payload);
        store.write("inbox/" + source + ".json", new As2Runtime.StoredPayload("M", source, payload, true, true));
        return source;
    }

    void process(String source) { runtime.process(source, "TEST", source, true); }

    @ParameterizedTest
    @EnumSource(value = EdiEnum.DocType.class, names = {"PO_850", "PO_ACK_855", "ASN_856", "INVENTORY_846"})
    void firstConfirmationKeepsAllFourWorkflowEvidence(EdiEnum.DocType type) throws Exception {
        selectOutbound(type);
        String source = receive("A");
        byte[] frozen = store.read("inbox/" + source + ".json", As2Runtime.StoredPayload.class).payload();
        process(source);
        assertEquals("ACK_RECEIVED", persisted.get().status());
        assertEquals("ACK_MATCHED", audits.get(source));
        assertTrue(persisted.get().detail().contains("source=" + source));
        assertArrayEquals(frozen, store.read("inbox/" + source + ".json", As2Runtime.StoredPayload.class).payload());
        verify(repository, never()).forEvents(anyList());
        verify(as2).linkPortCommunication("TEST", type.getCode(), source, "outbound-event");
        verify(as2).capturePortCommunication("TEST", type.getCode(), source);
        verify(as2, never()).sendFunctionalAck(anyString(), any(), anyString());
    }

    @Test void identicalReplayDoesNotOverwriteFirstConfirmationEvidence() throws Exception {
        String first = receive("A"); process(first);
        var committed = persisted.get();
        String replay = receive("A"); process(replay);
        assertEquals("ACK_MATCHED", audits.get(replay));
        assertEquals(committed, persisted.get());
        verify(repository).forEvents(List.of("outbound-event"));
    }

    @Test void sequentialConflictingOutcomeIsAnErrorAndKeepsOriginal() throws Exception {
        process(receive("A")); var committed = persisted.get();
        String rejected = receive("R"); process(rejected);
        assertEquals("ACK_ERROR", audits.get(rejected));
        assertTrue(details.get(rejected).contains("冲突"));
        assertEquals(committed, persisted.get());
    }

    @Test void contradictoryConcurrentReceiptsCannotBothMatch() throws Exception {
        concurrentReceipts("A", "R");
        assertEquals(1, audits.values().stream().filter("ACK_MATCHED"::equals).count());
        assertEquals(1, audits.values().stream().filter("ACK_ERROR"::equals).count());
        assertTrue(Set.of("ACK_RECEIVED", "ACK_REJECTED").contains(persisted.get().status()));
        assertTrue(details.values().stream().anyMatch(detail -> detail.contains("冲突")));
        verify(repository).forEvents(List.of("outbound-event"));
    }

    @Test void sameConcurrentBusinessOutcomeIsIdempotent() throws Exception {
        concurrentReceipts("A", "A");
        assertEquals(2, audits.values().stream().filter("ACK_MATCHED"::equals).count());
        verify(repository).forEvents(List.of("outbound-event"));
    }

    void concurrentReceipts(String one, String two) throws Exception {
        String first = receive(one), second = receive(two);
        var rendezvous = new CyclicBarrier(2);
        when(repository.expected(anyString(), anyString(), anyString(), anyString())).thenAnswer(call -> {
            var snapshot = persisted.get();
            rendezvous.await(5, TimeUnit.SECONDS); // Both workers read the same pending version before either CAS.
            return List.of(snapshot);
        });
        var executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> a = executor.submit(() -> process(first));
            Future<?> b = executor.submit(() -> process(second));
            a.get(10, TimeUnit.SECONDS); b.get(10, TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); }
    }

    @Test void zeroRowsMustUsePersistedTerminalInsteadOfPendingSnapshot() throws Exception {
        var pending = persisted.get();
        when(repository.expected(anyString(), anyString(), anyString(), anyString())).thenReturn(List.of(pending));
        persisted.set(withState(pending, "ACK_REJECTED", "AK9=R; source=winner"));
        doReturn(0).when(repository).acknowledge(anyString(), anyString(), anyString(), anyLong());
        String source = receive("A"); process(source);
        assertEquals("ACK_ERROR", audits.get(source));
        assertEquals("ACK_REJECTED", persisted.get().status());
        verify(repository).forEvents(List.of("outbound-event"));
    }

    @Test void zeroRowsWithMissingExpectedIsNotSuccessful() throws Exception {
        doReturn(0).when(repository).acknowledge(anyString(), anyString(), anyString(), anyLong());
        when(repository.forEvents(anyList())).thenReturn(List.of());
        String source = receive("A"); process(source);
        assertEquals("ACK_ERROR", audits.get(source));
    }

    @Test void zeroRowsStillPendingRequiresReview() throws Exception {
        doReturn(0).when(repository).acknowledge(anyString(), anyString(), anyString(), anyLong());
        String source = receive("A"); process(source);
        assertEquals("ACK_ERROR", audits.get(source));
        assertEquals("WAITING_997", persisted.get().status());
    }

    @Test void zeroRowsCannotUseAnotherGroupOnTheSameEvent() throws Exception {
        var row = persisted.get();
        var another = new IX12ProtocolRepository.Expected("other-group", row.partner(), row.event(),
                row.functionalId(), row.groupControl(), row.usage(), "ACK_RECEIVED", "AK9=A", 0, 2, row.transactionsJson());
        doReturn(0).when(repository).acknowledge(anyString(), anyString(), anyString(), anyLong());
        when(repository.forEvents(anyList())).thenReturn(List.of(another));
        String source = receive("A"); process(source);
        assertEquals("ACK_ERROR", audits.get(source));
    }

    @Test void unverifiableLegacyTerminalIsNotAReplaySuccess() throws Exception {
        persisted.set(withState(persisted.get(), "ACK_RECEIVED", "unknown legacy evidence"));
        String source = receive("A"); process(source);
        assertEquals("ACK_ERROR", audits.get(source));
    }

    @Test void updateExceptionCannotBeReportedAsMatched() throws Exception {
        doThrow(new DataAccessResourceFailureException("test database unavailable"))
                .when(repository).acknowledge(anyString(), anyString(), anyString(), anyLong());
        String source = receive("A"); process(source);
        assertEquals("ACK_ERROR", audits.get(source));
        assertEquals("WAITING_997", persisted.get().status());
        verify(repository, never()).forEvents(anyList());
    }

    @Test void rereadExceptionCannotBeReportedAsMatched() throws Exception {
        doReturn(0).when(repository).acknowledge(anyString(), anyString(), anyString(), anyLong());
        when(repository.forEvents(anyList())).thenThrow(new DataAccessResourceFailureException("test read unavailable"));
        String source = receive("A"); process(source);
        assertEquals("ACK_ERROR", audits.get(source));
    }

    @Test void unavailableFailureAuditPropagatesInsteadOfReturningSuccess() throws Exception {
        var failure = new DataAccessResourceFailureException("test database unavailable");
        doThrow(failure).when(repository).acknowledge(anyString(), anyString(), anyString(), anyLong());
        doThrow(failure).when(repository).finish(anyString(), anyString(), anyString(), anyLong());
        String source = receive("A");
        assertSame(failure, assertThrows(DataAccessResourceFailureException.class, () -> process(source)));
        assertFalse(audits.containsKey(source));
        assertEquals("WAITING_997", persisted.get().status());
    }

    @Test void timedOutExpectedStillAcceptsLateLegalConfirmation() throws Exception {
        persisted.set(withState(persisted.get(), "ACK_TIMEOUT", "timeout"));
        String source = receive("A"); process(source);
        assertEquals("ACK_RECEIVED", persisted.get().status());
        assertEquals("ACK_MATCHED", audits.get(source));
    }

    @Test void legacyAcceptedWithErrorsIsNormalizedForReplay() throws Exception {
        persisted.set(withState(persisted.get(), "ACK_RECEIVED", "AK9=E; source=legacy"));
        var committed = persisted.get();
        String source = receive("E"); process(source);
        assertEquals("ACK_MATCHED", audits.get(source));
        assertEquals(committed, persisted.get());
        verify(repository).forEvents(List.of("outbound-event"));
    }

    @Test void unexpectedAffectedRowCountIsNotSuccessful() throws Exception {
        doReturn(2).when(repository).acknowledge(anyString(), anyString(), anyString(), anyLong());
        String source = receive("A"); process(source);
        assertEquals("ACK_ERROR", audits.get(source));
    }
}
