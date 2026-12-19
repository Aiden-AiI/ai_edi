package com.yt.ai.as2;

import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository;
import com.yt.ai.domain.x12.service.FunctionalAckPolicy;
import com.yt.ai.governance.PartnerScopeFilter;
import java.util.*;
import org.springframework.stereotype.Service;

/** Batch views of the send-time policy and actual correlated functional confirmations. */
@Service
public class FunctionalAckQueryService {
    public record Group(String partner,String functionalId,String groupControl,String usage,String status,String detail,long dueAt,long updatedAt) {}
    public record View(String status,boolean required,List<Group> groups) {}
    private final IX12ProtocolRepository repository;
    public FunctionalAckQueryService(IX12ProtocolRepository repository) { this.repository=repository; }
    public Map<String,View> events(List<String> events) {
        if(events.size()>100||events.stream().anyMatch(id->id==null||!id.matches("[a-zA-Z0-9-]{1,64}")))throw new IllegalArgumentException("997查询须提供最多100个有效通信ID");
        var ids=events.stream().distinct().toList();
        var expected=repository.forEvents(ids).stream()
                .filter(e->PartnerScopeFilter.allows(e.partner()))
                .toList();
        var result=new LinkedHashMap<String,View>();
        for(String id:ids) {
            var groups=expected.stream().filter(e->e.event().equals(id)).map(e->new Group(e.partner(),e.functionalId(),e.groupControl(),e.usage(),FunctionalAckPolicy.receiptStatus(e.status(),e.detail()),e.detail(),e.dueAt(),e.updatedAt())).toList();
            String state=groups.isEmpty()?"NOT_TRACKED":"NOT_REQUIRED";
            for(String candidate:List.of("ACK_UNVERIFIED","ACK_REJECTED","ACK_PARTIAL","ACK_ACCEPTED_WITH_ERRORS","ACK_TIMEOUT","WAITING_997","ACK_RECEIVED"))
                if(groups.stream().anyMatch(g->g.status().equals(candidate))) {state=candidate;break;}
            result.put(id,new View(state,groups.stream().anyMatch(g->!g.status().equals("NOT_REQUIRED")),groups));
        }
        return result;
    }
}
