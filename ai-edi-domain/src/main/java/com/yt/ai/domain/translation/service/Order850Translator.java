package com.yt.ai.domain.translation.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.translation.model.valobj.*;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;
import javax.xml.stream.*;

/**
 * 004010 850 envelope validation and explicit mapping for the supplied dropship order format.
 */
public final class Order850Translator {

    public record Mapping(String distributorId, String supplierId, String country, String shipVia, String storeName, boolean detailArray) {
    }

    public record Order(String orderId, String controlNumber, ObjectNode json) {
    }

    public record Translation(String interchangeControl, String usageIndicator, String xml, List<Order> orders, String mappedXml) {

        public Translation(String interchangeControl, String usageIndicator, String xml, List<Order> orders) {
            this(interchangeControl, usageIndicator, xml, orders, null);
        }
    }

    public record Parsed(String interchangeControl, String usageIndicator, String xml, List<X12Transaction> transactions) {
    }

    private final ObjectMapper json = new ObjectMapper();

    public Translation translate(String text, PartnerEntity partner, Mapping mapping) {
        var parsed = parse(text, partner);
        return map850(parsed, mapping);
    }

    public Translation map850(Parsed parsed, Mapping mapping) {
        if (parsed.transactions().stream().anyMatch(tx -> !"850".equals(tx.transactionSetCode())))
            fail("此流程仅支持全部为850的交换；混合事务需独立分流");
        return new Translation(parsed.interchangeControl(), parsed.usageIndicator(), parsed.xml(), parsed.transactions().stream().map(tx -> map(tx, mapping)).toList());
    }

    public record Envelope(Parsed parsed, X12Interchange interchange) {
    }

    public Parsed parse(String text, PartnerEntity partner) {
        return parseEnvelope(text, partner).parsed();
    }

    public Envelope parseEnvelope(String text, PartnerEntity partner) {
        if (text == null || text.length() < 106 || text.length() > 8 * 1024 * 1024 || !text.startsWith("ISA"))
            fail("必须提供完整 ISA…IEA 报文（最大8MiB）");
        for (int n = 0; n < text.length(); n++) if (text.charAt(n) < 32 && "\r\n\t".indexOf(text.charAt(n)) < 0)
            fail("报文包含不允许的控制字符");
        char e = text.charAt(3), c = text.charAt(104), t = text.charAt(105);
        if (e == t || e == c || c == t)
            fail("报文分隔符冲突");
        String[] raw = text.split(Pattern.quote(String.valueOf(t)), -1);
        if (raw.length > 100000)
            fail("报文段数超限");
        List<X12Segment> segments = new ArrayList<>();
        for (String value : raw) {
            if (value.isBlank())
                continue;
            String[] fields = value.strip().split(Pattern.quote(String.valueOf(e)), -1);
            if (!fields[0].matches("[A-Z][A-Z0-9]{1,2}"))
                fail("X12段标识符无效");
            segments.add(new X12Segment(fields[0], Arrays.asList(fields).subList(1, fields.length)));
        }
        var isa = segments.get(0);
        int[] lengths = { 2, 10, 2, 10, 2, 15, 2, 15, 6, 4, 1, 5, 9, 1, 1, 1 };
        if (isa.size() != 16)
            fail("ISA 元素数不正确");
        for (int i = 0; i < 16; i++) if (isa.getElement(i + 1).length() != lengths[i])
            fail("ISA" + (i + 1) + " 定长不正确");
        if (!"00401".equals(isa.getElement(12)) || !"U".equals(isa.getElement(11)))
            fail("当前仅支持 X12 004010");
        expect(isa.getElement(5), partner.getIsaQualifier(), "伙伴 ISA 限定符");
        expect(isa.getElement(6).trim(), partner.getIsaId(), "伙伴 ISA ID");
        expect(isa.getElement(7), partner.getSelfIsaQualifier(), "本方 ISA 限定符");
        expect(isa.getElement(8).trim(), partner.getSelfIsaId(), "本方 ISA ID");
        expect(isa.getElement(15), partner.getUsageIndicator(), "测试/生产标识");
        if (!isa.getElement(13).matches("[0-9]{9}"))
            fail("ISA13 控制号无效");
        List<X12Transaction> transactionsParsed = new ArrayList<>();
        List<X12FunctionalGroup> functionalGroups = new ArrayList<>();
        int position = 1, groups = 0;
        Set<String> transactionIds = new HashSet<>();
        while (position < segments.size() && segments.get(position).tag().equals("GS")) {
            var gs = segments.get(position++);
            groups++;
            if (!"004010".equals(gs.getElement(8)))
                fail("当前仅支持 GS08=004010");
            expect(gs.getElement(2), partner.getGsId(), "伙伴 GS ID");
            expect(gs.getElement(3), partner.getSelfGsId(), "本方 GS ID");
            int transactions = 0;
            int groupStart = transactionsParsed.size();
            while (position < segments.size() && segments.get(position).tag().equals("ST")) {
                int start = position;
                var st = segments.get(position++);
                transactions++;
                if (!st.getElement(1).matches("[0-9]{3}"))
                    fail("ST01事务类型无效");
                if ("850".equals(st.getElement(1)) && !"PO".equals(gs.getElement(1)))
                    fail("850要求 GS01=PO");
                if (st.getElement(2).isBlank() || !transactionIds.add(gs.getElement(6) + "/" + st.getElement(2)))
                    fail("事务控制号缺失或重复");
                List<X12Segment> business = new ArrayList<>();
                while (position < segments.size() && !segments.get(position).tag().equals("SE")) {
                    var segment = segments.get(position++);
                    if (Set.of("ISA", "GS", "ST", "GE", "IEA").contains(segment.tag()))
                        fail("事务缺少SE或信封结构错误");
                    business.add(segment);
                }
                if (position >= segments.size())
                    fail("事务缺少SE");
                var se = segments.get(position++);
                expect(se.getElement(2), st.getElement(2), "ST/SE 控制号");
                count(se.getElement(1), position - start, "SE 段数");
                transactionsParsed.add(new X12Transaction(st.getElement(1), st.getElement(2), List.copyOf(business)));
            }
            if (transactions == 0 || position >= segments.size() || !segments.get(position).tag().equals("GE"))
                fail("功能组缺少事务或GE");
            var ge = segments.get(position++);
            count(ge.getElement(1), transactions, "GE 事务数");
            expect(ge.getElement(2), gs.getElement(6), "GS/GE 控制号");
            functionalGroups.add(new X12FunctionalGroup(gs.getElement(1), gs.getElement(2), gs.getElement(3), gs.getElement(4), gs.getElement(5), gs.getElement(6), gs.getElement(8), transactionsParsed.subList(groupStart, transactionsParsed.size())));
        }
        if (groups == 0 || position != segments.size() - 1 || !segments.get(position).tag().equals("IEA"))
            fail("交换缺少IEA或存在额外数据");
        var iea = segments.get(position);
        count(iea.getElement(1), groups, "IEA 功能组数");
        expect(iea.getElement(2), isa.getElement(13), "ISA/IEA 控制号");
        var parsed = new Parsed(isa.getElement(13), isa.getElement(15), xml(segments), List.copyOf(transactionsParsed));
        var interchange = new X12Interchange(new X12Delimiters(e, t, c, null), isa.getElement(5), isa.getElement(6).trim(), isa.getElement(7), isa.getElement(8).trim(), isa.getElement(9), isa.getElement(10), isa.getElement(12), isa.getElement(13), "1".equals(isa.getElement(14)), isa.getElement(15), functionalGroups);
        return new Envelope(parsed, interchange);
    }

    private Order map(X12Transaction tx, Mapping m) {
        var beg = tx.firstSegment("BEG");
        if (beg == null || beg.getElement(3).isBlank())
            fail("850缺少BEG订单号");
        if (!"00".equals(beg.getElement(1)))
            fail("当前仅支持原始订单 BEG01=00；变更订单需独立处理");
        String id = beg.getElement(3), date = date(beg.getElement(5));
        ObjectNode root = json.createObjectNode(), order = root.putObject("yt_order");
        common(order, id, m);
        order.put("order_type", beg.getElement(2)).put("order_date", date);
        var supplier = order.putObject("yt_supplier_info");
        common(supplier, id, m);
        supplier.put("supplier_number", Objects.toString(m.supplierId(), ""));
        for (String field : List.of("supplier_name", "delivery_contact", "phone", "address_line1", "address_line2", "city", "province", "postal_code", "country")) supplier.put(field, "");
        var info = order.putObject("yt_distributor_info");
        common(info, id, m);
        info.put("supplier_id", Objects.toString(m.supplierId(), ""));
        String shipDate = defaultShipNoLater(date);
        for (var d : tx.findSegments("DTM")) if ("010".equals(d.getElement(1)))
            shipDate = date(d.getElement(2));
        info.put("ship_no_later", shipDate).put("ship_via", Objects.toString(m.shipVia(), "")).put("contact_name", "").put("contact_phone", "").put("contact_email", "").put("store_name", Objects.toString(m.storeName(), "")).put("store_id", "");
        var shipping = order.putObject("yt_shipping_info");
        common(shipping, id, m);
        for (String field : List.of("recipient_name", "recipient_id", "recipient_delivery_contact", "recipient_phone", "address_line1", "address_line2", "city", "province", "postal_code")) shipping.put(field, "");
        shipping.put("country", Objects.toString(m.country(), ""));
        boolean ship = false, foundShip = false;
        List<ObjectNode> lines = new ArrayList<>();
        Set<String> lineIds = new HashSet<>();
        for (var s : tx.segments()) {
            if (s.tag().equals("N1")) {
                ship = "ST".equals(s.getElement(1));
                if (ship) {
                    if (foundShip)
                        fail("多个Ship-To地址不支持");
                    foundShip = true;
                    shipping.put("recipient_name", s.getElement(2)).put("recipient_id", s.getElement(4));
                }
            } else if (ship && s.tag().equals("N3"))
                shipping.put("address_line1", s.getElement(1)).put("address_line2", s.getElement(2));
            else if (ship && s.tag().equals("N4")) {
                shipping.put("city", s.getElement(1)).put("province", s.getElement(2)).put("postal_code", s.getElement(3));
                if (!s.getElement(4).isBlank())
                    shipping.put("country", s.getElement(4));
            } else if (ship && s.tag().equals("PER")) {
                shipping.put("recipient_delivery_contact", s.getElement(2));
                for (int n = 3; n <= s.size() - 1; n += 2) if ("PH".equals(s.getElement(n)))
                    shipping.put("recipient_phone", s.getElement(n + 1));
            } else if (s.tag().equals("PO1")) {
                ship = false;
                if (s.getElement(1).isBlank() || !lineIds.add(s.getElement(1)))
                    fail("商品行号缺失或重复");
                try {
                    if (new BigDecimal(s.getElement(2)).signum() <= 0 || new BigDecimal(s.getElement(4)).signum() < 0)
                        fail("商品数量/价格无效");
                } catch (NumberFormatException ex) {
                    fail("商品数量/价格必须为数值");
                }
                var line = json.createObjectNode();
                common(line, id, m);
                line.put("line_number", s.getElement(1)).put("quantity", s.getElement(2)).put("unit_of_measure", s.getElement(3)).put("unit_price", s.getElement(4));
                line.put("distributor_sku", "").put("aces_part_name", "").put("description", "");
                for (int n = 6; n <= s.size() - 1; n += 2) {
                    String field = switch(s.getElement(n)) {
                        case "BP" ->
                            "distributor_sku";
                        case "VP" ->
                            "aces_part_name";
                        case "BC" ->
                            "description";
                        default ->
                            null;
                    };
                    if (field != null)
                        line.put(field, s.getElement(n + 1));
                }
                lines.add(line);
            }
        }
        if (!foundShip || lines.isEmpty())
            fail("850必须包含Ship-To地址和商品行");
        if (shipping.path("address_line1").asText().isBlank() || shipping.path("city").asText().isBlank())
            fail("收货地址不完整");
        var ctt = tx.firstSegment("CTT");
        if (ctt != null)
            count(ctt.getElement(1), lines.size(), "CTT 商品行数");
        if (lines.size() == 1)
            order.set("yt_order_detail", lines.get(0));
        else {
            var array = order.putArray("yt_order_detail");
            lines.forEach(array::add);
        }
        return new Order(id, tx.controlNumber(), root);
    }

    private void common(ObjectNode node, String id, Mapping m) {
        node.put("order_id", id).put("distributor_id", m.distributorId());
    }

    public static String defaultShipNoLater(String orderDate) {
        try {
            return LocalDate.parse(orderDate).plusDays(1).toString();
        } catch (Exception ex) {
            throw new IllegalArgumentException("下单日期无效，无法计算最晚标发日期");
        }
    }

    private static String date(String value) {
        try {
            return LocalDate.parse(value, DateTimeFormatter.BASIC_ISO_DATE).toString();
        } catch (Exception ex) {
            throw new IllegalArgumentException("订单日期/发货日期无效");
        }
    }

    private static void expect(String actual, String expected, String name) {
        if (expected == null || expected.isBlank() || !expected.equals(actual))
            fail(name + "不匹配或未配置");
    }

    private static void count(String value, int expected, String name) {
        try {
            if (Integer.parseInt(value) != expected)
                fail(name + "不匹配");
        } catch (NumberFormatException ex) {
            fail(name + "无效");
        }
    }

    private static void fail(String message) {
        throw new IllegalArgumentException(message);
    }

    private static String xml(List<X12Segment> segments) {
        try {
            var output = new StringWriter();
            var w = XMLOutputFactory.newFactory().createXMLStreamWriter(output);
            w.writeStartDocument("UTF-8", "1.0");
            w.writeStartElement("Interchange");
            w.writeDefaultNamespace("urn:ai-edi:x12:004010");
            for (var s : segments) {
                w.writeStartElement(s.tag());
                for (int i = 1; i <= s.size(); i++) {
                    w.writeStartElement(s.tag() + String.format(Locale.ROOT, "%02d", i));
                    w.writeCharacters(s.getElement(i));
                    w.writeEndElement();
                }
                w.writeEndElement();
            }
            w.writeEndElement();
            w.writeEndDocument();
            w.close();
            return output.toString();
        } catch (XMLStreamException ex) {
            throw new IllegalStateException("XML转换失败", ex);
        }
    }
}
