package com.yt.ai.domain.order855.service;

import com.yt.ai.domain.order855.model.OrderConfirmation;
import com.yt.ai.domain.translation.model.valobj.X12Delimiters;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Explicit mapping of the supplied webhook/profile; no XML conversion is required. */
public final class Order855Translator {
    public record Rule(String source, String target) {}
    public static List<Rule> rules() {
        return List.of(
            new Rule("DocumentType / ConfirmationStatus", "BAK01 / BAK02（00 / AC）"),
            new Rule("DistributorInfo.DistributorOrderId / DistributorOrderDate", "BAK03 / BAK04"),
            new Rule("OrderId / OrderConfirmDate", "BAK05 / BAK06（伙伴约定）"),
            new Rule("DistributorInfo.SupplierID", "REF02（REF01=IA）"),
            new Rule("DistributorInfo.ShipVia", "TD505"),
            new Rule("OrderDetails.OrderItem[].LineNumber / Quantity / UnitOfMeasure / UnitPrice", "PO101 / PO102 / PO103 / PO104"),
            new Rule("OrderDetails.OrderItem[].AcesPartName / DistributorSKU", "PO107 / PO109（VP / BP）"),
            new Rule("OrderDetails.OrderItem[].EstShipDate", "DTM02（DTM01=017）"),
            new Rule("OrderSummary.TotalNumberOfItems", "CTT01"),
            new Rule("OrderSummary.TotalAmountOfOrder", "AMT02（AMT01=TT）"));
    }
    public List<X12Segment> translate(OrderConfirmation c, X12Delimiters delimiters) {
        require(c != null, "缺少 OrderConfirmation");
        require("00".equals(c.documentType()), "首版 DocumentType 仅支持 00");
        require("AC".equals(c.status()), "当前伙伴样例仅定义 AC；其他确认类型需要单独映射");
        text(c.orderId(), "OrderId", 50, delimiters);
        date(c.confirmationDate(), "OrderConfirmDate");
        require(c.distributor() != null && c.summary() != null && c.details() != null, "缺少订单、汇总或明细字段");
        var d = c.distributor();
        text(d.purchaseOrder(), "DistributorOrderId", 22, delimiters);
        text(d.supplierId(), "SupplierID", 30, delimiters);
        text(d.shipVia(), "ShipVia", 80, delimiters);
        date(d.orderDate(), "DistributorOrderDate");
        require(!LocalDate.parse(c.confirmationDate(), DateTimeFormatter.BASIC_ISO_DATE).isBefore(LocalDate.parse(d.orderDate(), DateTimeFormatter.BASIC_ISO_DATE)), "确认日期不能早于订单日期");
        var items = c.details().items();
        require(items != null && !items.isEmpty() && items.size() <= 1000, "OrderItem 必须为 1 至 1000 行数组");
        var result = new ArrayList<X12Segment>();
        result.add(X12Segment.of("BAK", c.documentType(), c.status(), d.purchaseOrder(), d.orderDate(), c.orderId(), c.confirmationDate()));
        result.add(X12Segment.of("REF", "IA", d.supplierId()));
        result.add(X12Segment.of("TD5", "", "", "", "", d.shipVia()));
        var lines = new HashSet<String>();
        BigDecimal total = BigDecimal.ZERO;
        for (var i : items) {
            require(i != null, "OrderItem 不得包含空行");
            text(i.line(), "LineNumber", 20, delimiters);
            require(i.line().matches("[1-9][0-9]*") && lines.add(new BigInteger(i.line()).toString()), "LineNumber 必须为唯一正整数");
            text(i.sellerSku(), "AcesPartName", 48, delimiters);
            text(i.buyerSku(), "DistributorSKU", 48, delimiters);
            text(i.unit(), "UnitOfMeasure", 2, delimiters);
            require(i.unit().matches("[A-Z0-9]{2}"), "UnitOfMeasure 必须为两位代码");
            var quantity = decimal(i.quantity(), "Quantity", true);
            var price = decimal(i.price(), "UnitPrice", false);
            date(i.shipDate(), "EstShipDate");
            require(!LocalDate.parse(i.shipDate(), DateTimeFormatter.BASIC_ISO_DATE).isBefore(LocalDate.parse(c.confirmationDate(), DateTimeFormatter.BASIC_ISO_DATE)), "预计发货日期不能早于确认日期");
            result.add(X12Segment.of("PO1", i.line(), i.quantity(), i.unit(), i.price(), "", "VP", i.sellerSku(), "BP", i.buyerSku()));
            result.add(X12Segment.of("DTM", "017", i.shipDate()));
            total = total.add(quantity.multiply(price));
        }
        require(String.valueOf(items.size()).equals(c.summary().count()), "TotalNumberOfItems 必须等于商品行数");
        require(total.compareTo(decimal(c.summary().amount(), "TotalAmountOfOrder", false)) == 0, "TotalAmountOfOrder 与明细数量乘单价之和不一致");
        result.add(X12Segment.of("CTT", c.summary().count()));
        result.add(X12Segment.of("AMT", "TT", c.summary().amount()));
        return List.copyOf(result);
    }
    private static void text(String value, String name, int max, X12Delimiters d) {
        require(value != null && !value.isBlank() && value.length() <= max, name + " 缺失或超长");
        require(value.chars().allMatch(ch -> ch >= 32 && ch <= 126 && ch != d.element() && ch != d.segment() && ch != d.component() && (d.repetition() == null || ch != d.repetition())), name + " 含控制字符、非 ASCII 或 X12 分隔符");
    }
    private static BigDecimal decimal(String value, String name, boolean positive) {
        require(value != null && value.matches("[0-9]{1,15}(\\.[0-9]{1,8})?"), name + " 必须为非负十进制数，最多8位小数");
        var result = new BigDecimal(value);
        require(!positive || result.signum() > 0, name + " 必须大于0");
        return result;
    }
    private static void date(String value, String name) {
        require(value != null && value.matches("[0-9]{8}"), name + " 必须为 yyyyMMdd");
        try { LocalDate.parse(value, DateTimeFormatter.BASIC_ISO_DATE); }
        catch (DateTimeException e) { throw new IllegalArgumentException(name + " 日期无效"); }
    }
    private static void require(boolean valid, String message) { if (!valid) throw new IllegalArgumentException(message); }
}
