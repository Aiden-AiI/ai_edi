package com.yt.ai.domain.mapping.service;

import com.yt.ai.domain.document.model.entity.PurchaseOrder;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.model.valobj.X12Transaction;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

@Service
public class DefaultPurchaseOrderMapping implements IPurchaseOrderMapping {

    private static final DateTimeFormatter X12_DATE = DateTimeFormatter.BASIC_ISO_DATE;

    @Override
    public PurchaseOrder toOrder(X12Transaction transaction) {
        PurchaseOrder order = new PurchaseOrder();
        X12Segment beg = transaction.firstSegment("BEG");
        if (beg != null) {
            order.setPurposeCode(beg.getElement(1));
            order.setTypeCode(beg.getElement(2));
            order.setPoNumber(beg.getElement(3));
            order.setOrderDate(parseDate(beg.getElement(5)));
        }
        X12Segment dtm = transaction.firstSegment("DTM");
        if (dtm != null && "002".equals(dtm.getElement(1))) {
            order.setRequestedDeliveryDate(parseDate(dtm.getElement(2)));
        }
        var shipTo = transaction.findSegments("N1").stream()
                .filter(segment -> "ST".equals(segment.getElement(1))).toList();
        if (shipTo.size() > 1) throw new IllegalArgumentException("旧850映射不支持多个收货方，请核对N1*ST");
        X12Segment n1 = shipTo.isEmpty() ? null : shipTo.get(0);
        if (n1 != null) {
            order.setShipToName(n1.getElement(2));
            order.setShipToCode(n1.getElement(4));
        }
        int lineNo = 1;
        for (X12Segment po1 : transaction.findSegments("PO1")) {
            PurchaseOrder.Line line = PurchaseOrder.Line.builder()
                    .lineNo(parseInt(po1.getElement(1), lineNo))
                    .qty(parseDecimal(po1.getElement(2)))
                    .uom(po1.getElement(3))
                    .unitPrice(parseDecimal(po1.getElement(4)))
                    .build();
            for (int i = 6; i <= po1.size(); i += 2) {
                String qualifier = po1.getElement(i);
                String value = po1.getElement(i + 1);
                if ("VP".equals(qualifier)) {
                    line.setVendorPart(value);
                } else if ("UP".equals(qualifier)) {
                    line.setUpc(value);
                }
            }
            order.getLines().add(line);
            lineNo++;
        }
        return order;
    }

    @Override
    public X12Transaction toAck855(PurchaseOrder order, String ackCode) {
        List<X12Segment> segments = new ArrayList<>();
        segments.add(X12Segment.of("BAK",
                "00",
                ackCode,
                order.getPoNumber(),
                formatDate(order.getOrderDate())));
        for (PurchaseOrder.Line line : order.getLines()) {
            segments.add(X12Segment.of("PO1",
                    String.valueOf(line.getLineNo()),
                    formatDecimal(line.getQty()),
                    nullToEmpty(line.getUom()),
                    formatDecimal(line.getUnitPrice()),
                    "",
                    line.getVendorPart() == null ? "" : "VP",
                    nullToEmpty(line.getVendorPart())));
            segments.add(X12Segment.of("ACK",
                    "IA",
                    formatDecimal(line.getQty()),
                    nullToEmpty(line.getUom()),
                    "068",
                    formatDate(order.getRequestedDeliveryDate())));
        }
        segments.add(X12Segment.of("CTT", String.valueOf(order.lineCount())));
        return new X12Transaction("855", "0001", segments);
    }

    private static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value, X12_DATE);
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    private static String formatDate(LocalDate date) {
        return date == null ? "" : date.format(X12_DATE);
    }

    private static BigDecimal parseDecimal(String value) {
        if (value == null || value.isBlank()) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException ex) {
            return BigDecimal.ZERO;
        }
    }

    private static String formatDecimal(BigDecimal value) {
        return value == null ? "0" : value.stripTrailingZeros().toPlainString();
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
