package com.yt.ai.domain.workflow.model;

import java.util.List;

/** Design metadata contains no credentials. Version 2 separates business MAP from shared X12 envelopes. */
public record WorkflowGraph(String name, String documentType, List<Node> nodes, List<Edge> edges, Integer schemaVersion) {
    public WorkflowGraph(String name, String documentType, List<Node> nodes, List<Edge> edges) {
        this(name, documentType, nodes, edges, 2);
    }
    public record Node(String id, String port, String label, double x, double y, String direction) {
        public Node(String id, String port, String label, double x, double y) { this(id,port,label,x,y,null); }
    }
    public record Edge(String source, String target) {}
}
