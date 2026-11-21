package com.yt.ai.infrastructure.translation;

import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.translation.adapter.repository.IControlNumberRepository;
import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.model.valobj.X12Transaction;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.types.enums.EdiEnum;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class StaediTranslationServiceTest {

    private static final String SAMPLE_850 = """
            ISA*00*          *00*          *ZZ*NORTHWINDDIST  *ZZ*YTSUPPLY       *260930*1557*U*00401*000004521*0*P*>~
            GS*PO*NWDIST*YTSUPPLY*20260930*1557*4521*X*004010~
            ST*850*0001~
            BEG*00*SA*PO-778120**20260930~
            REF*DP*042~
            DTM*002*20261008~
            N1*ST*NORTHWIND DC 07*92*0007~
            PO1*1*240*EA*12.50**VP*YT-AX200*UP*812345000125~
            PO1*2*120*EA*8.75**VP*YT-BX110*UP*812345000132~
            CTT*2~
            SE*9*0001~
            GE*1*4521~
            IEA*1*000004521~
            """;

    private StaediTranslationService service;

    @BeforeEach
    void setUp() {
        service = new StaediTranslationService(new FakeControlNumberRepository());
    }

    @Test
    void parse850ReadsPoNumberLinesAndTrimmedSender() {
        ITranslationService.ParseResult result = service.parse(x12Stream(SAMPLE_850));

        assertFalse(result.hasErrors());
        X12Transaction tx = firstTransaction(result.interchange());
        assertEquals("PO-778120", tx.firstSegment("BEG").getElement(3));
        assertEquals(2, tx.findSegments("PO1").size());
        assertEquals("NORTHWINDDIST", result.interchange().senderId());
        assertEquals("YTSUPPLY", result.interchange().receiverId());
        assertEquals('*', result.interchange().delimiters().element());
        assertEquals('~', result.interchange().delimiters().segment());
        assertEquals('>', result.interchange().delimiters().component());
    }

    @Test
    void roundTripPreservesBeg03AndPo1Count() {
        ITranslationService.ParseResult first = service.parse(x12Stream(SAMPLE_850));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.writeTo(first.interchange(), out);

        ITranslationService.ParseResult second = service.parse(new ByteArrayInputStream(out.toByteArray()));
        X12Transaction original = firstTransaction(first.interchange());
        X12Transaction roundTripped = firstTransaction(second.interchange());
        assertEquals(original.firstSegment("BEG").getElement(3), roundTripped.firstSegment("BEG").getElement(3));
        assertEquals(original.findSegments("PO1").size(), roundTripped.findSegments("PO1").size());
        assertEquals("NORTHWINDDIST", second.interchange().senderId());
    }

    @Test
    void wrapOutbound997IsParseableWithAk1() {
        PartnerEntity partner = PartnerEntity.builder()
                .partnerCode("NWDIST")
                .selfIsaQualifier("ZZ")
                .selfIsaId("YTSUPPLY")
                .isaQualifier("ZZ")
                .isaId("NORTHWINDDIST")
                .selfGsId("YTSUPPLY")
                .gsId("NWDIST")
                .x12Version("00401")
                .gsVersion("004010")
                .usageIndicator("P")
                .elementSeparator('*')
                .segmentTerminator('~')
                .componentSeparator('>')
                .build();
        List<X12Segment> segments = List.of(
                X12Segment.of("AK1", "PO", "4521"),
                X12Segment.of("AK9", "A", "1", "1", "1"));

        X12Interchange outbound = service.wrapOutbound(partner, EdiEnum.DocType.FUNCTIONAL_ACK_997, segments);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.writeTo(outbound, out);

        ITranslationService.ParseResult parsed = service.parse(new ByteArrayInputStream(out.toByteArray()));
        assertFalse(parsed.hasErrors());
        X12Transaction tx = firstTransaction(parsed.interchange());
        assertEquals("997", tx.transactionSetCode());
        X12Segment ak1 = tx.firstSegment("AK1");
        assertNotNull(ak1);
        assertEquals("PO", ak1.getElement(1));
        assertEquals("4521", ak1.getElement(2));
        assertEquals("YTSUPPLY", parsed.interchange().senderId());
        assertEquals("NORTHWINDDIST", parsed.interchange().receiverId());
        assertEquals("FA", parsed.interchange().groups().get(0).functionalId());
    }

    private static X12Transaction firstTransaction(X12Interchange interchange) {
        return interchange.groups().get(0).transactions().get(0);
    }

    private static InputStream x12Stream(String body) {
        return new ByteArrayInputStream(body.replace("\n", "").getBytes(StandardCharsets.US_ASCII));
    }

    private static final class FakeControlNumberRepository implements IControlNumberRepository {
        private final AtomicLong sequence = new AtomicLong(1);

        @Override
        public long next(String partnerCode, EdiEnum.Direction direction, EdiEnum.ControlNumberType type) {
            return sequence.getAndIncrement();
        }
    }
}
