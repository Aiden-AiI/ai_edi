package com.yt.ai.domain.evidence.adapter.repository;

import com.yt.ai.types.paging.ArchiveTier;
import java.util.List;

/** Durable AS2 event projection port. No file or application runtime types cross this boundary. */
public interface IEventIndexRepository {
    record Entry(String id, String partner, String direction, String messageId, String payloadHash,
                 String status, long eventTime, String docTypes, String documentJson) {}
    record Legacy(String id, String docTypes, String documentJson) {}
    record Query(String partner, String direction, String type, String search, String status, int page, int size) {}
    record CursorQuery(String partner,String direction,String type,String search,String status,String cursor,Long since,Long until,int size,ArchiveTier tier) {
        public CursorQuery(String partner,String direction,String type,String search,String status,String cursor,Long since,Long until,int size){this(partner,direction,type,search,status,cursor,since,until,size,ArchiveTier.ACTIVE);}
    }
    record CursorPage(List<String> documents,String nextCursor,boolean hasMore,long since,long until) {}
    CursorPage cursorPage(CursorQuery query);
    record Page(List<String> documents, long total, int page, int size) {}
    boolean bootstrapped(String archiveKey);
    void bootstrapState(String archiveKey, boolean complete);
    boolean save(Entry entry, List<String> orderNumbers, String expectedJson, boolean historical);
    record UnifiedQuery(
            String partner,
            java.util.Set<String> allowedPartners,
            String direction,
            String docType,
            String status,
            String search,
            int page,
            int size) {}
    Page page(Query query);
    default Page unifiedPage(UnifiedQuery query) {
        return new Page(List.of(), 0L, query.page(), query.size());
    }
    List<String> outboundByPayload(String partner, String payloadHash);
    List<Legacy> legacy(int limit);
    String current(String id);
    String docTypes(String id);
    List<String> orderNumbers(String id);
}
