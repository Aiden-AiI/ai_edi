package com.yt.ai.infrastructure.translation;

import static org.junit.jupiter.api.Assertions.*;

import com.yt.ai.domain.translation.adapter.repository.IControlNumberRepository;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec.ElementRule;
import com.yt.ai.domain.translation.model.valobj.PartnerGuideSpec.ViolationAction;
import com.yt.ai.domain.translation.model.valobj.X12ReadableDocument;
import com.yt.ai.domain.translation.model.valobj.X12ValidationError;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class PartnerGuideAndReadableX12Test {

    private final StaediTranslationService service =
            new StaediTranslationService(new StubControlNumberRepository());

    private static PartnerGuideSpec strict850Guide() {
        return new PartnerGuideSpec(
                "DEFAULT",
                "TARGET",
                "850",
                "INBOUND",
                1,
                false,
                ViolationAction.REJECT,
                List.of("BEG", "N1", "PO1", "CTT"),
                List.of(
                        new ElementRule("BEG", 1, true, List.of("00", "05"), 2, 2, "BEG01 目的代码"),
                        new ElementRule("BEG", 3, true, List.of(), 1, 15, "BEG03 订单号"),
                        new ElementRule("N1", 1, true, List.of("BY", "ST"), 2, 3, "N101 参与方"),
                        new ElementRule("PO1", 3, true, List.of("EA", "CA"), 2, 2, "PO103 单位")),
                "tester",
                1000L);
    }

    @Test
    void validatesMissingRequiredSegmentsAndInvalidElementCodes() {
        String missingN1AndBadCode = """
                ISA*00*          *00*          *ZZ*PARTNER        *ZZ*SELF           *261122*0900*U*00401*000000101*0*P*>~
                GS*PO*PARTNER*SELF*20261122*0900*101*X*004010~
                ST*850*0001~
                BEG*99*SA*PO-ORDER-TOO-LONG-123456**20261122~
                PO1*1*10*EA*5.00**VP*SKU-1~
                CTT*1~
                SE*5*0001~
                GE*1*101~
                IEA*1*000000101~
                """;
        List<X12ValidationError> errors =
                service.validate(
                        new ByteArrayInputStream(missingN1AndBadCode.getBytes(StandardCharsets.UTF_8)),
                        strict850Guide());
        assertTrue(errors.stream().anyMatch(e -> "X12_GUIDE_CODE_INVALID".equals(e.code()) && "BEG".equals(e.segmentTag())));
        assertTrue(errors.stream().anyMatch(e -> "X12_GUIDE_MISSING_SEG".equals(e.code()) && "N1".equals(e.segmentTag())));
    }

    @Test
    void rendersChineseDictionaryAndHighlightsMissingOrInvalidElements() {
        String badBegMissingPoNumber = """
                ISA*00*          *00*          *ZZ*PARTNER        *ZZ*SELF           *261122*0900*U*00401*000000102*0*P*>~
                GS*PO*PARTNER*SELF*20261122*0900*102*X*004010~
                ST*850*0001~
                BEG*00*SA~
                N1*ST*Northwind DC~
                PO1*1*10*EA*5.00**VP*SKU-1~
                CTT*1~
                SE*6*0001~
                GE*1*102~
                IEA*1*000000102~
                """;
        X12ReadableDocument doc =
                service.renderReadable(
                        new ByteArrayInputStream(badBegMissingPoNumber.getBytes(StandardCharsets.UTF_8)),
                        strict850Guide(),
                        2000);
        assertFalse(doc.truncated());
        assertEquals("850", doc.docType());
        assertTrue(doc.guideApplied());
        assertEquals(10, doc.totalSegments());
        assertEquals(10, doc.displayedSegments());

        var isaSeg = doc.segments().stream().filter(s -> "ISA".equals(s.tag())).findFirst().orElseThrow();
        assertEquals("交换控制头 (Interchange Header)", isaSeg.tagName());
        assertEquals("生产环境", isaSeg.elements().get(14).codeMeaning());

        var begSeg = doc.segments().stream().filter(s -> "BEG".equals(s.tag())).findFirst().orElseThrow();
        assertEquals("采购订单起始段 (850 Beginning)", begSeg.tagName());
        assertEquals("原始单据 (Original)", begSeg.elements().get(0).codeMeaning());
        assertTrue(begSeg.elements().size() >= 3);
        assertTrue(begSeg.elements().get(2).hasError(), "Missing BEG03 should be padded and highlighted as error");
        assertEquals("BEG03", begSeg.elements().get(2).code());

        var n1Seg = doc.segments().stream().filter(s -> "N1".equals(s.tag())).findFirst().orElseThrow();
        assertEquals("收货方 (Ship-To)", n1Seg.elements().get(0).codeMeaning());
    }

    @Test
    void streamsLarge846FileWithBoundedReadableSegmentsWhileValidatingTrailingViolation() {
        StringBuilder sb = new StringBuilder();
        sb.append("ISA*00*          *00*          *ZZ*SELF           *ZZ*PARTNER        *261122*0900*U*00401*000000200*0*P*>~");
        sb.append("GS*IB*SELF*PARTNER*20261122*0900*200*X*004010~");
        sb.append("ST*846*0001~");
        sb.append("BIA*00*MB*INV-LARGE*20261122~");
        int items = 1050;
        for (int i = 1; i <= items; i++) {
            sb.append("LIN*").append(i).append("*VP*SKU-").append(i).append("~");
            sb.append("QTY*").append(i == items ? "99" : "33").append("*10*EA~");
        }
        sb.append("SE*").append(items * 2 + 3).append("*0001~");
        sb.append("GE*1*200~");
        sb.append("IEA*1*000000200~");

        PartnerGuideSpec guide846 =
                new PartnerGuideSpec(
                        "DEFAULT",
                        "TARGET",
                        "846",
                        "OUTBOUND",
                        1,
                        false,
                        ViolationAction.WARN,
                        List.of("BIA", "LIN", "QTY"),
                        List.of(new ElementRule("QTY", 1, true, List.of("33", "17"), 2, 2, "QTY01")),
                        "tester",
                        1000L);

        InputStream stream = new ByteArrayInputStream(sb.toString().getBytes(StandardCharsets.UTF_8));
        X12ReadableDocument doc = service.renderReadable(stream, guide846, 150);

        assertTrue(doc.truncated());
        assertEquals(150, doc.displayedSegments());
        assertTrue(doc.totalSegments() > 2100);
        assertTrue(
                doc.errors().stream()
                        .anyMatch(e -> "X12_GUIDE_CODE_INVALID".equals(e.code()) && "QTY".equals(e.segmentTag())),
                "Full stream validation must still catch violation past display truncation limit");
    }

    private static final class StubControlNumberRepository implements IControlNumberRepository {
        private long seq = 1;

        @Override
        public long next(
                String partnerCode,
                com.yt.ai.types.enums.EdiEnum.Direction direction,
                com.yt.ai.types.enums.EdiEnum.ControlNumberType type) {
            return seq++;
        }
    }
}
