package com.yt.ai.domain.inventory846.adapter.repository;

import com.yt.ai.domain.inventory846.service.Inventory846Profile;

import java.util.List;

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

    void recover();

    void artifact(Artifact artifact);

    Artifact artifact(String partner, String job, String stage);

    Artifact artifact(String id);

    void link(String logId, String artifactId);

    Artifact forLog(String logId);
}
