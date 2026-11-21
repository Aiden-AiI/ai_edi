package com.yt.ai.as2.runtime;

import com.yt.ai.domain.ai.model.IntentDecision;
import com.yt.ai.prompt.PromptCatalog;
import com.yt.ai.domain.ai.model.IntentType;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Reviewed business instructions. A skill cannot register a tool or grant a permission. */
public final class AgentSkillCatalog {
    private static final Map<IntentType,String> FILES=Map.of(
            IntentType.ORDER_QUERY,"order-evidence",IntentType.ORDER_DIAGNOSE,"order-evidence",
            IntentType.PARTNER_DRAFT_CREATE,"partner-draft",IntentType.WORKFLOW_DRAFT_CREATE,"workflow-draft");
    private AgentSkillCatalog() {}
    public static String load(IntentDecision decision) {
        var ids=new LinkedHashSet<String>();
        decision.goals().forEach(goal->{var id=FILES.get(goal.type());if(id!=null) ids.add(id);});
        var result=new StringBuilder();
        for(String id:ids) {
            try(var input=AgentSkillCatalog.class.getResourceAsStream("/agent-skills/"+id+".md")) {
                if(input==null) throw new IllegalStateException("已注册业务skill资源缺失："+id);
                byte[] bytes=input.readNBytes(8193);
                if(bytes.length>8192) throw new IllegalStateException("业务skill超过上下文限额");
                result.append("\n").append(PromptCatalog.AGENT_SKILL_HEADER.text()).append("\n").append(new String(bytes,StandardCharsets.UTF_8));
            } catch(IOException e) { throw new IllegalStateException("无法读取已注册业务skill",e); }
        }
        return result.toString();
    }
}
