package com.yt.ai.domain.mapping.service;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.yt.ai.domain.translation.model.valobj.X12Segment;
import com.yt.ai.domain.translation.model.valobj.X12Transaction;
import com.yt.ai.domain.translation.service.Order850Translator;
import java.io.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.xpath.*;
import org.w3c.dom.*;
import org.xml.sax.InputSource;

/**
 * Partner-specific XPath overrides. The target XML is the typed input of the JSON node.
 */
public final class OrderMappingEngine {

    public record Branch(String source, String value, String sourceScope) {
    }

    public record Condition(String source, String operator, String operand, Branch thenBranch, Branch elseBranch, String sourceScope) {
    }

    public record Rule(String scope, String source, String target, String transform, String value, boolean required, String sourceScope, Condition condition) {

        public Rule(String scope, String source, String target, String transform, String value, boolean required, String sourceScope) {
            this(scope, source, target, transform, value, required, sourceScope, null);
        }

        public Rule(String scope, String source, String target, String transform, String value, boolean required) {
            this(scope, source, target, transform, value, required, null, null);
        }
    }

    public record Config(int revision, List<Rule> rules, JsonNode template, String detailPath, String sourceTemplate, String sourceName, String targetName, String sourceLoop, String outputFormat, String targetXmlTemplate, List<Loop> loops) {

        public Config(int revision, List<Rule> rules, JsonNode template, String detailPath, String sourceTemplate, String sourceName, String targetName, String sourceLoop, String outputFormat, String targetXmlTemplate) {
            this(revision, rules, template, detailPath, sourceTemplate, sourceName, targetName, sourceLoop, outputFormat, targetXmlTemplate, List.of());
        }

        public Config(int revision, List<Rule> rules, JsonNode template, String detailPath, String sourceTemplate, String sourceName, String targetName) {
            this(revision, rules, template, detailPath, sourceTemplate, sourceName, targetName, null, "JSON", null);
        }

        public Config(int revision, List<Rule> rules) {
            this(revision, rules, null, null, null, null, null, null, "JSON", null);
        }

        public Config(int revision, List<Rule> rules, JsonNode template, String detailPath) {
            this(revision, rules, template, detailPath, null, null, null, null, "JSON", null);
        }
    }

    public record Loop(String id, String parent, String source, String target) {}

    private static final ObjectMapper JSON = new ObjectMapper();

    public static Config defaults() {
        return new Config(0, List.of(rule("ORDER", "BEG/BEG02", "order_type"), rule("ORDER", "BEG/BEG05", "order_date", "DATE"), rule("ORDER", "DTM[DTM01='010']/DTM02", "yt_distributor_info.ship_no_later", "DATE"), rule("ORDER", "N1Loop[N1/N101='ST']/N1/N102", "yt_shipping_info.recipient_name"), rule("ORDER", "N1Loop[N1/N101='ST']/N1/N104", "yt_shipping_info.recipient_id"), rule("ORDER", "N1Loop[N1/N101='ST']/N3/N301", "yt_shipping_info.address_line1"), rule("ORDER", "N1Loop[N1/N101='ST']/N3/N302", "yt_shipping_info.address_line2"), rule("ORDER", "N1Loop[N1/N101='ST']/N4/N401", "yt_shipping_info.city"), rule("ORDER", "N1Loop[N1/N101='ST']/N4/N402", "yt_shipping_info.province"), rule("ORDER", "N1Loop[N1/N101='ST']/N4/N403", "yt_shipping_info.postal_code"), rule("ORDER", "N1Loop[N1/N101='ST']/N4/N404", "yt_shipping_info.country"), rule("ORDER", "N1Loop[N1/N101='ST']/PER/PER02", "yt_shipping_info.recipient_delivery_contact"), rule("ORDER", "N1Loop[N1/N101='SU']/N1/N102", "yt_supplier_info.supplier_name"), rule("ORDER", "N1Loop[N1/N101='SU']/N1/N104", "yt_supplier_info.supplier_number"), rule("ORDER", "N1Loop[N1/N101='SU']/N3/N301", "yt_supplier_info.address_line1"), rule("ORDER", "N1Loop[N1/N101='SU']/N3/N302", "yt_supplier_info.address_line2"), rule("ORDER", "N1Loop[N1/N101='SU']/N4/N401", "yt_supplier_info.city"), rule("ORDER", "N1Loop[N1/N101='SU']/N4/N402", "yt_supplier_info.province"), rule("ORDER", "N1Loop[N1/N101='SU']/N4/N403", "yt_supplier_info.postal_code"), rule("ORDER", "N1Loop[N1/N101='SU']/N4/N404", "yt_supplier_info.country"), rule("DETAIL", "PO1/PO101", "line_number"), rule("DETAIL", "PO1/PO102", "quantity"), rule("DETAIL", "PO1/PO103", "unit_of_measure"), rule("DETAIL", "PO1/PO104", "unit_price"), rule("DETAIL", "Products/VP", "aces_part_name"), rule("DETAIL", "Products/BP", "distributor_sku"), rule("DETAIL", "Products/BC", "description")));
    }

    private static Rule rule(String scope, String source, String target) {
        return rule(scope, source, target, "COPY");
    }

    private static Rule rule(String scope, String source, String target, String transform) {
        return new Rule(scope, source, target, transform, "", false);
    }

    public static void validate(Config c) {
        if (c != null && ((c.sourceTemplate() != null && c.sourceTemplate().length() > 262144) || (c.sourceName() != null && c.sourceName().length() > 255) || (c.targetName() != null && c.targetName().length() > 255)))
            throw new IllegalArgumentException("模板或文件名称过大");
        if (c == null || c.rules() == null || c.rules().size() > 128)
            throw new IllegalArgumentException("映射规则最多128条");
        if (c.template() != null && !c.template().isNull()) {
            if (!c.template().isObject() || c.template().toString().length() > 65536)
                throw new IllegalArgumentException("目标JSON模板必须为单张订单对象，最大64KiB");
            validateShape(c.template(), 0);
            if (c.detailPath() != null && !c.detailPath().isBlank() && !validPath(c.detailPath()))
                throw new IllegalArgumentException("商品循环目标路径无效");
        }
        if (c.outputFormat() != null && !Set.of("XML", "JSON", "X12").contains(c.outputFormat()))
            throw new IllegalArgumentException("输出格式必须为XML、JSON或X12");
        if (c.targetXmlTemplate() != null) {
            if (c.targetXmlTemplate().length() > 65536)
                throw new IllegalArgumentException("目标XML最大64KiB");
            try {
                GenericXmlMappingEngine.document(c.targetXmlTemplate());
            } catch (Exception e) {
                throw new IllegalArgumentException("目标XML模板无效", e);
            }
        }
        if (c.sourceLoop() != null && !c.sourceLoop().isBlank())
            validateXPath(c.sourceLoop());
        var scopes = new HashSet<String>(Set.of("ORDER", "DETAIL"));
        if (c.loops() != null && !c.loops().isEmpty()) {
            if (c.loops().size() > 8 || (c.detailPath() != null && !c.detailPath().isBlank())) throw new IllegalArgumentException("嵌套循环最多8组且不能同时配置旧明细循环");
            var targets = new HashSet<String>();
            for (var loop : c.loops()) {
                if (loop == null || loop.id() == null || !loop.id().matches("[A-Z_]{1,32}") || !scopes.add(loop.id()) || (loop.parent() != null && !scopes.contains(loop.parent())) || "ORDER".equals(loop.parent()) || "DETAIL".equals(loop.parent()) || loop.id().equals(loop.parent()) || !validPath(loop.target()) || !targets.add(Objects.toString(loop.parent(), "")+":"+loop.target())) throw new IllegalArgumentException("循环编号、父级或目标无效；父级须先定义");
                validateXPath(loop.source());
            }
        }
        var keys = new HashSet<String>();
        for (var r : c.rules()) {
            if (r == null || !scopes.contains(r.scope()) || r.target() == null || !validPath(r.target()) || r.target().length() > 200)
                throw new IllegalArgumentException("映射作用域或目标路径无效");
            if ((c.template() == null || c.template().isNull()) && r.scope().equals("ORDER") && r.target().startsWith("yt_order_detail"))
                throw new IllegalArgumentException("商品字段请使用DETAIL循环规则");
            if (r.sourceScope() != null && !Set.of("ROOT", "LOOP").contains(r.sourceScope()))
                throw new IllegalArgumentException("来源作用域无效");
            if (!keys.add(r.scope() + ":" + r.target()))
                throw new IllegalArgumentException("目标字段重复: " + r.target());
            if (!Set.of("COPY", "DATE", "DATE_PLUS_ONE", "NUMBER", "CONSTANT", "BOOLEAN", "LITERAL", "ARRAY_TEXT", "ARRAY_NUMBER", "ARRAY_BOOLEAN").contains(Objects.toString(r.transform(), "")))
                throw new IllegalArgumentException("转换方式无效");
            if (r.value() != null && r.value().length() > 2048)
                throw new IllegalArgumentException("固定/默认值过长");
            if (r.condition() != null) {
                var condition = r.condition();
                if (r.transform().startsWith("ARRAY_"))
                    throw new IllegalArgumentException("条件映射用于单值字段；对象数组请在循环内配置条件");
                if (!Set.of("EQ", "NE", "GT", "GTE", "LT", "LTE", "EMPTY", "NOT_EMPTY", "CONTAINS", "STARTS_WITH", "ENDS_WITH", "IN").contains(Objects.toString(condition.operator(), "")))
                    throw new IllegalArgumentException("条件比较方式无效");
                validateXPath(condition.source());
                checkScope(condition.sourceScope());
                if (condition.operand() != null && condition.operand().length() > 2048)
                    throw new IllegalArgumentException("比较值过长");
                if (Set.of("GT", "GTE", "LT", "LTE").contains(condition.operator()))
                    numeric(Objects.toString(condition.operand(), ""));
                for (var branch : Arrays.asList(condition.thenBranch(), condition.elseBranch())) {
                    if (branch == null)
                        throw new IllegalArgumentException("请配置条件命中及未命中的输出");
                    checkScope(branch.sourceScope());
                    if (branch.source() != null)
                        validateXPath(branch.source());
                    if (branch.value() != null && branch.value().length() > 2048)
                        throw new IllegalArgumentException("分支固定值过长");
                }
            }
            if (r.condition() == null && !Set.of("CONSTANT", "LITERAL").contains(r.transform())) {
                // Relative, bounded XPath only: no ancestor axes, document(), extension functions or global scans.
                validateXPath(r.source());
            }
        }
    }

    public static Order850Translator.Translation apply(Order850Translator.Parsed parsed, Order850Translator.Translation base, Config config) throws Exception {
        validate(config);
        var results = new ArrayList<Order850Translator.Order>();
        var xmls = new ArrayList<JsonNode>();
        for (int i = 0; i < base.orders().size(); i++) {
            var old = base.orders().get(i);
            boolean custom = config.template() != null && !config.template().isNull();
            var body = custom ? (ObjectNode) config.template().deepCopy() : old.json().deepCopy();
            var order = custom ? body : (ObjectNode) body.path("yt_order");
            var source = source(parsed.transactions().get(i));
            addContext(source, old.json());
            var xpath = XPathFactory.newInstance().newXPath();
            var loops = (NodeList) xpath.evaluate(config.sourceLoop() == null || config.sourceLoop().isBlank() ? "PO1Loop" : config.sourceLoop(), source.getDocumentElement(), XPathConstants.NODESET);
            var lines = new ArrayList<ObjectNode>();
            if (custom) {
                if (config.rules().stream().anyMatch(rule -> "DETAIL".equals(rule.scope())) && (config.detailPath() == null || config.detailPath().isBlank()))
                    throw new IllegalArgumentException("DETAIL规则需要指定商品循环路径");
                if (config.detailPath() != null && !config.detailPath().isBlank()) {
                    JsonNode prototype = at(body, config.detailPath());
                    boolean array = prototype.isArray();
                    if (array)
                        prototype = prototype.path(0);
                    if (!prototype.isObject())
                        throw new IllegalArgumentException("商品循环模板必须是对象或含一个对象的数组");
                    var target = JSON.createArrayNode();
                    for (int j = 0; j < loops.getLength(); j++) {
                        var line = (ObjectNode) prototype.deepCopy();
                        lines.add(line);
                        target.add(line);
                    }
                    put(body, config.detailPath(), array || lines.size() != 1 ? target : lines.get(0));
                }
            } else {
                var details = order.path("yt_order_detail");
                if (details.isArray())
                    details.forEach(n -> lines.add((ObjectNode) n));
                else
                    lines.add((ObjectNode) details);
            }
            for (var r : config.rules()) {
                if (r.scope().equals("ORDER"))
                    assign(order, source.getDocumentElement(), xpath, r);
                else
                    for (int j = 0; j < lines.size(); j++) assign(lines.get(j), r.condition() == null && "ROOT".equals(r.sourceScope()) ? source.getDocumentElement() : loops.item(j), xpath, r);
            }
            if (!custom) {
                for (String field : List.of("order_type", "order_date")) if (order.path(field).asText().isBlank())
                    throw new IllegalArgumentException("映射后缺少" + field);
                try {
                    LocalDate.parse(order.path("order_date").asText());
                    LocalDate.parse(order.path("yt_distributor_info").path("ship_no_later").asText());
                } catch (Exception e) {
                    throw new IllegalArgumentException("映射后的下单/最晚标发日期必须为yyyy-MM-dd");
                }
                for (String field : List.of("address_line1", "city")) if (order.path("yt_shipping_info").path(field).asText().isBlank())
                    throw new IllegalArgumentException("映射后的收货地址缺少" + field);
                var ids = new HashSet<String>();
                for (var line : lines) {
                    String lineId = line.path("line_number").asText();
                    if (lineId.isBlank() || !ids.add(lineId))
                        throw new IllegalArgumentException("映射后的商品行号缺失或重复");
                }
                for (var line : lines) try {
                    if (new BigDecimal(line.path("quantity").asText()).signum() <= 0 || new BigDecimal(line.path("unit_price").asText()).signum() < 0)
                        throw new NumberFormatException();
                } catch (Exception e) {
                    throw new IllegalArgumentException("映射后的商品数量/单价无效");
                }
            }
            xmls.add(body);
            results.add(new Order850Translator.Order(old.orderId(), old.controlNumber(), body));
        }
        String target = toXml(JSON.valueToTree(xmls));
        return new Order850Translator.Translation(base.interchangeControl(), base.usageIndicator(), base.xml(), results, target);
    }

    public static void validateXPath(String source) {
        if (source == null || source.isBlank() || source.length() > 512)
            throw new IllegalArgumentException("源XPath无效或过长");
        String code = source.replaceAll("'[^']*'|\"[^\"]*\"", "''");
        if (code.startsWith("/") || code.contains("..") || code.contains("//") || code.contains("::") || !code.matches("[A-Za-z0-9_ /\\[\\]@='\".():*+-]+"))
            throw new IllegalArgumentException("请使用相对XPath，不支持全局扫描和外部函数");
        var calls = Pattern.compile("([A-Za-z_-]+)\\s*\\(").matcher(code);
        while (calls.find()) if (!Set.of("local-name", "namespace-uri", "name", "text").contains(calls.group(1)))
            throw new IllegalArgumentException("XPath函数不支持");
        try {
            XPathFactory.newInstance().newXPath().compile(source);
        } catch (Exception ex) {
            throw new IllegalArgumentException("XPath无效: " + source);
        }
    }

    public static void assign(ObjectNode target, Node context, XPath xpath, Rule r) throws Exception {
        if (r.transform().startsWith("ARRAY_")) {
            var nodes = (NodeList) xpath.evaluate(r.source(), context, XPathConstants.NODESET);
            if (nodes.getLength() > 1000)
                throw new IllegalArgumentException("数组映射最多1000项");
            var values = JSON.createArrayNode();
            String transform = switch(r.transform()) {
                case "ARRAY_NUMBER" ->
                    "NUMBER";
                case "ARRAY_BOOLEAN" ->
                    "BOOLEAN";
                default ->
                    "COPY";
            };
            for (int i = 0; i < nodes.getLength(); i++) {
                var cell = JSON.createObjectNode();
                assign(cell, nodes.item(i), xpath, new Rule("ORDER", ".", "value", transform, r.value(), r.required()));
                if (cell.has("value"))
                    values.add(cell.get("value"));
            }
            if (values.isEmpty() && r.required())
                throw new IllegalArgumentException("必填数组映射缺少来源: " + r.target());
            put(target, r.target(), values);
            return;
        }
        boolean constant = Set.of("CONSTANT", "LITERAL").contains(r.transform());
        String text;
        if (r.condition() != null) {
            var c = r.condition();
            Node predicateContext = conditionContext(context, c.sourceScope() != null ? c.sourceScope() : r.sourceScope());
            String actual = (String) xpath.evaluate(c.source(), predicateContext, XPathConstants.STRING);
            var branch = matches(actual, c.operator(), Objects.toString(c.operand(), "")) ? c.thenBranch() : c.elseBranch();
            constant = branch.source() == null || branch.source().isBlank();
            text = constant ? Objects.toString(branch.value(), "") : (String) xpath.evaluate(branch.source(), conditionContext(context, branch.sourceScope()), XPathConstants.STRING);
        } else
            text = Set.of("CONSTANT", "LITERAL").contains(r.transform()) ? Objects.toString(r.value(), "") : (String) xpath.evaluate(r.source(), context, XPathConstants.STRING);
        if (text.isBlank() && !constant)
            text = Objects.toString(r.value(), "");
        if (text.isBlank() && !constant) {
            if (r.required())
                throw new IllegalArgumentException("必填映射字段缺失: " + r.target() + " ← " + r.source());
            return;
        }
        JsonNode value;
        try {
            value = switch(r.transform()) {
                case "DATE", "DATE_PLUS_ONE" ->
                    {
                        var d = text.matches("[0-9]{8}") ? LocalDate.parse(text, DateTimeFormatter.BASIC_ISO_DATE) : LocalDate.parse(text);
                        yield TextNode.valueOf((r.transform().equals("DATE_PLUS_ONE") ? d.plusDays(1) : d).toString());
                    }
                case "NUMBER" ->
                    {
                        if (text.length() > 100)
                            throw new IllegalArgumentException();
                        var number = new BigDecimal(text);
                        if (number.precision() > 50 || Math.abs(number.scale()) > 20)
                            throw new IllegalArgumentException();
                        yield DecimalNode.valueOf(number);
                    }
                case "BOOLEAN" ->
                    {
                        if (!Set.of("true", "false", "1", "0").contains(text.toLowerCase(Locale.ROOT)))
                            throw new IllegalArgumentException();
                        yield BooleanNode.valueOf(text.equalsIgnoreCase("true") || text.equals("1"));
                    }
                case "LITERAL" ->
                    {
                        var n = JSON.readTree(text);
                        if (n == null || !n.isValueNode())
                            throw new IllegalArgumentException();
                        yield n;
                    }
                default ->
                    TextNode.valueOf(text);
            };
        } catch (Exception ex) {
            throw new IllegalArgumentException("字段转换失败: " + r.target() + " (" + r.transform() + ")");
        }
        put(target, r.target(), value);
    }

    private static void checkScope(String scope) {
        if (scope != null && !Set.of("ROOT", "LOOP").contains(scope))
            throw new IllegalArgumentException("条件来源范围无效");
    }

    private static Node conditionContext(Node context, String scope) {
        return "ROOT".equals(scope) ? GenericXmlMappingEngine.context(context.getOwnerDocument()) : context;
    }

    private static BigDecimal numeric(String text) {
        try {
            if (text.length() > 100)
                throw new NumberFormatException();
            var n = new BigDecimal(text);
            if (n.precision() > 50 || Math.abs(n.scale()) > 20)
                throw new NumberFormatException();
            return n;
        } catch (Exception ex) {
            throw new IllegalArgumentException("条件数值无效: " + text);
        }
    }

    public static boolean matches(String actual, String operator, String operand) {
        return switch(operator) {
            case "EQ" ->
                actual.equals(operand);
            case "NE" ->
                !actual.equals(operand);
            case "EMPTY" ->
                actual.isBlank();
            case "NOT_EMPTY" ->
                !actual.isBlank();
            case "CONTAINS" ->
                actual.contains(operand);
            case "STARTS_WITH" ->
                actual.startsWith(operand);
            case "ENDS_WITH" ->
                actual.endsWith(operand);
            case "IN" ->
                Arrays.stream(operand.split(",", -1)).map(String::strip).anyMatch(actual::equals);
            case "GT", "GTE", "LT", "LTE" ->
                {
                    if (actual.isBlank())
                        yield false;
                    int compared = numeric(actual).compareTo(numeric(operand));
                    yield switch(operator) {
                        case "GT" ->
                            compared > 0;
                        case "GTE" ->
                            compared >= 0;
                        case "LT" ->
                            compared < 0;
                        default ->
                            compared <= 0;
                    };
                }
            default ->
                throw new IllegalArgumentException("条件比较方式无效");
        };
    }

    private static boolean validPath(String path) {
        return path != null && path.matches("[A-Za-z_][A-Za-z0-9_:]*(\\.[A-Za-z_][A-Za-z0-9_:]*){0,7}");
    }

    public static JsonNode at(JsonNode node, String path) {
        for (String part : path.split("\\.")) node = node.path(part);
        return node;
    }

    public static void put(ObjectNode target, String path, JsonNode value) {
        var parts = path.split("\\.");
        ObjectNode parent = target;
        for (int i = 0; i < parts.length - 1; i++) {
            var next = parent.get(parts[i]);
            if (next != null && !next.isObject())
                throw new IllegalArgumentException("目标路径覆盖非对象字段: " + path);
            if (next == null)
                next = parent.putObject(parts[i]);
            parent = (ObjectNode) next;
        }
        parent.set(parts[parts.length - 1], value);
    }

    private static void validateShape(JsonNode node, int depth) {
        if (depth > 10)
            throw new IllegalArgumentException("目标JSON层级最多10层");
        if (node.isObject())
            node.fields().forEachRemaining(e -> {
                if (!e.getKey().matches("[A-Za-z_][A-Za-z0-9_:]*"))
                    throw new IllegalArgumentException("目标JSON字段须为XML兼容名称: " + e.getKey());
                validateShape(e.getValue(), depth + 1);
            });
        else if (node.isArray()) {
            if (node.size() > 100)
                throw new IllegalArgumentException("目标样例数组最多100项");
            node.forEach(n -> validateShape(n, depth + 1));
        }
    }

    public static void addContext(Document source, JsonNode baseline) {
        var order = baseline.path("yt_order");
        var context = source.createElement("Context");
        Map<String, String> values = Map.of("OrderId", order.path("order_id").asText(), "DistributorId", order.path("distributor_id").asText(), "SupplierId", order.path("yt_distributor_info").path("supplier_id").asText(), "Country", order.path("yt_shipping_info").path("country").asText(), "ShipVia", order.path("yt_distributor_info").path("ship_via").asText(), "StoreName", order.path("yt_distributor_info").path("store_name").asText(), "ShipNoLater", order.path("yt_distributor_info").path("ship_no_later").asText());
        values.forEach((k, v) -> {
            var e = source.createElement(k);
            e.setTextContent(v);
            context.appendChild(e);
        });
        source.getDocumentElement().appendChild(context);
        var loops = source.getDocumentElement().getElementsByTagName("PO1Loop");
        for (int i = 0; i < loops.getLength(); i++) loops.item(i).appendChild(context.cloneNode(true));
    }

    public static Document source(X12Transaction tx) throws Exception {
        var doc = factory().newDocumentBuilder().newDocument();
        var root = doc.createElement("Transaction");
        doc.appendChild(root);
        Element group = root;
        for (var s : tx.segments()) {
            if (s.tag().equals("N1") || s.tag().equals("PO1")) {
                group = doc.createElement(s.tag() + "Loop");
                root.appendChild(group);
            } else if (!Set.of("N3", "N4", "PER", "REF", "PID", "PO4").contains(s.tag()))
                group = root;
            var segment = doc.createElement(s.tag());
            group.appendChild(segment);
            for (int n = 1; n <= s.size(); n++) {
                var field = doc.createElement(s.tag() + String.format(Locale.ROOT, "%02d", n));
                field.setTextContent(s.getElement(n));
                segment.appendChild(field);
            }
            if (s.tag().equals("PO1")) {
                var products = doc.createElement("Products");
                group.appendChild(products);
                for (int n = 6; n < s.size(); n += 2) {
                    String qualifier = s.getElement(n);
                    if (qualifier.matches("[A-Z][A-Z0-9_]{0,15}")) {
                        var product = doc.createElement(qualifier);
                        product.setTextContent(s.getElement(n + 1));
                        products.appendChild(product);
                    }
                }
            }
        }
        return doc;
    }

    /**
     * XML upload is a mapping preview only; live AS2 still validates complete X12 envelopes.
     */
    public static Order850Translator.Parsed parseTemplate(String text) throws Exception {
        if (text.length() > 262144)
            throw new IllegalArgumentException("源XML模板最大256KiB");
        var doc = factory().newDocumentBuilder().parse(new InputSource(new StringReader(text)));
        var all = doc.getElementsByTagName("*");
        var transactions = new ArrayList<X12Transaction>();
        for (int i = 0; i < all.getLength(); i++) {
            var e = (Element) all.item(i);
            String tag = local(e);
            if (!tag.matches("TX-[0-9]+-850") && !tag.equals("Transaction"))
                continue;
            if (tag.equals("Transaction") && hasTransactionChild(e))
                continue;
            var segments = new ArrayList<X12Segment>();
            collectSegments(e, segments, 0);
            if (segments.isEmpty())
                continue;
            var st = e.getElementsByTagName("ST01");
            if (st.getLength() > 0 && !"850".equals(st.item(0).getTextContent().strip()))
                throw new IllegalArgumentException("源XML模板仅支持850");
            transactions.add(new X12Transaction("850", "TEMPLATE-" + transactions.size(), segments));
            if (transactions.size() > 100)
                throw new IllegalArgumentException("源模板最多100张订单");
        }
        if (transactions.isEmpty())
            throw new IllegalArgumentException("请上传X12端口输出的850 XML（TX-00401-850）或规范化Transaction XML");
        return new Order850Translator.Parsed("TEMPLATE", "T", text, List.copyOf(transactions));
    }

    private static String local(Element e) {
        return e.getTagName().contains(":") ? e.getTagName().substring(e.getTagName().indexOf(':') + 1) : e.getTagName();
    }

    private static boolean hasTransactionChild(Element e) {
        var children = e.getElementsByTagName("*");
        for (int i = 0; i < children.getLength(); i++) if (local((Element) children.item(i)).matches("TX-[0-9]+-850"))
            return true;
        return false;
    }

    private static void collectSegments(Element e, List<X12Segment> out, int depth) {
        if (depth > 20)
            throw new IllegalArgumentException("源XML层级过深");
        String tag = local(e);
        if (tag.matches("[A-Z][A-Z0-9]{1,2}") && !Set.of("ST", "SE", "ISA", "GS", "GE", "IEA").contains(tag)) {
            var values = new TreeMap<Integer, String>();
            for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) if (n instanceof Element field && local(field).matches(tag + "[0-9]{2}")) {
                int index = Integer.parseInt(local(field).substring(tag.length()));
                if (index > 0)
                    values.put(index, field.getTextContent());
            }
            if (!values.isEmpty()) {
                var elements = new ArrayList<String>();
                for (int i = 1; i <= values.lastKey(); i++) elements.add(values.getOrDefault(i, ""));
                out.add(new X12Segment(tag, elements));
                return;
            }
        }
        if (tag.equals("Context") || tag.equals("Products"))
            return;
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) if (n instanceof Element child)
            collectSegments(child, out, depth + 1);
    }

    public static String sourceXml(Order850Translator.Parsed p) throws Exception {
        var doc = factory().newDocumentBuilder().newDocument();
        var root = doc.createElement("Transactions");
        doc.appendChild(root);
        for (var tx : p.transactions()) root.appendChild(doc.importNode(source(tx).getDocumentElement(), true));
        return serialize(doc);
    }

    public static String sourceXml(Order850Translator.Parsed p, Order850Translator.Translation base) throws Exception {
        var doc = factory().newDocumentBuilder().newDocument();
        var root = doc.createElement("Transactions");
        doc.appendChild(root);
        for (int i = 0; i < p.transactions().size(); i++) {
            var source = source(p.transactions().get(i));
            addContext(source, base.orders().get(i).json());
            root.appendChild(doc.importNode(source.getDocumentElement(), true));
        }
        return serialize(doc);
    }

    public static String toXml(JsonNode value) throws Exception {
        var d = factory().newDocumentBuilder().newDocument();
        var root = d.createElement("Orders");
        d.appendChild(root);
        write(d, root, value);
        return serialize(d);
    }

    private static void write(Document d, Element e, JsonNode n) {
        e.setAttribute("type", n.isArray() ? "array" : n.isObject() ? "object" : n.isNumber() ? "number" : n.isBoolean() ? "boolean" : n.isNull() ? "null" : "string");
        if (n.isObject())
            n.fields().forEachRemaining(v -> {
                var c = d.createElement(v.getKey());
                e.appendChild(c);
                write(d, c, v.getValue());
            });
        else if (n.isArray())
            for (var v : n) {
                var c = d.createElement("item");
                e.appendChild(c);
                write(d, c, v);
            }
        else if (!n.isNull())
            e.setTextContent(n.asText());
    }

    public static JsonNode fromXml(String xml) throws Exception {
        return read(factory().newDocumentBuilder().parse(new InputSource(new StringReader(xml))).getDocumentElement());
    }

    private static JsonNode read(Element e) {
        var children = new ArrayList<Element>();
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) if (n instanceof Element c)
            children.add(c);
        return switch(e.getAttribute("type")) {
            case "object" ->
                {
                    var o = JSON.createObjectNode();
                    children.forEach(c -> o.set(c.getTagName(), read(c)));
                    yield o;
                }
            case "array" ->
                {
                    var a = JSON.createArrayNode();
                    children.forEach(c -> a.add(read(c)));
                    yield a;
                }
            case "number" ->
                DecimalNode.valueOf(new BigDecimal(e.getTextContent()));
            case "boolean" ->
                BooleanNode.valueOf(Boolean.parseBoolean(e.getTextContent()));
            case "null" ->
                NullNode.instance;
            default ->
                TextNode.valueOf(e.getTextContent());
        };
    }

    private static DocumentBuilderFactory factory() throws Exception {
        var f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature("http://xml.org/sax/features/external-general-entities", false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        return f;
    }

    public static String serialize(Document doc) throws Exception {
        var f = TransformerFactory.newInstance();
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        var t = f.newTransformer();
        t.setOutputProperty(OutputKeys.INDENT, "yes");
        var out = new StringWriter();
        t.transform(new DOMSource(doc), new StreamResult(out));
        return out.toString();
    }
}
