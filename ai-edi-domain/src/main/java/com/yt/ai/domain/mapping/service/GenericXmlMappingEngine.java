package com.yt.ai.domain.mapping.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.yt.ai.domain.translation.model.valobj.X12Delimiters;
import java.io.StringReader;
import java.util.*;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.*;
import org.w3c.dom.*;
import org.xml.sax.InputSource;

/**
 * General XML mapping independent of EDI transaction and order validation.
 */
public final class GenericXmlMappingEngine {

    public record Result(String sourceXml, String targetXml, JsonNode json, String outputFormat, String output) {
    }

    public static Document document(String xml) throws Exception {
        if (xml == null || xml.isBlank() || xml.length() > 262144)
            throw new IllegalArgumentException("源XML最大256KiB且不能为空");
        var f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature("http://xml.org/sax/features/external-general-entities", false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        var d = f.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
        check(d.getDocumentElement(), 0, new int[] { 0 });
        return d;
    }

    private static void check(Element e, int depth, int[] count) {
        if (depth > 20 || ++count[0] > 10000)
            throw new IllegalArgumentException("XML最多20层、10000个节点");
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) if (n instanceof Element child)
            check(child, depth + 1, count);
    }

    public static Element context(Document d) {
        var root = d.getDocumentElement();
        if (root.getTagName().equals("Transactions")) {
            var tx = root.getElementsByTagName("Transaction");
            if (tx.getLength() == 1)
                return (Element) tx.item(0);
        }
        return root;
    }

    public static Result apply(String xml, OrderMappingEngine.Config c) throws Exception {
        OrderMappingEngine.validate(c);
        if (c.template() == null || !c.template().isObject())
            throw new IllegalArgumentException("通用XML映射请先上传目标XML或JSON模板");
        xml = MappingFormats.source(xml);
        var source = document(xml);
        var context = context(source);
        var out = (ObjectNode) c.template().deepCopy();
        var xpath = XPathFactory.newInstance().newXPath();
        var lines = new ArrayList<ObjectNode>();
        NodeList loops = null;
        if (c.loops() != null && !c.loops().isEmpty()) {
            for (var rule : c.rules()) if ("ORDER".equals(rule.scope())) OrderMappingEngine.assign(out, context, xpath, rule);
            nestedLoops(c, null, context, context, out, xpath, new int[]{0}, 0);
            String target = xml(out, c.targetXmlTemplate());
            String format = c.outputFormat() == null ? "JSON" : c.outputFormat();
            String output = "XML".equals(format) ? target : "X12".equals(format) ? MappingFormats.x12(out, new X12Delimiters('*', '~', '>', null)) : out.toPrettyString();
            return new Result(xml, target, out, format, output);
        }

        if (c.detailPath() != null && !c.detailPath().isBlank()) {
            String sourceLoop = c.sourceLoop();
            if (sourceLoop == null || sourceLoop.isBlank()) {
                if (context.getTagName().equals("Transaction"))
                    sourceLoop = "PO1Loop";
                else
                    throw new IllegalArgumentException("请选择来源循环节点并连接目标数组");
            }
            loops = (NodeList) xpath.evaluate(sourceLoop, context, XPathConstants.NODESET);
            if (loops.getLength() > 1000)
                throw new IllegalArgumentException("循环最多1000项");
            var prototype = OrderMappingEngine.at(out, c.detailPath());
            boolean array = prototype.isArray();
            if (array)
                prototype = prototype.path(0);
            if (!prototype.isObject())
                throw new IllegalArgumentException("循环目标需为对象或对象数组");
            var values = JsonNodeFactory.instance.arrayNode();
            for (int i = 0; i < loops.getLength(); i++) {
                var line = (ObjectNode) prototype.deepCopy();
                lines.add(line);
                values.add(line);
            }
            OrderMappingEngine.put(out, c.detailPath(), array || lines.size() != 1 ? values : lines.get(0));
        }
        for (var rule : c.rules()) if (rule.scope().equals("ORDER"))
            OrderMappingEngine.assign(out, context, xpath, rule);
        else {
            if (loops == null)
                throw new IllegalArgumentException("DETAIL规则缺少循环配置");
            for (int i = 0; i < lines.size(); i++) OrderMappingEngine.assign(lines.get(i), rule.condition() == null && "ROOT".equals(rule.sourceScope()) ? context : loops.item(i), xpath, rule);
        }
        String target = xml(out, c.targetXmlTemplate());
        String format = c.outputFormat() == null ? "JSON" : c.outputFormat();
        String output = switch (format) {
            case "XML" -> target;
            case "X12" -> MappingFormats.x12(out, new X12Delimiters('*', '~', '>', null));
            default -> out.toPrettyString();
        };
        return new Result(xml, target, out, format, output);
    }

    private static void nestedLoops(OrderMappingEngine.Config c, String parent, Node source, Node root, ObjectNode target, XPath xpath, int[] count, int depth) throws Exception {
        if (depth > 8) throw new IllegalArgumentException("嵌套循环最多8层");
        for (var loop : c.loops()) if (Objects.equals(parent, loop.parent())) {
            var matches = (NodeList) xpath.evaluate(loop.source(), source, XPathConstants.NODESET);
            var prototype = OrderMappingEngine.at(target, loop.target());
            if (!prototype.isArray() || prototype.size() != 1 || !prototype.get(0).isObject()) throw new IllegalArgumentException("循环目标必须是含一个原型对象的数组："+loop.target());
            var values = JsonNodeFactory.instance.arrayNode();
            for (int i = 0; i < matches.getLength(); i++) {
                if (++count[0] > 1000) throw new IllegalArgumentException("嵌套循环合计最多1000项");
                var item = (ObjectNode) prototype.get(0).deepCopy();
                for (var rule : c.rules()) if (rule.scope().equals(loop.id())) OrderMappingEngine.assign(item, rule.condition() == null && "ROOT".equals(rule.sourceScope()) ? root : matches.item(i), xpath, rule);
                nestedLoops(c, loop.id(), matches.item(i), root, item, xpath, count, depth+1);
                values.add(item);
            }
            OrderMappingEngine.put(target, loop.target(), values);
        }
    }

    public static String xml(JsonNode value, String template) throws Exception {
        if (template == null || template.isBlank())
            return OrderMappingEngine.toXml(value);
        var d = document(template);
        var root = d.getDocumentElement();
        JsonNode data = value.path(root.getTagName());
        // Typed Orders/Items are legacy containers with an unwrapped JSON body.
        if (data.isMissingNode())
            data = value;
        populate(root, data);
        return OrderMappingEngine.serialize(d);
    }

    private static void populate(Element element, JsonNode value) {
        if (value.isValueNode()) {
            element.setTextContent(value.isNull() ? "" : value.asText());
            return;
        }
        var attrs = value.path("_attributes");
        if (attrs.isObject())
            attrs.fields().forEachRemaining(a -> element.setAttribute(a.getKey(), a.getValue().asText()));
        var originals = new LinkedHashMap<String, Element>();
        for (Node n = element.getFirstChild(); n != null; n = n.getNextSibling()) if (n instanceof Element child)
            originals.putIfAbsent(child.getTagName(), (Element) child.cloneNode(true));
        for (Node n = element.getFirstChild(); n != null; ) {
            Node next = n.getNextSibling();
            element.removeChild(n);
            n = next;
        }
        if (value.has("_text"))
            element.appendChild(element.getOwnerDocument().createTextNode(value.path("_text").asText()));
        value.fields().forEachRemaining(f -> {
            if (f.getKey().equals("_attributes") || f.getKey().equals("_text"))
                return;
            var values = f.getValue().isArray() ? f.getValue() : JsonNodeFactory.instance.arrayNode().add(f.getValue());
            for (var item : values) {
                Element original = originals.get(f.getKey());
                Element child = original == null ? element.getOwnerDocument().createElement(f.getKey()) : (Element) original.cloneNode(true);
                populate(child, item);
                element.appendChild(child);
            }
        });
    }
}
