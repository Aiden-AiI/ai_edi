package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.workflow.adapter.repository.IWorkflowPortLogRepository;
import com.yt.ai.infrastructure.dao.WorkflowPortLogMapper;
import java.util.List;
import org.springframework.stereotype.Repository;

@Repository
public class WorkflowPortLogRepository implements IWorkflowPortLogRepository {
    private final WorkflowPortLogMapper mapper;
    public WorkflowPortLogRepository(WorkflowPortLogMapper mapper) { this.mapper=mapper; }
    public List<String> communicationWorkflows(String partner,String execution) { return mapper.communicationWorkflows(partner,execution); }
    public boolean historyComplete(String partner,String workflow) {return mapper.historyComplete(partner,workflow);}
    public void historyComplete(String partner,String workflow,boolean complete) {mapper.historyComplete(partner,workflow,complete);}
    public void insert(Snapshot snapshot) { mapper.insert(snapshot); }
    public void linkExecutions(String partner,String workflow,String execution,String related) { mapper.linkExecutions(partner,workflow,execution,related); }
    public CursorPage cursorPage(CursorQuery query) { return mapper.cursorPage(query); }
    public Page page(String partner,String workflow,String node,String port,String side,String search,int page,int size) { return mapper.page(partner,workflow,node,port,side,search,page,size); }
    public Snapshot legacyPayload(String id){return mapper.legacyPayload(id);}
    public List<String> legacyPayloadIds(String after,int limit) { return mapper.legacyPayloadIds(after,limit); }
    public boolean replaceLegacyPayload(String id,String expected,String preview,String hash) { return mapper.replaceLegacyPayload(id,expected,preview,hash); }
    public Snapshot get(String partner,String workflow,String node,String port,String id) { return mapper.get(partner,workflow,node,port,id); }
}
