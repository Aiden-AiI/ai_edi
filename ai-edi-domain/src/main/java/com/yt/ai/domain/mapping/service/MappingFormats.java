package com.yt.ai.domain.mapping.service;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.yt.ai.domain.translation.model.valobj.*;
import java.util.*;
import java.util.regex.Pattern;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/** Format adapters for the common field/loop mapper. X12 templates contain business segments only. */
public final class MappingFormats {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final Set<String> ENVELOPE = Set.of("ISA", "GS", "ST", "SE", "GE", "IEA");
    private MappingFormats() {}

    public static JsonNode json(String text) throws Exception {
        if (text == null || text.isBlank() || text.length() > 262144)
            throw new IllegalArgumentException("JSON模板最大256KiB且不能为空");
        var value = JSON.readTree(text);
        if (value == null || !value.isObject()) throw new IllegalArgumentException("来源JSON必须为对象");
        checkJson(value, 0, new int[]{0});
        return value;
    }
    private static void checkJson(JsonNode value, int depth, int[] count) {
        if (depth > 20 || ++count[0] > 10000) throw new IllegalArgumentException("JSON最多20层、10000个节点");
        if (value.isObject()) value.fields().forEachRemaining(f -> {
            if (!f.getKey().matches("[A-Za-z_][A-Za-z0-9_]*")) throw new IllegalArgumentException("映射字段名需为字母、数字或下划线：" + f.getKey());
            checkJson(f.getValue(), depth + 1, count);
        });
        else if (value.isArray()) value.forEach(v -> checkJson(v, depth + 1, count));
    }
    /** Internal field tree for XPath evaluation; this does not introduce an XML workflow node. */
    public static String source(String input) throws Exception {
        if (input.stripLeading().startsWith("<")) { GenericXmlMappingEngine.document(input); return input; }
        var value = json(input);
        var d = GenericXmlMappingEngine.document("<Source/>");
        writeSource(d, d.getDocumentElement(), value);
        return OrderMappingEngine.serialize(d);
    }
    private static void writeSource(Document d, Element parent, JsonNode value) {
        value.fields().forEachRemaining(f -> {
            var values = f.getValue().isArray() ? f.getValue() : JsonNodeFactory.instance.arrayNode().add(f.getValue());
            for (var item : values) {
                var child = d.createElement(f.getKey()); parent.appendChild(child);
                if (item.isObject()) writeSource(d, child, item);
                else if (item.isArray()) throw new IllegalArgumentException("来源不支持直接嵌套数组");
                else if (!item.isNull()) child.setTextContent(item.asText());
            }
        });
    }
    public record Target(JsonNode template, String outputFormat, String targetXmlTemplate) {}
    public static Target x12Template(String text) {
        if (text == null || text.length() > 65536) throw new IllegalArgumentException("X12目标模板最大64KiB");
        String clean = text.strip();
        char element = '*', terminator = '~';
        if (clean.startsWith("ISA") && clean.length() >= 106) { element = clean.charAt(3); terminator = clean.charAt(105); }
        else {
            int first = clean.indexOf('*');
            if (first < 0) throw new IllegalArgumentException("X12业务段模板需使用 * 元素分隔符");
            if (clean.indexOf('^') >= 0) terminator = '^';
            else if (clean.indexOf('~') < 0) terminator = '\n';
        }
        var out = JSON.createObjectNode(); ObjectNode group = out;
        for (var line : clean.split(Pattern.quote(String.valueOf(terminator)))) {
            if (line.isBlank()) continue;
            var parts = line.strip().split(Pattern.quote(String.valueOf(element)), -1);
            String tag = parts[0];
            if (!tag.matches("[A-Z][A-Z0-9]{1,2}")) throw new IllegalArgumentException("X12段名无效：" + tag);
            if (ENVELOPE.contains(tag)) continue;
            if (tag.equals("PO1")) {
                var loops = out.withArray("PO1Loop");
                group = JSON.createObjectNode(); loops.add(group);
            } else if (Set.of("CTT", "AMT").contains(tag)) group = out;
            var segment = JSON.createObjectNode();
            for (int i = 1; i < parts.length; i++) segment.put(tag + String.format(Locale.ROOT, "%02d", i), parts[i]);
            if (group.has(tag)) throw new IllegalArgumentException("重复段请使用规范化JSON数组模板：" + tag);
            group.set(tag, segment);
        }
        if (out.isEmpty()) throw new IllegalArgumentException("目标模板缺少X12业务段");
        return new Target(out, "X12", null);
    }
    public static List<X12Segment> segments(JsonNode value, X12Delimiters delimiters) {
        var out = new ArrayList<X12Segment>();
        collect(value, delimiters, out, 0);
        if (out.isEmpty() || out.size() > 5000) throw new IllegalArgumentException("X12业务段需为1至5000段");
        return List.copyOf(out);
    }
    private static void collect(JsonNode value, X12Delimiters d, List<X12Segment> out, int depth) {
        if (depth > 10 || !value.isObject()) throw new IllegalArgumentException("X12目标需为段对象或循环对象数组");
        value.fields().forEachRemaining(f -> {
            String tag = f.getKey(); JsonNode item = f.getValue();
            if (ENVELOPE.contains(tag)) throw new IllegalArgumentException("交换头和控制段由共用X12端口生成：" + tag);
            if (tag.endsWith("Loop")) {
                if (!item.isArray()) throw new IllegalArgumentException("X12循环必须为数组：" + tag);
                item.forEach(v -> collect(v, d, out, depth + 1));
                return;
            }
            if (!tag.matches("[A-Z][A-Z0-9]{1,2}")) throw new IllegalArgumentException("X12段名无效：" + tag);
            var instances = item.isArray() ? item : JsonNodeFactory.instance.arrayNode().add(item);
            for (var segment : instances) {
                if (!segment.isObject()) throw new IllegalArgumentException("X12段必须为元素对象：" + tag);
                var values = new TreeMap<Integer, String>();
                segment.fields().forEachRemaining(e -> {
                    if (!e.getKey().matches(tag + "[0-9]{2}") || !e.getValue().isValueNode()) throw new IllegalArgumentException("X12元素格式无效：" + e.getKey());
                    int index = Integer.parseInt(e.getKey().substring(tag.length()));
                    if (index < 1) throw new IllegalArgumentException("X12元素序号从01开始");
                    String text = e.getValue().isNull() ? "" : e.getValue().asText();
                    if (text.length() > 2048 || text.chars().anyMatch(ch -> ch < 32 || ch > 126 || ch == d.element() || ch == d.segment() || ch == d.component() || (d.repetition() != null && ch == d.repetition())))
                        throw new IllegalArgumentException("X12元素含非法字符或分隔符：" + e.getKey());
                    values.put(index, text);
                });
                if (values.isEmpty()) throw new IllegalArgumentException("X12段缺少元素：" + tag);
                var elements = new ArrayList<String>();
                for (int i = 1; i <= values.lastKey(); i++) elements.add(values.getOrDefault(i, ""));
                out.add(new X12Segment(tag, elements));
            }
        });
    }
    public static String x12(JsonNode value, X12Delimiters d) {
        var result = new StringBuilder();
        for (var segment : segments(value, d)) result.append(segment.tag()).append(d.element()).append(String.join(String.valueOf(d.element()), segment.elements())).append(d.segment()).append('\n');
        return result.toString();
    }
}
