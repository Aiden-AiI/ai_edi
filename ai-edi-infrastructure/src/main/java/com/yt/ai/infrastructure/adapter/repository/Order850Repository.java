package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.types.enums.OrderResolution;
import java.util.List;
import java.util.UUID;
import com.yt.ai.domain.order.service.OrderReviewPolicy;
import java.util.Map;
import java.util.concurrent.Callable;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.infrastructure.dao.Order850Mapper;
import org.springframework.stereotype.Repository;

@Repository
public class Order850Repository implements IOrder850Repository {
    private final Order850Mapper mapper;
    public Order850Repository(Order850Mapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public <T> T transaction(Callable<T> action) {
        return mapper.transaction(action);
    }

    @Override
    public List<ShipmentOrder> shipmentOrders(List<ShipmentOrderKey> keys) { return mapper.shipmentOrders(keys); }

    @Override
    public Order850Models.Job job(String id) {
        return mapper.job(id);
    }

    @Override
    public List<Order850Models.Job> jobsByIds(List<String> ids) {
        return mapper.jobsByIds(ids);
    }

    @Override
    public Order850Models.Job lockedJob(String id) {
        return mapper.lockedJob(id);
    }

    @Override
    public boolean insertJob(Order850Models.Job j) {
        return mapper.insertJob(j);
    }

    @Override
    public boolean insertJob(Order850Models.Job j, String bodyJson) {
        return mapper.insertJob(j, bodyJson);
    }

    @Override
    public void source(Order850Models.Source s) {
        mapper.source(s);
    }

    @Override
    public Order850Models.Source source(String id) {
        return mapper.source(id);
    }

    @Override
    public void run(Order850Models.Run r) {
        mapper.run(r);
    }

    @Override
    public Order850Models.Run run(String id) {
        return mapper.run(id);
    }

    @Override
    public List<Order850Models.Run> runs(String code) {
        return mapper.runs(code);
    }

    @Override
    public List<Order850Models.Job> related(String sourceId) {
        return mapper.related(sourceId);
    }

    @Override
    public Page<Order850Models.Job> jobs(String partner, String status, String query, int page, int size) {
        return mapper.jobs(partner, status, query, page, size);
    }

    @Override
    public Page<Order850Models.Job> jobs(String partner, String status, String query, int page, int size, java.util.Set<String> allowedPartners) {
        return mapper.jobs(partner, status, query, page, size, allowedPartners);
    }

    @Override
    public List<Order850Models.Job> exactOrderJobs(String partner, String orderId, java.util.Set<String> allowedPartners) {
        return mapper.exactOrderJobs(partner, orderId, allowedPartners);
    }

    @Override
    public Page<Order850Models.Job> receivedJobs(String partner, long start, long end, String status, int page, int size) {
        return mapper.receivedJobs(partner, start, end, status, page, size);
    }

    @Override
    public Page<Order850Models.Job> receivedJobs(String partner, long start, long end, String status, int page, int size, java.util.Set<String> allowedPartners) {
        return mapper.receivedJobs(partner, start, end, status, page, size, allowedPartners);
    }

    @Override
    public List<ReceivedCursorItem> scanReceivedByCursor(
            long windowStartMs, long windowEndMs, Long cursorReceivedAt, String cursorId, int limit) {
        return mapper.scanReceivedByCursor(windowStartMs, windowEndMs, cursorReceivedAt, cursorId, limit);
    }

    @Override
    public long countLegacyMissingReceivedAt() {
        return mapper.countLegacyMissingReceivedAt();
    }

    @Override
    public Page<Order850Models.Source> sources(String partner, int page, int size) {
        return mapper.sources(partner, page, size);
    }

    @Override
    public Page<Order850Models.Source> sources(String partner, int page, int size, java.util.Set<String> allowedPartners) {
        return mapper.sources(partner, page, size, allowedPartners);
    }

    @Override
    public void enqueue(String id, String partner, String message) {
        mapper.enqueue(id, partner, message);
    }

    @Override
    public List<Inbox> inboxCandidates(int limit) {
        return mapper.inboxCandidates(limit);
    }

    @Override
    public void wake(String partner) {
        mapper.wake(partner);
    }

    @Override
    public boolean claimInbox(String id, String owner, long lease) {
        return mapper.claimInbox(id, owner, lease);
    }

    @Override
    public void finishInbox(String id, String owner, boolean waiting, String detail) {
        mapper.finishInbox(id, owner, waiting, detail);
    }

    @Override
    public boolean ownsInbox(String id, String owner) {
        return mapper.ownsInbox(id, owner);
    }

    @Override
    public boolean lockInbox(String id, String owner) {
        return mapper.lockInbox(id, owner);
    }

    @Override
    public List<Order850Models.Job> candidates(String partner, int limit) {
        return mapper.candidates(partner, limit);
    }

    @Override
    public void recover() {
        mapper.recover();
    }

    @Override
    public List<Attempt> attempts(String partner, String jobId) {
        return mapper.attempts(partner, jobId);
    }

    @Override
    public void createAttempt(String owner, String partner, List<Order850Models.Job> jobs, String key, String hash) {
        mapper.createAttempt(owner, partner, jobs, key, hash);
    }

    @Override
    public void finishAttempt(String owner, String status, String detail) {
        mapper.finishAttempt(owner, status, detail);
    }

    @Override
    public void restoreBatchResponseDecisions() {
        mapper.restoreBatchResponseDecisions();
    }

    @Override
    public void releaseSlots(String owner) {
        mapper.releaseSlots(owner);
    }

    @Override
    public boolean migrated() {
        return mapper.migrated();
    }

    @Override
    public void migrationDone() {
        mapper.migrationDone();
    }

    @Override
    public Map<String, Object> metrics() {
        return mapper.metrics();
    }

    @Override
    public void claimJobs(List<Order850Models.Job> jobs, String owner, long lease) {
        long now=System.currentTimeMillis();
        for (var job:jobs) {
            if (mapper.claimJob(job,owner,lease,now)!=1) throw new IllegalStateException("任务已被其他请求抢占，请刷新");
        }
    }
    @Override
    public void finishJobs(List<Order850Models.Job> jobs, String owner, String status, String detail) {
        transaction(() -> {
            updateOwnedJobsWithObservability(jobs, owner, status, detail, System.currentTimeMillis());
            return null;
        });
    }
    @Override
    public void finishBatch(List<Order850Models.Job> jobs, String owner, String status, String jobDetail, String attemptDetail) {
        // 批次任务终态与 Attempt 终态必须在同一事务提交，防止 Attempt 滞留 DISPATCHING 永久毒化 uk_850_attempt_inflight
        transaction(() -> {
            long now = System.currentTimeMillis();
            updateOwnedJobsWithObservability(jobs, owner, status, jobDetail, now);
            mapper.finishAttempt(owner, status, attemptDetail);
            return null;
        });
    }
    private int updateOwnedJobsWithObservability(List<Order850Models.Job> jobs, String owner, String status, String detail, long now) {
        if (jobs == null || jobs.isEmpty()) {
            return 0;
        }
        int[] counts = mapper.finishOwnedJobsBatch(jobs, owner, status, detail, now);
        List<String> mismatchedIds = new java.util.ArrayList<>();
        for (int i = 0; i < jobs.size(); i++) {
            int updated = i < counts.length ? counts[i] : 0;
            if (updated == 0) {
                mismatchedIds.add(jobs.get(i).id());
            } else if (updated < 0 && updated != java.sql.Statement.SUCCESS_NO_INFO) {
                mismatchedIds.add(jobs.get(i).id());
            }
        }
        if (!mismatchedIds.isEmpty()) {
            // 仅告警并保留已完成/已被接管行的现有状态，绝不覆盖新 owner 写入的结果
            org.slf4j.LoggerFactory.getLogger(Order850Repository.class).warn(
                    "EDI_LEASE_FENCE_MISMATCH stage=order850-finish owner={} targetStatus={} mismatchedCount={} total={} mismatchedJobIds={}",
                    owner, status, mismatchedIds.size(), jobs.size(), mismatchedIds);
        }
        return mismatchedIds.size();
    }
    @Override
    public Order850Models.Job recordResponseDecision(String code, String id, String status, String detail, String responseAttempt) {
        return transaction(() -> {
            var job=mapper.job(id);
            OrderReviewPolicy.requireResponseRecheck(code,job);
            if (mapper.updateResponseDecision(code,job,status,detail,System.currentTimeMillis())!=1) throw new IllegalStateException("订单状态已变化，请刷新");
            String audit=UUID.randomUUID().toString();
            mapper.createAttempt(audit,code,List.of(job),job.id(),job.payloadHash());
            mapper.finishAttempt(audit,"RESPONSE_RECHECKED","依据已保存HTTP响应 "+responseAttempt+"："+detail);
            return mapper.job(id);
        });
    }
    @Override
    public boolean acquireSlots(String partner, String owner, int global, int perPartner, long lease) {
        return acquireScopedSlots("", partner, owner, global, perPartner, lease);
    }
    @Override
    public boolean acquireAckSlots(String partner, String owner, int global, int perPartner, long lease) {
        // 997 ACK 使用独立槽位命名空间，避免与 850/855/856/810 业务流量互相抢占导致 ACK 饿死
        return acquireScopedSlots("ack997:", partner, owner, global, perPartner, lease);
    }
    private boolean acquireScopedSlots(String scopePrefix, String partner, String owner, int global, int perPartner, long lease) {
        return transaction(() -> {
            if (mapper.acquireSlot(scopePrefix + "global", owner, global, lease) == null) return false;
            if (mapper.acquireSlot(scopePrefix + "partner:" + partner, owner, perPartner, lease) == null) {
                mapper.releaseSlots(owner);
                return false;
            }
            return true;
        });
    }
    @Override
    public boolean acquireReceive(String id, String owner, long lease) {
        return transaction(() -> mapper.acquireSlot("as2-message:"+id,owner,1,lease)!=null);
    }
    @Override
    public Order850Models.Job resolve(String code, String id, boolean delivered, String evidence) {
        return resolve(code,id,OrderResolution.fromConfirmedDelivery(delivered),evidence);
    }
    @Override
    public Order850Models.Job resolve(String code, String id, OrderResolution outcome, String evidence) {
        return transaction(() -> {
            var job=mapper.job(id);
            OrderReviewPolicy.requireReviewable(code,job);
            if (mapper.updateResolved(id,outcome.state(),"人工核对："+evidence,System.currentTimeMillis())!=1) throw new IllegalStateException("任务仍执行中，请等待租约结束后核对");
            String audit=UUID.randomUUID().toString();
            mapper.createAttempt(audit,code,List.of(job),job.id(),job.payloadHash());
            mapper.finishAttempt(audit,outcome.auditState(),evidence);
            return mapper.job(id);
        });
    }
    @Override
    public boolean migrateBatch(Callable<Void> action) {
        mapper.ensureMigrationLock();
        return transaction(() -> {
            mapper.lockMigration();
            if (mapper.migrated()) return false;
            action.call();
            return true;
        });
    }
}
