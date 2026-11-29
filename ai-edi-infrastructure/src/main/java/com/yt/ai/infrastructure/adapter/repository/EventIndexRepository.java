package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.evidence.adapter.repository.IEventIndexRepository;
import com.yt.ai.infrastructure.dao.As2EventIndexMapper;
import org.springframework.stereotype.Repository;
import java.util.List;

@Repository
public class EventIndexRepository implements IEventIndexRepository {
    private final As2EventIndexMapper mapper;
    public EventIndexRepository(As2EventIndexMapper mapper) {
        this.mapper=mapper;
    }
    public boolean bootstrapped(String key) { return mapper.bootstrapped(key); }
    public void bootstrapState(String key, boolean complete) { mapper.bootstrapState(key, complete); }
    @Override
    public boolean save(Entry entry, List<String> orders, String expected, boolean historical) {
        return mapper.save(entry,orders,expected,historical);
    }
    @Override
    public List<String> outboundByPayload(String partner,String hash) { return mapper.outboundByPayload(partner,hash); }
    public CursorPage cursorPage(CursorQuery query) { return mapper.cursorPage(query); }
    public Page page(Query query) {
        return mapper.page(query);
    }
    @Override
    public Page unifiedPage(UnifiedQuery query) {
        return mapper.unifiedPage(query);
    }
    @Override
    public List<Legacy> legacy(int limit) {
        return mapper.legacy(limit);
    }
    @Override
    public String current(String id) {
        return mapper.current(id);
    }
    @Override
    public String docTypes(String id) {
        return mapper.docTypes(id);
    }
    @Override
    public List<String> orderNumbers(String id) {
        return mapper.orderNumbers(id);
    }
}
