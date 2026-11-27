package com.yt.ai.domain.invoice810.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.yt.ai.domain.invoice810.model.Invoice810Models.InvoiceLine;
import com.yt.ai.domain.invoice810.model.Invoice810Models.OrderPriceItem;
import com.yt.ai.domain.invoice810.model.Invoice810Models.ValidatedInvoice;
import com.yt.ai.domain.mapping.service.GenericXmlMappingEngine;
import com.yt.ai.domain.order856.service.ShipmentProgressPolicy;
import com.yt.ai.domain.translation.model.valobj.X12Delimiters;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.w3c.dom.Element;

/**
 * EDI 810 发票确定性校验与 X12 业务段生成器。
 *
 * <ul>
 *   <li>全程采用 {@link BigDecimal} 精确核算金额，严禁使用 {@code double}/{@code float}。</li>
 *   <li>强制核验 {@code sum(IT1_qty * IT1_unit_price) + SAC_net + tax == TDS_total}。</li>
 *   <li>支持与 850 订单及 856 发货单进行三单数量与单价容差防呆比对。</li>
 * </ul>
 */
public final class Invoice810Validator {

    private Invoice810Validator() {}

    public static ValidatedInvoice translateAndValidate(JsonNode mapped, String asnNumberHint, X12Delimiters delimiters) {
        if (mapped == null || !mapped.isObject()) {
            throw new IllegalArgumentException("810映射输出必须为JSON对象");
        }
        JsonNode big = mapped.path("BIG");
        String invoiceDate = text(big, "BIG01");
        String invoiceNo = text(big, "BIG02");
        String orderDate = text(big, "BIG03");
        String purchaseOrder = text(big, "BIG04");

        validateDate(invoiceDate, "BIG01(发票日期)");
        if (invoiceNo.isEmpty() || invoiceNo.length() > 64) {
            throw new IllegalArgumentException("BIG02(发票号)必填且不超过64字符");
        }
        if (!orderDate.isEmpty()) {
            validateDate(orderDate, "BIG03(订单日期)");
        }
        if (purchaseOrder.length() > 128) {
            throw new IllegalArgumentException("BIG04(采购订单号)不超过128字符");
        }
        ensureClean(invoiceNo, delimiters, "BIG02");
        ensureClean(purchaseOrder, delimiters, "BIG04");

        List<X12Segment> segments = new ArrayList<>();
        if (!purchaseOrder.isEmpty() || !orderDate.isEmpty()) {
            segments.add(new X12Segment("BIG", List.of(invoiceDate, invoiceNo, orderDate, purchaseOrder)));
        } else {
            segments.add(new X12Segment("BIG", List.of(invoiceDate, invoiceNo)));
        }

        String currency = text(mapped.path("CUR"), "CUR02");
        if (currency.isEmpty()) {
            currency = "USD";
        }
        if (!currency.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("CUR02(币种代码)须为3位大写ISO货币码，如 USD");
        }
        String curEntity = firstNonBlank(text(mapped.path("CUR"), "CUR01"), "BY").toUpperCase(Locale.ROOT);
        ensureClean(curEntity, delimiters, "CUR01");
        if (!curEntity.matches("[A-Z0-9]{2,3}")) {
            throw new IllegalArgumentException("CUR01(币种实体代码)须为2至3位大写字母或数字");
        }
        segments.add(new X12Segment("CUR", List.of(curEntity, currency)));

        addPartySegment(segments, "RE", mapped.path("RemitTo"), delimiters);
        addPartySegment(segments, "BT", mapped.path("BillTo"), delimiters);

        String netDays = text(mapped.path("ITD"), "ITD07");
        if (!netDays.isEmpty()) {
            if (!netDays.matches("[0-9]{1,3}")) {
                throw new IllegalArgumentException("ITD07(账期天数)须为1至3位整数");
            }
            segments.add(new X12Segment("ITD", List.of("01", "3", "", "", "", "", netDays)));
        }

        JsonNode itemsNode = mapped.path("ItemLoop");
        if (!itemsNode.isArray() || itemsNode.isEmpty() || itemsNode.size() > 1000) {
            throw new IllegalArgumentException("810发票必须包含1至1000条商品行明细（ItemLoop）");
        }

        List<InvoiceLine> lines = new ArrayList<>();
        java.util.Set<Integer> seenLineNos = new java.util.HashSet<>();
        BigDecimal linesSubtotal = BigDecimal.ZERO;
        int idx = 0;
        for (JsonNode itemNode : itemsNode) {
            idx++;
            JsonNode it1 = itemNode.path("IT1");
            String lineIdRaw = text(it1, "IT101");
            int lineNo = lineIdRaw.isEmpty() ? idx : parsePositiveInt(lineIdRaw, "IT101(行号)");
            if (!seenLineNos.add(lineNo)) {
                throw new IllegalArgumentException("810发票存在重复的 IT101(行号): " + lineNo);
            }
            BigDecimal qty = parseDecimal(text(it1, "IT102"), "IT102(开票数量)");
            if (qty.signum() <= 0) {
                throw new IllegalArgumentException("第" + idx + "行开票数量必须大于0");
            }
            String unit = text(it1, "IT103");
            if (unit.isEmpty() || !unit.matches("[A-Z0-9]{2}")) {
                throw new IllegalArgumentException("第" + idx + "行 IT103(计量单位)须为2位X12单位码，如 EA");
            }
            BigDecimal unitPrice = parseDecimal(text(it1, "IT104"), "IT104(单价)");
            if (unitPrice.signum() < 0) {
                throw new IllegalArgumentException("第" + idx + "行单价不能为负数");
            }
            String vpQual = firstNonBlank(text(it1, "IT106"), "VP").toUpperCase(Locale.ROOT);
            String vendorPart = text(it1, "IT107");
            String bpQual = firstNonBlank(text(it1, "IT108"), "BP").toUpperCase(Locale.ROOT);
            String buyerSku = text(it1, "IT109");
            if (vendorPart.isEmpty() && buyerSku.isEmpty()) {
                throw new IllegalArgumentException("第" + idx + "行至少提供供应商料号(IT107)或买方SKU(IT109)");
            }
            if (!vpQual.matches("[A-Z0-9]{2}") || !bpQual.matches("[A-Z0-9]{2}")) {
                throw new IllegalArgumentException("第" + idx + "行料号限定符(IT106/IT108)须为2位大写字母或数字");
            }
            ensureClean(vpQual, delimiters, "IT106");
            ensureClean(bpQual, delimiters, "IT108");
            ensureClean(vendorPart, delimiters, "IT107");
            ensureClean(buyerSku, delimiters, "IT109");

            List<String> it1Elements = new ArrayList<>(List.of(
                    String.valueOf(lineNo),
                    stripTrailingZeros(qty),
                    unit,
                    stripTrailingZeros(unitPrice),
                    "PE"));
            if (!vendorPart.isEmpty()) {
                it1Elements.add(vpQual);
                it1Elements.add(vendorPart);
            }
            if (!buyerSku.isEmpty()) {
                it1Elements.add(bpQual);
                it1Elements.add(buyerSku);
            }
            segments.add(new X12Segment("IT1", it1Elements));

            String desc = text(itemNode.path("PID"), "PID05");
            if (!desc.isEmpty()) {
                ensureClean(desc, delimiters, "PID05");
                segments.add(new X12Segment("PID", List.of("F", "", "", "", desc.length() > 80 ? desc.substring(0, 80) : desc)));
            }

            InvoiceLine line = new InvoiceLine(lineNo, qty, unit, unitPrice, vendorPart, buyerSku, desc);
            lines.add(line);
            linesSubtotal = linesSubtotal.add(line.extendedAmount());
        }

        BigDecimal taxAmount = parseOptionalMoney(text(mapped.path("TXI"), "TXI02"), "TXI02(税额)")
                .setScale(2, RoundingMode.HALF_UP);
        if (taxAmount.signum() < 0) {
            throw new IllegalArgumentException("税额不能为负数");
        }

        JsonNode sacNode = mapped.path("SAC");
        BigDecimal sacRawAmount = parseOptionalMoney(text(sacNode, "SAC05"), "SAC05(附加费/折扣)")
                .setScale(2, RoundingMode.HALF_UP);
        if (sacRawAmount.signum() < 0) {
            throw new IllegalArgumentException("SAC05金额须填写非负绝对值，扣减请用 SAC01=A");
        }
        String sacInd = firstNonBlank(text(sacNode, "SAC01"), "C").toUpperCase(Locale.ROOT);
        if (!"C".equals(sacInd) && !"A".equals(sacInd)) {
            throw new IllegalArgumentException("SAC01须为 C(费用增加) 或 A(折扣扣减)");
        }
        String sacCode = firstNonBlank(text(sacNode, "SAC02"), "D240").toUpperCase(Locale.ROOT);
        ensureClean(sacCode, delimiters, "SAC02");
        if (!sacCode.matches("[A-Z0-9]{4}")) {
            throw new IllegalArgumentException("SAC02(费用代码)须为4位大写字母或数字");
        }
        BigDecimal sacNet = "A".equals(sacInd) ? sacRawAmount.negate() : sacRawAmount;

        String tdsRaw = text(mapped.path("TDS"), "TDS01");
        if (tdsRaw.isEmpty()) {
            throw new IllegalArgumentException("TDS01(发票总金额)不能为空");
        }
        BigDecimal expectedTotal = linesSubtotal.setScale(2, RoundingMode.HALF_UP)
                .add(sacNet)
                .add(taxAmount)
                .setScale(2, RoundingMode.HALF_UP);
        if (expectedTotal.signum() < 0) {
            throw new IllegalArgumentException("核算后的发票总金额不能小于0");
        }
        BigDecimal declaredTotal = parseTdsAmount(tdsRaw);
        if (declaredTotal.compareTo(expectedTotal) != 0) {
            throw new IllegalArgumentException(
                    "810发票金额平衡校验不通过：行合计("
                            + linesSubtotal.setScale(2, RoundingMode.HALF_UP).toPlainString()
                            + ") + 附加费净额("
                            + sacNet.setScale(2, RoundingMode.HALF_UP).toPlainString()
                            + ") + 税额("
                            + taxAmount.setScale(2, RoundingMode.HALF_UP).toPlainString()
                            + ") = "
                            + expectedTotal.toPlainString()
                            + "，与申报总额("
                            + declaredTotal.toPlainString()
                            + ")不一致");
        }

        // X12 810 TDS01 uses N2 format (implied 2 decimal places, in cents)
        String tdsCents = expectedTotal.movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).toPlainString();
        segments.add(new X12Segment("TDS", List.of(tdsCents)));

        if (taxAmount.signum() > 0) {
            segments.add(new X12Segment("TXI", List.of("TX", taxAmount.setScale(2, RoundingMode.HALF_UP).toPlainString())));
        }

        String carrier = text(mapped.path("CAD"), "CAD05");
        if (!carrier.isEmpty()) {
            ensureClean(carrier, delimiters, "CAD05");
            segments.add(new X12Segment("CAD", List.of("T", "", "", "", carrier)));
        }

        if (sacRawAmount.signum() > 0) {
            String sacCents = sacRawAmount.setScale(2, RoundingMode.HALF_UP)
                    .movePointRight(2)
                    .setScale(0, RoundingMode.UNNECESSARY)
                    .toPlainString();
            segments.add(new X12Segment("SAC", List.of(sacInd, sacCode, "", "", sacCents)));
        }

        segments.add(new X12Segment("CTT", List.of(String.valueOf(lines.size()))));

        String cleanAsn = asnNumberHint == null ? "" : asnNumberHint.trim();
        if (cleanAsn.length() > 64) {
            throw new IllegalArgumentException("关联ASN单号长度不超过64字符");
        }

        return new ValidatedInvoice(
                invoiceNo,
                invoiceDate,
                purchaseOrder,
                cleanAsn,
                currency,
                linesSubtotal.setScale(2, RoundingMode.HALF_UP),
                sacNet.setScale(2, RoundingMode.HALF_UP),
                taxAmount.setScale(2, RoundingMode.HALF_UP),
                expectedTotal,
                lines.size(),
                List.copyOf(lines),
                List.copyOf(segments));
    }

    /**
     * 跨单据三单防呆核对：比对 810 开票明细与 850 采购订单及已发 856 发货单。
     */
    public static void validateThreeWayMatch(
            ValidatedInvoice invoice,
            List<OrderPriceItem> orderItems,
            List<ShipmentProgressPolicy.Notice> shipmentNotices,
            BigDecimal amountTolerance) {
        validateThreeWayMatch(invoice, orderItems, shipmentNotices, Map.of(), amountTolerance);
    }

    public static void validateThreeWayMatch(
            ValidatedInvoice invoice,
            List<OrderPriceItem> orderItems,
            List<ShipmentProgressPolicy.Notice> shipmentNotices,
            Map<String, BigDecimal> priorInvoicedByItem,
            BigDecimal amountTolerance) {
        BigDecimal tol = amountTolerance == null ? new BigDecimal("0.01") : amountTolerance.max(BigDecimal.ZERO);
        if (invoice.purchaseOrder() == null || invoice.purchaseOrder().isBlank()) {
            throw new IllegalArgumentException("已开启订单匹配校验（requireOrderMatch），810发票必须提供采购订单号（BIG04）");
        }
        if (orderItems == null || orderItems.isEmpty()) {
            throw new IllegalArgumentException("810三单匹配拦截：未找到同伙伴、同环境的850采购订单 " + invoice.purchaseOrder());
        }

        boolean hasShipments = shipmentNotices != null && !shipmentNotices.isEmpty();
        if (!invoice.asnNumber().isBlank()) {
            if (!hasShipments || shipmentNotices.stream().noneMatch(n -> invoice.asnNumber().equals(n.asnNumber()))) {
                throw new IllegalArgumentException("810三单匹配拦截：未找到已发出的关联856发货单 " + invoice.asnNumber());
            }
        }

        Map<String, BigDecimal> shippedByItem = new LinkedHashMap<>();
        if (hasShipments) {
            for (var notice : shipmentNotices) {
                if (!notice.error().isBlank()) continue;
                if (!invoice.asnNumber().isBlank() && !invoice.asnNumber().equals(notice.asnNumber())) {
                    continue;
                }
                for (var pkg : notice.packages()) {
                    for (var sItem : pkg.items()) {
                        String key = matchKey(sItem.sku(), sItem.part());
                        shippedByItem.merge(key, sItem.quantity(), BigDecimal::add);
                    }
                }
            }
        }

        Map<String, BigDecimal> currentInvoicedByOrderItem = new LinkedHashMap<>();
        for (InvoiceLine invLine : invoice.lines()) {
            List<OrderPriceItem> matchingOrders = findMatchingOrderItems(invLine, orderItems);
            if (matchingOrders.isEmpty()) {
                throw new IllegalArgumentException(
                        "810三单匹配拦截：第" + invLine.lineNo() + "行商品(" + invLine.buyerSku() + "/" + invLine.vendorPart()
                                + ")不在850采购订单 " + invoice.purchaseOrder() + " 明细中");
            }
            OrderPriceItem refOrder = matchingOrders.get(0);
            if (!refOrder.unit().isBlank() && !refOrder.unit().equalsIgnoreCase(invLine.unit())) {
                throw new IllegalArgumentException(
                        "810三单匹配拦截：第" + invLine.lineNo() + "行计量单位(" + invLine.unit()
                                + ")与850订单单位(" + refOrder.unit() + ")不一致");
            }
            for (OrderPriceItem matchedOrder : matchingOrders) {
                if (matchedOrder.unitPrice() != null) {
                    BigDecimal unitDiff = invLine.unitPrice().subtract(matchedOrder.unitPrice()).abs();
                    if (unitDiff.compareTo(tol) > 0) {
                        throw new IllegalArgumentException(
                                "810三单匹配拦截：商品 " + firstNonBlank(invLine.buyerSku(), invLine.vendorPart())
                                        + " 开票单价(" + invLine.unitPrice().toPlainString()
                                        + ")与850订单单价(" + matchedOrder.unitPrice().toPlainString()
                                        + ")偏差超出容差(" + tol.toPlainString() + ")");
                    }
                }
            }
            String itemKey = matchKey(refOrder.buyerSku(), refOrder.vendorPart());
            currentInvoicedByOrderItem.merge(itemKey, invLine.quantity(), BigDecimal::add);
        }

        // Aggregate ordered quantities & check cumulative invoiced quantities (prior + current)
        Map<String, BigDecimal> orderedByItem = new LinkedHashMap<>();
        Map<String, OrderPriceItem> sampleByItem = new LinkedHashMap<>();
        for (OrderPriceItem oi : orderItems) {
            String k = matchKey(oi.buyerSku(), oi.vendorPart());
            orderedByItem.merge(k, oi.orderedQty(), BigDecimal::add);
            sampleByItem.putIfAbsent(k, oi);
        }

        for (var entry : currentInvoicedByOrderItem.entrySet()) {
            String k = entry.getKey();
            OrderPriceItem ref = sampleByItem.get(k);
            String label = firstNonBlank(ref.buyerSku(), ref.vendorPart());
            BigDecimal priorQty = lookupPriorQty(ref, priorInvoicedByItem);
            BigDecimal totalInvoiced = entry.getValue().add(priorQty);
            BigDecimal orderedQty = orderedByItem.getOrDefault(k, BigDecimal.ZERO);
            if (totalInvoiced.compareTo(orderedQty) > 0) {
                throw new IllegalArgumentException(
                        "810三单匹配拦截：商品 " + label
                                + " 累计开票数量(" + totalInvoiced.toPlainString()
                                + ")超过850订购数量(" + orderedQty.toPlainString() + ")");
            }
            if (hasShipments) {
                BigDecimal shippedQty = lookupShippedQty(
                        new InvoiceLine(1, entry.getValue(), ref.unit(), BigDecimal.ZERO, ref.vendorPart(), ref.buyerSku(), ""),
                        shippedByItem);
                BigDecimal compareQty = invoice.asnNumber().isBlank() ? totalInvoiced : entry.getValue();
                if (compareQty.compareTo(shippedQty) > 0) {
                    throw new IllegalArgumentException(
                            "810三单匹配拦截：商品 " + label
                                    + " 开票数量(" + compareQty.toPlainString()
                                    + ")超过856累计实发数量(" + shippedQty.toPlainString() + ")");
                }
            }
        }
    }

    /** 从 850 sourceXml 提取含单价（PO104）的订购商品行，供 810 三单匹配与全链路对账共享。 */
    public static List<OrderPriceItem> parseOrderPriceItems(String sourceXml, String purchaseOrder) {
        if (sourceXml == null || sourceXml.isBlank()) {
            return List.of();
        }
        try {
            var doc = GenericXmlMappingEngine.document(sourceXml);
            var all = doc.getElementsByTagNameNS("*", "*");
            var result = new ArrayList<OrderPriceItem>();
            String currentPo = "";
            for (int i = 0; i < all.getLength(); i++) {
                var e = (Element) all.item(i);
                String name = e.getLocalName() == null ? e.getTagName() : e.getLocalName();
                if ("BEG".equals(name)) {
                    currentPo = child(e, "BEG03");
                }
                if (!"PO1".equals(name) || (!purchaseOrder.isBlank() && !purchaseOrder.equals(currentPo))) {
                    continue;
                }
                String sku = "";
                String part = "";
                for (int n = 6; n < 30; n += 2) {
                    String q = child(e, "PO1" + String.format(Locale.ROOT, "%02d", n));
                    if (q.isBlank()) break;
                    String code = child(e, "PO1" + String.format(Locale.ROOT, "%02d", n + 1));
                    if ("BP".equals(q)) sku = code;
                    if ("VP".equals(q)) part = code;
                }
                if (e.getParentNode() instanceof Element parent) {
                    if (sku.isBlank()) sku = descendant(parent, "BP");
                    if (part.isBlank()) part = descendant(parent, "VP");
                }
                BigDecimal qty = new BigDecimal(child(e, "PO102"));
                String unit = child(e, "PO103");
                String priceRaw = child(e, "PO104");
                BigDecimal price = priceRaw.isBlank() ? null : new BigDecimal(priceRaw);
                result.add(new OrderPriceItem(sku, part, unit, qty, price));
            }
            return List.copyOf(result);
        } catch (Exception ex) {
            return List.of();
        }
    }

    /** 从冻结 X12 810 原文中解析总金额（TDS01 分为单位转元），供全链路对账核验。 */
    public static BigDecimal parseTotalFromX12(String x12) {
        if (x12 == null || !x12.startsWith("ISA") || x12.length() < 106) {
            return BigDecimal.ZERO;
        }
        char elem = x12.charAt(3);
        char segTerm = x12.charAt(105);
        for (String seg : x12.split(Pattern.quote(String.valueOf(segTerm)))) {
            String trimmed = seg.strip();
            if (trimmed.startsWith("TDS" + elem)) {
                String[] parts = trimmed.split(Pattern.quote(String.valueOf(elem)), -1);
                if (parts.length >= 2 && parts[1].matches("-?[0-9]+")) {
                    return new BigDecimal(parts[1]).movePointLeft(2).setScale(2, RoundingMode.HALF_UP);
                }
            }
        }
        return BigDecimal.ZERO;
    }

    private static List<OrderPriceItem> findMatchingOrderItems(InvoiceLine line, List<OrderPriceItem> orderItems) {
        List<OrderPriceItem> matches = new ArrayList<>();
        for (OrderPriceItem item : orderItems) {
            boolean hasLineSku = !line.buyerSku().isEmpty();
            boolean hasLinePart = !line.vendorPart().isEmpty();
            boolean skuConflict = hasLineSku && !item.buyerSku().isEmpty() && !line.buyerSku().equals(item.buyerSku());
            boolean partConflict = hasLinePart && !item.vendorPart().isEmpty() && !line.vendorPart().equals(item.vendorPart());
            if (skuConflict || partConflict) {
                continue;
            }
            boolean skuMatch = hasLineSku && line.buyerSku().equals(item.buyerSku());
            boolean partMatch = hasLinePart && line.vendorPart().equals(item.vendorPart());
            if (skuMatch || partMatch) {
                matches.add(item);
            }
        }
        return matches;
    }

    private static BigDecimal lookupPriorQty(OrderPriceItem ref, Map<String, BigDecimal> priorByItem) {
        if (priorByItem == null || priorByItem.isEmpty()) {
            return BigDecimal.ZERO;
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (var entry : priorByItem.entrySet()) {
            String[] parts = entry.getKey().split("\u0000", -1);
            String pSku = parts.length > 0 ? parts[0] : "";
            String pPart = parts.length > 1 ? parts[1] : "";
            if ((!ref.buyerSku().isEmpty() && ref.buyerSku().equals(pSku))
                    || (!ref.vendorPart().isEmpty() && ref.vendorPart().equals(pPart))) {
                sum = sum.add(entry.getValue());
            }
        }
        return sum;
    }

    public static Map<String, BigDecimal> parseInvoicedQuantitiesFromX12(String x12) {
        Map<String, BigDecimal> map = new LinkedHashMap<>();
        if (x12 == null || !x12.startsWith("ISA") || x12.length() < 106) {
            return map;
        }
        char elem = x12.charAt(3);
        char segTerm = x12.charAt(105);
        for (String seg : x12.split(Pattern.quote(String.valueOf(segTerm)))) {
            String trimmed = seg.strip();
            if (!trimmed.startsWith("IT1" + elem)) continue;
            String[] f = trimmed.split(Pattern.quote(String.valueOf(elem)), -1);
            if (f.length < 3 || f[2].isBlank()) continue;
            BigDecimal qty;
            try {
                qty = new BigDecimal(f[2].trim());
            } catch (NumberFormatException ex) {
                continue;
            }
            String sku = "";
            String part = "";
            for (int i = 6; i + 1 < f.length; i += 2) {
                if ("BP".equals(f[i])) sku = f[i + 1].trim();
                if ("VP".equals(f[i])) part = f[i + 1].trim();
            }
            if (!sku.isEmpty() || !part.isEmpty()) {
                map.merge(matchKey(sku, part), qty, BigDecimal::add);
            }
        }
        return map;
    }

    private static BigDecimal lookupShippedQty(InvoiceLine line, Map<String, BigDecimal> shippedByItem) {
        String exact = matchKey(line.buyerSku(), line.vendorPart());
        if (shippedByItem.containsKey(exact)) {
            return shippedByItem.get(exact);
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (var entry : shippedByItem.entrySet()) {
            String[] parts = entry.getKey().split("\u0000", -1);
            String sSku = parts.length > 0 ? parts[0] : "";
            String sPart = parts.length > 1 ? parts[1] : "";
            if ((!line.buyerSku().isEmpty() && Objects.equals(line.buyerSku(), sSku))
                    || (!line.vendorPart().isEmpty() && Objects.equals(line.vendorPart(), sPart))) {
                sum = sum.add(entry.getValue());
            }
        }
        return sum;
    }

    private static String matchKey(String sku, String part) {
        return Objects.toString(sku, "") + "\u0000" + Objects.toString(part, "");
    }

    private static void addPartySegment(List<X12Segment> out, String qualifier, JsonNode party, X12Delimiters d) {
        if (party == null || !party.isObject()) return;
        String name = text(party, "N102");
        String code = text(party, "N104");
        if (name.isEmpty() && code.isEmpty()) return;
        ensureClean(name, d, qualifier + ".N102");
        ensureClean(code, d, qualifier + ".N104");
        if (!code.isEmpty()) {
            out.add(new X12Segment("N1", List.of(qualifier, name.isEmpty() ? qualifier : name, "92", code)));
        } else {
            out.add(new X12Segment("N1", List.of(qualifier, name)));
        }
    }

    private static BigDecimal parseTdsAmount(String raw) {
        return parseDecimal(raw, "TDS01(发票总金额)").setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal parseOptionalMoney(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return BigDecimal.ZERO;
        }
        if (!raw.trim().matches("-?[0-9]+(\\.[0-9]{1,2})?")) {
            throw new IllegalArgumentException(field + " 最多保留2位小数");
        }
        return new BigDecimal(raw.trim());
    }

    private static BigDecimal parseDecimal(String raw, String field) {
        if (raw == null || !raw.trim().matches("-?[0-9]+(\\.[0-9]{1,4})?")) {
            throw new IllegalArgumentException(field + " 必须为合法十进制数值");
        }
        return new BigDecimal(raw.trim());
    }

    private static int parsePositiveInt(String raw, String field) {
        if (!raw.matches("[0-9]{1,6}") || Integer.parseInt(raw) <= 0) {
            throw new IllegalArgumentException(field + " 必须为正整数");
        }
        return Integer.parseInt(raw);
    }

    private static void validateDate(String value, String field) {
        try {
            if (!value.matches("[0-9]{8}")) {
                throw new IllegalArgumentException();
            }
            LocalDate.parse(value, DateTimeFormatter.BASIC_ISO_DATE);
        } catch (Exception e) {
            throw new IllegalArgumentException(field + " 须为有效 yyyyMMdd 日期");
        }
    }

    private static void ensureClean(String value, X12Delimiters d, String field) {
        if (value == null || value.isEmpty()) return;
        if (value.indexOf(d.element()) >= 0 || value.indexOf(d.segment()) >= 0 || value.indexOf(d.component()) >= 0) {
            throw new IllegalArgumentException(field + " 包含非法的 X12 分隔符字符");
        }
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch < 32 || ch > 126) {
                throw new IllegalArgumentException(field + " 仅允许可打印 ASCII 字符");
            }
        }
    }

    private static String stripTrailingZeros(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0).toPlainString() : stripped.toPlainString();
    }

    private static String text(JsonNode node, String key) {
        if (node == null || node.isMissingNode()) return "";
        return node.path(key).asText("").trim();
    }

    private static String firstNonBlank(String a, String fallback) {
        return a == null || a.isBlank() ? fallback : a.trim();
    }

    private static String child(Element e, String name) {
        for (var n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element c && name.equals(c.getLocalName() == null ? c.getTagName() : c.getLocalName())) {
                return c.getTextContent().trim();
            }
        }
        return "";
    }

    private static String descendant(Element e, String name) {
        var nodes = e.getElementsByTagNameNS("*", name);
        return nodes.getLength() > 0 ? nodes.item(0).getTextContent().trim() : "";
    }
}
