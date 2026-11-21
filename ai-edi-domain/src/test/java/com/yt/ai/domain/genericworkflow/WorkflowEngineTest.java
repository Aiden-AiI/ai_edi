package com.yt.ai.domain.genericworkflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;

import static com.yt.ai.domain.genericworkflow.WorkflowModel.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowEngineTest {
    final ObjectMapper json = new ObjectMapper();
    Node node(String id, String type) { return new Node(id,type,id,json.createObjectNode(),0,0); }
    Definition graph(List<Node> nodes, List<Edge> edges) { return new Definition("invoice","Invoice","test","OUTBOUND","test","810","004010","T",nodes,edges); }
    NodeHandler handler(String type, Status status, String branch, List<String> calls) {
        return new NodeHandler() {
            public String type(){return type;}
            public void validate(Node node){}
            public Result execute(Context ctx, Node node){calls.add(node.id());return new Result(status,ctx.input(),branch,status==Status.SUCCESS?null:"test failure");}
        };
    }
    @Test void runsInDependencyOrderEvenWhenNodesAreReversed() {
        var calls=new ArrayList<String>();
        var engine=new WorkflowEngine(List.of(handler("MANUAL",Status.SUCCESS,null,calls),handler("PASS",Status.SUCCESS,null,calls)));
        var graph=graph(List.of(node("end","PASS"),node("start","MANUAL"),node("middle","PASS")),List.of(new Edge("start","middle",null),new Edge("middle","end",null)));
        var run=engine.run("e1",new Revision(7,graph),json.createObjectNode(),(n,r)->{});
        assertEquals(List.of("start","middle","end"),calls);assertEquals(7,run.revision());assertEquals(Status.SUCCESS,run.status());
    }
    @Test void skipsUnselectedBranchAndMergesWithoutHanging() {
        var calls=new ArrayList<String>();
        var engine=new WorkflowEngine(List.of(handler("MANUAL",Status.SUCCESS,null,calls),handler("CONDITION",Status.SUCCESS,"true",calls),handler("PASS",Status.SUCCESS,null,calls)));
        var graph=graph(List.of(node("s","MANUAL"),node("c","CONDITION"),node("a","PASS"),node("b","PASS"),node("join","PASS")),List.of(new Edge("s","c",null),new Edge("c","a","true"),new Edge("c","b","false"),new Edge("a","join",null),new Edge("b","join",null)));
        var run=engine.run("e",new Revision(1,graph),json.createObjectNode(),(n,r)->{});
        assertEquals(List.of("s","c","a","join"),calls);assertEquals(Status.SKIPPED,run.nodes().get("b").status());assertEquals(Status.SUCCESS,run.status());
    }
    @Test void rejectsCyclesDisconnectedNodesAndUnknownHandler() {
        var e=new WorkflowEngine(List.of(handler("MANUAL",Status.SUCCESS,null,new ArrayList<>())));
        assertThrows(IllegalArgumentException.class,()->e.validate(graph(List.of(node("s","MANUAL"),node("x","BAD")),List.of(new Edge("s","x",null)))));
        assertThrows(IllegalArgumentException.class,()->e.validate(graph(List.of(node("s","MANUAL"),node("x","MANUAL")),List.of())));
        assertThrows(IllegalArgumentException.class,()->e.validate(graph(List.of(node("s","MANUAL"),node("x","MANUAL")),List.of(new Edge("s","x",null),new Edge("x","s",null)))));
    }
    @Test void stopsOnEveryNonSuccessAndNeverRetriesUnconfirmed() {
        for(var status:List.of(Status.FAILED,Status.RETRYABLE,Status.WAITING_EXTERNAL,Status.UNCONFIRMED)) {
            var calls=new ArrayList<String>();var e=new WorkflowEngine(List.of(handler("MANUAL",Status.SUCCESS,null,calls),handler("SEND",status,null,calls),handler("PASS",Status.SUCCESS,null,calls)));
            var run=e.run("e",new Revision(1,graph(List.of(node("s","MANUAL"),node("send","SEND"),node("end","PASS")),List.of(new Edge("s","send",null),new Edge("send","end",null)))),json.createObjectNode(),(n,r)->{});
            assertEquals(status,run.status());assertEquals(List.of("s","send"),calls);assertEquals(Status.SKIPPED,run.nodes().get("end").status());
        }
    }
    @Test void snapshotsCannotBeMutatedThroughConfigurationAccessors() {
        var config=json.createObjectNode().put("value",1);var n=new Node("s","MANUAL","start",config,0,0);config.put("value",2);
        ((ObjectNode)n.configuration()).put("value",3);
        assertEquals(1,n.configuration().path("value").asInt());
    }
    @Test void duplicateRegistryEntriesAreRejected() {
        var h=handler("MANUAL",Status.SUCCESS,null,new ArrayList<>());assertThrows(IllegalArgumentException.class,()->new WorkflowEngine(List.of(h,h)));
    }
}
