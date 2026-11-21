package com.yt.ai.domain.workflow;

import com.yt.ai.domain.workflow.model.WorkflowGraph;
import com.yt.ai.domain.workflow.service.WorkflowGraphPolicy;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WorkflowGraphPolicyTest {
    private WorkflowGraph.Node node(String id, String port) { return new WorkflowGraph.Node(id, port, id, 0, 0); }
    @Test void orderingFollowsEdgesRatherThanArrayOrderAndAllowsCustomNodeIds() {
        var graph = new WorkflowGraph("订单确认", "855", List.of(node("send", "AS2"), node("entry", "WEBHOOK"), node("convert", "X12")), List.of(new WorkflowGraph.Edge("convert", "send"), new WorkflowGraph.Edge("entry", "convert")));
        WorkflowGraphPolicy.validateDraft("855", graph);
        assertEquals(List.of("WEBHOOK", "X12", "AS2"), WorkflowGraphPolicy.executionOrder(graph));
    }
    @Test void draftsMayBeIncompleteButCannotContainUnknownPortsOrDanglingEdges() {
        WorkflowGraphPolicy.validateDraft("810", new WorkflowGraph("发票", "810", List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> WorkflowGraphPolicy.validateDraft("810", new WorkflowGraph("发票", "810", List.of(node("a", "SQL")), List.of())));
        assertThrows(IllegalArgumentException.class, () -> WorkflowGraphPolicy.validateDraft("810", new WorkflowGraph("发票", "810", List.of(node("a", "REST")), List.of(new WorkflowGraph.Edge("a", "missing")))));
    }
    @Test void publishRejectsDisconnectedCyclesAndBranches() {
        var nodes = List.of(node("a", "WEBHOOK"), node("b", "X12"), node("c", "AS2"));
        var branched = new WorkflowGraph("确认", "855", nodes, List.of(new WorkflowGraph.Edge("a", "b"), new WorkflowGraph.Edge("a", "c")));
        assertThrows(IllegalArgumentException.class, () -> WorkflowGraphPolicy.executionOrder(branched));
        var cycle = new WorkflowGraph("确认", "855", nodes, List.of(new WorkflowGraph.Edge("b", "c"), new WorkflowGraph.Edge("c", "b")));
        assertThrows(IllegalArgumentException.class, () -> WorkflowGraphPolicy.executionOrder(cycle));
    }
    @Test void x12DirectionIsScopedToDocumentWorkflow() {
        var graph=new WorkflowGraph("856","856",List.of(
            new WorkflowGraph.Node("w","WEBHOOK","w",0,0),
            new WorkflowGraph.Node("m","MAP","m",0,0),
            new WorkflowGraph.Node("x","X12","x",0,0,"DECODE"),
            new WorkflowGraph.Node("a","AS2","a",0,0)),
            List.of(new WorkflowGraph.Edge("w","m"),new WorkflowGraph.Edge("m","x"),new WorkflowGraph.Edge("x","a")));
        Assertions.assertThrows(IllegalArgumentException.class,()->WorkflowGraphPolicy.requireChain(graph,List.of("WEBHOOK","MAP","X12","AS2")));
    }

}
