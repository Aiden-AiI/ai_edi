package com.yt.ai.domain.order855.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** Immutable webhook contract. Preserve decimal text for the partner's X12 profile. */
public record OrderConfirmation(
    @JsonProperty("ConfirmationStatus") String status,
    @JsonProperty("OrderConfirmDate") String confirmationDate,
    @JsonProperty("OrderDetails") Details details,
    @JsonProperty("DistributorInfo") Distributor distributor,
    @JsonProperty("OrderSummary") Summary summary,
    @JsonProperty("DocumentType") String documentType,
    @JsonProperty("OrderId") String orderId) {
    public record Envelope(@JsonProperty("OrderConfirmation") OrderConfirmation confirmation) {}
    public record Details(@JsonProperty("OrderItem") List<Item> items) {}
    public record Item(@JsonProperty("AcesPartName") String sellerSku,
        @JsonProperty("UnitPrice") String price, @JsonProperty("UnitOfMeasure") String unit,
        @JsonProperty("EstShipDate") String shipDate, @JsonProperty("Quantity") String quantity,
        @JsonProperty("DistributorSKU") String buyerSku, @JsonProperty("LineNumber") String line) {}
    public record Distributor(@JsonProperty("SupplierID") String supplierId,
        @JsonProperty("DistributorOrderId") String purchaseOrder,
        @JsonProperty("DistributorOrderDate") String orderDate,
        @JsonProperty("ShipVia") String shipVia) {}
    public record Summary(@JsonProperty("TotalAmountOfOrder") String amount,
        @JsonProperty("TotalNumberOfItems") String count) {}
}
