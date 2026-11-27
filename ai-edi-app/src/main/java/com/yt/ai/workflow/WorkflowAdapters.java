package com.yt.ai.workflow;

import com.yt.ai.domain.workflow.model.WorkflowGraph;
import com.yt.ai.domain.workflow.service.WorkflowGraphPolicy;
import com.yt.ai.inventory846.Inventory846Service;
import com.yt.ai.invoice810.Invoice810Service;
import com.yt.ai.order855.Order855Service;
import com.yt.ai.order856.Order856Service;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class WorkflowAdapters {
    @Bean WorkflowExecutionAdapter inventory846WorkflowAdapter(Inventory846Service inventory) {
        return new WorkflowExecutionAdapter() {
            public String documentType(){return "846";}
            public void validate(WorkflowGraph graph){WorkflowGraphPolicy.requireChain(graph,List.of("WEBHOOK","CSV","MAP","X12","AS2"));}
            public void activate(String partner){inventory.attach(partner);}
        };
    }
    @Bean WorkflowExecutionAdapter order850WorkflowAdapter() {
        return new WorkflowExecutionAdapter() {
            public String documentType() { return "850"; }
            public void validate(WorkflowGraph graph) { WorkflowGraphPolicy.requireChain(graph, List.of("AS2", "X12", "MAP", "REST")); }
            public void activate(String partner) { /* Existing 850 binding and enabled state are retained. */ }
        };
    }
    @Bean WorkflowExecutionAdapter order856WorkflowAdapter(Order856Service shipments) {
        return new WorkflowExecutionAdapter() {
            public String documentType() { return "856"; }
            public void validate(WorkflowGraph graph) { WorkflowGraphPolicy.requireChain(graph, List.of("WEBHOOK", "MAP", "X12", "AS2")); }
            public void activate(String partner) { shipments.attachWorkflow(partner); }
        };
    }
    @Bean WorkflowExecutionAdapter order855WorkflowAdapter(Order855Service confirmations) {
        return new WorkflowExecutionAdapter() {
            public String documentType() { return "855"; }
            public void validate(WorkflowGraph graph) { WorkflowGraphPolicy.requireChain(graph, List.of("WEBHOOK", "MAP", "X12", "AS2")); }
            public void activate(String partner) { confirmations.attachWorkflow(partner); }
        };
    }
    @Bean public WorkflowExecutionAdapter invoice810WorkflowAdapter(Invoice810Service invoices) {
        return new WorkflowExecutionAdapter() {
            public String documentType() { return "810"; }
            public void validate(WorkflowGraph graph) { WorkflowGraphPolicy.requireChain(graph, List.of("WEBHOOK", "MAP", "X12", "AS2")); }
            public void activate(String partner) { invoices.attachWorkflow(partner); }
        };
    }
}
