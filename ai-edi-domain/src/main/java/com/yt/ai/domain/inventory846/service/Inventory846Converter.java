package com.yt.ai.domain.inventory846.service;

import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

import javax.xml.stream.*;

/** Bounded RFC4180 CSV and StAX mapping; never retains the whole inventory or a DOM. */
public final class Inventory846Converter {
    public static final int MAX_ROW_CHARS = 1024 * 1024;

    private Inventory846Converter() {}

    public static long csvToXml(InputStream input, OutputStream output, Inventory846Profile profile)
            throws Exception {
        var reader =
                new PushbackReader(
                        new BufferedReader(
                                new InputStreamReader(
                                        input,
                                        StandardCharsets.UTF_8
                                                .newDecoder()
                                                .onMalformedInput(CodingErrorAction.REPORT)
                                                .onUnmappableCharacter(CodingErrorAction.REPORT)),
                                65536),
                        2);
        int first = reader.read();
        if (first != -1 && first != 0xfeff) reader.unread(first);
        var headers = row(reader);
        if (headers == null
                || headers.size() > 128
                || new HashSet<>(headers).size() != headers.size())
            throw new IllegalArgumentException("CSV表头为空、重复或超过128列");
        for (String name : headers)
            if (name.isBlank() || name.length() > 80)
                throw new IllegalArgumentException("CSV列名为空或过长");
        if (!headers.containsAll(profile.columns()))
            throw new IllegalArgumentException(
                    "CSV缺少映射列：" + difference(profile.columns(), headers));
        var names = headers.stream().map(Inventory846Converter::xmlName).toList();
        if (new HashSet<>(names).size() != names.size())
            throw new IllegalArgumentException("CSV列名转换为XML后重复，请调整表头");
        var xml = XMLOutputFactory.newFactory().createXMLStreamWriter(output, "UTF-8");
        xml.writeStartDocument("UTF-8", "1.0");
        xml.writeStartElement("Items");
        xml.writeNamespace("flatfile", "http://arc.cdata.com/ns/flatfileconnector");
        long count = 0;
        List<String> cells;
        while ((cells = row(reader)) != null) {
            if (cells.size() == 1 && cells.get(0).isEmpty()) continue;
            if (cells.size() != headers.size())
                throw new IllegalArgumentException("CSV第" + (count + 2) + "行列数不一致");
            xml.writeStartElement("data");
            for (int i = 0; i < cells.size(); i++) {
                xml.writeStartElement(names.get(i));
                xml.writeAttribute(
                        "flatfile",
                        "http://arc.cdata.com/ns/flatfileconnector",
                        "column",
                        headers.get(i));
                validateXml(cells.get(i));
                xml.writeCharacters(cells.get(i));
                xml.writeEndElement();
            }
            xml.writeEndElement();
            count++;
        }
        if (count == 0) throw new IllegalArgumentException("库存文件没有商品");
        xml.writeEndElement();
        xml.writeEndDocument();
        xml.flush();
        return count;
    }

    private static Set<String> difference(Set<String> required, List<String> headers) {
        var result = new LinkedHashSet<>(required);
        result.removeAll(headers);
        return result;
    }

    public static String xmlName(String name) {
        String result = name.replaceAll("[^A-Za-z0-9_.-]", "_");
        return result.matches("[A-Za-z_].*") ? result : "_" + result;
    }

    /** Quoted newlines, escaped quotes and CRLF are handled within one bounded row. */
    static List<String> row(PushbackReader reader) throws IOException {
        var result = new ArrayList<String>();
        var cell = new StringBuilder();
        boolean quoted = false, closed = false, seen = false;
        int length = 0, c;
        while ((c = reader.read()) != -1) {
            seen = true;
            if (++length > MAX_ROW_CHARS) throw new IllegalArgumentException("CSV单行超过1MiB字符限制");
            if (quoted) {
                if (c == '"') {
                    int next = reader.read();
                    if (next == '"') cell.append('"');
                    else {
                        quoted = false;
                        closed = true;
                        if (next != -1) reader.unread(next);
                    }
                } else cell.append((char) c);
            } else if (c == ',' || c == '\r' || c == '\n') {
                result.add(cell.toString());
                if (result.size() > 128) throw new IllegalArgumentException("CSV列数超过128");
                cell.setLength(0);
                closed = false;
                if (c != ',') {
                    if (c == '\r') {
                        int next = reader.read();
                        if (next != -1 && next != '\n') reader.unread(next);
                    }
                    return result;
                }
            } else if (closed) throw new IllegalArgumentException("CSV引号结束后存在非分隔字符");
            else if (c == '"') {
                if (!cell.isEmpty()) throw new IllegalArgumentException("CSV非引号字段中出现引号");
                quoted = true;
            } else cell.append((char) c);
        }
        if (quoted) throw new IllegalArgumentException("CSV引号未闭合");
        if (!seen) return null;
        result.add(cell.toString());
        return result;
    }

    public record ConversionMetrics(long skuCount, long totalQty, long zeroSkuCount, double zeroSkuRatio) {}

    private static final ThreadLocal<ConversionMetrics> LAST_METRICS = new ThreadLocal<>();

    public static ConversionMetrics consumeLastMetrics() {
        var metrics = LAST_METRICS.get();
        LAST_METRICS.remove();
        return metrics;
    }

    public static void clearLastMetrics() {
        LAST_METRICS.remove();
    }

    public static long mapToBusinessXml(
            InputStream input,
            OutputStream output,
            Inventory846Profile profile,
            String reference,
            LocalDate date)
            throws Exception {
        var metrics = mapToBusinessXmlWithMetrics(input, output, profile, reference, date);
        LAST_METRICS.set(metrics);
        return metrics.skuCount();
    }

    public static ConversionMetrics mapToBusinessXmlWithMetrics(
            InputStream input,
            OutputStream output,
            Inventory846Profile profile,
            String reference,
            LocalDate date)
            throws Exception {
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty("javax.xml.stream.isSupportingExternalEntities", false);
        var reader = factory.createXMLStreamReader(input, "UTF-8");
        var writer = XMLOutputFactory.newFactory().createXMLStreamWriter(output, "UTF-8");
        writer.writeStartDocument("UTF-8", "1.0");
        writer.writeStartElement("X12Business");
        segment(
                writer,
                "BIA",
                "08",
                "00",
                reference,
                date.format(DateTimeFormatter.BASIC_ISO_DATE));
        long count = 0;
        long zeroCount = 0;
        BigDecimal totalQtySum = BigDecimal.ZERO;
        Map<String, String> values = null;
        boolean root = false;
        while (reader.hasNext()) {
            int event = reader.next();
            if (event == XMLStreamConstants.DTD) throw new IllegalArgumentException("不允许DTD");
            if (event == XMLStreamConstants.START_ELEMENT) {
                String name = reader.getLocalName();
                if (!root) {
                    if (!name.equals("Items"))
                        throw new IllegalArgumentException("CSV输入XML必须为Items");
                    root = true;
                    continue;
                }
                if (name.equals("data")) {
                    if (values != null) throw new IllegalArgumentException("库存XML行不能嵌套");
                    values = new LinkedHashMap<>();
                } else {
                    if (values == null) throw new IllegalArgumentException("库存XML列必须位于data内");
                    String column =
                            reader.getAttributeValue(
                                    "http://arc.cdata.com/ns/flatfileconnector", "column");
                    if (column == null) column = name;
                    String value = reader.getElementText();
                    if (value.length() > MAX_ROW_CHARS || values.put(column, value) != null)
                        throw new IllegalArgumentException("库存XML列重复或过长");
                }
            } else if (event == XMLStreamConstants.END_ELEMENT
                    && reader.getLocalName().equals("data")) {
                if (values == null || !values.keySet().containsAll(profile.columns()))
                    throw new IllegalArgumentException("库存XML缺少映射列");
                String sku = required(values, profile.sku());
                String quantity = number(values, profile.quantity());
                String price = number(values, profile.price());
                String retail = number(values, profile.retailPrice());
                BigDecimal qtyValue = new BigDecimal(quantity);
                totalQtySum = totalQtySum.add(qtyValue);
                if (qtyValue.signum() == 0) zeroCount++;
                segment(
                        writer,
                        "LIN",
                        "1",
                        "UP",
                        " ",
                        "VP",
                        sku,
                        "BP",
                        " ",
                        "VB",
                        profile.vendor(),
                        "BC",
                        "",
                        "VC",
                        price,
                        "CC",
                        "0");
                segment(writer, "PID", "F", "", "", "", values.get(profile.description()));
                segment(writer, "CTP", "RS", "", retail);
                segment(writer, "QTY", "33", quantity);
                segment(writer, "LS", "REF");
                for (var site : profile.warehouses().entrySet()) {
                    String flag = values.get(site.getKey());
                    if (!Set.of("0", "1").contains(flag))
                        throw new IllegalArgumentException("仓库标志列" + site.getKey() + "须为0或1");
                    if (flag.equals("1")) segment(writer, "REF", "WS", site.getValue());
                }
                segment(writer, "LE", "REF");
                count++;
                values = null;
            }
        }
        if (count == 0) throw new IllegalArgumentException("库存XML没有商品");
        segment(writer, "CTT", Long.toString(count), Long.toString(count));
        writer.writeEndElement();
        writer.writeEndDocument();
        writer.flush();
        reader.close();
        BigDecimal roundedTotal = totalQtySum.setScale(0, java.math.RoundingMode.HALF_UP);
        long totalQty = roundedTotal.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) >= 0
                ? Long.MAX_VALUE
                : roundedTotal.longValue();
        double zeroRatio = (zeroCount * 1.0) / count;
        return new ConversionMetrics(count, totalQty, zeroCount, zeroRatio);
    }

    private static String required(Map<String, String> values, String column) {
        String value = values.get(column);
        if (value == null || value.isBlank() || value.length() > 80)
            throw new IllegalArgumentException("商品列" + column + "为空或过长");
        return value;
    }

    private static String number(Map<String, String> values, String column) {
        String value = values.get(column);
        if (value == null
                || !value.matches("[0-9]{1,12}(\\.[0-9]{1,8})?")
                || new BigDecimal(value).signum() < 0)
            throw new IllegalArgumentException("列" + column + "必须是非负数值");
        return value;
    }

    private static void validateXml(String value) {
        for (int c : value.codePoints().toArray())
            if (!(c == 9
                    || c == 10
                    || c == 13
                    || c >= 32 && c <= 0xd7ff
                    || c >= 0xe000 && c <= 0xfffd
                    || c >= 0x10000 && c <= 0x10ffff))
                throw new IllegalArgumentException("CSV包含XML非法控制字符");
    }

    private static void segment(XMLStreamWriter writer, String tag, String... values)
            throws XMLStreamException {
        writer.writeStartElement(tag);
        for (int i = 0; i < values.length; i++) {
            writer.writeStartElement(tag + (i < 9 ? "0" : "") + (i + 1));
            writer.writeCharacters(values[i]);
            writer.writeEndElement();
        }
        writer.writeEndElement();
    }
}
