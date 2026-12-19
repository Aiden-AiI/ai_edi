package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository;
import com.yt.ai.infrastructure.dao.Invoice810Mapper;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Repository;

@Repository
public class Invoice810Repository implements IInvoice810Repository {

    private final Invoice810Mapper mapper;

    public Invoice810Repository(Invoice810Mapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Workflow workflow(String partner) {
        return mapper.workflow(partner);
    }

    @Override
    public Workflow attachWorkflow(String partner) {
        return mapper.attachWorkflow(partner);
    }

    @Override
    public boolean updateWorkflow(String partner, boolean enabled, int revision) {
        return mapper.updateWorkflow(partner, enabled, revision);
    }

    @Override
    public Configuration configuration(String partner) {
        return mapper.configuration(partner);
    }

    @Override
    public void configure(String partner, Configuration configuration) {
        mapper.configure(partner, configuration);
    }

    @Override
    public Job createOrGet(Job candidate) {
        return mapper.createOrGet(candidate);
    }

    @Override
    public Job get(String partner, String id) {
        return mapper.get(partner, id);
    }

    @Override
    public Page browse(
            String partner,
            int page,
            int size,
            String invoiceNo,
            String poNumber,
            String status,
            String environment,
            Set<String> allowedPartners) {
        return mapper.browse(partner, page, size, invoiceNo, poNumber, status, environment, allowedPartners);
    }

    @Override
    public List<Job> forOrders(List<OrderKey> orders) {
        return mapper.forOrders(orders);
    }

    @Override
    public List<String> x12ForEvent(String partner, String eventId) {
        return mapper.x12ForEvent(partner, eventId);
    }

    @Override
    public List<Attempt> attempts(String partner, String id) {
        return mapper.attempts(partner, id);
    }

    @Override
    public List<Job> candidates(int limit) {
        return mapper.candidates(limit);
    }

    @Override
    public boolean queue(String partner, String id, String expectedStatus, String reviewNote) {
        return mapper.queue(partner, id, expectedStatus, reviewNote);
    }

    @Override
    public boolean claim(String partner, String id, String owner, long deadline) {
        return mapper.claim(partner, id, owner, deadline);
    }

    @Override
    public boolean owns(String id, String owner, long now) {
        return mapper.owns(id, owner, now);
    }

    @Override
    public void finish(String id, String owner, String status, String eventId, String detail) {
        mapper.finish(id, owner, status, eventId, detail);
    }

    @Override
    public boolean completeAsyncMdn(String partner, String eventId, String toStatus, String detail) {
        return mapper.completeAsyncMdn(partner, eventId, toStatus, detail);
    }

    @Override
    public java.util.Optional<String> findJobIdByEvent(String partner, String eventId) {
        return mapper.findJobIdByEvent(partner, eventId);
    }

    @Override
    public void recover(long now) {
        mapper.recover(now);
    }

    @Override
    public List<ExpiredSending> recoverAndReport(long now) {
        return mapper.recoverAndReport(now);
    }
}
