package com.yt.ai.domain.genericworkflow;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.HexFormat;
public final class CanonicalJson {
    private CanonicalJson() {}
    public static String digest(byte[] bytes){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    public static JsonNode ordered(JsonNode value) {
        if(value.isObject()) {var out=JsonNodeFactory.instance.objectNode();var names=new TreeSet<String>();value.fieldNames().forEachRemaining(names::add);for(var name:names)out.set(name,ordered(value.get(name)));return out;}
        if(value.isArray()){var out=JsonNodeFactory.instance.arrayNode();value.forEach(v->out.add(ordered(v)));return out;}
        return value.deepCopy();
    }
    public static byte[] bytes(ObjectMapper json,Object value){try{return json.writeValueAsBytes(ordered(json.valueToTree(value)));}catch(Exception e){throw new IllegalArgumentException("Cannot encode",e);}}
}
