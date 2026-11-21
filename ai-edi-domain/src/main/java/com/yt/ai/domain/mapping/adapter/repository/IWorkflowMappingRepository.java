package com.yt.ai.domain.mapping.adapter.repository;

import com.yt.ai.domain.mapping.service.OrderMappingEngine;

/** MAP configurations are scoped by partner and workflow. */
public interface IWorkflowMappingRepository {
    OrderMappingEngine.Config get(String partner, String workflow);
    boolean save(String partner, String workflow, OrderMappingEngine.Config config);
    /** Import an existing configuration without replacing a workflow's newer database version. */
    OrderMappingEngine.Config initialize(String partner, String workflow, OrderMappingEngine.Config config);
}
