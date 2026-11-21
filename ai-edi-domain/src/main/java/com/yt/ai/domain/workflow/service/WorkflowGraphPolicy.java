package com.yt.ai.domain.workflow.service;

import com.yt.ai.domain.workflow.model.WorkflowGraph;
import java.util.*;

/** Graph structure and executable ordering are domain rules, independent of transport and persistence. */
public final class WorkflowGraphPolicy {
    public static final Set<String> PORTS = Set.of("WEBHOOK", "REST", "X12", "AS2", "MAP", "CSV");
    private WorkflowGraphPolicy() {}
    public static void validateDraft(String code, WorkflowGraph graph) {
        if (code == null || !code.matches("[A-Za-z0-9_-]{1,32}")) throw new IllegalArgumentException("工作流编号须为1至32位字母、数字、下划线或短横线");
        if (graph == null || graph.name() == null || graph.name().isBlank() || graph.name().length() > 80)
            throw new IllegalArgumentException("工作流名称须为1至80个字符");
        if (graph.documentType() == null || !graph.documentType().matches("[A-Za-z0-9_-]{1,32}")) throw new IllegalArgumentException("请填写单据类型");
        if ((code.equals("850") || code.equals("855") || code.equals("856") || code.equals("846")) && !code.equals(graph.documentType())) throw new IllegalArgumentException("已有订单工作流不能改变单据类型");
        if (graph.nodes() == null || graph.edges() == null || graph.nodes().size() > 32 || graph.edges().size() > 64)
            throw new IllegalArgumentException("画布最多32个节点、64条连线");
        var ids = new HashSet<String>();
        for (var node : graph.nodes()) {
            if (node == null || node.id() == null || !node.id().matches("[A-Za-z0-9_-]{1,64}") || !ids.add(node.id())) throw new IllegalArgumentException("节点编号无效或重复");
            if (node.direction()!=null && (!node.port().equals("X12") || !Set.of("DECODE","ENCODE").contains(node.direction()))) throw new IllegalArgumentException("X12方向必须为DECODE或ENCODE");
            if (!PORTS.contains(Objects.toString(node.port(), ""))) throw new IllegalArgumentException("未知端口类型");
            if (node.label() == null || node.label().isBlank() || node.label().length() > 80) throw new IllegalArgumentException("节点名称须为1至80个字符");
            if (!Double.isFinite(node.x()) || !Double.isFinite(node.y()) || Math.abs(node.x()) > 100000 || Math.abs(node.y()) > 100000) throw new IllegalArgumentException("节点坐标无效");
        }
        var links = new HashSet<String>();
        for (var edge : graph.edges()) {
            if (edge == null || !ids.contains(edge.source()) || !ids.contains(edge.target()) || edge.source().equals(edge.target()) || !links.add(edge.source() + ":" + edge.target()))
                throw new IllegalArgumentException("连线端点无效、重复或连接自身");
        }
    }
    public static List<String> executionOrder(WorkflowGraph graph) {
        if (graph.nodes().isEmpty() || graph.edges().size() != graph.nodes().size() - 1)
            throw new IllegalArgumentException("发布需要一条完整的单入口、单出口链路");
        var outgoing = new HashMap<String, String>();
        var incoming = new HashSet<String>();
        for (var edge : graph.edges()) {
            if (outgoing.put(edge.source(), edge.target()) != null || !incoming.add(edge.target())) throw new IllegalArgumentException("当前执行器不支持分支或合并");
        }
        var starts = graph.nodes().stream().filter(n -> !incoming.contains(n.id())).toList();
        if (starts.size() != 1) throw new IllegalArgumentException("工作流必须有且只有一个入口");
        var byId = new HashMap<String, WorkflowGraph.Node>();
        graph.nodes().forEach(n -> byId.put(n.id(), n));
        var visited = new HashSet<String>();
        var ports = new ArrayList<String>();
        String id = starts.get(0).id();
        while (id != null) {
            if (!visited.add(id)) throw new IllegalArgumentException("工作流不能包含环路");
            ports.add(byId.get(id).port()); id = outgoing.get(id);
        }
        if (visited.size() != graph.nodes().size()) throw new IllegalArgumentException("存在未连接节点或环路");
        return List.copyOf(ports);
    }
    public static void requireChain(WorkflowGraph graph, List<String> expected) {
        String mode = graph.documentType().equals("850") ? "DECODE" : "ENCODE";
        for (var node : graph.nodes()) if (node.port().equals("X12") && node.direction()!=null && !node.direction().equals(mode)) throw new IllegalArgumentException("该工作流X12方向须为"+mode);
        if (!executionOrder(graph).equals(expected)) throw new IllegalArgumentException("该单据执行器要求链路：" + String.join(" → ", expected));
    }
}
