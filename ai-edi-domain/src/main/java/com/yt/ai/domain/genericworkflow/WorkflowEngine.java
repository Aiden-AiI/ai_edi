package com.yt.ai.domain.genericworkflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.*;
import static com.yt.ai.domain.genericworkflow.WorkflowModel.*;

/** Deterministic serial DAG scheduler. No automatic retry or external side effects of its own. */
public final class WorkflowEngine {
    public interface Evidence { void record(Node node,Result result); }
    private final Map<String,NodeHandler> handlers;
    public WorkflowEngine(List<NodeHandler> registered) {
        var map=new LinkedHashMap<String,NodeHandler>();
        for(var h:registered) if(map.putIfAbsent(h.type(),h)!=null) throw new IllegalArgumentException("Duplicate node handler: "+h.type());
        handlers=Map.copyOf(map);
    }
    public Set<String> nodeTypes(){return handlers.keySet();}
    public List<Node> validate(Definition d) {
        if(d==null || d.code()==null || !d.code().matches("[A-Za-z0-9_-]{1,32}") || d.partnerId()==null || !d.partnerId().matches("[A-Za-z0-9_-]{1,32}")) throw new IllegalArgumentException("Invalid workflow/partner code");
        if(d.name()==null || d.name().isBlank() || d.name().length()>80 || !"OUTBOUND".equals(d.direction()) || !"T".equals(d.usageIndicator()) || !"004010".equals(d.x12Version()) || d.transactionSet()==null || !d.transactionSet().matches("[0-9]{3}")) throw new IllegalArgumentException("Test workflows require OUTBOUND / T / 004010 and valid metadata");
        if(d.nodes().isEmpty() || d.nodes().size()>32 || d.edges().size()>64) throw new IllegalArgumentException("Workflow size exceeds limits");
        var nodes=new LinkedHashMap<String,Node>();var degrees=new LinkedHashMap<String,Integer>();
        for(var n:d.nodes()) {
            if(n.id()==null || !n.id().matches("[A-Za-z0-9_-]{1,64}") || nodes.putIfAbsent(n.id(),n)!=null || n.name()==null || n.name().isBlank() || n.name().length()>80 || !Double.isFinite(n.x()) || !Double.isFinite(n.y()) || Math.abs(n.x())>100000 || Math.abs(n.y())>100000) throw new IllegalArgumentException("Invalid node");
            var handler=handlers.get(n.type());if(handler==null)throw new IllegalArgumentException("Unknown node type: "+n.type());
            handler.validate(n);degrees.put(n.id(),0);
        }
        var outgoing=new HashMap<String,List<Edge>>();var unique=new HashSet<String>();
        for(var e:d.edges()) {
            if(!nodes.containsKey(e.source()) || !nodes.containsKey(e.target()) || e.source().equals(e.target()) || !unique.add(e.source()+":"+e.target())) throw new IllegalArgumentException("Invalid or duplicate edge");
            boolean conditional="CONDITION".equals(nodes.get(e.source()).type());
            if(conditional ? !Set.of("true","false").contains(Objects.toString(e.branch(),"")) : e.branch()!=null)throw new IllegalArgumentException("Edge branch must match source node type");
            outgoing.computeIfAbsent(e.source(),k->new ArrayList<>()).add(e);degrees.compute(e.target(),(k,v)->v+1);
        }
        for(var n:d.nodes())if("CONDITION".equals(n.type())) {
            var edges=outgoing.getOrDefault(n.id(),List.of());
            if(edges.stream().noneMatch(e->"true".equals(e.branch())) || edges.stream().noneMatch(e->"false".equals(e.branch())))throw new IllegalArgumentException("Condition requires true and default false branches");
        }
        var roots=degrees.entrySet().stream().filter(e->e.getValue()==0).map(Map.Entry::getKey).toList();
        if(roots.size()!=1 || !Set.of("MANUAL","WEBHOOK").contains(nodes.get(roots.get(0)).type())) throw new IllegalArgumentException("Exactly one trigger root required");
        if(d.nodes().stream().filter(n->Set.of("MANUAL","WEBHOOK").contains(n.type())).count()!=1)throw new IllegalArgumentException("Only root may be a trigger");
        var queue=new ArrayDeque<String>(roots);var order=new ArrayList<Node>();
        while(!queue.isEmpty()) {String id=queue.remove();order.add(nodes.get(id));for(var e:outgoing.getOrDefault(id,List.of()))if(degrees.compute(e.target(),(k,v)->v-1)==0)queue.add(e.target());}
        if(order.size()!=nodes.size())throw new IllegalArgumentException("Cycle or disconnected graph");return List.copyOf(order);
    }
    public Run run(String executionId,Revision revision,JsonNode trigger,Evidence evidence) {
        return runRestoring(executionId,revision,trigger,evidence,Map.of(),Set.of(),false);
    }
    /** Trusted durable checkpoints only; no handler is invoked for an already successful node. */
    public Run runRestoring(String executionId,Revision revision,JsonNode trigger,Evidence evidence,Map<String,Result> completed,Set<String> effectfulTypes) {
        return runRestoring(executionId,revision,trigger,evidence,completed,effectfulTypes,true);
    }
    private Run runRestoring(String executionId,Revision revision,JsonNode trigger,Evidence evidence,Map<String,Result> completed,Set<String> effectfulTypes,boolean reliable) {
        var order=validate(revision.definition());var results=new LinkedHashMap<String,Result>();Status status=Status.SUCCESS;
        for(var key:completed.keySet())if(order.stream().noneMatch(n->n.id().equals(key)))throw new IllegalArgumentException("Checkpoint not in pinned revision");
        for(var node:order) {
            var incoming=revision.definition().edges().stream().filter(e->e.target().equals(node.id())).toList();
            var active=incoming.stream().filter(e->{var r=results.get(e.source());return r.status()==Status.SUCCESS && (e.branch()==null || e.branch().equals(r.branch()));}).toList();
            if(status!=Status.SUCCESS || (!incoming.isEmpty() && active.isEmpty())) {
                var skipped=new Result(Status.SKIPPED,null,null,"Upstream stopped or branch not selected");results.put(node.id(),skipped);evidence.record(node,skipped);continue;
            }
            JsonNode input=trigger;
            if(incoming.size()==1) input=results.get(active.get(0).source()).output();
            else if(!incoming.isEmpty()) {var joined=JsonNodeFactory.instance.objectNode();for(var e:active)joined.set(e.source(),results.get(e.source()).output());input=joined;}
            var checkpoint=completed.get(node.id());
            if(checkpoint!=null) {
                if(checkpoint.status()!=Status.SUCCESS||checkpoint.output()==null||("CONDITION".equals(node.type())&&!Set.of("true","false").contains(Objects.toString(checkpoint.branch(),""))))throw new IllegalArgumentException("Invalid checkpoint");
                results.put(node.id(),checkpoint);continue;
            }
            evidence.record(node,new Result(Status.RUNNING,input,null,null));
            Result result;
            try { result=Objects.requireNonNull(handlers.get(node.type()).execute(new Context(executionId,node.id(),revision,trigger,input),node));
                if(result.status()==Status.RUNNING || result.status()==Status.SKIPPED || ("CONDITION".equals(node.type()) && result.status()==Status.SUCCESS && !Set.of("true","false").contains(Objects.toString(result.branch(),""))))throw new IllegalArgumentException("Invalid handler result");
                if(result.status()==Status.SUCCESS && result.output()==null)throw new IllegalArgumentException("Successful node must provide output");
            } catch(Exception failure) {result=new Result(reliable?(effectfulTypes.contains(node.type())?Status.UNCONFIRMED:Status.RETRYABLE):Status.FAILED,null,null,"Node execution failed ("+failure.getClass().getSimpleName()+")");}
            results.put(node.id(),result);evidence.record(node,result);if(result.status()!=Status.SUCCESS)status=result.status();
        }
        return new Run(executionId,revision.revision(),status,results);
    }
}
