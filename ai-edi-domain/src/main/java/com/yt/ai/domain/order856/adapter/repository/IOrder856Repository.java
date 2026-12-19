package com.yt.ai.domain.order856.adapter.repository;

import java.util.List;

public interface IOrder856Repository {
    record Configuration(boolean enabled, boolean autoSend, String tokenHash) {}
    record Job(String id, String partnerCode, String asnNumber, String purchaseOrder, String payloadHash,
               String json, String x12, String status, String eventId, String detail, long createdAt, long updatedAt, String mappingProfile) {
        public Job(String id,String partnerCode,String asnNumber,String purchaseOrder,String payloadHash,String json,String x12,String status,String eventId,String detail,long createdAt,long updatedAt) {
            this(id,partnerCode,asnNumber,purchaseOrder,payloadHash,json,x12,status,eventId,detail,createdAt,updatedAt,"");
        }
    }
    record Attempt(String id, String jobId, String status, String eventId, String detail, String reviewNote, long startedAt, Long finishedAt) {}
    record Page(List<Job> items, long total, int page, int pageSize) {}
    record Workflow(boolean enabled, int revision) {}
    record OrderKey(String partnerCode, String purchaseOrder) {}
    Workflow workflow(String partner);
    Workflow attachWorkflow(String partner);
    boolean updateWorkflow(String partner, boolean enabled, int revision);
    record ShipmentReceiptState(String id, String partnerCode, String purchaseOrder, String usageIndicator, String status, String detail, long updatedAt, String asnNumber, String x12) {}
    List<ShipmentReceiptState> forOrders(List<OrderKey> orders);
    Configuration configuration(String partner);
    void configure(String partner, Configuration configuration);
    Job createOrGet(Job candidate);
    Job get(String partner, String id);
    Page page(String partner, int page, int size);
    Page page(String partner, int page, int size, String purchaseOrder, String status);
    /** Independent shipment register, optionally scoped to a partner; never joins against orders. */
    Page browse(String partner, int page, int size, String purchaseOrder, String status);
    Page browse(String partner, int page, int size, String purchaseOrder, String status, String environment);
    default Page browse(String partner, int page, int size, String purchaseOrder, String status, String environment, java.util.Set<String> allowedPartners) {
        return browse(partner, page, size, purchaseOrder, status, environment);
    }
    List<String> x12ForEvent(String partner, String eventId);
    List<Attempt> attempts(String partner, String id);
    List<Job> candidates(int limit);
    boolean queue(String partner, String id, String expectedStatus, String reviewNote);
    boolean claim(String partner, String id, String owner, long deadline);
    boolean owns(String id, String owner, long now);
    void finish(String id, String owner, String status, String eventId, String detail);
    boolean completeAsyncMdn(String partner, String eventId, String toStatus, String detail);
    default java.util.Optional<String> findJobIdByEvent(String partner, String eventId) { return java.util.Optional.empty(); }
    record ExpiredSending(String id, String partnerCode) {}
    void recover(long now);
    default List<ExpiredSending> recoverAndReport(long now) { recover(now); return List.of(); }
}
