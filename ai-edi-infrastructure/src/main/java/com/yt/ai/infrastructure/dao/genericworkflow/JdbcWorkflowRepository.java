package com.yt.ai.infrastructure.dao.genericworkflow;

import com.fasterxml.jackson.databind.*;
import com.yt.ai.domain.genericworkflow.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static com.yt.ai.domain.genericworkflow.WorkflowModel.*;

/** Authoritative JDBC state; a dedicated schema and one artifact-root owner are required. */
public final class JdbcWorkflowRepository implements WorkflowRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    public JdbcWorkflowRepository(DataSource source,ObjectMapper json) {
        jdbc=new JdbcTemplate(source); transactions=new TransactionTemplate(new DataSourceTransactionManager(source)); this.json=json;
    }
    public <T> T transaction(Supplier<T> work) { return transactions.execute(s -> work.get()); }
    public static String workflowKey(String partner,String code) {
        if(partner==null||code==null||!partner.matches("[A-Za-z0-9_-]{1,32}")||!code.matches("[A-Za-z0-9_-]{1,32}"))throw new IllegalArgumentException("Invalid identity");
        return partner+"/"+code;
    }
    public static String digest(String value) {return CanonicalJson.digest(value.getBytes(StandardCharsets.UTF_8));}
    private String encode(Object value) {try{return new String(CanonicalJson.bytes(json,value),StandardCharsets.UTF_8);}catch(Exception e){throw new IllegalArgumentException("Cannot encode state",e);}}
    private JsonNode decode(String value) {try{return value==null?null:json.readTree(value);}catch(Exception e){throw new IllegalStateException("Invalid persisted state",e);}}
    /** Deployment/test migration only. MySQL DDL commits implicitly, so this is NOT transactional. */
    public void initialize() {
        String version=jdbc.queryForObject("SELECT VERSION()",String.class);
        if(version==null||!version.matches("8\\.0\\.32(?:[-+].*)?"))throw new IllegalStateException("Requires native MySQL 8.0.32");
        try(var in=getClass().getResourceAsStream("/generic-workflow/v1.sql")) {
            if(in==null)throw new IllegalStateException("Missing V1 migration");
            String sql=new String(in.readAllBytes(),StandardCharsets.UTF_8).replaceAll("(?m)^--.*$","");
            for(String statement:sql.split(";"))if(!statement.isBlank())jdbc.execute(statement);
            for(String table:List.of("gw_v1_revision","gw_v1_schema"))for(String action:List.of("UPDATE","DELETE")) {
                String name=table+"_deny_"+action.toLowerCase(Locale.ROOT);
                Integer count=jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND trigger_name=?",Integer.class,name);
                if(count==0)jdbc.execute("CREATE TRIGGER "+name+" BEFORE "+action+" ON "+table+" FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Frozen revision is immutable'");
            }
        }catch(IOException e){throw new UncheckedIOException(e);}
    }
    public int save(String key,int expected,Definition definition) {
        if(!workflowKey(definition.partnerId(),definition.code()).equals(key))throw new IllegalArgumentException("Identity mismatch");
        String document=encode(definition);
        if(expected==0){jdbc.update("INSERT INTO gw_v1_definition(workflow_key,draft_version,draft_json) VALUES (?,1,?)",key,document);return 1;}
        if(jdbc.update("UPDATE gw_v1_definition SET draft_version=draft_version+1,draft_json=? WHERE workflow_key=? AND draft_version=?",document,key,expected)!=1)throw new IllegalStateException("Draft CAS conflict");
        return expected+1;
    }
    public Revision publish(String key,int expected) {
        return transaction(()->{
            var rows=jdbc.queryForList("SELECT draft_json,draft_version FROM gw_v1_definition WHERE workflow_key=? FOR UPDATE",key);
            if(rows.size()!=1||((Number)rows.get(0).get("draft_version")).intValue()!=expected)throw new IllegalStateException("Publish CAS conflict");
            Definition definition=json.convertValue(decode(rows.get(0).get("draft_json").toString()),Definition.class);
            String document=encode(definition); String hash=digest(document);
            var previous=jdbc.queryForList("SELECT digest FROM gw_v1_revision WHERE workflow_key=? AND revision=?",key,expected);
            if(previous.isEmpty())jdbc.update("INSERT INTO gw_v1_revision VALUES (?,?,?,?)",key,expected,document,hash);
            else if(!hash.equals(previous.get(0).get("digest")))throw new IllegalStateException("Frozen revision differs");
            jdbc.update("UPDATE gw_v1_definition SET published_version=?,enabled=TRUE WHERE workflow_key=?",expected,key);
            return new Revision(expected,definition);
        });
    }
    public long nextControl(){return transaction(()->{long next=jdbc.queryForObject("SELECT next_value FROM gw_v1_counter WHERE counter_id='test-x12' FOR UPDATE",Long.class);if(next>999999999)throw new IllegalStateException("Control range exhausted");jdbc.update("UPDATE gw_v1_counter SET next_value=next_value+1 WHERE counter_id='test-x12'");return next;});}
    public List<Execution> history(String key){return jdbc.query("SELECT execution_id FROM gw_v1_execution WHERE workflow_key=? ORDER BY created_at DESC,execution_id DESC LIMIT 100",(r,n)->r.getString(1),key).stream().map(this::find).toList();}
    public void disable(String key){jdbc.update("UPDATE gw_v1_definition SET enabled=FALSE WHERE workflow_key=?",key);}
    public Revision revision(String key,int revision){return jdbc.queryForObject("SELECT definition_json,digest FROM gw_v1_revision WHERE workflow_key=? AND revision=?",(r,n)->{
        Definition d=json.convertValue(decode(r.getString(1)),Definition.class);
        if(!digest(encode(d)).equals(r.getString(2)))throw new IllegalStateException("Revision integrity failure");return new Revision(revision,d);
    },key,revision);}
    public Execution reserve(String key,int revision,String idem,String inputDigest,JsonNode trigger) {
        if(idem==null||!idem.matches("[A-Za-z0-9_-]{1,128}"))throw new IllegalArgumentException("Invalid idempotency key");
        String hash=digest(idem),id=digest(key+"/"+revision+"/"+hash);
        // Replays may inspect a stopped workflow. New reservations require enabled pinned publication.
        var previous=find(id);if(previous!=null){if(!previous.inputDigest().equals(inputDigest))throw new IllegalStateException("Idempotency payload conflict");return previous;}
        try { transaction(()->{
            var row=jdbc.queryForList("SELECT published_version,enabled FROM gw_v1_definition WHERE workflow_key=? FOR UPDATE",key);
            if(row.size()!=1||!Boolean.TRUE.equals(row.get(0).get("enabled"))||((Number)row.get(0).get("published_version")).intValue()!=revision)throw new IllegalStateException("Publication disabled or changed");
            jdbc.update("INSERT INTO gw_v1_execution(execution_id,workflow_key,revision,idempotency_digest,input_digest,trigger_ref,state) VALUES (?,?,?,?,?,?,'RUNNING')",id,key,revision,hash,inputDigest,encode(trigger));return null;
        });}catch(DuplicateKeyException conflict){var winner=find(id);if(winner==null||!winner.inputDigest().equals(inputDigest))throw conflict;}
        var result=find(id);if(!result.inputDigest().equals(inputDigest))throw new IllegalStateException("Idempotency payload conflict");return result;
    }
    public Execution find(String id){var rows=jdbc.query("SELECT * FROM gw_v1_execution WHERE execution_id=?",(r,n)->new Execution(r.getString("execution_id"),r.getString("workflow_key"),r.getInt("revision"),r.getString("input_digest"),decode(r.getString("trigger_ref")),Status.valueOf(r.getString("state")),r.getLong("version")),id);return rows.isEmpty()?null:rows.get(0);}
    public List<Execution> recoverable(){return jdbc.query("SELECT execution_id FROM gw_v1_execution WHERE state IN ('RUNNING','RETRYABLE') ORDER BY created_at,execution_id LIMIT 1000",(r,n)->r.getString(1)).stream().map(this::find).toList();}
    public boolean transition(String id,long version,Status expected,Status next){return jdbc.update("UPDATE gw_v1_execution SET state=?,version=version+1 WHERE execution_id=? AND version=? AND state=?",next.name(),id,version,expected.name())==1;}
    private void lockRunning(String id){var states=jdbc.queryForList("SELECT state FROM gw_v1_execution WHERE execution_id=? FOR UPDATE",String.class,id);if(states.size()!=1||!"RUNNING".equals(states.get(0)))throw new IllegalStateException("Execution is not running");}
    public Attempt start(String id,String node,boolean effectful,JsonNode input) {
        return transaction(()->{
            lockRunning(id);var latest=attempts(id).stream().filter(a->a.node().equals(node)).max(Comparator.comparingInt(Attempt::number));
            if(latest.isPresent()&&!Set.of(Status.RETRYABLE,Status.FAILED).contains(latest.get().state()))throw new IllegalStateException("Attempt cannot be repeated");
            int number=latest.map(a->a.number()+1).orElse(1);String operation=digest(id+"/"+node);
            jdbc.update("INSERT INTO gw_v1_attempt(execution_id,node_id,attempt_no,operation_id,state,effectful,input_ref) VALUES (?,?,?,?,'RUNNING',?,?)",id,node,number,operation,effectful,encode(input));
            return new Attempt(id,node,number,operation,Status.RUNNING,effectful,input,null,null);
        });
    }
    public void finish(Attempt attempt,Result result,JsonNode evidence){
        transaction(()->{
            lockRunning(attempt.execution());
            if(jdbc.update("UPDATE gw_v1_attempt SET state=?,result_json=?,evidence_ref=? WHERE execution_id=? AND node_id=? AND attempt_no=? AND state='RUNNING'",result.status().name(),encode(result),encode(evidence),attempt.execution(),attempt.node(),attempt.number())!=1)throw new IllegalStateException("Attempt CAS conflict");return null;
        });
    }
    public List<Attempt> attempts(String id){return jdbc.query("SELECT * FROM gw_v1_attempt WHERE execution_id=? ORDER BY node_id,attempt_no",(r,n)->new Attempt(id,r.getString("node_id"),r.getInt("attempt_no"),r.getString("operation_id"),Status.valueOf(r.getString("state")),r.getBoolean("effectful"),decode(r.getString("input_ref")),r.getString("result_json")==null?null:json.convertValue(decode(r.getString("result_json")),Result.class),decode(r.getString("evidence_ref"))),id);}
    public void evidence(Attempt a,JsonNode reference){transaction(()->{
        if(jdbc.update("UPDATE gw_v1_attempt SET evidence_ref=? WHERE execution_id=? AND node_id=? AND attempt_no=? AND state='RUNNING'",encode(reference),a.execution(),a.node(),a.number())!=1)throw new IllegalStateException("Evidence CAS conflict");
        jdbc.update("INSERT INTO gw_v1_audit(execution_id,node_id,action,detail_json) VALUES (?,?,'CONNECTOR_EVIDENCE',?)",a.execution(),a.node(),encode(Map.of("attempt",a.number(),"operationId",a.operationId(),"artifact",reference)));return null;
    });}
    public List<JsonNode> audit(String id){return jdbc.query("SELECT id,node_id,action,detail_json,created_at FROM gw_v1_audit WHERE execution_id=? ORDER BY id",(r,n)->{var row=json.createObjectNode().put("id",r.getLong(1)).put("nodeId",r.getString(2)).put("action",r.getString(3)).put("createdAt",r.getString(5));row.set("detail",decode(r.getString(4)));return row;},id);}
    public void interrupted(Attempt a,Status next){if(!Set.of(Status.RETRYABLE,Status.UNCONFIRMED).contains(next))throw new IllegalArgumentException("Invalid recovery state");if(jdbc.update("UPDATE gw_v1_attempt SET state=? WHERE execution_id=? AND node_id=? AND attempt_no=? AND state='RUNNING'",next.name(),a.execution(),a.node(),a.number())!=1)throw new IllegalStateException("Recovery CAS conflict");}
    public void reconcile(String id,String node,Result result,JsonNode evidence,String note) {
        if(note==null||note.isBlank()||note.length()>512||!Set.of(Status.SUCCESS,Status.RETRYABLE,Status.FAILED).contains(result.status()))throw new IllegalArgumentException("Explicit reconciliation evidence required");
        transaction(()->{
            var current=jdbc.queryForObject("SELECT state FROM gw_v1_execution WHERE execution_id=? FOR UPDATE",String.class,id);
            if(!Set.of("UNCONFIRMED","WAITING_EXTERNAL").contains(current))throw new IllegalStateException("Not awaiting reconciliation");
            var a=attempts(id).stream().filter(x->x.node().equals(node)).max(Comparator.comparingInt(Attempt::number)).orElseThrow();
            if(!Set.of(Status.UNCONFIRMED,Status.WAITING_EXTERNAL).contains(a.state()))throw new IllegalStateException("Node is not unconfirmed");
            jdbc.update("UPDATE gw_v1_attempt SET state=?,result_json=?,evidence_ref=? WHERE execution_id=? AND node_id=? AND attempt_no=? AND state IN ('UNCONFIRMED','WAITING_EXTERNAL')",result.status().name(),encode(result),encode(evidence),id,node,a.number());
            jdbc.update("INSERT INTO gw_v1_audit(execution_id,node_id,action,detail_json) VALUES (?,?,'MANUAL_RECONCILIATION',?)",id,node,encode(Map.of("note",note,"result",result.status().name())));
            boolean uncertain=attempts(id).stream().anyMatch(x->Set.of(Status.UNCONFIRMED,Status.WAITING_EXTERNAL).contains(x.state()));
            jdbc.update("UPDATE gw_v1_execution SET state=?,version=version+1 WHERE execution_id=?",uncertain?"UNCONFIRMED":result.status()==Status.FAILED?"FAILED":"RETRYABLE",id);return null;
        });
    }
    public void artifact(JsonNode ref){jdbc.update("INSERT INTO gw_v1_artifact(digest,media_type,byte_count) VALUES (?,?,?) ON DUPLICATE KEY UPDATE digest=digest",ref.path("artifactId").asText(),ref.path("mediaType").asText(),ref.path("size").asInt());}
    public void register(String id,int revision,JsonNode document) {
        if(id==null||!id.matches("[A-Za-z0-9_-]{1,64}")||revision<1)throw new IllegalArgumentException("Invalid schema");
        if("JSON".equals(document.path("kind").asText()))JsonRules.schema(document.path("schema"));else EdiSchema.validateDefinition(document);
        try{jdbc.update("INSERT INTO gw_v1_schema VALUES (?,?,?)",id,revision,encode(document));}catch(DuplicateKeyException e){if(!get(id,revision).equals(document))throw new IllegalStateException("Schema revision immutable",e);}
    }
    public JsonNode get(String id,int revision){return jdbc.queryForObject("SELECT document_json FROM gw_v1_schema WHERE schema_id=? AND revision=?",(r,n)->decode(r.getString(1)),id,revision);}
}
