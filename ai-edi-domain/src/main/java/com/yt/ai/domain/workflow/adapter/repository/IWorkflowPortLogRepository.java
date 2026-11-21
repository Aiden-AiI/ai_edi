package com.yt.ai.domain.workflow.adapter.repository;

import com.yt.ai.types.paging.ArchiveTier;
import java.util.List;

/** Immutable execution snapshots. List queries never load payload bodies. */
public interface IWorkflowPortLogRepository {
    record Entry(String id, String partner, String workflow, String nodeId, String port, String side,
                 String executionId, String reference, String format, String status, long timestamp,
                 int revision, String origin, String detail, int bytes, String sha256, boolean rawAvailable) {}
    record Snapshot(Entry entry, String body, String base64, String downloadUrl, String artifactHash) {
        public Snapshot(Entry entry,String body,String base64){this(entry,body,base64,null,null);}
        public Snapshot(Entry entry,String body,String base64,String downloadUrl){this(entry,body,base64,downloadUrl,null);}
    }
    record Page(List<Entry> items, long total, int page, int size) {}
    record CursorQuery(String partner,String workflow,String nodeId,String port,String side,String search,String cursor,Long since,Long until,int size,ArchiveTier tier) {
        public CursorQuery(String partner,String workflow,String nodeId,String port,String side,String search,String cursor,Long since,Long until,int size){this(partner,workflow,nodeId,port,side,search,cursor,since,until,size,ArchiveTier.ACTIVE);}
    }
    record CursorPage(List<Entry> items,String nextCursor,boolean hasMore,long since,long until) {}
    CursorPage cursorPage(CursorQuery query);
    boolean historyComplete(String partner,String workflow);
    void historyComplete(String partner,String workflow,boolean complete);
    void insert(Snapshot snapshot);
    List<String> communicationWorkflows(String partner, String executionId);
    /** Real execution/transport associations, e.g. a received 997 and its original send. */
    void linkExecutions(String partner, String workflow, String executionId, String relatedExecutionId);
    Page page(String partner, String workflow, String nodeId, String port, String side, String search, int page, int size);
    Snapshot legacyPayload(String id);
    List<String> legacyPayloadIds(String after, int limit);
    boolean replaceLegacyPayload(String id, String expectedBase64, String preview, String hash);
    Snapshot get(String partner, String workflow, String nodeId, String port, String id);
}
