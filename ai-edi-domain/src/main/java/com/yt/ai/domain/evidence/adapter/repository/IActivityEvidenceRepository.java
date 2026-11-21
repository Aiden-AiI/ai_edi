package com.yt.ai.domain.evidence.adapter.repository;

import java.util.List;
import java.util.Map;

/** Read projection port; filtering and aggregation are performed by persistence, never application SQL. */
public interface IActivityEvidenceRepository {
    record Scope(String partner, long start, long end, String type, String order, int page, int size) {}
    record Duplicate(String kind, String partner, String reference, long receipts, long extra, long messageIds, String first, String last) {}
    record Snapshot(long total, long incoming, long outgoing, long duplicateReceipts, long httpErrors,
                    long unconfirmed, Map<String, Long> statuses, List<Duplicate> duplicates,
                    List<String> eventDocuments, List<String> jobIds) {}
    Snapshot activity(Scope scope);
}
