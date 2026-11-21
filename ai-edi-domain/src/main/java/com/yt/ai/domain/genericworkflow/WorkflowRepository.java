package com.yt.ai.domain.genericworkflow;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;
import static com.yt.ai.domain.genericworkflow.WorkflowModel.*;

/** Database-independent state port. No leases or multi-instance ownership protocol in V1. */
public interface WorkflowRepository extends SchemaRegistry {
    record Execution(String id,String workflow,int revision,String inputDigest,JsonNode trigger,Status state,long version) {}
    record Attempt(String execution,String node,int number,String operationId,Status state,boolean effectful,JsonNode input,Result result,JsonNode evidence) {}
    static String workflowKey(String partner,String code){if(partner==null||code==null||!partner.matches("[A-Za-z0-9_-]{1,32}")||!code.matches("[A-Za-z0-9_-]{1,32}"))throw new IllegalArgumentException("Invalid workflow identity");return partner+"/"+code;}
    static String digest(String value){return CanonicalJson.digest(value.getBytes(StandardCharsets.UTF_8));}
    <T> T transaction(Supplier<T> work);
    int save(String key,int expected,Definition definition);
    Revision publish(String key,int expected);
    void disable(String key);
    Revision revision(String key,int revision);
    long nextControl();
    List<Execution> history(String key);
    Execution reserve(String key,int revision,String idem,String inputDigest,JsonNode trigger);
    Execution find(String id);
    List<Execution> recoverable();
    boolean transition(String id,long version,Status expected,Status next);
    Attempt start(String id,String node,boolean effectful,JsonNode input);
    void finish(Attempt attempt,Result result,JsonNode evidence);
    List<Attempt> attempts(String id);
    void evidence(Attempt attempt,JsonNode reference);
    List<JsonNode> audit(String id);
    void interrupted(Attempt attempt,Status next);
    void reconcile(String id,String node,Result result,JsonNode evidence,String note);
    void artifact(JsonNode ref);
    void register(String id,int revision,JsonNode document);
}
