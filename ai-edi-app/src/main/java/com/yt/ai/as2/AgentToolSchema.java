package com.yt.ai.as2;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.stream.StreamSupport;
/** Core JSON Schema checks; refuses unresolved references rather than claiming full schema support. */
public final class AgentToolSchema {
    public static void validate(JsonNode schema,JsonNode value) { check(schema,value,"参数",0); }
    private static void check(JsonNode s,JsonNode v,String path,int depth) {
        if(depth>20) fail(path,"嵌套过深");
        if(s.isBoolean()) { if(!s.asBoolean()) fail(path,"不允许此值");return; }
        if(s.has("$ref")) fail(path,"包含未解析的schema引用，请提供内联schema");
        for(String k:List.of("allOf","anyOf","oneOf")) if(s.has(k)) {
            int ok=0;for(var option:s.get(k)) try { check(option,v,path,depth+1);ok++; } catch(IllegalArgumentException ignored) {}
            if(k.equals("allOf") ? ok!=s.get(k).size() : k.equals("oneOf") ? ok!=1 : ok<1) fail(path,"不符合"+k);
        }
        if(s.has("const") && !s.get("const").equals(v)) fail(path,"不符合const");
        if(s.has("enum")) { boolean found=false;for(var e:s.get("enum")) if(e.equals(v)) found=true;if(!found) fail(path,"不在允许枚举中"); }
        if(s.has("type")) {
            JsonNode t=s.get("type");boolean match=t.isArray() ? StreamSupport.stream(t.spliterator(),false).anyMatch(x->matches(x.asText(),v)) : matches(t.asText(),v);
            if(!match) fail(path,"类型不匹配");
        }
        if(v.isObject()) {
            for(var required:s.path("required")) if(!v.has(required.asText())) fail(path,"缺少"+required.asText());
            v.fields().forEachRemaining(e->{JsonNode property=s.path("properties").get(e.getKey());if(property!=null) check(property,e.getValue(),path+"."+e.getKey(),depth+1);else if(s.has("additionalProperties")) { var extra=s.get("additionalProperties");if(extra.isBoolean()&&!extra.asBoolean()) fail(path,"未知字段"+e.getKey());else if(extra.isObject()) check(extra,e.getValue(),path+"."+e.getKey(),depth+1); }});
        }
        if(v.isArray()) { if(s.has("minItems")&&v.size()<s.get("minItems").asInt() || s.has("maxItems")&&v.size()>s.get("maxItems").asInt()) fail(path,"数组长度不匹配");if(s.has("items")) for(var item:v) check(s.get("items"),item,path+"[]",depth+1); }
        if(v.isTextual()) { int length=v.asText().length();if(s.has("minLength")&&length<s.get("minLength").asInt() || s.has("maxLength")&&length>s.get("maxLength").asInt()) fail(path,"字符串长度不匹配"); }
        if(v.isNumber()) { double n=v.asDouble();if(s.has("minimum")&&n<s.get("minimum").asDouble() || s.has("maximum")&&n>s.get("maximum").asDouble()) fail(path,"数值范围不匹配"); }
    }
    private static boolean matches(String type,JsonNode v) { return switch(type) { case "object"->v.isObject();case "array"->v.isArray();case "string"->v.isTextual();case "integer"->v.isIntegralNumber();case "number"->v.isNumber();case "boolean"->v.isBoolean();case "null"->v.isNull();default->false; }; }
    private static void fail(String path,String reason) { throw new IllegalArgumentException(path+"："+reason); }
}
