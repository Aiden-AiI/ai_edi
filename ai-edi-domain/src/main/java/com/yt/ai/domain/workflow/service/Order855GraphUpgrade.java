package com.yt.ai.domain.workflow.service;

import com.yt.ai.domain.workflow.model.WorkflowGraph;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Only old three-stage designs are upgraded. New drafts and arbitrary unfinished graphs stay untouched. */
public final class Order855GraphUpgrade {
    private Order855GraphUpgrade() {}
    public static WorkflowGraph upgrade(WorkflowGraph graph) {
        if (graph == null || graph.schemaVersion() != null || !"855".equals(graph.documentType())) return graph;
        try { if (!WorkflowGraphPolicy.executionOrder(graph).equals(List.of("WEBHOOK", "X12", "AS2"))) return graph; }
        catch (IllegalArgumentException e) { return graph; }
        var x12 = graph.nodes().stream().filter(n -> n.port().equals("X12")).findFirst().orElseThrow();
        var as2 = graph.nodes().stream().filter(n -> n.port().equals("AS2")).findFirst().orElseThrow();
        var used = graph.nodes().stream().map(WorkflowGraph.Node::id).toList();
        String id = "MAP";
        while (used.contains(id)) id += "_855";
        var nodes = new ArrayList<WorkflowGraph.Node>();
        for (var node : graph.nodes()) {
            boolean move = node.id().equals(x12.id()) || node.id().equals(as2.id());
            String label = node.id().equals(x12.id()) && Objects.equals(node.label(), "生成855 X12") ? "X12信封与997" : node.label();
            nodes.add(new WorkflowGraph.Node(node.id(), node.port(), label, node.x() + (move ? 245 : 0), node.y()));
        }
        nodes.add(new WorkflowGraph.Node(id, "MAP", "855业务映射", x12.x(), x12.y()));
        var edges = new ArrayList<WorkflowGraph.Edge>();
        for (var edge : graph.edges()) {
            if (edge.target().equals(x12.id())) {
                edges.add(new WorkflowGraph.Edge(edge.source(), id));
                edges.add(new WorkflowGraph.Edge(id, x12.id()));
            } else edges.add(edge);
        }
        return new WorkflowGraph(graph.name(), graph.documentType(), List.copyOf(nodes), List.copyOf(edges));
    }
}
