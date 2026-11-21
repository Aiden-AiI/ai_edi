package com.yt.ai.domain.order856;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.domain.mapping.service.GenericXmlMappingEngine;
import com.yt.ai.domain.mapping.service.MappingFormats;
import com.yt.ai.domain.order856.model.AdvanceShipNotice;
import com.yt.ai.domain.translation.model.valobj.X12Delimiters;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.service.X12BusinessXmlCodec;
import java.math.BigDecimal;
import java.util.List;
import javax.xml.xpath.XPathFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AdvanceShipNoticeTest {
    private final ObjectMapper json = new ObjectMapper();
    @Test void providedContractKeepsTrackingNumberAndDecimalValues() throws Exception {
        try (var input = getClass().getResourceAsStream("/order856/asn.json")) {
            var notice = json.readValue(input, AdvanceShipNotice.Envelope.class).asn();
            assertEquals("SP1598836963", notice.asnNumber());
            assertEquals("9235990407538200948438", notice.packages().get(0).tracking().trackingNumber());
            assertEquals(new BigDecimal("1"), notice.packages().get(0).items().get(0).quantity());
            assertEquals(new BigDecimal("1"), notice.totalWeight());
            assertThrows(UnsupportedOperationException.class, () -> notice.packages().clear());
        }
    }
    @Test void multiplePackagesRetainTheirItemsInTheModelAndMappingFieldTree() throws Exception {
        ObjectNode envelope;
        try (var input = getClass().getResourceAsStream("/order856/asn.json")) {
            envelope = (ObjectNode) json.readTree(input);
        }
        var packages = envelope.withObject("/ASN").withArray("Packages");
        var second = (ObjectNode) packages.get(0).deepCopy();
        second.withObject("/Tracking").put("TrackingNumber", "SECOND-TRACKING");
        ((ObjectNode) second.withArray("Items").get(0)).put("ACESPartName", "SECOND-PART").put("QtyShipped", 2);
        second.withArray("Items").add(second.withArray("Items").get(0).deepCopy());
        packages.add(second);
        var notice = json.treeToValue(envelope, AdvanceShipNotice.Envelope.class).asn();
        assertEquals(2, notice.packages().size());
        assertEquals(1, notice.packages().get(0).items().size());
        assertEquals(2, notice.packages().get(1).items().size());
        assertEquals("SECOND-PART", notice.packages().get(1).items().get(0).sellerSku());
        var xml = GenericXmlMappingEngine.document(MappingFormats.source(envelope.toString()));
        var xpath = XPathFactory.newInstance().newXPath();
        assertEquals("2", xpath.evaluate("count(/Source/ASN/Packages)", xml));
        assertEquals("2", xpath.evaluate("count(/Source/ASN/Packages[2]/Items)", xml));
        assertEquals("SECOND-TRACKING", xpath.evaluate("/Source/ASN/Packages[2]/Tracking/TrackingNumber", xml));
    }
    @Test void segmentXmlIsExplicitAndRejectsRawAsnXml() throws Exception {
        var delimiters=new X12Delimiters('*','^','>',null);
        var segments=List.of(new X12Segment("HL",List.of("1","","S")));
        var xml=X12BusinessXmlCodec.write(segments);
        assertEquals(segments,X12BusinessXmlCodec.read(xml,delimiters));
        assertThrows(IllegalArgumentException.class,()->X12BusinessXmlCodec.read("<Items><ASN/></Items>",delimiters));
    }

}
