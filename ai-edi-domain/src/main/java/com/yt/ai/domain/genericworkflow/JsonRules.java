package com.yt.ai.domain.genericworkflow;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** Deliberately bounded, fail-closed JSON Schema subset. Unsupported keywords are errors. */
public final class JsonRules {
    private static final Set<String> KEYS=Set.of("type","properties","required","items","enum","minLength","maxLength","minimum","maximum","minItems","maxItems","additionalProperties","description");
    private JsonRules() {}
    public static void fields(JsonNode node,Set<String> allowed) {
        if(!node.isObject())throw new IllegalArgumentException("Expected object");
        node.fieldNames().forEachRemaining(k->{if(!allowed.contains(k))throw new IllegalArgumentException("Unsupported field: "+k);});
    }
    public static String text(JsonNode n,String key) {
        var v=n.get(key);if(v==null || !v.isTextual() || v.asText().isBlank())throw new IllegalArgumentException("Required string: "+key);return v.asText();
    }
    public static void schema(JsonNode s) { schema(s,0); }
    private static void schema(JsonNode s,int depth) {
        if(depth>20)throw new IllegalArgumentException("Schema nesting exceeds limit");fields(s,KEYS);
        String type=text(s,"type");if(!Set.of("object","array","string","number","integer","boolean","null").contains(type))throw new IllegalArgumentException("Unsupported type");
        for(String k:List.of("properties","required","additionalProperties"))if(s.has(k)&&!type.equals("object"))throw new IllegalArgumentException(k+" requires object schema");
        for(String k:List.of("items","minItems","maxItems"))if(s.has(k)&&!type.equals("array"))throw new IllegalArgumentException(k+" requires array schema");
        for(String k:List.of("minLength","maxLength"))if(s.has(k)&&!type.equals("string"))throw new IllegalArgumentException(k+" requires string schema");
        for(String k:List.of("minimum","maximum"))if(s.has(k)&&!Set.of("number","integer").contains(type))throw new IllegalArgumentException(k+" requires numeric schema");
        if(s.has("properties")) {if(!type.equals("object") || !s.get("properties").isObject())throw new IllegalArgumentException("properties require object");s.get("properties").forEach(p->schema(p,depth+1));}
        if(s.has("items")){if(!type.equals("array"))throw new IllegalArgumentException("items require array");schema(s.get("items"),depth+1);}
        if(type.equals("array") && !s.has("items"))throw new IllegalArgumentException("Array items schema required");
        if(s.has("required")){if(!type.equals("object") || !s.get("required").isArray())throw new IllegalArgumentException("Invalid required");for(var r:s.get("required"))if(!r.isTextual())throw new IllegalArgumentException("Required field names must be strings");}
        if(s.has("enum") && (!s.get("enum").isArray() || s.get("enum").isEmpty()))throw new IllegalArgumentException("Invalid enum");
        if(s.has("additionalProperties") && !s.get("additionalProperties").isBoolean())throw new IllegalArgumentException("additionalProperties must be boolean");
        for(String k:List.of("minLength","maxLength","minItems","maxItems"))if(s.has(k) && (!s.get(k).isIntegralNumber() || s.get(k).asLong()<0 || s.get(k).asLong()>100000))throw new IllegalArgumentException("Invalid bound: "+k);
        for(String k:List.of("minimum","maximum"))if(s.has(k) && !s.get(k).isNumber())throw new IllegalArgumentException("Invalid numeric bound");
    }
    public static List<String> validate(JsonNode s,JsonNode value) {schema(s);var errors=new ArrayList<String>();validate(s,value,"",errors);return List.copyOf(errors);}
    private static void validate(JsonNode s,JsonNode v,String path,List<String> errors) {
        if(errors.size()>=100)return;
        String t=s.path("type").asText();boolean matches=v!=null && switch(t) {case "object"->v.isObject();case "array"->v.isArray();case "string"->v.isTextual();case "number"->v.isNumber();case "integer"->v.isIntegralNumber();case "boolean"->v.isBoolean();case "null"->v.isNull();default->false;};
        if(!matches){errors.add(path+": expected "+t);return;}
        if(s.has("enum")){boolean found=false;for(var option:s.get("enum"))if(option.equals(v))found=true;if(!found)errors.add(path+": value outside enum");}
        if(v.isObject()) {
            for(var required:s.path("required"))if(!v.has(required.asText()))errors.add(path+"/"+escape(required.asText())+": required");
            v.fields().forEachRemaining(e->{var child=s.path("properties").get(e.getKey());if(child!=null)validate(child,e.getValue(),path+"/"+escape(e.getKey()),errors);else if(s.has("additionalProperties")&&!s.get("additionalProperties").asBoolean())errors.add(path+"/"+escape(e.getKey())+": undeclared field");});
        } else if(v.isArray()) {bound(s,v.size(),"minItems","maxItems",path,errors);for(int i=0;i<v.size();i++)validate(s.get("items"),v.get(i),path+"/"+i,errors);}
        else if(v.isTextual())bound(s,v.asText().length(),"minLength","maxLength",path,errors);
        else if(v.isNumber()){if(s.has("minimum")&&v.decimalValue().compareTo(s.get("minimum").decimalValue())<0)errors.add(path+": below minimum");if(s.has("maximum")&&v.decimalValue().compareTo(s.get("maximum").decimalValue())>0)errors.add(path+": above maximum");}
    }
    private static void bound(JsonNode s,int value,String min,String max,String p,List<String> e){if(s.has(min)&&value<s.get(min).asInt())e.add(p+": below "+min);if(s.has(max)&&value>s.get(max).asInt())e.add(p+": above "+max);}
    public static String escape(String s){return s.replace("~","~0").replace("/","~1");}
}
