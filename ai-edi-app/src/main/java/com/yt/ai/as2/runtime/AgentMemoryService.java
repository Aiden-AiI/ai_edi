package com.yt.ai.as2.runtime;

import com.yt.ai.as2.AgentRuntimeService;
import com.yt.ai.as2.AiEvidenceRepository;
import com.yt.ai.domain.ai.model.IntentDecision;
import com.yt.ai.domain.ai.model.IntentType;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.governance.PartnerScopeFilter;
import com.yt.ai.ops.OpsForbiddenException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Explicitly curated guidance, scoped to this deployment or one partner; never automatic learning. */
@Service
public class AgentMemoryService {
    public record Entry(int revision,String scope,String key,List<IntentType> intents,String content,String source,long verifiedAt,long expiresAt) {
        public Entry { intents=List.copyOf(intents); }
    }
    public record Save(int revision,String scope,String key,List<IntentType> intents,String content,String source,int ttlHours,boolean confirmed) {}
    private final AiEvidenceRepository store;
    private final Clock clock;
    private String sweepCursor="";
    @Value("${ai.agent.memory.max-total:5000}") private int maxTotal=5000;
    @Autowired
    public AgentMemoryService(AiEvidenceRepository store) { this(store,Clock.systemUTC()); }
    public AgentMemoryService(AiEvidenceRepository store,Clock clock) { this.store=store;this.clock=clock; }
    private static String scope(String value) {
        String scope=Objects.toString(value,"GLOBAL").trim();
        if(scope.isBlank() || scope.length()>80 || scope.contains("\n") || !AgentRuntimeService.clean(scope).equals(scope))
            throw new IllegalArgumentException("长期记忆范围无效");
        if("GLOBAL".equals(scope)) return scope;
        if(scope.startsWith("PARTNER:")) {
            String partner=scope.substring("PARTNER:".length()).trim();
            if(!partner.matches("[A-Za-z0-9._-]{1,64}")) throw new IllegalArgumentException("长期记忆伙伴范围无效");
            return "PARTNER:"+partner;
        }
        throw new IllegalArgumentException("长期记忆范围无效");
    }
    private static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(Exception e) { throw new IllegalStateException(e); }
    }
    private static String id(String scope,String key) { return digest(scope+"\n"+key); }
    private static String partition(String scope) { return "memory:"+digest(scope).substring(0,32); }
    private static void text(String value,int maximum) {
        if(value==null || value.isBlank() || value.length()>maximum || !AgentRuntimeService.clean(value).equals(value)) throw new IllegalArgumentException("记忆内容/来源无效或含凭据，不能保存");
        if(value.startsWith("https://") || value.startsWith("http://"))
            if(URI.create(value).getRawUserInfo()!=null) throw new IllegalArgumentException("记忆不能包含带凭据的URL");
    }
    private static void enforceScopeAccess(String scope, boolean write) {
        if (scope.startsWith("PARTNER:")) {
            String partner = scope.substring("PARTNER:".length());
            PartnerScopeFilter.requirePartner(partner);
            return;
        }
        // GLOBAL 写/删仅限全伙伴权限；读在无任何伙伴权限时亦拦截
        var principal = AdminPrincipalContext.current().orElse(null);
        if (principal == null) {
            return;
        }
        if (write && !principal.allPartners()) {
            throw new OpsForbiddenException("全局长期记忆仅限全伙伴权限管理员修改");
        }
        if (PartnerScopeFilter.isEmptyDenied()) {
            throw new OpsForbiddenException("当前账号未授予任何伙伴访问权限");
        }
    }

    public synchronized List<Entry> list(String requestedScope) {
        String scope=scope(requestedScope);
        enforceScopeAccess(scope, false);
        long now=clock.millis();
        var active=new ArrayList<Entry>();
        for(var entry:store.list("AGENT_MEMORY",partition(scope),Entry.class)) {
            if(!entry.scope().equals(scope)) continue;
            if(entry.expiresAt()<=now) store.delete("AGENT_MEMORY",id(scope,entry.key()),entry);
            else active.add(entry);
        }
        active.sort(Comparator.comparing(Entry::key)); return List.copyOf(active);
    }
    public synchronized Entry save(Save request) {
        if(request==null || !request.confirmed()) throw new IllegalArgumentException("长期记忆必须人工核验并确认保存");
        String scope=scope(request.scope());
        enforceScopeAccess(scope, true);
        if(request.key()==null || !request.key().matches("[A-Za-z0-9._-]{1,80}") || request.intents()==null || request.intents().isEmpty() || request.intents().stream().anyMatch(Objects::isNull) || request.intents().size()>12
                || new HashSet<>(request.intents()).size()!=request.intents().size() || request.ttlHours()<1 || request.ttlHours()>8760) throw new IllegalArgumentException("记忆键、适用意图或有效期无效");
        text(request.content(),800);text(request.source(),512);
        if(maxTotal<1 || maxTotal>100000) throw new IllegalStateException("长期记忆总量配置须为1至100000");
        list(scope); // Best-effort expiry cleanup must survive a later capacity rejection.
        return store.admissionTransaction(()-> {
            String scopeKey=partition(scope);
            store.lockAgentMemoryGlobal();
            store.lockAgentMemoryScope(scopeKey);
            String id=id(scope,request.key());
            var previous=store.get("AGENT_MEMORY",id,Entry.class);
            if(request.revision()!=(previous==null?0:previous.revision())) throw new IllegalStateException("长期记忆版本已变化，请刷新");
            if(previous==null && store.countAgentMemory(scopeKey)>=50)
                throw new IllegalStateException("当前范围最多50条记忆，请删除/整合旧项后再保存");
            if(previous==null && store.countAgentMemoryAll()>=maxTotal)
                throw new IllegalStateException("长期记忆总量已达上限，请删除/整合旧项后再保存");
            long now=clock.millis();
            var next=new Entry(request.revision()+1,scope,request.key(),request.intents(),request.content(),request.source,now,now+request.ttlHours()*3600000L);
            if(previous==null) {
                if(!store.createIfAbsent("AGENT_MEMORY",id,scopeKey,next)) throw new IllegalStateException("长期记忆已并发创建，请刷新");
            } else if(!store.replace("AGENT_MEMORY",id,previous,next)) throw new IllegalStateException("长期记忆并发变化，请刷新");
            return next;
        });
    }
    public synchronized boolean delete(String requestedScope,String key,int revision) {
        String scope=scope(requestedScope);
        enforceScopeAccess(scope, true);
        var current=store.get("AGENT_MEMORY",id(scope,key),Entry.class);
        if(current==null) return false;
        if(!current.scope().equals(scope) || current.revision()!=revision || !store.delete("AGENT_MEMORY",id(scope,key),current)) throw new IllegalStateException("长期记忆已变化，请刷新");
        return true;
    }
    public record Sweep(int scanned,int deleted,int protectedRecords,String nextCursor,boolean hasMore) {}
    public Sweep sweepBatch(String afterId,int limit) {
        if(afterId==null || afterId.length()>64 || limit<1 || limit>100) throw new IllegalArgumentException("记忆清理游标或批量无效");
        var rows=store.agentMemoryBatch(afterId,limit+1);
        boolean more=rows.size()>limit;
        var page=rows.stream().limit(limit).toList();
        int deleted=0;
        long now=clock.millis();
        for(var row:page) {
            Entry entry;
            try {
                entry=store.decode(row.documentJson(),Entry.class);
                if(entry.revision()<1 || entry.key()==null || !entry.key().matches("[A-Za-z0-9._-]{1,80}")
                        || !partition(scope(entry.scope())).equals(row.partner()) || !id(entry.scope(),entry.key()).equals(row.id())
                        || entry.expiresAt()>now) continue;
            } catch(RuntimeException invalid) {
                // Malformed records are preserved for inspection.
                continue;
            }
            if(store.delete("AGENT_MEMORY",row.id(),entry)) deleted++;
        }
        return new Sweep(page.size(),deleted,page.size()-deleted,page.isEmpty()?afterId:page.get(page.size()-1).id(),more);
    }
    @Scheduled(initialDelay=60000,fixedDelay=60000)
    public synchronized void sweep() {
        var result=sweepBatch(sweepCursor,100);
        sweepCursor=result.hasMore()?result.nextCursor():"";
    }
    public List<Entry> retrieve(IntentDecision decision) {
        var scopes=new LinkedHashSet<String>(); scopes.add("GLOBAL");
        var types=new HashSet<IntentType>();
        for(var goal:decision.goals()) {
            types.add(goal.type());
            String partner=goal.slots().path("partnerScope").path("partnerCode").asText("").trim();
            if(!partner.isBlank() && partner.matches("[A-Za-z0-9._-]{1,64}") && PartnerScopeFilter.allows(partner)) scopes.add("PARTNER:"+partner);
        }
        var found=new ArrayList<Entry>();int budget=0;
        for(String scope:scopes) for(var entry:list(scope)) {
            if(entry.intents().stream().noneMatch(types::contains)) continue;
            int bytes=store.encode(entry).getBytes(StandardCharsets.UTF_8).length;
            if(found.size()>=6 || budget+bytes>6000) continue;
            found.add(entry);budget+=bytes;
        }
        return List.copyOf(found);
    }
}
