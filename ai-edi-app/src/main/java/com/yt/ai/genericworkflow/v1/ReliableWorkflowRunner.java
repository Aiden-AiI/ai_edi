package com.yt.ai.genericworkflow.v1;
import com.fasterxml.jackson.databind.*;
import com.yt.ai.domain.genericworkflow.*;
import com.yt.ai.domain.genericworkflow.CanonicalJson;
import com.yt.ai.domain.genericworkflow.WorkflowRepository;
import com.yt.ai.genericworkflow.GenericFileStore;
import java.util.*;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static com.yt.ai.domain.genericworkflow.WorkflowModel.*;

/** Serial single-instance recovery. Repository owns state; the artifact store holds the process lock. */
public final class ReliableWorkflowRunner {
    private static final Logger LOG=LoggerFactory.getLogger(ReliableWorkflowRunner.class);
    private static final Set<String> PURE=Set.of("MANUAL","WEBHOOK","MAP","VALIDATE","CONDITION","X12_GENERATE","EDI_VALIDATE","X12_PARSE");
    private static final int MAX_ATTEMPTS=3;
    private final WorkflowRepository repository;private final DurableArtifacts artifacts;private final ObjectMapper json;
    private WorkflowEngine engine;
    public ReliableWorkflowRunner(WorkflowRepository repository,DurableArtifacts artifacts,ObjectMapper json){this.repository=repository;this.artifacts=artifacts;this.json=json;}
    public synchronized void register(WorkflowEngine engine){if(this.engine!=null)throw new IllegalStateException("Registry already frozen");this.engine=engine;}
    public synchronized int save(int expected,Definition definition){engine.validate(definition);return repository.save(WorkflowRepository.workflowKey(definition.partnerId(),definition.code()),expected,definition);}
    public synchronized Revision publish(String partner,String code,int expected){String key=WorkflowRepository.workflowKey(partner,code);return repository.transaction(()->{var revision=repository.publish(key,expected);engine.validate(revision.definition());return revision;});}
    public synchronized WorkflowRepository.Execution run(String partner,String code,int revision,String idempotency,JsonNode trigger) {
        if(trigger==null)throw new IllegalArgumentException("Trigger required");byte[] bytes=CanonicalJson.bytes(json,trigger);if(bytes.length>262144)throw new IllegalArgumentException("Trigger exceeds budget");
        var ref=artifacts.put(bytes,"application/json");var record=repository.reserve(WorkflowRepository.workflowKey(partner,code),revision,idempotency,GenericFileStore.digest(bytes),ref);
        // Existing RUNNING reservations are never dispatched by a duplicate trigger; recovery is explicit.
        if(!repository.attempts(record.id()).isEmpty()||record.state()!=Status.RUNNING)return record;
        return execute(record.id());
    }
    /** Bind once before dispatch; a late worker must never discover a newer Attempt. */
    public HttpConnector.Audit audit() {
        return new HttpConnector.Audit() {
            public void record(Context context,JsonNode evidence) {bind(context).record(context,evidence);}
            public HttpConnector.Audit bind(Context context) {
                var attempt=repository.attempts(context.executionId()).stream().filter(a->a.node().equals(context.nodeId())&&a.state()==Status.RUNNING).max(Comparator.comparingInt(WorkflowRepository.Attempt::number)).orElseThrow();
                return (ignored,evidence)->repository.evidence(attempt,artifacts.put(CanonicalJson.bytes(json,evidence),"application/json"));
            }
        };
    }
    public synchronized List<WorkflowRepository.Execution> recover() {
        var results=new ArrayList<WorkflowRepository.Execution>();
        for(var execution:repository.recoverable()) {
            boolean uncertain=false;
            for(var attempt:repository.attempts(execution.id()))if(attempt.state()==Status.RUNNING){repository.interrupted(attempt,attempt.effectful()?Status.UNCONFIRMED:Status.RETRYABLE);uncertain|=attempt.effectful();}
            if(uncertain){var fresh=repository.find(execution.id());if(!repository.transition(fresh.id(),fresh.version(),fresh.state(),Status.UNCONFIRMED))throw new IllegalStateException("Recovery CAS conflict");results.add(repository.find(fresh.id()));}
            else results.add(execute(execution.id()));
        }return results;
    }
    public synchronized WorkflowRepository.Execution resume(String id){var e=repository.find(id);if(e==null||e.state()!=Status.RETRYABLE)throw new IllegalStateException("Only safe retryable executions can resume");return execute(id);}
    /** Operator must establish accepted success, definitive failure, or no remote commit before safe reattempt. */
    public synchronized WorkflowRepository.Execution reconcile(String id,String node,Result outcome,String evidenceNote) {
        if(outcome.status()==Status.SUCCESS&&outcome.output()==null)throw new IllegalArgumentException("Confirmed result required");
        if(outcome.output()!=null)verify(outcome.output());repository.reconcile(id,node,outcome,artifacts.put(CanonicalJson.bytes(json,outcome),"application/json"),evidenceNote);return repository.find(id);
    }
    private void verify(JsonNode tree) {
        if(tree.isObject()&&tree.has("artifactId")){artifacts.read(tree);return;}
        for(var child:tree)verify(child);
    }
    private WorkflowRepository.Execution execute(String id) {
        var record=repository.find(id);if(record.state()==Status.RETRYABLE){if(!repository.transition(id,record.version(),Status.RETRYABLE,Status.RUNNING))throw new IllegalStateException("Resume CAS conflict");record=repository.find(id);}
        if(record.state()!=Status.RUNNING)return record;
        var revision=repository.revision(record.workflow(),record.revision());
        JsonNode trigger;
        try{trigger=json.readTree(artifacts.read(record.trigger()));}catch(Exception missing){return stop(id,Status.UNCONFIRMED);}
        var latest=new HashMap<String,WorkflowRepository.Attempt>();for(var attempt:repository.attempts(id))latest.put(attempt.node(),attempt);
        var completed=new LinkedHashMap<String,Result>();
        try{for(var attempt:latest.values()) {
            artifacts.read(attempt.input());
            if(attempt.state()==Status.UNCONFIRMED||attempt.state()==Status.WAITING_EXTERNAL)return stop(id,attempt.state());
            if(attempt.state()==Status.RUNNING)return stop(id,Status.UNCONFIRMED);
            if(attempt.state()==Status.FAILED)return stop(id,Status.FAILED);
            if(attempt.state()==Status.RETRYABLE&&attempt.number()>=MAX_ATTEMPTS)return stop(id,Status.FAILED);
            if(attempt.state()==Status.SUCCESS){if(!Arrays.equals(artifacts.read(attempt.evidence()),CanonicalJson.bytes(json,attempt.result())))throw new IllegalStateException("Checkpoint evidence mismatch");verify(attempt.result().output());completed.put(attempt.node(),attempt.result());}
        }}catch(RuntimeException corrupt){return stop(id,Status.UNCONFIRMED);}
        var active=new HashMap<String,WorkflowRepository.Attempt>();
        try {
            var effects=new HashSet<String>(engine.nodeTypes());effects.removeAll(PURE);
            var run=engine.runRestoring(id,revision,trigger,(node,result)->{
                if(result.status()==Status.SKIPPED)return; // Derived branch state; no attempt is issued.
                if(result.status()==Status.RUNNING){var input=artifacts.put(CanonicalJson.bytes(json,result.output()),"application/json");active.put(node.id(),repository.start(id,node.id(),!PURE.contains(node.type()),input));}
                else {verify(result.output()==null?json.nullNode():result.output());var evidence=artifacts.put(CanonicalJson.bytes(json,result),"application/json");repository.finish(active.remove(node.id()),result,evidence);}
            },completed,effects);
            return stop(id,run.status());
        }catch(RuntimeException persistenceFailure){
            boolean uncertain=false;
            for(var attempt:repository.attempts(id))if(attempt.state()==Status.RUNNING){repository.interrupted(attempt,attempt.effectful()?Status.UNCONFIRMED:Status.RETRYABLE);uncertain|=attempt.effectful();}
            return stop(id,uncertain?Status.UNCONFIRMED:Status.RETRYABLE);
        }
    }
    private WorkflowRepository.Execution stop(String id,Status status){LOG.info("genericWorkflow executionId={} state={}",id,status);var current=repository.find(id);if(current.state()!=Status.RUNNING)return current;if(!repository.transition(id,current.version(),Status.RUNNING,status))throw new IllegalStateException("Execution terminal CAS conflict");return repository.find(id);}
}
