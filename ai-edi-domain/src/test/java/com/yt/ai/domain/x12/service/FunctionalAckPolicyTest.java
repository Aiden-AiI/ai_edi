package com.yt.ai.domain.x12.service;
import com.yt.ai.domain.translation.model.valobj.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class FunctionalAckPolicyTest {
    X12Transaction ack(X12Segment... segments) { return new X12Transaction("997","0001",List.of(segments)); }
    @Test void oldMatchedRejectionsAreNeverDisplayedAsAccepted() {
        assertEquals("ACK_REJECTED",FunctionalAckPolicy.receiptStatus("ACK_RECEIVED","AK9=R; source=old"));
        assertEquals("ACK_ACCEPTED_WITH_ERRORS",FunctionalAckPolicy.receiptStatus("ACK_RECEIVED","AK9=E; source=old"));
        assertEquals("ACK_UNVERIFIED",FunctionalAckPolicy.receiptStatus("ACK_RECEIVED",""));
    }
    @Test void pasted856AckAcceptsAndControlsMatchDespiteZeroPadding() {
        var result=FunctionalAckPolicy.read(ack(X12Segment.of("AK1","SH","0008"),X12Segment.of("AK2","856","0008"),X12Segment.of("AK5","A"),X12Segment.of("AK9","A","1","1","1")),List.of(new FunctionalAckPolicy.Transaction("856","8")));
        assertEquals("8",result.groupControl());assertEquals("ACK_RECEIVED",result.status());
    }
    @Test void partialAndGroupOnlyRepliesDoNotRequireEveryAk2() {
        var expected=List.of(new FunctionalAckPolicy.Transaction("850","1"),new FunctionalAckPolicy.Transaction("850","2"));
        var result=FunctionalAckPolicy.read(ack(X12Segment.of("AK1","PO","1"),X12Segment.of("AK2","850","1"),X12Segment.of("AK5","A"),X12Segment.of("AK2","850","2"),X12Segment.of("AK5","R"),X12Segment.of("AK9","P","2","2","1")),expected);
        assertEquals("ACK_PARTIAL",result.status());
        assertEquals("ACK_RECEIVED",FunctionalAckPolicy.read(ack(X12Segment.of("AK1","PO","1"),X12Segment.of("AK9","A","2","2","2")),expected).status());
    }
    @Test void inconsistentAcceptanceAndUnknownTransactionsAreInvalid() {
        var expected=List.of(new FunctionalAckPolicy.Transaction("856","1"));
        assertThrows(IllegalArgumentException.class,()->FunctionalAckPolicy.read(ack(X12Segment.of("AK1","SH","1"),X12Segment.of("AK2","856","1"),X12Segment.of("AK5","R"),X12Segment.of("AK9","A","1","1","1")),expected));
        assertThrows(IllegalArgumentException.class,()->FunctionalAckPolicy.read(ack(X12Segment.of("AK1","SH","1"),X12Segment.of("AK2","856","2"),X12Segment.of("AK5","A"),X12Segment.of("AK9","A","1","1","1")),expected));
        assertThrows(IllegalArgumentException.class,()->FunctionalAckPolicy.read(ack(X12Segment.of("AK1","SH","1"),X12Segment.of("AK9","A","1","1","2")),expected));
    }
}
