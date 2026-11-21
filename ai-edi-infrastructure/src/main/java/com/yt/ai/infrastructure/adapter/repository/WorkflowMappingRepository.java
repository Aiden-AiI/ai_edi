package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.mapping.adapter.repository.IWorkflowMappingRepository;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import com.yt.ai.infrastructure.dao.WorkflowMappingMapper;
import org.springframework.stereotype.Repository;

@Repository
public class WorkflowMappingRepository implements IWorkflowMappingRepository {
    private final WorkflowMappingMapper mapper;
    public WorkflowMappingRepository(WorkflowMappingMapper mapper) { this.mapper = mapper; }
    public OrderMappingEngine.Config get(String partner, String workflow) { return mapper.get(partner, workflow); }
    public boolean save(String partner, String workflow, OrderMappingEngine.Config c) { return mapper.save(partner, workflow, c); }
    public OrderMappingEngine.Config initialize(String partner, String workflow, OrderMappingEngine.Config c) { return mapper.initialize(partner, workflow, c); }
}
