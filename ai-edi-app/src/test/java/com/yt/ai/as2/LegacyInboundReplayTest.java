package com.yt.ai.as2;
import com.yt.ai.types.exception.AppException;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;
import org.springframework.dao.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Deterministic Java concurrency model; does not claim to verify MySQL behavior. */
class LegacyInboundReplayTest extends LegacyInboundReplayFixture {
    @Test void sequentialSameBytesReturnsOriginalWithoutNewFrozenFiles() throws Exception {
        var first=ingest("same",payload);var again=ingest("same",payload);
        assertEquals(first,again);assertEquals(2,frozenFileCount());
        verify(messages,times(2)).save(any());
    }
    @Test void simultaneousSameBytesBothReturnOriginalBusinessResult() throws Exception {
        synchronizeFirstQueries();var results=compete(()->ingest("same",payload),()->ingest("same",payload));
        assertEquals(results.get(0),results.get(1));assertEquals(1,collisions.get());
        assertEquals(4,frozenFileCount(),"Losing prepared files remain as diagnostic evidence");
    }
    @Test void sameIdDifferentBytesNeverReturnsIdempotentSuccess() {
        ingest("same",payload);assertThrows(AppException.class,()->ingest("same",changedPayload()));
    }
    @Test void concurrentMdnMatchesCommittedBusinessOutcome() throws Exception {
        synchronizeFirstQueries();var responses=compete(()->mdn("same",payload),()->mdn("same",payload));
        assertTrue(responses.stream().noneMatch(x->x.contains("processed/error")));assertNotNull(committed.get());
    }
    @Test void unrelatedUniqueConstraintIsNotConvertedToSuccess() {
        doThrow(duplicate("uk_message_no")).when(messages).save(any());
        assertThrows(DuplicateKeyException.class,()->ingest("id",payload));
    }
    @Test void unknownDatabaseFailurePropagatesAndMdnIsNegative() {
        doThrow(new DataAccessResourceFailureException("injected database failure")).when(messages).save(any());
        assertThrows(DataAccessResourceFailureException.class,()->ingest("id",payload));
        assertTrue(mdn("other",payload).contains("processed/error"));assertNull(committed.get());
    }
    @Test void tamperedFrozenEvidenceCannotBeReplayed() throws Exception {
        ingest("same",payload);
        try(var in=files.open(committed.get().getPayloadPath())){assertArrayEquals(payload,in.readAllBytes());}
        try(var out=Files.newOutputStream(directory.resolve(committed.get().getPayloadPath()))){out.write(changedPayload());}
        assertThrows(AppException.class,()->ingest("same",payload));
    }
    @Test void unavailableFrozenEvidenceCannotBeReplayed() throws Exception {
        ingest("same",payload);files.delete(committed.get().getPayloadPath());assertThrows(AppException.class,()->ingest("same",payload));
    }
}
