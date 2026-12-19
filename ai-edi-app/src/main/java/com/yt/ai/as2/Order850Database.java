package com.yt.ai.as2;

import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.types.enums.OrderResolution;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository.Page;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository.Inbox;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository.Attempt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Application compatibility facade; persistence is provided by the domain repository port. */
@Component
public class Order850Database  {
    private final IOrder850Repository repository;
    @Autowired
    public Order850Database(IOrder850Repository repository) {
        this.repository = repository;
    }

    public <T> T transaction(Callable<T> action) {
        return repository.transaction(action);
    }

    public List<IOrder850Repository.ShipmentOrder> shipmentOrders(List<IOrder850Repository.ShipmentOrderKey> keys) { return repository.shipmentOrders(keys); }

    public Order850Models.Job job(String id) {
        return repository.job(id);
    }

    public List<Order850Models.Job> jobsByIds(List<String> ids) {
        return repository.jobsByIds(ids);
    }

    public Order850Models.Job lockedJob(String id) {
        return repository.lockedJob(id);
    }

    public boolean insertJob(Order850Models.Job j) {
        return repository.insertJob(j);
    }

    public boolean insertJob(Order850Models.Job j, String bodyJson) {
        return repository.insertJob(j, bodyJson);
    }

    public void source(Order850Models.Source s) {
        repository.source(s);
    }

    public Order850Models.Source source(String id) {
        return repository.source(id);
    }

    public void run(Order850Models.Run r) {
        repository.run(r);
    }

    public Order850Models.Run run(String id) {
        return repository.run(id);
    }

    public List<Order850Models.Run> runs(String code) {
        return repository.runs(code);
    }

    public List<Order850Models.Job> related(String sourceId) {
        return repository.related(sourceId);
    }

    public Page<Order850Models.Job> jobs(String partner, String status, String query, int page, int size) {
        return repository.jobs(partner, status, query, page, size);
    }

    public Page<Order850Models.Job> jobs(String partner, String status, String query, int page, int size, java.util.Set<String> allowedPartners) {
        return repository.jobs(partner, status, query, page, size, allowedPartners);
    }

    public List<Order850Models.Job> exactOrderJobs(String partner, String orderId, java.util.Set<String> allowedPartners) {
        return repository.exactOrderJobs(partner, orderId, allowedPartners);
    }

    public Page<Order850Models.Job> receivedJobs(String partner, long start, long end, String status, int page, int size) {
        return repository.receivedJobs(partner, start, end, status, page, size);
    }

    public Page<Order850Models.Job> receivedJobs(String partner, long start, long end, String status, int page, int size, java.util.Set<String> allowedPartners) {
        return repository.receivedJobs(partner, start, end, status, page, size, allowedPartners);
    }

    public List<IOrder850Repository.ReceivedCursorItem> scanReceivedByCursor(
            long windowStartMs, long windowEndMs, Long cursorReceivedAt, String cursorId, int limit) {
        return repository.scanReceivedByCursor(windowStartMs, windowEndMs, cursorReceivedAt, cursorId, limit);
    }

    public long countLegacyMissingReceivedAt() {
        return repository.countLegacyMissingReceivedAt();
    }

    public Page<Order850Models.Source> sources(String partner, int page, int size) {
        return repository.sources(partner, page, size);
    }

    public Page<Order850Models.Source> sources(String partner, int page, int size, java.util.Set<String> allowedPartners) {
        return repository.sources(partner, page, size, allowedPartners);
    }

    public void enqueue(String id, String partner, String message) {
        repository.enqueue(id, partner, message);
    }

    public List<Inbox> inboxCandidates(int limit) {
        return repository.inboxCandidates(limit);
    }

    public void wake(String partner) {
        repository.wake(partner);
    }

    public boolean claimInbox(String id, String owner, long lease) {
        return repository.claimInbox(id, owner, lease);
    }

    public void finishInbox(String id, String owner, boolean waiting, String detail) {
        repository.finishInbox(id, owner, waiting, detail);
    }

    public boolean ownsInbox(String id, String owner) {
        return repository.ownsInbox(id, owner);
    }

    public boolean lockInbox(String id, String owner) {
        return repository.lockInbox(id, owner);
    }

    public List<Order850Models.Job> candidates(String partner, int limit) {
        return repository.candidates(partner, limit);
    }

    public void claimJobs(List<Order850Models.Job> jobs, String owner, long lease) {
        repository.claimJobs(jobs, owner, lease);
    }

    public void finishJobs(List<Order850Models.Job> jobs, String owner, String status, String detail) {
        repository.finishJobs(jobs, owner, status, detail);
    }

    public void finishBatch(List<Order850Models.Job> jobs, String owner, String status, String jobDetail, String attemptDetail) {
        repository.finishBatch(jobs, owner, status, jobDetail, attemptDetail);
    }

    public void recover() {
        repository.recover();
    }

    public List<Attempt> attempts(String partner, String jobId) {
        return repository.attempts(partner, jobId);
    }

    public void createAttempt(String owner, String partner, List<Order850Models.Job> jobs, String key, String hash) {
        repository.createAttempt(owner, partner, jobs, key, hash);
    }

    public void finishAttempt(String owner, String status, String detail) {
        repository.finishAttempt(owner, status, detail);
    }

    public void restoreBatchResponseDecisions() {
        repository.restoreBatchResponseDecisions();
    }

    public Order850Models.Job recordResponseDecision(String code, String id, String status, String detail, String responseAttempt) {
        return repository.recordResponseDecision(code, id, status, detail, responseAttempt);
    }

    public boolean acquireSlots(String partner, String owner, int global, int perPartner, long lease) {
        return repository.acquireSlots(partner, owner, global, perPartner, lease);
    }

    public boolean acquireAckSlots(String partner, String owner, int global, int perPartner, long lease) {
        return repository.acquireAckSlots(partner, owner, global, perPartner, lease);
    }

    public boolean acquireReceive(String id, String owner, long lease) {
        return repository.acquireReceive(id, owner, lease);
    }

    public void releaseSlots(String owner) {
        repository.releaseSlots(owner);
    }

    public Order850Models.Job resolve(String code, String id, boolean delivered, String evidence) {
        return repository.resolve(code, id, delivered, evidence);
    }

    public Order850Models.Job resolve(String code, String id, OrderResolution outcome, String evidence) {
        return repository.resolve(code, id, outcome, evidence);
    }

    public boolean migrateBatch(Callable<Void> action) {
        return repository.migrateBatch(action);
    }

    public boolean migrated() {
        return repository.migrated();
    }

    public void migrationDone() {
        repository.migrationDone();
    }

    public Map<String, Object> metrics() {
        return repository.metrics();
    }

}
