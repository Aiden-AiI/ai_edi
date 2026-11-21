package com.yt.ai.domain.workflow.adapter.repository;

import com.yt.ai.domain.workflow.model.WorkflowGraph;
import java.util.List;
import java.util.concurrent.Callable;

public interface IWorkflowRepository {
    record Design(String code, int revision, WorkflowGraph draft, WorkflowGraph published) {}
    Design get(String partner, String code);
    List<Design> list(String partner);
    boolean upgrade(String partner, String code, int revision, WorkflowGraph draft, WorkflowGraph published);
    boolean save(String partner, String code, int revision, WorkflowGraph graph);
    /** The version comparison, published snapshot and runtime activation commit together. */
    boolean publish(String partner, String code, int revision, Callable<Void> activate);
}
