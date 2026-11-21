package com.yt.ai.genericworkflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.yt.ai.domain.genericworkflow.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import static com.yt.ai.domain.genericworkflow.WorkflowModel.*;

/** Serial TEST lifecycle. Every execution starts with an immutable published revision and a durable reservation. */
public final class GenericWorkflowService {
    private final GenericFileStore store;private final WorkflowEngine engine;private final ObjectMapper json;
    public GenericWorkflowService(GenericFileStore store,WorkflowEngine engine,ObjectMapper json){this.store=store;this.engine=engine;this.json=json;}
    private String key(String partner,String code){return GenericFileStore.digest((GenericFileStore.safe(partner)+"/"+GenericFileStore.safe(code)).getBytes(StandardCharsets.UTF_8));}
    public synchronized JsonNode get(String partner,String code){return store.load("drafts",key(partner,code));}
    public synchronized JsonNode save(String partner,String code,int expected,Definition definition) {
        if(!partner.equals(definition.partnerId())||!code.equals(definition.code()))throw new IllegalArgumentException("Workflow identity mismatch");
        // Reject invalid/unknown configuration before persisting or returning it to the designer.
        engine.validate(definition);
        if(definition.nodes().size()>32||definition.edges().size()>64)throw new IllegalArgumentException("Draft exceeds size limit");
        var previous=get(partner,code);int version=previous==null?0:previous.path("revision").asInt();if(expected!=version)throw conflict("Draft changed");
        var draft=json.createObjectNode().put("revision",version+1).put("status","DRAFT").put("enabled",previous!=null&&previous.path("enabled").asBoolean()).put("publishedRevision",previous==null?0:previous.path("publishedRevision").asInt());draft.set("definition",json.valueToTree(definition));store.write("drafts",key(partner,code),draft);return draft.deepCopy();
    }
    public synchronized JsonNode validate(String partner,String code,int expected) {
        var draft=requireDraft(partner,code,expected);engine.validate(definition(draft.get("definition")));draft.put("status","VALIDATED");store.write("drafts",key(partner,code),draft);return draft.deepCopy();
    }
    public synchronized JsonNode publish(String partner,String code,int expected) {
        var draft=requireDraft(partner,code,expected);var def=definition(draft.get("definition"));engine.validate(def);
        String revisionKey=key(partner,code)+"-"+expected;var existing=store.load("revisions",revisionKey);var revision=json.valueToTree(new Revision(expected,def));if(existing!=null&&!existing.equals(revision))throw conflict("Published revision is immutable");
        if(existing==null)store.write("revisions",revisionKey,revision);draft.put("status","PUBLISHED").put("enabled",true).put("publishedRevision",expected);store.write("drafts",key(partner,code),draft);return draft.deepCopy();
    }
    public synchronized JsonNode disable(String partner,String code,int expected){var draft=requireDraft(partner,code,expected);draft.put("status","DISABLED").put("enabled",false);store.write("drafts",key(partner,code),draft);return draft.deepCopy();}
    private ObjectNode requireDraft(String partner,String code,int expected){var draft=get(partner,code);if(draft==null||expected<1||draft.path("revision").asInt()!=expected)throw conflict("Draft changed or missing");return (ObjectNode)draft;}
    public synchronized JsonNode run(String partner,String code,int publishedRevision,String idempotencyKey,JsonNode payload) {
        if(idempotencyKey==null||!idempotencyKey.matches("[A-Za-z0-9_-]{1,128}"))throw new IllegalArgumentException("Idempotency key required");
        var draft=get(partner,code);if(draft==null||!draft.path("enabled").asBoolean()||draft.path("publishedRevision").asInt()!=publishedRevision||publishedRevision<1)throw conflict("Published version changed, missing or disabled");
        var pinned=store.load("revisions",key(partner,code)+"-"+publishedRevision);if(pinned==null)throw conflict("Published revision missing");Revision revision=json.convertValue(pinned,Revision.class);
        if(payload==null)throw new IllegalArgumentException("Trigger payload required");byte[] content=bytes(payload);if(content.length>256*1024)throw new IllegalArgumentException("Trigger payload exceeds 256 KiB");
        String executionId=GenericFileStore.digest((key(partner,code)+"/"+publishedRevision+"/"+idempotencyKey).getBytes(StandardCharsets.UTF_8));String inputDigest=GenericFileStore.digest(content);
        var existing=store.load("executions",executionId);if(existing!=null){if(!inputDigest.equals(existing.path("inputDigest").asText()))throw conflict("Idempotency key reused with different input");return existing;}
        var execution=json.createObjectNode().put("executionId",executionId).put("partner",partner).put("workflow",code).put("revision",publishedRevision).put("status","RUNNING").put("inputDigest",inputDigest).put("startedAt",Instant.now().toString());execution.set("trigger",store.put(content,"application/json"));execution.set("nodes",json.createObjectNode());store.write("executions",executionId,execution);
        try {
            var run=engine.run(executionId,revision,payload,(node,result)->{
                var nodes=(ObjectNode)execution.get("nodes");var evidence=(ObjectNode)nodes.get(node.id());if(evidence==null){evidence=json.createObjectNode().put("nodeId",node.id()).put("type",node.type()).put("attempt",result.status()==Status.SKIPPED?0:1);nodes.set(node.id(),evidence);}
                evidence.put("status",result.status().name());if(result.status()==Status.RUNNING){evidence.put("startedAt",Instant.now().toString());evidence.set("input",store.put(bytes(result.output()),"application/json"));}
                else {evidence.put("endedAt",Instant.now().toString());if(result.output()!=null)evidence.set("output",store.put(bytes(result.output()),"application/json"));if(result.branch()!=null)evidence.put("branch",result.branch());if(result.error()!=null)evidence.put("error",result.error());}
                store.write("executions",executionId,execution);
            });execution.put("status",run.status().name());
        } catch(RuntimeException failure){execution.put("status","UNCONFIRMED").put("error","Execution interrupted; inspect persisted node evidence; no automatic retry");}
        execution.put("endedAt",Instant.now().toString());store.write("executions",executionId,execution);return execution.deepCopy();
    }
    public synchronized JsonNode execution(String partner,String code,String id){var record=store.load("executions",id);if(record==null||!partner.equals(record.path("partner").asText())||!code.equals(record.path("workflow").asText()))throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Execution not found");return record;}
    public synchronized List<JsonNode> history(String partner,String code){return store.list("executions").stream().filter(e->partner.equals(e.path("partner").asText())&&code.equals(e.path("workflow").asText())).sorted(Comparator.comparing((JsonNode e)->e.path("startedAt").asText()).reversed()).limit(100).toList();}
    public synchronized JsonNode artifact(String partner,String code,String executionId,String artifactId) {
        var record=execution(partner,code,executionId);
        if(!references(record,artifactId))throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Artifact not in execution");
        byte[] content=store.read(json.createObjectNode().put("artifactId",artifactId));
        try{return json.readTree(content);}catch(IOException notJson){return json.createObjectNode().put("content",new String(content,StandardCharsets.US_ASCII));}
    }
    private boolean references(JsonNode node,String id){if(node.isObject()&&id.equals(node.path("artifactId").asText()))return true;for(var child:node)if(references(child,id))return true;
        // An evidence output can itself contain an X12 artifact reference.
        if(node.isObject()&&node.path("artifactId").asText().matches("[a-f0-9]{64}")&&"application/json".equals(node.path("mediaType").asText()))try{return references(json.readTree(store.read(node)),id);}catch(IOException error){throw new UncheckedIOException(error);}return false;
    }
    private byte[] bytes(JsonNode value){try{return json.writeValueAsBytes(value);}catch(IOException e){throw new UncheckedIOException(e);}}
    private Definition definition(JsonNode value){return json.convertValue(value,Definition.class);}
    private ResponseStatusException conflict(String detail){return new ResponseStatusException(HttpStatus.CONFLICT,detail);}
}
