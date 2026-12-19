package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository;
import com.yt.ai.infrastructure.dao.X12ProtocolMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.Optional;

@Repository
public class X12ProtocolRepository implements IX12ProtocolRepository {
    private final X12ProtocolMapper mapper;
    public X12ProtocolRepository(X12ProtocolMapper mapper) {
        this.mapper=mapper;
    }
    @Override
    public Configuration configuration(String partner) {
        return mapper.configuration(partner);
    }
    @Override
    public void configure(String partner, Configuration configuration) {
        if (mapper.updateConfiguration(partner,configuration)!=0) return;
        try { mapper.insertConfiguration(partner,configuration); }
        catch (DuplicateKeyException concurrentInsert) { if (mapper.updateConfiguration(partner,configuration)==0) throw concurrentInsert; }
    }
    @Override
    public void registerInbound(String id, String partner, boolean autoReply, long now) {
        try { mapper.registerInbound(id,partner,autoReply,now); }
        catch (DuplicateKeyException duplicateReceipt) { /* Durable source registration is idempotent. */ }
    }
    @Override
    public void registerExpected(String id, String partner, String event, String functionalId, String groupControl, String usage, String detail, long dueAt, long now,String transactionsJson,boolean required) {
        try { mapper.registerExpected(id,partner,event,functionalId,groupControl,usage,detail,dueAt,now,transactionsJson,required); }
        catch (DuplicateKeyException duplicate) { /* Send-event registration is idempotent. */ }
    }
    @Override
    public Receipt inboundReceipt(String partner, String source) { return mapper.inboundReceipt(partner,source); }
    public List<Receipt> records(String partner) {
        return mapper.records(partner);
    }
    @Override
    public void expire(long now) {
        mapper.expire(now);
    }
    @Override
    public List<Candidate> candidates(int limit) {
        return mapper.candidates(limit);
    }
    @Override
    public boolean claim(String id, long leaseUntil, long now) {
        return mapper.claim(id,leaseUntil,now);
    }
    @Override
    public Optional<AckLease> claimWithLease(String id, String owner, long leaseUntil, long now) {
        return mapper.claimWithLease(id, owner, leaseUntil, now);
    }
    @Override
    public boolean renewLease(AckLease lease, long newLeaseUntil, long now) {
        return mapper.renewLease(lease, newLeaseUntil, now);
    }
    @Override
    public void finish(String id, String status, String detail, long now) {
        mapper.finish(id,status,detail,now);
    }
    @Override
    public boolean finishOwned(AckLease lease, String status, String detail, long now) {
        return mapper.finishOwned(lease, status, detail, now);
    }
    public List<Expected> expected(String partner,String functionalId,String usage,String groupControl) { return mapper.expected(partner,functionalId,usage,groupControl); }
    public List<Expected> forEvents(List<String> events) { return mapper.forEvents(events); }
    @Override
    public int acknowledge(String id,String status,String detail,long now) { return mapper.acknowledge(id,status,detail,now); }
    @Override
    public boolean owns(String id, long now) {
        return mapper.owns(id,now);
    }
    @Override
    public boolean ownsLease(AckLease lease, long now) {
        return mapper.ownsLease(lease, now);
    }
    @Override
    public void releaseToReady(String id, long now) {
        mapper.releaseToReady(id,now);
    }
    @Override
    public boolean releaseToReadyOwned(AckLease lease, long now) {
        return mapper.releaseToReadyOwned(lease, now);
    }
}
