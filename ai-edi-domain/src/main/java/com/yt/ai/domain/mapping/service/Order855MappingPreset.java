package com.yt.ai.domain.mapping.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Editable starting templates for the partner's validated 004010 / 00 / AC profile. */
public final class Order855MappingPreset {
    private Order855MappingPreset() {}
    public static OrderMappingEngine.Config defaults() {
        try (var stream = Order855MappingPreset.class.getResourceAsStream("/mapping/order855-source.json")) {
            if (stream == null) throw new IllegalStateException("Missing 855 source template");
            var source = MappingFormats.source(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            var target = MappingFormats.x12Template("BAK*00*AC****~REF*IA*~TD5*****~PO1***** *VP**BP*~DTM*017*~CTT*~AMT*TT*~").template();
            // The sample tree describes fields; only explicit constant rules supply wire defaults.
            var rules = new ArrayList<OrderMappingEngine.Rule>();
            String root = "OrderConfirmation/";
            add(rules, "ORDER", root + "DocumentType", "BAK.BAK01");
            add(rules, "ORDER", root + "ConfirmationStatus", "BAK.BAK02");
            add(rules, "ORDER", root + "DistributorInfo/DistributorOrderId", "BAK.BAK03");
            add(rules, "ORDER", root + "DistributorInfo/DistributorOrderDate", "BAK.BAK04");
            add(rules, "ORDER", root + "OrderId", "BAK.BAK05");
            add(rules, "ORDER", root + "OrderConfirmDate", "BAK.BAK06");
            fixed(rules, "ORDER", "REF.REF01", "IA");
            add(rules, "ORDER", root + "DistributorInfo/SupplierID", "REF.REF02");
            add(rules, "ORDER", root + "DistributorInfo/ShipVia", "TD5.TD505");
            add(rules, "DETAIL", "LineNumber", "PO1.PO101");
            add(rules, "DETAIL", "Quantity", "PO1.PO102");
            add(rules, "DETAIL", "UnitOfMeasure", "PO1.PO103");
            add(rules, "DETAIL", "UnitPrice", "PO1.PO104");
            fixed(rules, "DETAIL", "PO1.PO105", "");
            fixed(rules, "DETAIL", "PO1.PO106", "VP");
            add(rules, "DETAIL", "AcesPartName", "PO1.PO107");
            fixed(rules, "DETAIL", "PO1.PO108", "BP");
            add(rules, "DETAIL", "DistributorSKU", "PO1.PO109");
            fixed(rules, "DETAIL", "DTM.DTM01", "017");
            add(rules, "DETAIL", "EstShipDate", "DTM.DTM02");
            add(rules, "ORDER", root + "OrderSummary/TotalNumberOfItems", "CTT.CTT01");
            fixed(rules, "ORDER", "AMT.AMT01", "TT");
            add(rules, "ORDER", root + "OrderSummary/TotalAmountOfOrder", "AMT.AMT02");
            // Neutralize all sample fields including empty optional positions.
            neutral(target);
            return new OrderMappingEngine.Config(0, List.copyOf(rules), target, "PO1Loop", source,
                "OrderConfirmation.json", "855-business.x12", "OrderConfirmation/OrderDetails/OrderItem", "X12", null);
        } catch (Exception e) { throw new IllegalStateException("855映射预设初始化失败", e); }
    }
    private static void neutral(JsonNode value) {
        if (value.isObject()) {
            var object = (ObjectNode)value;
            var names = new ArrayList<String>(); value.fieldNames().forEachRemaining(names::add);
            names.forEach(name -> { if (value.get(name).isContainerNode()) neutral(value.get(name)); else object.put(name, ""); });
        } else if (value.isArray()) value.forEach(Order855MappingPreset::neutral);
    }
    private static void add(List<OrderMappingEngine.Rule> rules, String scope, String source, String target) {
        rules.add(new OrderMappingEngine.Rule(scope, source, target, "COPY", "", true, scope.equals("DETAIL") ? "LOOP" : "ROOT"));
    }
    private static void fixed(List<OrderMappingEngine.Rule> rules, String scope, String target, String value) {
        rules.add(new OrderMappingEngine.Rule(scope, "", target, "CONSTANT", value, !value.isBlank()));
    }
}
