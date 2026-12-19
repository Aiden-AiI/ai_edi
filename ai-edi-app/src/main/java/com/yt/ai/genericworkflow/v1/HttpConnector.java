package com.yt.ai.genericworkflow.v1;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.yt.ai.domain.genericworkflow.*;
import com.yt.ai.domain.genericworkflow.CanonicalJson;
import com.yt.ai.domain.genericworkflow.WorkflowRepository;
import com.yt.ai.genericworkflow.GenericFileStore;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static com.yt.ai.domain.genericworkflow.WorkflowModel.*;

/** Fixed IP origins avoid DNS rebinding. No redirects, proxy, arbitrary URLs, or expression eval. */
public final class HttpConnector implements NodeHandler,AutoCloseable {
    public enum Semantics { READ_ONLY, IDEMPOTENT_BY_KEY, NON_IDEMPOTENT }
    public record SecretReference(String name,int version) {
        public SecretReference {if(name==null||!name.matches("[A-Z][A-Z0-9_]{0,63}")||version<1)throw new IllegalArgumentException("Invalid secret reference");}
    }
    public interface Secrets { String resolve(SecretReference reference); }
    public interface Audit {
        void record(Context context,JsonNode evidence);
        default Audit bind(Context context) {return this;}
    }
    public record Target(String id,int revision,URI origin,String method,String pathTemplate,Semantics semantics,
                         int connectMs,int readMs,int totalMs,SecretReference secret,Set<String> sensitiveFields,Set<Integer> definiteRejections,boolean localTest) {
        public Target {
            sensitiveFields=Collections.unmodifiableSet(new TreeSet<>(sensitiveFields));
            definiteRejections=Collections.unmodifiableSet(new TreeSet<>(definiteRejections));
            if(definiteRejections.stream().anyMatch(status->status<400||status>=500||status==408))throw new IllegalArgumentException("Invalid definitive rejection contract");
            if(id==null||!id.matches("[A-Za-z0-9_-]{1,64}")||revision<1||origin.getUserInfo()!=null||origin.getFragment()!=null||origin.getQuery()!=null||!(origin.getPath().isEmpty()||origin.getPath().equals("/"))||origin.getPort()<1||origin.getPort()>65535)throw new IllegalArgumentException("Invalid origin");
            // Only registered literal IPv4 addresses are supported in V1. Hostnames/IPv6 fail closed.
            if(origin.getHost()==null||!origin.getHost().matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))throw new IllegalArgumentException("A fixed approved IP is required");
            try {
                InetAddress ip=InetAddress.getByName(origin.getHost());
                if(localTest ? !origin.getHost().equals("127.0.0.1")||!origin.getScheme().equals("http") : !origin.getScheme().equals("https")||ip.isAnyLocalAddress()||ip.isLoopbackAddress()||ip.isLinkLocalAddress()||ip.isSiteLocalAddress()||ip.isMulticastAddress())throw new IllegalArgumentException("Destination policy rejected");
                int first=ip.getAddress()[0]&255,second=ip.getAddress()[1]&255;
                if(!localTest&&(first==0||first==100&&second>=64&&second<=127||first>=224||first==192&&second==0||first==198&&(second==18||second==19)))throw new IllegalArgumentException("Reserved destination");
            }catch(UnknownHostException e){throw new IllegalArgumentException("Invalid fixed IP",e);}
            if(!Set.of("GET","POST","PUT").contains(method)||semantics==null||semantics==Semantics.READ_ONLY&&!method.equals("GET")||method.equals("GET")&&semantics!=Semantics.READ_ONLY)throw new IllegalArgumentException("Invalid operation contract");
            if(connectMs<10||readMs<10||totalMs<connectMs||totalMs<readMs||totalMs>60000)throw new IllegalArgumentException("Invalid execution budgets");
            if(pathTemplate==null||!pathTemplate.startsWith("/")||pathTemplate.contains("//")||pathTemplate.contains("..")||!pathTemplate.matches("/[A-Za-z0-9_/{},-]*")||pathTemplate.contains(","))throw new IllegalArgumentException("Invalid path template");
        }
    }
    private final Map<String,Target> targets;
    private final Secrets secrets;private final Audit audit;private final ObjectMapper json;
    private final ThreadPoolExecutor executor=new ThreadPoolExecutor(2,2,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(8),r->{Thread t=new Thread(r,"gw-v1-http");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    private final ThreadPoolExecutor cleanup=new ThreadPoolExecutor(1,1,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(8),r->{Thread t=new Thread(r,"gw-v1-http-cleanup");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    public HttpConnector(List<Target> targets,Secrets secrets,Audit audit,ObjectMapper json) {
        var registered=new HashMap<String,Target>();for(var t:targets)if(registered.putIfAbsent(t.id()+"/"+t.revision(),t)!=null)throw new IllegalArgumentException("Duplicate connector revision");this.targets=Map.copyOf(registered);this.secrets=secrets;this.audit=audit;this.json=json;
    }
    public String type(){return "HTTP";}
    public String fingerprint(Target t){return GenericFileStore.digest(CanonicalJson.bytes(json,t));}
    private Target target(JsonNode config) {
        var target=targets.get(JsonRules.text(config,"connectorId")+"/"+config.path("connectorRevision").asInt());
        if(target==null||!fingerprint(target).equals(config.path("connectorDigest").asText()))throw new IllegalArgumentException("Unknown or changed connector contract");return target;
    }
    public void validate(Node node) {
        JsonNode config=node.configuration();JsonRules.fields(config,Set.of("connectorId","connectorRevision","connectorDigest","pathParameters","requestMapping","responseMapping"));target(config);
        if(config.has("requestMapping"))MappingEngine.validate(config.get("requestMapping"));if(config.has("responseMapping"))MappingEngine.validate(config.get("responseMapping"));
        if(config.has("pathParameters")) {if(!config.get("pathParameters").isObject())throw new IllegalArgumentException("Path parameters must be pointers");config.get("pathParameters").forEach(MappingEngine::pointer);}
    }
    private String path(Target t,JsonNode config,JsonNode input) {
        String path=t.pathTemplate();var params=config.path("pathParameters");var fields=params.fields();
        while(fields.hasNext()) {var f=fields.next();if(!f.getKey().matches("[A-Za-z0-9_]{1,32}")||!path.contains("{"+f.getKey()+"}"))throw new IllegalArgumentException("Unknown path parameter");var v=input.at(f.getValue().asText());if(!v.isValueNode()||!v.asText().matches("[A-Za-z0-9_-]{1,128}"))throw new IllegalArgumentException("Unsafe path parameter");path=path.replace("{"+f.getKey()+"}",v.asText());}
        if(path.contains("{")||path.contains("}")||!path.matches("/[A-Za-z0-9_/-]*"))throw new IllegalArgumentException("Unresolved path");return path;
    }
    private JsonNode redact(JsonNode value,Set<String> fields,String secret) {
        if(value.isObject()){var out=JsonNodeFactory.instance.objectNode();value.fields().forEachRemaining(f->out.set(secret==null?f.getKey():f.getKey().replace(secret,"[REDACTED]"),fields.stream().anyMatch(k->k.equalsIgnoreCase(f.getKey()))||Set.of("password","secret","authorization","token","access_token","api_key").contains(f.getKey().toLowerCase(Locale.ROOT))?new TextNode("[REDACTED]"):redact(f.getValue(),fields,secret)));return out;}
        if(value.isArray()){var out=JsonNodeFactory.instance.arrayNode();value.forEach(v->out.add(redact(v,fields,secret)));return out;}if(value.isTextual()&&secret!=null)return new TextNode(value.asText().replace(secret,"[REDACTED]"));return value.deepCopy();
    }
    public Result execute(Context context,Node node) {
        long deadline=System.nanoTime();
        validate(node);Target t=target(node.configuration());deadline+=TimeUnit.MILLISECONDS.toNanos(t.totalMs());
        if(!"T".equals(context.revision().definition().usageIndicator()))throw new IllegalArgumentException("V1 admits TEST only");
        Audit boundAudit=audit.bind(context);
        var connection=new AtomicReference<HttpURLConnection>();
        var dispatched=new AtomicBoolean();
        var cancelled=new AtomicBoolean();
        final long expires=deadline;
        Future<Result> future;
        try{future=executor.submit(()->{
            // Secret resolution, mapping and durable pre-dispatch audit consume the same budget.
            JsonNode request=node.configuration().has("requestMapping")?MappingEngine.map(node.configuration().get("requestMapping"),context.input()):context.input();
            byte[] bytes=CanonicalJson.bytes(json,request);
            if(bytes.length>262144)return new Result(Status.FAILED,null,null,"Request exceeds limit");
            String path=path(t,node.configuration(),context.input()),operation=WorkflowRepository.digest(context.executionId()+"/"+context.nodeId());
            String secret=t.secret()==null?null:secrets.resolve(t.secret());
            if(secret!=null&&(secret.isBlank()||secret.length()>4096||secret.contains("\r")||secret.contains("\n")))return new Result(Status.FAILED,null,null,"Invalid secret material");
            if(t.secret()!=null&&secret==null)return new Result(Status.FAILED,null,null,"Secret reference unavailable");
            if(cancelled.get()||Thread.currentThread().isInterrupted()||System.nanoTime()>=expires)return new Result(Status.RETRYABLE,null,null,"Budget expired before dispatch");
            var rawEvidence=json.createObjectNode().put("operationId",operation).put("connectorId",t.id()).put("connectorRevision",t.revision()).put("method",t.method()).put("path",path).put("payloadDigest",GenericFileStore.digest(bytes)).put("semantics",t.semantics().name());rawEvidence.set("request",request);
            JsonNode evidence=redact(rawEvidence,t.sensitiveFields(),secret);
            boundAudit.record(context,evidence); // Durable BEFORE networking; exceptions prevent dispatch.
            if(cancelled.get()||Thread.currentThread().isInterrupted()||System.nanoTime()>=expires)return new Result(Status.RETRYABLE,null,null,"Budget expired before dispatch");
            HttpURLConnection http=(HttpURLConnection)URI.create(t.origin().getScheme()+"://"+t.origin().getHost()+":"+t.origin().getPort()+path).toURL().openConnection(Proxy.NO_PROXY);connection.set(http);
            try{
                http.setConnectTimeout(t.connectMs());http.setReadTimeout(t.readMs());http.setInstanceFollowRedirects(false);http.setRequestMethod(t.method());http.setRequestProperty("Accept","application/json");http.setRequestProperty("Idempotency-Key",operation);
                if(secret!=null)http.setRequestProperty("Authorization","Bearer "+secret);
                if(!t.method().equals("GET")){http.setDoOutput(true);http.setFixedLengthStreamingMode(bytes.length);http.setRequestProperty("Content-Type","application/json");}
                // Cancellation after this check remains uncertain; no automatic retry is permitted.
                if(cancelled.get()||Thread.currentThread().isInterrupted()||System.nanoTime()>=expires)return new Result(Status.RETRYABLE,null,null,"Budget expired before dispatch");
                http.connect();dispatched.set(true);
                if(!t.method().equals("GET"))try(var out=http.getOutputStream()){out.write(bytes);}
                int status=http.getResponseCode();byte[] body;
                try(var stream=status>=400?http.getErrorStream():http.getInputStream()){body=stream==null?new byte[0]:stream.readNBytes(1048577);}
                if(body.length>1048576)return new Result(Status.UNCONFIRMED,null,null,"Response exceeded evidence limit");
                JsonNode response;
                try{response=body.length==0?json.createObjectNode():json.readTree(body);}catch(Exception invalid){response=json.createObjectNode().put("unparsedBodyDigest",GenericFileStore.digest(body));}
                JsonNode redacted=redact(response,t.sensitiveFields(),secret);var captured=(ObjectNode)evidence.deepCopy();captured.put("httpStatus",status);captured.set("response",redacted);boundAudit.record(context,captured);
                Status resultStatus=status==202?Status.WAITING_EXTERNAL:status>=200&&status<300?Status.SUCCESS:t.definiteRejections().contains(status)?Status.FAILED:Status.UNCONFIRMED;
                JsonNode output=node.configuration().has("responseMapping")?MappingEngine.map(node.configuration().get("responseMapping"),redacted):redacted;
                return new Result(resultStatus,output,null,resultStatus==Status.SUCCESS?null:"HTTP response "+status);
            }finally{http.disconnect();}
        });}catch(RejectedExecutionException busy){return new Result(Status.RETRYABLE,null,null,"Connector capacity exhausted before dispatch");}
        try {return future.get(Math.max(1,expires-System.nanoTime()),TimeUnit.NANOSECONDS);}
        catch(InterruptedException interrupted){Thread.currentThread().interrupt();return new Result(Status.UNCONFIRMED,null,null,"Interrupted request; reconcile before retry");}
        catch(TimeoutException timeout){return new Result(Status.UNCONFIRMED,null,null,"Total execution budget exceeded; reconcile before retry");}
        catch(ExecutionException failure){Throwable cause=failure.getCause();boolean refused=cause instanceof ConnectException&&!dispatched.get();return new Result(refused?(t.semantics()==Semantics.NON_IDEMPOTENT?Status.FAILED:Status.RETRYABLE):Status.UNCONFIRMED,null,null,refused?"Connection refused before request":"Request result unavailable; reconcile before retry");}
        finally {cancelled.set(true);boolean unfinished=!future.isDone();future.cancel(true);executor.remove((Runnable)future);HttpURLConnection http=connection.get();if(unfinished&&http!=null)try{cleanup.execute(http::disconnect);}catch(RejectedExecutionException saturated){/* Worker also closes in finally; outcome remains unconfirmed. */}}
    }
    public void close(){com.yt.ai.config.GracefulExecutors.shutdown(executor, "http-connector-exec", 10);com.yt.ai.config.GracefulExecutors.shutdown(cleanup, "http-connector-cleanup", 3);}
}
