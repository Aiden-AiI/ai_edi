package com.yt.ai.domain.order.adapter.repository;

import com.yt.ai.domain.order.model.Order850Models;
import com.yt.ai.types.enums.OrderResolution;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/** Durable order queue port. Implementations preserve leases, ownership fencing and atomic transitions. */
public interface IOrder850Repository {
    record Page<T>(List<T> items, long total, int page, int size, Map<String, Long> counts) {}
    record Inbox(String id, String partner, String message) {}
    record Attempt(String id, String status, String detail, String startedAt, String finishedAt, String requestHash, String idempotencyKey) {}
    <T> T transaction(Callable<T> action);
    record ShipmentOrderKey(String partnerCode, String purchaseOrder) {}
    record ShipmentOrder(Order850Models.Job job, String sourceXml) {}
    List<ShipmentOrder> shipmentOrders(List<ShipmentOrderKey> keys);
    Order850Models.Job job(String id);
    default List<Order850Models.Job> jobsByIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Order850Models.Job> result = new java.util.ArrayList<>();
        for (String id : new java.util.LinkedHashSet<>(ids)) {
            if (id == null) {
                continue;
            }
            var found = job(id);
            if (found != null) {
                result.add(found);
            }
        }
        return result;
    }
    Order850Models.Job lockedJob(String id);
    boolean insertJob(Order850Models.Job j);
    boolean insertJob(Order850Models.Job j, String bodyJson);
    void source(Order850Models.Source s);
    Order850Models.Source source(String id);
    void run(Order850Models.Run r);
    Order850Models.Run run(String id);
    List<Order850Models.Run> runs(String code);
    List<Order850Models.Job> related(String sourceId);
    Page<Order850Models.Job> jobs(String partner, String status, String query, int page, int size);
    default Page<Order850Models.Job> jobs(String partner, String status, String query, int page, int size, java.util.Set<String> allowedPartners) {
        return jobs(partner, status, query, page, size);
    }
    default List<Order850Models.Job> exactOrderJobs(String partner, String orderId, java.util.Set<String> allowedPartners) {
        if (orderId == null || orderId.isBlank()) {
            return List.of();
        }
        return jobs(partner, null, orderId, 1, 100, allowedPartners).items()
                .stream()
                .filter(j -> orderId.equals(j.orderId()))
                .toList();
    }
    public record ReceivedCursorItem(Order850Models.Job job, long receivedAt) {}
    Page<Order850Models.Job> receivedJobs(String partner, long start, long end, String status, int page, int size);
    default Page<Order850Models.Job> receivedJobs(String partner, long start, long end, String status, int page, int size, java.util.Set<String> allowedPartners) {
        return receivedJobs(partner, start, end, status, page, size);
    }
    /** 按不可变 (received_at, id) 二元游标升序分页拉取订单；绝不使用 updated_at 替代 received_at。 */
    default List<ReceivedCursorItem> scanReceivedByCursor(
            long windowStartMs, long windowEndMs, Long cursorReceivedAt, String cursorId, int limit) {
        return List.of();
    }
    /** 统计 received_at 为空的历史存量订单数，供对账报告诚实标注覆盖缺口。 */
    default long countLegacyMissingReceivedAt() {
        return 0L;
    }
    Page<Order850Models.Source> sources(String partner, int page, int size);
    default Page<Order850Models.Source> sources(String partner, int page, int size, java.util.Set<String> allowedPartners) {
        return sources(partner, page, size);
    }
    void enqueue(String id, String partner, String message);
    List<Inbox> inboxCandidates(int limit);
    void wake(String partner);
    boolean claimInbox(String id, String owner, long lease);
    void finishInbox(String id, String owner, boolean waiting, String detail);
    boolean ownsInbox(String id, String owner);
    boolean lockInbox(String id, String owner);
    List<Order850Models.Job> candidates(String partner, int limit);
    void claimJobs(List<Order850Models.Job> jobs, String owner, long lease);
    void finishJobs(List<Order850Models.Job> jobs, String owner, String status, String detail);
    default void finishBatch(List<Order850Models.Job> jobs, String owner, String status, String jobDetail, String attemptDetail) {
        transaction(() -> {
            finishJobs(jobs, owner, status, jobDetail);
            finishAttempt(owner, status, attemptDetail);
            return null;
        });
    }
    void recover();
    List<Attempt> attempts(String partner, String jobId);
    void createAttempt(String owner, String partner, List<Order850Models.Job> jobs, String key, String hash);
    void finishAttempt(String owner, String status, String detail);
    void restoreBatchResponseDecisions();
    Order850Models.Job recordResponseDecision(String code, String id, String status, String detail, String responseAttempt);
    boolean acquireSlots(String partner, String owner, int global, int perPartner, long lease);
    default boolean acquireAckSlots(String partner, String owner, int global, int perPartner, long lease) {
        return acquireSlots(partner, owner, global, perPartner, lease);
    }
    boolean acquireReceive(String id, String owner, long lease);
    void releaseSlots(String owner);
    Order850Models.Job resolve(String code, String id, boolean delivered, String evidence);
    Order850Models.Job resolve(String code, String id, OrderResolution outcome, String evidence);
    boolean migrateBatch(Callable<Void> action);
    boolean migrated();
    void migrationDone();
    Map<String, Object> metrics();
}
