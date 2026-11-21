package com.yt.ai.domain.document.model.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** 标准采购订单（850 映射目标 / 855 映射来源）。与伙伴无关。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PurchaseOrder {

    private String poNumber;
    private String purposeCode;
    private String typeCode;
    private LocalDate orderDate;
    private LocalDate requestedDeliveryDate;
    private String shipToCode;
    private String shipToName;
    @Builder.Default
    private List<Line> lines = new ArrayList<>();

    public int lineCount() {
        return lines == null ? 0 : lines.size();
    }

    public BigDecimal totalQty() {
        if (lines == null) {
            return BigDecimal.ZERO;
        }
        return lines.stream().map(Line::getQty).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public BigDecimal totalAmount() {
        if (lines == null) {
            return BigDecimal.ZERO;
        }
        return lines.stream().map(Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Line {
        private int lineNo;
        private BigDecimal qty;
        private String uom;
        private BigDecimal unitPrice;
        private String vendorPart;
        private String upc;
        private String description;

        public BigDecimal amount() {
            if (qty == null || unitPrice == null) {
                return BigDecimal.ZERO;
            }
            return qty.multiply(unitPrice);
        }
    }
}
