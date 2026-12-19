package com.yt.ai.domain.invoice810.adapter.repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

/** EDI 810 发票持久化仓储端口。 */
public interface IInvoice810Repository {

    record Configuration(
            boolean enabled,
            boolean autoSend,
            String tokenHash,
            boolean requireOrderMatch,
            BigDecimal amountTolerance,
            long updatedAt) {}

    record Workflow(boolean enabled, int revision, long updatedAt) {}

    record Job(
            String id,
            String partnerCode,
            String invoiceNo,
            String poNumber,
            String asnNumber,
            String idempotencyKey,
            String environment,
            String payloadHash,
            String payloadJson,
            String x12,
            String status,
            String eventId,
            BigDecimal totalAmount,
            String currencyCode,
            int lineCount,
            String mappingProfile,
            String detail,
            long createdAt,
            long updatedAt) {}

    record Attempt(
            String id,
            String jobId,
            String status,
            String eventId,
            String detail,
            String reviewNote,
            long startedAt,
            Long finishedAt) {}

    record Page(List<Job> items, long total, int page, int pageSize) {}

    record OrderKey(String partnerCode, String purchaseOrder) {}

    Workflow workflow(String partner);

    Workflow attachWorkflow(String partner);

    boolean updateWorkflow(String partner, boolean enabled, int revision);

    Configuration configuration(String partner);

    void configure(String partner, Configuration configuration);

    Job createOrGet(Job candidate);

    Job get(String partner, String id);

    Page browse(
            String partner,
            int page,
            int size,
            String invoiceNo,
            String poNumber,
            String status,
            String environment,
            Set<String> allowedPartners);

    List<Job> forOrders(List<OrderKey> orders);

    List<String> x12ForEvent(String partner, String eventId);

    List<Attempt> attempts(String partner, String id);

    List<Job> candidates(int limit);

    boolean queue(String partner, String id, String expectedStatus, String reviewNote);

    boolean claim(String partner, String id, String owner, long deadline);

    boolean owns(String id, String owner, long now);

    void finish(String id, String owner, String status, String eventId, String detail);

    boolean completeAsyncMdn(String partner, String eventId, String toStatus, String detail);

    default java.util.Optional<String> findJobIdByEvent(String partner, String eventId) {
        return java.util.Optional.empty();
    }

    record ExpiredSending(String id, String partnerCode) {}

    void recover(long now);

    default List<ExpiredSending> recoverAndReport(long now) {
        recover(now);
        return List.of();
    }
}
