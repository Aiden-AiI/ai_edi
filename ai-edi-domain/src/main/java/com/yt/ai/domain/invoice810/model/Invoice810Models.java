package com.yt.ai.domain.invoice810.model;

import com.yt.ai.domain.translation.model.valobj.X12Segment;
import java.math.BigDecimal;
import java.util.List;

/** EDI 810 发票领域模型与校验结果值对象。 */
public final class Invoice810Models {

    private Invoice810Models() {}

    public record InvoiceLine(
            int lineNo,
            BigDecimal quantity,
            String unit,
            BigDecimal unitPrice,
            String vendorPart,
            String buyerSku,
            String description) {
        public BigDecimal extendedAmount() {
            return quantity.multiply(unitPrice);
        }
    }

    public record ValidatedInvoice(
            String invoiceNo,
            String invoiceDate,
            String purchaseOrder,
            String asnNumber,
            String currency,
            BigDecimal linesSubtotal,
            BigDecimal sacNetAmount,
            BigDecimal taxAmount,
            BigDecimal totalAmount,
            int lineCount,
            List<InvoiceLine> lines,
            List<X12Segment> segments) {}

    public record OrderPriceItem(
            String buyerSku,
            String vendorPart,
            String unit,
            BigDecimal orderedQty,
            BigDecimal unitPrice) {}
}
