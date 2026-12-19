package com.yt.ai.domain.inventory846.adapter.repository;

import com.yt.ai.domain.inventory846.service.Inventory846Profile;

import java.util.List;
import java.util.OptionalLong;

public interface IInventory846Repository {
    record Configuration(
            boolean installed,
            boolean enabled,
            int revision,
            boolean webhookEnabled,
            boolean autoSend,
            Inventory846Profile profile) {
        public static Configuration empty() {
            return new Configuration(false, false, 0, false, false, Inventory846Profile.sample());
        }
    }

    record Job(
            String id,
            String partner,
            String filename,
            String requestKey,
            String sha256,
            long bytes,
            String status,
            long items,
            String detail,
            String eventId,
            long createdAt,
            long updatedAt,
            String snapshot) {}

    record Artifact(
            String id,
            String partner,
            String job,
            String stage,
            String relativePath,
            String filename,
            long bytes,
            String sha256) {}

    record Page(List<Job> items, long total, int page, int size) {}

    record ExpiredJob(String id, String partner, String fromStatus) {}

    Configuration configuration(String partner);

    void attach(String partner);

    boolean configure(String partner, int revision, Configuration value);

    Job createOrGet(Job job);

    Job get(String partner, String id);

    Job forEvent(String partner, String event);

    Page page(String partner, String search, int page, int size);

    default Page page(String partner, String search, int page, int size, java.util.Set<String> allowedPartners) {
        return page(partner, search, page, size);
    }

    List<Job> pending();

    boolean transition(String id, String from, String to, long items, String detail, String event);

    /** 多实例原子租约抢占并递增 fencing_token，防止双节点并发执行同一 846 任务。 */
    default OptionalLong claimWithLease(
            String id,
            String from,
            String to,
            String owner,
            long now,
            long leaseUntil,
            long items,
            String detail,
            String event) {
        return transition(id, from, to, items, detail, event)
                ? OptionalLong.of(1L)
                : OptionalLong.empty();
    }

    /** 心跳续期：仅允许持有有效 (owner, fencingToken) 且租约未过期的节点延长 lease_until。 */
    default boolean renewLease(String id, String owner, long fencingToken, long now, long newLeaseUntil) {
        return true;
    }

    /** Fencing 写回终态并清空 owner/lease_until，阻止失联旧节点覆盖新状态。 */
    default boolean finishOwned(
            String id,
            String owner,
            long fencingToken,
            String from,
            String to,
            long items,
            String detail,
            String event) {
        return transition(id, from, to, items, detail, event);
    }

    /** 异步 MDN 回调推进 WAITING_MDN -> SENT/UNCONFIRMED。 */
    default boolean completeAsyncMdn(String partner, String eventId, String toStatus, String detail) {
        Job job = forEvent(partner, eventId);
        return job != null
                && "WAITING_MDN".equals(job.status())
                && transition(job.id(), "WAITING_MDN", toStatus, job.items(), detail, eventId);
    }

    void recover();

    /** 租约感知恢复：仅回收无租约或 lease_until <= now 的滞留任务，绝不误杀存活兄弟节点任务。 */
    default void recover(long now) {
        recover();
    }

    /** 租约感知恢复并返回本次回收的任务列表，供应用层同步闭环 DISPATCHED 安全重放审计。 */
    default List<ExpiredJob> recoverAndReport(long now) {
        recover(now);
        return List.of();
    }

    void artifact(Artifact artifact);

    Artifact artifact(String partner, String job, String stage);

    Artifact artifact(String id);

    void link(String logId, String artifactId);

    Artifact forLog(String logId);
}
