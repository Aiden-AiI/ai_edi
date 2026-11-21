package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import com.yt.ai.domain.workflow.model.WorkflowGraph;
import com.yt.ai.infrastructure.dao.WorkflowMapper;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.concurrent.Callable;

@Repository
public class WorkflowRepository implements IWorkflowRepository {
    private final WorkflowMapper mapper;
    public WorkflowRepository(WorkflowMapper mapper) { this.mapper = mapper; }
    public Design get(String partner, String code) { return mapper.get(partner, code); }
    public List<Design> list(String partner) { return mapper.list(partner); }
    public boolean upgrade(String partner, String code, int revision, WorkflowGraph draft, WorkflowGraph published) { return mapper.upgrade(partner, code, revision, draft, published); }
    public boolean save(String partner, String code, int revision, WorkflowGraph graph) { return mapper.save(partner, code, revision, graph); }
    public boolean publish(String partner, String code, int revision, Callable<Void> activate) { return mapper.publish(partner, code, revision, activate); }
}
