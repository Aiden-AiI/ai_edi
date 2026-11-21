package com.yt.ai.domain.translation.service;

import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;
import static com.yt.ai.domain.translation.service.X12TestMessageGenerator.Direction.*;

class X12TestMessageGeneratorTest {
    PartnerEntity partner() {
        return PartnerEntity.builder().isaQualifier("ZZ").isaId("PremiumPartsYT")
            .selfIsaQualifier("ZZ").selfIsaId("AI_EDI_TEST").gsId("PEER_GS").selfGsId("SELF_GS")
            .x12Version("00401").gsVersion("004010").usageIndicator("T")
            .elementSeparator('*').segmentTerminator('~').componentSeparator('>').build();
    }
    @Test void fixedEnvelopeCountsAndControlsMatchInBothDirections() {
        for(var direction:new X12TestMessageGenerator.Direction[]{OUTBOUND,INBOUND}) {
            var sample=X12TestMessageGenerator.generate(partner(),direction,Instant.parse("2026-10-02T01:23:00Z"),42);
            String[] segments=sample.content().split("~"),isa=segments[0].split("\\*",-1);
            assertEquals(106,segments[0].length()+1);
            assertEquals(direction==OUTBOUND?"AI_EDI_TEST":"PremiumPartsYT",isa[6].trim());
            assertEquals(direction==OUTBOUND?"PremiumPartsYT":"AI_EDI_TEST",isa[8].trim());
            assertEquals(15,isa[6].length());assertEquals(15,isa[8].length());
            assertEquals("261002",isa[9]);assertEquals("0123",isa[10]);assertEquals("T",isa[15]);
            String[] gs=segments[1].split("\\*");
            assertEquals(direction==OUTBOUND?"SELF_GS":"PEER_GS",gs[2]);
            assertEquals(direction==OUTBOUND?"PEER_GS":"SELF_GS",gs[3]);
            assertEquals("ST*850*000000042",segments[2]);
            assertEquals("SE*8*000000042",segments[9]);
            assertEquals("GE*1*42",segments[10]);assertEquals("IEA*1*000000042",segments[11]);
            assertTrue(sample.filename().endsWith(".edi"));
        }
    }
    @Test void configuredDelimitersAndIncompleteOrUnsafeConfiguration() {
        var p=partner();p.setElementSeparator('|');p.setSegmentTerminator('!');p.setComponentSeparator(':');
        var content=X12TestMessageGenerator.generate(p,OUTBOUND).content();
        assertEquals(12,content.split(Pattern.quote("!")).length);assertEquals(':',content.charAt(104));
        p.setSelfGsId("");var incomplete=p;assertThrows(IllegalArgumentException.class,()->X12TestMessageGenerator.generate(incomplete,OUTBOUND));
        p=partner();p.setUsageIndicator("P");var production=p;
        assertThrows(IllegalArgumentException.class,()->X12TestMessageGenerator.generate(production,OUTBOUND));
        p=partner();p.setIsaId("PEER*INJECT");var injected=p;
        assertThrows(IllegalArgumentException.class,()->X12TestMessageGenerator.generate(injected,OUTBOUND));
    }
}
