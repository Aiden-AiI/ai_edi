package com.yt.ai.domain.order856;

import com.yt.ai.domain.order856.service.ShipmentProgressPolicy;
import com.yt.ai.domain.order856.service.ShipmentProgressPolicy.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ShipmentProgressPolicyTest {
    private Item item(String sku,String part,String qty) { return new Item(sku,part,"EA",new BigDecimal(qty)); }
    private Notice notice(String asn,Item... items) { return new Notice(asn,"PO","P","20261006",List.of(new ShipmentProgressPolicy.Package(1,"TRACK","USPS","20261006",List.of(items))),""); }
    @Test void splitShipmentsMustCoverEveryProductAndUseExactDecimals() {
        var ordered=List.of(item("A","PA","0.3"),item("B","PB","2"));
        assertEquals("NONE",ShipmentProgressPolicy.progress(ordered,List.of(),"").status());
        var first=notice("ASN1",item("A","PA","0.1"),item("B","PB","1"));
        var partial=ShipmentProgressPolicy.progress(ordered,List.of(first),"");
        assertEquals("PARTIAL",partial.status());
        assertEquals(new BigDecimal("0.2"),partial.lines().get(0).remaining());
        var second=notice("ASN2",item("A","PA","0.2"),item("B","PB","1"));
        assertEquals("COMPLETE",ShipmentProgressPolicy.progress(ordered,List.of(first,second),"").status());
        var wrongDistribution=ShipmentProgressPolicy.progress(ordered,List.of(notice("ASN3",item("B","PB","2.3"))),"");
        assertEquals("EXCEPTION",wrongDistribution.status());
        assertEquals(new BigDecimal("0.3"),wrongDistribution.lines().get(1).overShipped());
    }
    @Test void unmatchedSkuUnitAndMissingOriginalNeverClaimComplete() {
        var ordered=List.of(item("A","PA","1"));
        assertEquals("EXCEPTION",ShipmentProgressPolicy.progress(ordered,List.of(notice("ASN",item("BAD","PA","1"))),"").status());
        assertEquals("EXCEPTION",ShipmentProgressPolicy.progress(ordered,List.of(notice("ASN",new Item("A","PA","CS",BigDecimal.ONE))),"").status());
        assertEquals("UNKNOWN",ShipmentProgressPolicy.progress(List.of(),List.of(notice("ASN",item("A","PA","1"))),"").status());
        assertEquals("EXCEPTION",ShipmentProgressPolicy.progress(ordered,List.of(notice("ASN",item("A","PA","1"))),"850版本冲突").status());
    }
    @Test void repeatedOrderProductLinesAreAggregatedAndAmbiguousIdentificationIsFlagged() {
        var ordered=List.of(item("A","PA","1"),item("A","PA","2"));
        var p=ShipmentProgressPolicy.progress(ordered,List.of(notice("ASN",item("A","PA","3"))),"");
        assertEquals("COMPLETE",p.status());assertEquals(1,p.lines().size());
        assertEquals("EXCEPTION",ShipmentProgressPolicy.progress(List.of(item("A","PA","1"),item("A","PB","1")),List.of(notice("ASN",item("A","","1"))),"").status());
    }
    @Test void readsOriginalNamespaceXmlAndSelectsOrderInMultiTransactionInterchange() {
        String xml="<Interchange xmlns='urn:ai-edi:x12:004010'><BEG><BEG03>OTHER</BEG03></BEG><PO1><PO102>999</PO102><PO103>EA</PO103><PO106>VP</PO106><PO107>OTHER</PO107></PO1><BEG><BEG03>PO</BEG03></BEG><PO1><PO102>2.5</PO102><PO103>EA</PO103><PO106>VP</PO106><PO107>PART</PO107><PO108>BP</PO108><PO109>SKU</PO109></PO1></Interchange>";
        assertEquals(List.of(item("SKU","PART","2.5")),ShipmentProgressPolicy.ordered(xml,"PO"));
        assertTrue(ShipmentProgressPolicy.ordered(xml,"MISSING").isEmpty());
        assertTrue(ShipmentProgressPolicy.ordered("<!DOCTYPE x [<!ENTITY e SYSTEM 'file:///etc/passwd'>]><x>&e;</x>","PO").isEmpty());
    }
    @Test void frozenAsnPreservesPackagesAndLongTrackingNumbers() throws Exception {
        var wire=new String(getClass().getResourceAsStream("/order856/sample.x12").readAllBytes(),StandardCharsets.UTF_8);
        var n=ShipmentProgressPolicy.notice(wire);
        assertEquals("",n.error());assertEquals("P",n.usageIndicator());assertEquals("5844557",n.purchaseOrder());
        assertEquals("9235990407538200948438",n.packages().get(0).trackingNumber());
        assertEquals(List.of(item("SD56821","APAPT014","1")),n.packages().get(0).items());
    }
}
