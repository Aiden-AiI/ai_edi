package com.yt.ai.domain.mapping.service;

import com.yt.ai.domain.document.model.entity.PurchaseOrder;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.model.valobj.X12Transaction;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class DefaultPurchaseOrderMappingTest {

    @Test
    void toOrderMapsBegPo1AndShipTo() {
        X12Transaction transaction = new X12Transaction("850", "0001", List.of(
                X12Segment.of("BEG", "00", "SA", "PO-778120", "", "20260930"),
                X12Segment.of("REF", "DP", "042"),
                X12Segment.of("DTM", "002", "20261008"),
                X12Segment.of("N1", "ST", "NORTHWIND DC 07", "92", "0007"),
                X12Segment.of("PO1", "1", "240", "EA", "12.50", "", "VP", "YT-AX200", "UP", "812345000125"),
                X12Segment.of("PO1", "2", "120", "EA", "8.75", "", "VP", "YT-BX110", "UP", "812345000132"),
                X12Segment.of("CTT", "2")));

        PurchaseOrder order = new DefaultPurchaseOrderMapping().toOrder(transaction);

        assertEquals("PO-778120", order.getPoNumber());
        assertEquals("00", order.getPurposeCode());
        assertEquals("SA", order.getTypeCode());
        assertEquals(LocalDate.of(2026, 9, 30), order.getOrderDate());
        assertEquals(LocalDate.of(2026, 10, 8), order.getRequestedDeliveryDate());
        assertEquals("NORTHWIND DC 07", order.getShipToName());
        assertEquals("0007", order.getShipToCode());
        assertEquals(2, order.lineCount());

        PurchaseOrder.Line first = order.getLines().get(0);
        assertEquals(1, first.getLineNo());
        assertEquals(new BigDecimal("240"), first.getQty());
        assertEquals("EA", first.getUom());
        assertEquals(new BigDecimal("12.50"), first.getUnitPrice());
        assertEquals("YT-AX200", first.getVendorPart());
        assertEquals("812345000125", first.getUpc());

        PurchaseOrder.Line second = order.getLines().get(1);
        assertEquals(2, second.getLineNo());
        assertEquals(new BigDecimal("120"), second.getQty());
        assertNotNull(second.getVendorPart());
        assertEquals("YT-BX110", second.getVendorPart());
    }
    @ParameterizedTest
    @ValueSource(strings={"BY,BT,ST","BT,ST,BY","ST,BY,BT"})
    void shipToIsSelectedByQualifierRegardlessOfPartyLoopOrder(String order) {
        var segments=new ArrayList<X12Segment>();
        segments.add(X12Segment.of("BEG","00","SA","PO-1","","20261001"));
        for(String party:order.split(",")) {
            segments.add(X12Segment.of("N1",party,party.equals("ST")?"RECIPIENT":party,"92",party+"-CODE"));
            segments.add(X12Segment.of("N3",party+" address"));
            segments.add(X12Segment.of("N4",party+" city","CA","90001"));
        }
        segments.add(X12Segment.of("PO1","1","1","EA","1.00","","VP","SKU"));
        var mapped=new DefaultPurchaseOrderMapping().toOrder(new X12Transaction("850","1",segments));
        assertEquals("RECIPIENT",mapped.getShipToName());
        assertEquals("ST-CODE",mapped.getShipToCode());
    }
    @Test void buyerOnlyNeverBecomesShipToAndMissingShipToKeepsExistingEmptyContract() {
        var mapped=new DefaultPurchaseOrderMapping().toOrder(new X12Transaction("850","1",List.of(X12Segment.of("N1","BY","BUYER","92","BUYER-CODE"))));
        Assertions.assertNull(mapped.getShipToName());
        Assertions.assertNull(mapped.getShipToCode());
    }
    @Test void ambiguousMultipleShipToLoopsAreRejectedInsteadOfSilentlyChoosingOne() {
        Assertions.assertThrows(IllegalArgumentException.class,()->new DefaultPurchaseOrderMapping().toOrder(new X12Transaction("850","1",List.of(
            X12Segment.of("N1","ST","FIRST","92","A"),X12Segment.of("N1","ST","SECOND","92","B")))));
    }

}
