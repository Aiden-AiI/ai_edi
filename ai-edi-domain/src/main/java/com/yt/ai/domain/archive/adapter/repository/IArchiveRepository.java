package com.yt.ai.domain.archive.adapter.repository;

import java.util.List;

public interface IArchiveRepository {
    class PolicyConflict extends RuntimeException { public PolicyConflict(){super("归档策略已改变，请刷新后重试");} }
    record Policy(boolean enabled,int hotDays,int batchSize,long intervalMs,int previewDays,long revision) {}
    record Status(Policy policy,boolean running,long lastRun,int events,int ports,int scanned,int skipped,String error) {}
    record Batch(int events,int ports,int scanned,int skipped) {}
    record Preview(String logId,String partner,String workflow,long timestamp,String payloadHash,long bytes,boolean sqlReferenced,String reason) {}
    Status status(long now);
    Policy save(Policy policy);
    boolean claim(String owner,long now,boolean manual);
    Batch archive(String owner,long now);
    void finish(String owner,long now,Batch result,String error);
    List<Preview> preview(long cutoff,int limit);
}
