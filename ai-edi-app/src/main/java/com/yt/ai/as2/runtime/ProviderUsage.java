package com.yt.ai.as2.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.yt.ai.domain.ai.model.AgentTelemetry;

/** Supports the configured Chat Completions shape; absent/invalid counts remain unknown. */
public final class ProviderUsage {
    private ProviderUsage() {}
    public static AgentTelemetry.Usage parse(JsonNode response) {
        var usage=response.path("usage");
        Long input=number(usage.path("prompt_tokens")),output=number(usage.path("completion_tokens"));
        Long cached=number(usage.path("prompt_tokens_details").path("cached_tokens"));
        if(cached==null) cached=number(usage.path("prompt_cache_hit_tokens"));
        Long writes=number(usage.path("prompt_tokens_details").path("cache_write_tokens"));
        Long reasoning=number(usage.path("completion_tokens_details").path("reasoning_tokens"));
        // Older compatible APIs explicitly returning a zero cache count report no cache writes only
        // if a caller supplies that field. We do not assume an omitted field is free or zero.
        if(input!=null && cached!=null && cached>input) cached=null;
        if(input!=null && writes!=null && writes>input) writes=null;
        if(output!=null && reasoning!=null && reasoning>output) reasoning=null;
        return new AgentTelemetry.Usage(input,output,cached,writes,reasoning,input==null||output==null?"UNKNOWN":"PROVIDER_REPORTED");
    }
    private static Long number(JsonNode node) { return node.isIntegralNumber() && node.canConvertToLong() && node.longValue()>=0 && node.longValue()<=1_000_000_000L ? node.longValue() : null; }
}
