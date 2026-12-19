package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.infrastructure.dao.Order856Mapper;
import org.springframework.stereotype.Repository;
import java.util.List;

@Repository
public class Order856Repository implements IOrder856Repository {
    private final Order856Mapper mapper;
    public Order856Repository(Order856Mapper mapper) { this.mapper = mapper; }
    public Workflow workflow(String p) { return mapper.workflow(p); }
    public Workflow attachWorkflow(String p) { return mapper.attachWorkflow(p); }
    public boolean updateWorkflow(String p, boolean enabled, int revision) { return mapper.updateWorkflow(p, enabled, revision); }
    public List<ShipmentReceiptState> forOrders(List<OrderKey> orders) { return mapper.forOrders(orders); }
    public Configuration configuration(String p) { return mapper.configuration(p); }
    public void configure(String p, Configuration c) { mapper.configure(p, c); }
    public Job createOrGet(Job j) { return mapper.createOrGet(j); }
    public Job get(String p, String id) { return mapper.get(p, id); }
    public Page page(String p, int page, int size) { return mapper.page(p, page, size); }
    public Page page(String p, int page, int size, String po, String status) { return mapper.page(p,page,size,po,status); }
    public Page browse(String p, int page, int size, String po, String status) { return mapper.browse(p,page,size,po,status); }
    public Page browse(String p,int page,int size,String po,String status,String environment) { return mapper.browse(p,page,size,po,status,environment); }
    @Override
    public Page browse(String p,int page,int size,String po,String status,String environment,java.util.Set<String> allowedPartners) { return mapper.browse(p,page,size,po,status,environment,allowedPartners); }
    public List<String> x12ForEvent(String partner,String eventId) { return mapper.x12ForEvent(partner,eventId); }
    public List<Attempt> attempts(String p, String id) { return mapper.attempts(p, id); }
    public List<Job> candidates(int limit) { return mapper.candidates(limit); }
    public boolean queue(String p, String id, String expected, String note) { return mapper.queue(p, id, expected, note); }
    public boolean claim(String p, String id, String owner, long deadline) { return mapper.claim(p, id, owner, deadline); }
    public boolean owns(String id, String owner, long now) { return mapper.owns(id, owner, now); }
    public void finish(String id, String owner, String state, String event, String detail) { mapper.finish(id, owner, state, event, detail); }
    public boolean completeAsyncMdn(String p, String event, String toStatus, String detail) { return mapper.completeAsyncMdn(p, event, toStatus, detail); }
    @Override
    public java.util.Optional<String> findJobIdByEvent(String p, String event) { return mapper.findJobIdByEvent(p, event); }
    public void recover(long now) { mapper.recover(now); }
    @Override
    public List<ExpiredSending> recoverAndReport(long now) { return mapper.recoverAndReport(now); }
}
