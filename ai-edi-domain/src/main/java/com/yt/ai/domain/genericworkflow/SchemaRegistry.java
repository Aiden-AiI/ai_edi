package com.yt.ai.domain.genericworkflow;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;

/** Exact revision lookup; implementations must never resolve a latest draft at execution time. */
public interface SchemaRegistry {
    JsonNode get(String id,int revision);
    static void reference(JsonNode config){JsonRules.fields(config,Set.of("schemaId","schemaRevision"));JsonRules.text(config,"schemaId");if(!config.path("schemaRevision").isInt()||config.path("schemaRevision").asInt()<1)throw new IllegalArgumentException("Pinned schema revision required");}
    default JsonNode resolve(JsonNode config){reference(config);return get(config.get("schemaId").asText(),config.get("schemaRevision").asInt());}
}
