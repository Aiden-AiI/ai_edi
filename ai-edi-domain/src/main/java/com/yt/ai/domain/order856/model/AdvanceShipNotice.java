package com.yt.ai.domain.order856.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.util.List;

/**
 * Internal ASN webhook contract. Keep every package and its own items together.
 * Partner-specific X12 qualifiers and HL structure belong to the workflow mapping,
 * not this input model.
 */
public record AdvanceShipNotice(
    @JsonProperty("SupplierId") String supplierId,
    @JsonProperty("AsnTime") String asnTime,
    @JsonProperty("TotalWeight") BigDecimal totalWeight,
    @JsonProperty("DistributorOrderId") String purchaseOrder,
    @JsonProperty("Packages") List<Package> packages,
    @JsonProperty("AsnNumber") String asnNumber,
    @JsonProperty("TotalWeightUnit") String totalWeightUnit,
    @JsonProperty("AsnDate") String asnDate,
    @JsonProperty("OrderId") String orderId) {
    public AdvanceShipNotice {
        if (packages != null) packages = List.copyOf(packages);
    }
    public record Envelope(@JsonProperty("ASN") AdvanceShipNotice asn) {}
    public record Package(
        @JsonProperty("Tracking") Tracking tracking,
        @JsonProperty("WeightUnit") String weightUnit,
        @JsonProperty("Items") List<Item> items,
        @JsonProperty("ShipDate") String shipDate,
        @JsonProperty("Weight") BigDecimal weight) {
        public Package { if (items != null) items = List.copyOf(items); }
    }
    public record Tracking(
        @JsonProperty("TrackingNumber") String trackingNumber,
        @JsonProperty("ShipVia") String shipVia) {}
    public record Item(
        @JsonProperty("ACESPartName") String sellerSku,
        @JsonProperty("QtyShipped") BigDecimal quantity,
        @JsonProperty("DistributorSKU") String buyerSku) {}
}
