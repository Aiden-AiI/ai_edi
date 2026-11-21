package com.yt.ai.domain.translation.service;

import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class Order850TranslatorTest {
    static final String SAMPLE="ISA*00*0000000000*00*0000000000*12*4247021455T    *ZZ*AISINPartsYT   *260903*0651*U*00401*000000002*0*T*>~GS*PO*4247021455T*AISINPartsYT*20260903*0651*2*X*004010~ST*850*199075276~BEG*00*DS*199075276**20260902~N9*ZZ*199075276~N1*ST*Test Test Test*92*92801-1330~N3*1401 N Weeping Willow Ln~N4*Anaheim*CA*92801-1330~REF*VR*199075276~PER*BD*Test Test Test*PH*+1 234-567-8908*EM*testcpwos@gmail.com~PO1*1*1*EA*20.87**VP*GASAZ-00748*BP*ASCGASAZ00748*BC*AISIN~CTT*1*1~SE*11*199075276~GE*1*2~IEA*1*000000002~";
    PartnerEntity partner(){return PartnerEntity.builder().isaQualifier("12").isaId("4247021455T").selfIsaQualifier("ZZ").selfIsaId("AISINPartsYT").gsId("4247021455T").selfGsId("AISINPartsYT").usageIndicator("T").build();}
    Order850Translator.Mapping mapping(){return new Order850Translator.Mapping("CarPartsAisin","A-Premium","US","STANDARD SHIPPING","HTTP://WWW.TestCartParts.COM",false);}
    @Test void mapsSuppliedOrderWithOmsArraysAndNumericAmounts() {
        var result=new Order850Translator().translate(SAMPLE,partner(),mapping());
        assertEquals(1,result.orders().size());var order=result.orders().get(0).json().path("yt_order");
        assertEquals("199075276",order.path("order_id").asText());assertEquals("2026-09-02",order.path("order_date").asText());
        assertEquals("CarPartsAisin",order.path("distributor_id").asText());
        var shipping=order.path("yt_shipping_info");assertEquals("Test Test Test",shipping.path("recipient_name").asText());
        assertEquals("+1 234-567-8908",shipping.path("recipient_phone").asText());assertEquals("Anaheim",shipping.path("city").asText());assertEquals("US",shipping.path("country").asText());
        var item=order.path("yt_order_detail");assertTrue(item.isObject());assertTrue(item.path("quantity").isTextual());assertTrue(item.path("unit_price").isTextual());assertEquals("ASCGASAZ00748",item.path("distributor_sku").asText());assertEquals("GASAZ-00748",item.path("aces_part_name").asText());assertEquals("20.87",item.path("unit_price").asText());assertEquals("AISIN",item.path("description").asText());
        assertTrue(order.path("yt_supplier_info").isObject());
        assertEquals("2026-09-03",order.path("yt_distributor_info").path("ship_no_later").asText());
        assertTrue(result.xml().contains("<PO107>GASAZ-00748</PO107>"));
    }
    @Test void multipleLinesUseArrayAndProductQualifierOrderIsIndependent() {
        String multiple=SAMPLE.replace("CTT*1*1~", "PO1*2*3*EA*2.00**BP*BUYER2*VP*SELLER2~CTT*2*4~").replace("SE*11*","SE*12*");
        var detail=new Order850Translator().translate(multiple,partner(),mapping()).orders().get(0).json().path("yt_order").path("yt_order_detail");
        assertTrue(detail.isArray());assertEquals(2,detail.size());assertEquals("SELLER2",detail.get(1).path("aces_part_name").asText());
    }
    @Test void rejectsWrongEnvelopeCountPartyDateAndRepeatedLine() {
        var translator=new Order850Translator();
        for(String bad:new String[]{SAMPLE.replace("SE*11*","SE*10*"),SAMPLE.replace("IEA*1*000000002","IEA*1*000000003"),SAMPLE.replace("**20260902","**20260230"),SAMPLE.replace("CTT*1*1~","PO1*1*3*EA*2**VP*DUP~CTT*2*4~").replace("SE*11*","SE*12*")})assertThrows(IllegalArgumentException.class,()->translator.translate(bad,partner(),mapping()));
        var wrong=partner();wrong.setSelfIsaId("OTHER");assertThrows(IllegalArgumentException.class,()->translator.translate(SAMPLE,wrong,mapping()));
    }
    @Test void explicitShippingDateOverridesNextDayAndCalendarRolloverWorks() {
        String dated=SAMPLE.replace("N9*ZZ*", "DTM*010*20260907~N9*ZZ*").replace("SE*11*", "SE*12*");
        var order=new Order850Translator().translate(dated,partner(),mapping()).orders().get(0).json().path("yt_order");
        assertEquals("2026-09-07",order.path("yt_distributor_info").path("ship_no_later").asText());
        assertEquals("2027-01-01",Order850Translator.defaultShipNoLater("2026-12-31"));
        assertEquals("2028-02-29",Order850Translator.defaultShipNoLater("2028-02-28"));
        assertThrows(IllegalArgumentException.class,()->Order850Translator.defaultShipNoLater("2026-02-30"));
    }

}
