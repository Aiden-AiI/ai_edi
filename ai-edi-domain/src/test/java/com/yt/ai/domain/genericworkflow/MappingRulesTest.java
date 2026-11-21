package com.yt.ai.domain.genericworkflow;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class MappingRulesTest {
    final ObjectMapper json=new ObjectMapper();
    JsonNode j(String s)throws Exception{return json.readTree(s);}
    @Test void mapsArraysConstantsDefaultsExactDecimalsDatesLookupAndConditional()throws Exception {
        var rule=j("""
        {"fields":{"amount":{"path":"/amount","convert":"decimal","scale":2},"date":{"path":"/date","dateFrom":"uuuu-MM-dd","dateTo":"uuuuMMdd"},"items":{"array":"/items","item":{"fields":{"sku":{"path":"/sku","required":true},"unit":{"constant":"EA"}}}},"defaulted":{"path":"/missing","default":"fallback"},"lookup":{"path":"/code","lookup":{"A":"active"}},"conditional":{"when":{"path":"/code","equals":"A"},"then":{"constant":true},"else":{"constant":false}}}}
        """);
        var result=MappingEngine.map(rule,j("""
        {"amount":"12.30","date":"2026-10-10","items":[{"sku":"A"},{"sku":"B"}],"code":"A"}"""));
        assertEquals("20261010",result.path("date").asText());assertEquals(2,result.path("items").size());assertEquals("fallback",result.path("defaulted").asText());assertTrue(result.path("conditional").asBoolean());assertEquals("active",result.path("lookup").asText());assertEquals("12.30",result.path("amount").asText());
    }
    @Test void rejectsScriptsMissingRequiredAndSilentRounding()throws Exception {
        assertThrows(IllegalArgumentException.class,()->MappingEngine.validate(j("{\"script\":\"Runtime.exec\"}")));
        assertThrows(IllegalArgumentException.class,()->MappingEngine.map(j("{\"path\":\"/missing\",\"required\":true}"),j("{}")));
        assertThrows(ArithmeticException.class,()->MappingEngine.map(j("{\"path\":\"/n\",\"convert\":\"decimal\",\"scale\":2}"),j("{\"n\":\"1.234\"}")));
    }
    @Test void reportsExactArrayPathAndRejectsUnsupportedSchemaKeyword()throws Exception {
        var schema=j("{\"type\":\"array\",\"items\":{\"type\":\"object\",\"required\":[\"sku\"],\"properties\":{\"sku\":{\"type\":\"string\"}}}}");assertTrue(JsonRules.validate(schema,j("[{}]")).get(0).contains("/0/sku"));
        assertThrows(IllegalArgumentException.class,()->JsonRules.schema(j("{\"type\":\"string\",\"pattern\":\".*\"}")));
    }
}
