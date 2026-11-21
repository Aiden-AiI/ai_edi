package com.yt.ai.as2.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.AiModelService;
import com.yt.ai.prompt.PromptCatalog;
import com.yt.ai.domain.ai.model.AgentTelemetry;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Deterministic compaction of old result bodies. Policies, goal slots and latest evidence stay pinned. */
public final class AgentContextAssembler {
    public record Built(String prompt,AgentTelemetry.Context report) {}
    private final ObjectMapper json;
    public AgentContextAssembler(ObjectMapper json) { this.json=json; }
    public Built build(String system,String base,List<Map<String,Object>> observations,AiModelService.View model,int requestedOutput) throws Exception {
        return build(system,base,observations,model,requestedOutput,true);
    }
    public Built build(String system,String base,List<Map<String,Object>> observations,AiModelService.View model,int requestedOutput,boolean canReadEvidence) throws Exception {
        int output=AiModelService.taskOutputLimit(model.maxOutputTokens(),requestedOutput);
        int reserve=output==AiModelService.MAX_OUTPUT_AUTO ? AiModelService.AUTO_OUTPUT_RESERVE : output;
        long limit=model.contextTokens()-reserve-1024L;
        long trigger=Math.max(0,limit*80/100),target=Math.max(0,limit*60/100);
        var selected=new ArrayList<Map<String,Object>>();
        for(var observation:observations) selected.add(new LinkedHashMap<>(observation));
        String notice=PromptCatalog.OBSERVATION_NOTICE.text()+"\n"+(canReadEvidence?PromptCatalog.EVIDENCE_NOTICE.text()+"\n":"");
        int compacted=0;
        String data=json.writeValueAsString(selected);
        long bytes=bytes(system+base+notice+data);
        if(canReadEvidence && bytes>trigger) {
            for(int index=0;index<selected.size()-1 && bytes>target;index++) {
                var item=selected.get(index);
                // Keep IDs, arguments, status and result provenance. Full sanitized evidence is archived independently.
                item.put("result",PromptCatalog.COMPACTED_EVIDENCE.text());
                compacted++;
                data=json.writeValueAsString(selected); bytes=bytes(system+base+notice+data);
            }
        }
        var report=new AgentTelemetry.Context(model.contextTokens(),reserve,bytes,limit,trigger,target,compacted,"UTF8_BYTE_UPPER_BOUND_NOT_TOKEN_COUNT");
        AgentTrace.context(report);
        if(limit<=0 || bytes>limit) throw new IllegalArgumentException("当前请求、工具定义或最新证据超过上下文预算，不能丢弃关键条件，请减少工具/样本或调大窗口");
        return new Built(base+notice+data,report);
    }
    private static long bytes(String value) { return value.getBytes(StandardCharsets.UTF_8).length; }
}
