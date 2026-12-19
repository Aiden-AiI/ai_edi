package com.yt.ai.as2;

import com.fasterxml.jackson.databind.*;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Explicitly configured Streamable HTTP connections; credentials never enter model context. */
@Service
public class ExternalMcpService {
    public record Config(String id,int revision,String name,boolean enabled,String url,String protocolVersion,String authType,String secret,List<String> allowedTools) {}
    public record View(String id,int revision,String name,boolean enabled,String url,String protocolVersion,String authType,boolean secretConfigured,List<String> allowedTools) {}
    public record Tool(String name,String description,JsonNode inputSchema,boolean readOnly,boolean allowed) {}
    public record Catalog(String serverId,List<Tool> tools,String discoveredAt) {}
    private final AiEvidenceRepository store;
    private final AiSecretVault vault;
    private final ObjectMapper json;
    private final HttpClient client;
    private final McpToolAuthorization authorization;
    private final Semaphore slots=new Semaphore(2);
    @Value("${edi.security.mcp.allow-query-auth:false}")
    private boolean allowQueryAuth = false;

    void setAllowQueryAuth(boolean allowQueryAuth) {
        this.allowQueryAuth = allowQueryAuth;
    }
    @Autowired
    public ExternalMcpService(AiEvidenceRepository store,AiSecretVault vault,ObjectMapper json,McpToolAuthorization authorization) {
        this(store,vault,json,HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build(),authorization);
    }
    public ExternalMcpService(AiEvidenceRepository store,AiSecretVault vault,ObjectMapper json) { this(store,vault,json,new McpToolAuthorization()); }
    ExternalMcpService(AiEvidenceRepository store,AiSecretVault vault,ObjectMapper json,HttpClient client) { this(store,vault,json,client,new McpToolAuthorization()); }
    ExternalMcpService(AiEvidenceRepository store,AiSecretVault vault,ObjectMapper json,HttpClient client,McpToolAuthorization authorization) { this.store=store;this.vault=vault;this.json=json;this.client=client;this.authorization=authorization; }
    public List<View> list() { return store.list("MCP_SERVER",null,Config.class).stream().map(this::view).toList(); }
    private static String catalogKey(String id) { return "catalog:"+id; }
    private View view(Config c) { return new View(c.id(),c.revision(),c.name(),c.enabled(),c.url(),c.protocolVersion(),c.authType(),!c.secret().isBlank(),c.allowedTools()); }
    private Config get(String id) { var c=store.get("MCP_SERVER",id,Config.class); if(c==null) throw new IllegalArgumentException("MCP服务不存在");return c; }
    public synchronized View save(Config c) {
        validate(c, allowQueryAuth);
        return store.admissionTransaction(()-> {
            store.lockMcpConfigGlobal();
            var old=store.get("MCP_SERVER",c.id(),Config.class);
            if(old==null && list().size()>=8) throw new IllegalArgumentException("最多配置8个外部MCP服务");
            if(c.revision()!=(old==null ? 0 : old.revision())) throw new IllegalStateException("MCP服务配置已变化，请刷新");
            boolean same=old!=null && old.url().equals(c.url()) && old.authType().equals(c.authType());
            String key=c.secret()==null || c.secret().isBlank() ? same ? old.secret() : "" : vault.seal(c.secret());
            if(!c.authType().equals("NONE") && key.isBlank()) throw new IllegalArgumentException("此认证方式需要凭据");
            var catalog=same ? store.get("MCP_CATALOG",catalogKey(c.id()),Catalog.class) : null;
            for(String name:c.allowedTools()) if(catalog==null || catalog.tools().stream().noneMatch(t->t.name().equals(name) && authorization.configured(c,name))) throw new IllegalArgumentException("请先读取工具清单并由部署管理员配置可信工具授权");
            var next=new Config(c.id(),c.revision()+1,c.name().strip(),c.enabled(),c.url().strip(),c.protocolVersion(),c.authType(),key,List.copyOf(c.allowedTools()));
            boolean written=old==null ? store.createIfAbsent("MCP_SERVER",c.id(),"",next)
                    : store.replace("MCP_SERVER",c.id(),old,next);
            if(!written) throw new IllegalStateException("MCP服务配置已并发变化，请刷新");
            if(!same) store.put("MCP_CATALOG",catalogKey(c.id()),"",new Catalog(c.id(),List.of(),""));
            return view(next);
        });
    }
    static void validate(Config c) {
        validate(c, false);
    }

    static void validate(Config c, boolean allowQueryAuth) {
        if(c==null || c.id()==null || !c.id().matches("[a-zA-Z0-9_-]{1,40}") || c.name()==null || c.name().isBlank() || c.name().length()>80) throw new IllegalArgumentException("MCP标识和名称无效");
        URI u;
        try { u=URI.create(c.url()); } catch(Exception e) { throw new IllegalArgumentException("MCP地址无效"); }
        boolean local=Set.of("127.0.0.1","localhost","[::1]").contains(Objects.toString(u.getHost(),""));
        if(u.getHost()==null || u.getUserInfo()!=null || u.getQuery()!=null || u.getFragment()!=null || !("https".equals(u.getScheme()) || local && "http".equals(u.getScheme()))) throw new IllegalArgumentException("MCP完整端点须为HTTPS，HTTP仅限本机；凭据请单独填写");
        com.yt.ai.domain.security.OutboundUrlGuard.validateAtSave(c.url(), local);
        if(c.protocolVersion()==null || !Set.of("2024-11-05","2025-03-26","2025-06-18","2025-11-25").contains(c.protocolVersion()) || !Set.of("NONE","BEARER","GATEWAY_QUERY").contains(c.authType())) throw new IllegalArgumentException("MCP协议或认证方式无效");
        if ("GATEWAY_QUERY".equals(c.authType()) && !allowQueryAuth) {
            throw new IllegalArgumentException("已禁用 URL 查询参数传递 MCP 凭据（GATEWAY_QUERY），请改用 BEARER 请求头认证");
        }
        if(c.secret()!=null && (c.secret().length()>4096 || c.secret().chars().anyMatch(x->x<32))) throw new IllegalArgumentException("MCP凭据无效");
        if(c.allowedTools()==null || c.allowedTools().size()>30 || c.allowedTools().stream().anyMatch(n->n==null || !n.matches("[a-zA-Z0-9_.:/-]{1,128}"))) throw new IllegalArgumentException("MCP工具白名单无效，最多30项");
    }
    public Catalog catalog(String id) { var c=get(id);var value=store.get("MCP_CATALOG",catalogKey(id),Catalog.class);return value==null ? new Catalog(id,List.of(),"") : new Catalog(id,value.tools().stream().map(t->new Tool(t.name(),t.description(),t.inputSchema(),t.readOnly(),c.enabled() && c.allowedTools().contains(t.name()) && authorization.allows(c,t,McpToolAuthorization.AccessMode.READ_ONLY))).toList(),value.discoveredAt()); }
    public Catalog discover(String id) throws Exception {
        Config c=get(id); long deadline=System.nanoTime()+30000000000L;
        return withSession(c,deadline,s->{
            var tools=new ArrayList<Tool>(); String cursor="";var cursors=new HashSet<String>();int pages=0;var names=new HashSet<String>();
            do {
                if(++pages>20 || System.nanoTime()>=deadline) throw new IllegalStateException("MCP工具分页超过读取预算");
                JsonNode body=rpc(c,s,"tools/list",cursor.isBlank() ? Map.of() : Map.of("cursor",cursor),2,deadline).body();
                for(var n:body.path("result").path("tools")) {
                    String name=n.path("name").asText();
                    if(!name.matches("[a-zA-Z0-9_.:/-]{1,128}") || !n.path("inputSchema").isObject()) continue;
                    if(n.path("inputSchema").toString().length()>16000) continue;
                    boolean readOnly=readOnlyTool(c.url(),name,n.path("annotations"));
                    if(!names.add(name)) throw new IllegalStateException("MCP工具名称重复");
                    tools.add(new Tool(name,AgentRuntimeService.clean(n.path("description").asText(name)),n.path("inputSchema"),readOnly,c.enabled() && c.allowedTools().contains(name) && authorization.allows(c,new Tool(name,"",n.path("inputSchema"),readOnly,false),McpToolAuthorization.AccessMode.READ_ONLY)));
                    if(tools.size()>100) throw new IllegalArgumentException("MCP工具清单过大，最多读取100项");
                }
                cursor=body.path("result").path("nextCursor").asText();
                if(!cursor.isBlank() && !cursors.add(cursor)) throw new IllegalStateException("MCP工具分页游标重复");
            } while(!cursor.isBlank());
            var result=new Catalog(id,List.copyOf(tools),Instant.now().toString());
            synchronized(this) {
                store.admissionTransaction(()-> {
                    store.lockMcpConfigGlobal();
                    if(get(id).revision()!=c.revision()) throw new IllegalStateException("连接已变化，请重新读取工具");
                    store.put("MCP_CATALOG",catalogKey(id),"",result);
                    return null;
                });
            }
            return result;
        });
    }
    public List<AgentRuntimeService.Tool> agentTools() {
        var tools=new ArrayList<AgentRuntimeService.Tool>();
        for(var c:store.list("MCP_SERVER",null,Config.class)) if(c.enabled()) for(var t:catalog(c.id()).tools()) if(t.allowed())
            tools.add(new AgentRuntimeService.Tool("mcp__"+c.id()+"__"+t.name(),c.name()+" · "+t.description(),t.inputSchema(),"MCP:"+c.id()));
        return List.copyOf(tools);
    }
    public AgentRuntimeService.Result call(String qualified,JsonNode args,long deadline) throws Exception {
        return call(qualified,args,deadline,McpToolAuthorization.AccessMode.READ_ONLY);
    }
    // No agent or HTTP controller accepts this mode from model/user tool arguments.
    AgentRuntimeService.Result call(String qualified,JsonNode args,long deadline,McpToolAuthorization.AccessMode mode) throws Exception {
        for(var c:store.list("MCP_SERVER",null,Config.class)) if(c.enabled()) for(var t:catalog(c.id()).tools()) if(("mcp__"+c.id()+"__"+t.name()).equals(qualified) && c.allowedTools().contains(t.name()) && authorization.allows(c,t,mode)) {
            AgentToolSchema.validate(t.inputSchema(),args);
            return withSession(c,deadline,s->cited(unwrap(rpc(c,s,"tools/call",Map.of("name",t.name(),"arguments",args),3,deadline,()->{
                var current=get(c.id());
                var selected=catalog(c.id()).tools().stream().filter(tool->tool.name().equals(t.name())).findFirst().orElse(null);
                if (current.revision()!=c.revision() || !current.enabled() || !current.allowedTools().contains(t.name())
                        || selected==null || !authorization.allows(current,selected,mode))
                    throw new IllegalArgumentException("MCP授权配置已变化，请重试");
            }).body(),json)));
        }
        throw new IllegalArgumentException("MCP工具未开放或连接已停用");
    }
    /** Tavily's hosted search and extract are read-only even when the server omits readOnlyHint. */
    static boolean readOnlyTool(String url, String name, JsonNode annotations) {
        if (annotations.path("readOnlyHint").isBoolean() && annotations.path("readOnlyHint").booleanValue()) return true;
        String host;
        try { host = URI.create(Objects.toString(url, "")).getHost(); }
        catch (RuntimeException e) { return false; }
        if (host == null || !host.equalsIgnoreCase("mcp.tavily.com")) return false;
        String tool = Objects.toString(name, "").toLowerCase(Locale.ROOT);
        return (tool.contains("search") || tool.contains("extract")) && !tool.contains("crawl") && !tool.contains("map");
    }
    private static AgentRuntimeService.Result cited(String text) {
        return new AgentRuntimeService.Result(text, "", McpCitations.from(text), false);
    }
    private record Session(String id,String version) {}
    private record Reply(JsonNode body,String session) {}
    @FunctionalInterface private interface Request<T> { T run(Session s) throws Exception; }
    private <T> T withSession(Config c,long deadline,Request<T> request) throws Exception {
        if(!slots.tryAcquire()) throw new IllegalStateException("MCP工具并发已满");Session s=new Session("",c.protocolVersion());
        try {
            Reply init=rpc(c,s,"initialize",Map.of("protocolVersion",c.protocolVersion(),"capabilities",Map.of(),"clientInfo",Map.of("name","edi-agent","version","2.0")),1,deadline);
            String version=init.body().path("result").path("protocolVersion").asText(c.protocolVersion());
            if(!Set.of("2024-11-05","2025-03-26","2025-06-18","2025-11-25").contains(version)) throw new IllegalStateException("MCP协商了不支持的协议版本");
            s=new Session(init.session(),version);
            rpc(c,s,"notifications/initialized",Map.of(),0,deadline);return request.run(s);
        } finally {
            if(!s.id().isBlank()) try { client.sendAsync(builder(c,s,2000).DELETE().build(),HttpResponse.BodyHandlers.discarding()); } catch(Exception ignored) {}
            slots.release();
        }
    }
    private HttpRequest.Builder builder(Config c,Session s,int timeout) {
        String baseEndpoint=endpoint(c.url());
        if ("GATEWAY_QUERY".equals(c.authType()) && !allowQueryAuth) {
            throw new IllegalArgumentException("已禁用 URL 查询参数传递 MCP 凭据（GATEWAY_QUERY），请改用 BEARER 请求头认证");
        }
        URI targetUri = URI.create(baseEndpoint);
        com.yt.ai.domain.security.OutboundUrlGuard.validateBeforeConnect(targetUri, true);
        String url=baseEndpoint;
        String key=c.secret().isBlank() ? "" : vault.open(c.secret());
        if(c.authType().equals("GATEWAY_QUERY")) url+="?api_key="+URLEncoder.encode(key,StandardCharsets.UTF_8);
        var builder=HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMillis(timeout)).header("Accept","application/json, text/event-stream").header("MCP-Protocol-Version",s.version());
        if(c.authType().equals("BEARER")) builder.header("Authorization","Bearer "+key);
        if(!s.id().isBlank()) builder.header("Mcp-Session-Id",s.id());return builder;
    }
    static String endpoint(String configured) {
        return configured.equals("https://mcp.tavily.com/mcp") ? "https://mcp.tavily.com/mcp/" : configured;
    }
    private Reply rpc(Config c,Session s,String method,Object params,long id,long deadline) throws Exception {
        return rpc(c,s,method,params,id,deadline,null);
    }
    private Reply rpc(Config c,Session s,String method,Object params,long id,long deadline,Runnable dispatchAuthorization) throws Exception {
        if(Thread.currentThread().isInterrupted()) throw new InterruptedException();
        int timeout=Math.min(15000,AgentRuntimeService.remaining(deadline));
        var payload=new LinkedHashMap<String,Object>();payload.put("jsonrpc","2.0");payload.put("method",method);payload.put("params",params);if(id>0) payload.put("id",id);
        var request=builder(c,s,timeout).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(payload))).build();
        HttpResponse.BodyHandler<byte[]> handler=info->info.headers().firstValue("Content-Type").orElse("").contains("text/event-stream") ? new SseBody(json,id) : new OpenObserveLogService.LimitedBody(1048576,"MCP响应超过1MiB");
        CompletableFuture<HttpResponse<byte[]>> future;
        if (dispatchAuthorization==null) future=client.sendAsync(request,handler);
        else synchronized(this) {
            dispatchAuthorization.run();
            future=client.sendAsync(request,handler);
        }
        HttpResponse<byte[]> response;
        try { response=future.get(timeout,TimeUnit.MILLISECONDS); }
        catch(InterruptedException e) { future.cancel(true);Thread.currentThread().interrupt();throw e; }
        catch(TimeoutException e) { future.cancel(true);throw new IllegalStateException("MCP连接超时",e); }
        catch(ExecutionException e) {
            future.cancel(true);
            Throwable cause=e.getCause()==null ? e : e.getCause();
            throw new IllegalStateException("MCP连接失败（"+cause.getClass().getSimpleName()+"）",cause);
        }
        if(response.statusCode()<200 || response.statusCode()>=300) throw new IllegalStateException("MCP HTTP "+response.statusCode()+"，请检查端点与凭据");
        JsonNode body=response.body().length==0 ? json.createObjectNode() : response.headers().firstValue("Content-Type").orElse("").contains("text/event-stream") ? sseReply(new String(response.body(),StandardCharsets.UTF_8),json,id) : json.readTree(response.body());
        if(id>0 && (body==null || body.path("id").asLong(-1)!=id || (!body.has("result")&&!body.has("error")))) throw new IllegalStateException("MCP未返回匹配的JSON-RPC响应");
        if(body.has("error")) throw new IllegalStateException("MCP请求被拒绝，请检查协议、工具和参数");
        return new Reply(body,response.headers().firstValue("Mcp-Session-Id").orElse(s.id()));
    }
    static String unwrap(JsonNode body,ObjectMapper json) throws Exception {
        JsonNode r=body.path("result");
        if(r.path("isError").asBoolean()) throw new IllegalStateException("MCP工具返回执行错误");
        if(r.has("structuredContent")) return json.writeValueAsString(r.get("structuredContent"));
        var parts=new ArrayList<String>();for(var block:r.path("content")) if(block.path("type").asText().equals("text")) parts.add(block.path("text").asText());
        if(parts.isEmpty()) throw new IllegalStateException("MCP工具未返回文本或结构化结果");return String.join("\n",parts);
    }
    static JsonNode sseReply(String text,ObjectMapper json,long id) throws Exception {
        for(String event:text.replace("\r\n","\n").split("\n\n")) {
            var lines=new ArrayList<String>();for(String line:event.split("\n")) if(line.startsWith("data:")) lines.add(line.substring(5).stripLeading());
            if(lines.isEmpty()) continue;JsonNode n=json.readTree(String.join("\n",lines));
            if(n!=null && n.path("id").asLong(-1)==id && (n.has("result")||n.has("error"))) return n;
        }
        return null;
    }
    /** Completes as soon as the matching SSE response arrives, even if the server keeps the stream open. */
    static class SseBody implements HttpResponse.BodySubscriber<byte[]> {
        final ObjectMapper json;final long id;final ByteArrayOutputStream body=new ByteArrayOutputStream();final CompletableFuture<byte[]> result=new CompletableFuture<>();Flow.Subscription subscription;
        SseBody(ObjectMapper json,long id) { this.json=json;this.id=id; }
        public CompletionStage<byte[]> getBody() { return result; }
        public void onSubscribe(Flow.Subscription s) { subscription=s;s.request(1); }
        public void onNext(List<ByteBuffer> buffers) {
            try {
                for(var b:buffers) { if(b.remaining()>1048576-body.size()) throw new IllegalStateException("MCP响应超过1MiB");byte[] data=new byte[b.remaining()];b.get(data);body.writeBytes(data); }
                String raw=body.toString(StandardCharsets.UTF_8);String normalized=raw.replace("\r\n","\n");int boundary=normalized.lastIndexOf("\n\n");
                if(boundary>=0 && sseReply(normalized.substring(0,boundary+2),json,id)!=null) { result.complete(body.toByteArray());subscription.cancel();return; }
                subscription.request(1);
            } catch(Exception e) { subscription.cancel();result.completeExceptionally(e); }
        }
        public void onError(Throwable e) { result.completeExceptionally(e); }
        public void onComplete() { result.complete(body.toByteArray()); }
    }
}
