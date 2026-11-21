package com.yt.ai.domain.genericworkflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.math.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.*;

/** Structured expression tree only; JSON Pointer reads and no eval, reflection, or user scripts. */
public final class MappingEngine {
    private MappingEngine() {}
    private static final Set<String> KEYS=Set.of("path","constant","default","required","convert","scale","dateFrom","dateTo","lookup","when","then","else","fields","array","item");
    public static void validate(JsonNode rule){validate(rule,0);}
    private static void validate(JsonNode r,int depth) {
        if(depth>20)throw new IllegalArgumentException("Mapping depth exceeds limit");JsonRules.fields(r,KEYS);
        int source=(r.has("path")?1:0)+(r.has("constant")?1:0)+(r.has("fields")?1:0)+(r.has("array")?1:0)+(r.has("when")?1:0);
        if(source!=1)throw new IllegalArgumentException("Mapping requires exactly one source");
        if(r.has("path"))pointer(r.get("path"));
        if(r.has("required")&&!r.get("required").isBoolean())throw new IllegalArgumentException("required must be boolean");
        if(r.has("fields")){if(!r.get("fields").isObject())throw new IllegalArgumentException("fields must be object");r.get("fields").forEach(child->validate(child,depth+1));}
        if(r.has("array")){pointer(r.get("array"));if(!r.has("item"))throw new IllegalArgumentException("Array item required");validate(r.get("item"),depth+1);}
        else if(r.has("item"))throw new IllegalArgumentException("item requires array");
        if(r.has("when")){JsonRules.fields(r.get("when"),Set.of("path","equals"));pointer(r.get("when").get("path"));if(!r.get("when").has("equals")||!r.has("then")||!r.has("else"))throw new IllegalArgumentException("Conditional requires equals/then/else");validate(r.get("then"),depth+1);validate(r.get("else"),depth+1);}
        else if(r.has("then")||r.has("else"))throw new IllegalArgumentException("then/else require when");
        if(r.has("lookup")&&!r.get("lookup").isObject())throw new IllegalArgumentException("lookup must be object");
        if(r.has("convert")&&!Set.of("string","integer","decimal").contains(r.get("convert").asText()))throw new IllegalArgumentException("Unsupported conversion");
        if(r.has("scale")&&(!r.get("scale").isIntegralNumber()||r.get("scale").asInt()<0||r.get("scale").asInt()>9))throw new IllegalArgumentException("Invalid scale");
        if(r.has("dateFrom")!=r.has("dateTo"))throw new IllegalArgumentException("Date formats require pair");
        if(r.has("dateFrom")) {DateTimeFormatter.ofPattern(JsonRules.text(r,"dateFrom"));DateTimeFormatter.ofPattern(JsonRules.text(r,"dateTo"));}
    }
    public static String pointer(JsonNode node){if(node==null||!node.isTextual()||(!node.asText().isEmpty()&&!node.asText().startsWith("/"))||node.asText().length()>512)throw new IllegalArgumentException("Invalid JSON Pointer");return node.asText();}
    public static JsonNode map(JsonNode rule,JsonNode input){validate(rule);return apply(rule,input);}
    private static JsonNode apply(JsonNode r,JsonNode input) {
        JsonNode value;
        if(r.has("fields")){var out=JsonNodeFactory.instance.objectNode();r.get("fields").fields().forEachRemaining(f->out.set(f.getKey(),apply(f.getValue(),input)));value=out;}
        else if(r.has("array")){var source=input.at(r.get("array").asText());if(!source.isArray()||source.size()>1000)throw new IllegalArgumentException("Array source missing or exceeds 1000 items: "+r.get("array").asText());var out=JsonNodeFactory.instance.arrayNode();for(var item:source)out.add(apply(r.get("item"),item));value=out;}
        else if(r.has("when")){var condition=r.get("when");value=apply(input.at(condition.get("path").asText()).equals(condition.get("equals"))?r.get("then"):r.get("else"),input);}
        else value=r.has("constant")?r.get("constant"):input.at(r.get("path").asText());
        if(value.isMissingNode()||value.isNull()){if(r.has("default"))value=r.get("default");else if(r.path("required").asBoolean())throw new IllegalArgumentException("Required mapping source: "+r.path("path").asText());else value=NullNode.instance;}
        if(r.has("lookup")){value=r.get("lookup").get(value.asText());if(value==null)throw new IllegalArgumentException("Lookup did not match");}
        if(r.has("convert")&&!value.isNull()) {
            if(!value.isValueNode())throw new IllegalArgumentException("Cannot convert complex value");
            value=switch(r.get("convert").asText()) {case "string"->new TextNode(value.asText());case "integer"->new BigIntegerNode(new BigDecimal(value.asText()).toBigIntegerExact());case "decimal"->new DecimalNode(new BigDecimal(value.asText()).setScale(r.path("scale").asInt(2),RoundingMode.UNNECESSARY));default->throw new IllegalArgumentException("Conversion");};
        }
        if(r.has("dateFrom"))value=new TextNode(LocalDate.parse(value.asText(),DateTimeFormatter.ofPattern(r.get("dateFrom").asText()).withResolverStyle(ResolverStyle.STRICT)).format(DateTimeFormatter.ofPattern(r.get("dateTo").asText())));
        return value.deepCopy();
    }
}
