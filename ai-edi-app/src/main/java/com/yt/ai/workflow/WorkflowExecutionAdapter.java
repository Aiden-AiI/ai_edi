package com.yt.ai.workflow;

import com.yt.ai.domain.workflow.model.WorkflowGraph;

/** Register one adapter per document type. New invoice/inventory adapters must implement real mapping and transport before publication. */
public interface WorkflowExecutionAdapter {
    String documentType();
    void validate(WorkflowGraph graph);
    void activate(String partner) throws Exception;
}
