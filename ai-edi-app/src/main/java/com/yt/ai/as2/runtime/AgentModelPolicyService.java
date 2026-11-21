package com.yt.ai.as2.runtime;

import com.yt.ai.as2.AiEvidenceRepository;
import com.yt.ai.as2.AiModelService;
import com.yt.ai.domain.ai.model.AgentTelemetry;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.util.*;

/** A role may name a provider profile; without one it stays on the main endpoint and credential. Price tables are admin supplied. */
@Service
public class AgentModelPolicyService {
    public record Profile(String model,int contextTokens,int maxOutputTokens,@JsonInclude(JsonInclude.Include.NON_NULL) String providerId) {
        @JsonCreator public Profile {}
        public Profile(String model,int contextTokens,int maxOutputTokens) { this(model,contextTokens,maxOutputTokens,null); }
    }
    public record Price(String model,BigDecimal inputPerMillion,BigDecimal cachedInputPerMillion,
                        BigDecimal cacheWritePerMillion,BigDecimal outputPerMillion,String currency,String version) {}
    public record Settings(int revision,Map<String,Profile> profiles,List<Price> prices) {
        // 用保序的 LinkedHashMap 而非 Map.copyOf：MapN 的迭代顺序随 JVM 进程随机，
        // 保存时 CAS 会把 old 重新序列化后与库中 document_json 做字节级比较，
        // 顺序一旦漂移就会误报“模型角色设置已并发变化，请刷新”。
        public Settings { profiles=profiles==null?Map.of():Collections.unmodifiableMap(new LinkedHashMap<>(profiles)); prices=prices==null?List.of():List.copyOf(prices); }
        public static final Settings EMPTY=new Settings(0,Map.of(),List.of());
    }
    public record Cost(BigDecimal amount,String currency,String version) {}
    private static final Set<String> PHASES=Set.of("DEFAULT","INTENT","EXECUTION_SIMPLE","EXECUTION_COMPLEX","ANSWER","ACTIVITY","INCIDENT","MAPPING");
    private final AiEvidenceRepository store;
    private volatile java.util.function.Predicate<String> providerExists=id->false;
    public AgentModelPolicyService(AiEvidenceRepository store) { this.store=store; }
    public void attachProviderCatalog(java.util.function.Predicate<String> exists) { providerExists=exists; }
    public Settings settings() {
        var saved=store.get("AGENT_MODEL_POLICY","model-policy",Settings.class);
        return saved==null?new Settings(0,Map.of(),List.of()):saved;
    }
    public synchronized Settings save(Settings request) {
        if(request==null || request.profiles().size()>PHASES.size() || request.prices().size()>20) throw new IllegalArgumentException("模型角色或价格配置超出范围");
        for(var entry:request.profiles().entrySet()) {
            var profile=entry.getValue();
            if(!PHASES.contains(entry.getKey()) || profile==null || !safeName(profile.model()) || profile.contextTokens()<2048 || profile.contextTokens()>1048576
                    || (profile.maxOutputTokens()!=AiModelService.MAX_OUTPUT_AUTO
                        && (profile.maxOutputTokens()<128 || profile.maxOutputTokens()>AiModelService.MAX_OUTPUT_TOKENS || profile.maxOutputTokens()>=profile.contextTokens()))
                    || profile.providerId()!=null && !AiModelService.validProviderId(profile.providerId()))
                throw new IllegalArgumentException("模型角色或上下文/输出预算无效");
            if(profile.providerId()!=null && !providerExists.test(profile.providerId()))
                throw new IllegalArgumentException("模型角色 "+entry.getKey()+" 选择的供应商不存在，请先在模型服务中保存供应商");
        }
        var models=new HashSet<String>();
        for(var price:request.prices()) {
            if(price==null || !safeName(price.model()) || !models.add(price.model()) || !Set.of("USD","CNY","EUR").contains(Objects.toString(price.currency(),""))
                    || price.version()==null || !price.version().matches("[A-Za-z0-9._-]{1,64}")) throw new IllegalArgumentException("模型计价标识无效或重复");
            for(var rate:Arrays.asList(price.inputPerMillion(),price.cachedInputPerMillion(),price.cacheWritePerMillion(),price.outputPerMillion()))
                if(rate==null || rate.signum()<0 || rate.compareTo(new BigDecimal("1000000"))>0 || rate.scale()>12) throw new IllegalArgumentException("模型价格须为非负且有限精度的每百万token单价");
        }
        var old=settings(); if(request.revision()!=old.revision()) throw new IllegalStateException("模型角色设置已变化，请刷新");
        var next=new Settings(old.revision()+1,request.profiles(),request.prices());
        boolean saved=old.revision()==0
                ? store.createIfAbsent("AGENT_MODEL_POLICY","model-policy","",next)
                : store.replace("AGENT_MODEL_POLICY","model-policy",old,next);
        if(!saved) throw new IllegalStateException("模型角色设置已并发变化，请刷新");
        return next;
    }
    private static boolean safeName(String name) { return name!=null && name.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}"); }
    public void recordUsage(String taskId,AgentTelemetry.ModelCall call) {
        if(taskId!=null && taskId.matches("[A-Za-z0-9_-]{1,64}")) store.put("AI_MODEL_USAGE",call.requestId(),taskId,call);
    }
    public List<AgentTelemetry.ModelCall> usage(String taskId) { return store.list("AI_MODEL_USAGE",taskId,AgentTelemetry.ModelCall.class); }
    public AiModelService.Config select(AiModelService.Config original,String phase) {
        return select(original,phase,settings());
    }
    public AiModelService.Config select(AiModelService.Config original,String phase,Settings snapshot) {
        var profile=snapshot.profiles().getOrDefault(phase,snapshot.profiles().get("DEFAULT"));
        return select(original,profile);
    }
    public AiModelService.Config select(AiModelService.Config original,Profile profile) {
        if(profile==null) return original;
        return new AiModelService.Config(original.revision(),original.enabled(),original.provider(),original.baseUrl(),original.completionsPath(),profile.model(),profile.contextTokens(),profile.maxOutputTokens(),original.temperature(),original.topP(),original.timeoutMs(),original.apiKey());
    }
    public Cost price(String reportedModel,AgentTelemetry.Usage usage) {
        return price(reportedModel,usage,settings());
    }
    public static Cost price(String reportedModel,AgentTelemetry.Usage usage,Settings snapshot) {
        if(usage==null || usage.inputTokens()==null || usage.outputTokens()==null || usage.cachedInputTokens()==null) return null;
        var tariff=snapshot.prices().stream().filter(p->p.model().equals(reportedModel)).findFirst().orElse(null); if(tariff==null) return null;
        if(usage.cacheWriteTokens()==null && tariff.cacheWritePerMillion().compareTo(tariff.inputPerMillion())!=0) return null;
        long writes=usage.cacheWriteTokens()==null ? 0 : usage.cacheWriteTokens();
        long plain=usage.inputTokens()-usage.cachedInputTokens()-writes; if(plain<0) return null;
        var amount=BigDecimal.valueOf(plain).multiply(tariff.inputPerMillion())
                .add(BigDecimal.valueOf(usage.cachedInputTokens()).multiply(tariff.cachedInputPerMillion()))
                .add(BigDecimal.valueOf(writes).multiply(tariff.cacheWritePerMillion()))
                .add(BigDecimal.valueOf(usage.outputTokens()).multiply(tariff.outputPerMillion())).movePointLeft(6);
        return new Cost(amount,tariff.currency(),tariff.version());
    }
}
