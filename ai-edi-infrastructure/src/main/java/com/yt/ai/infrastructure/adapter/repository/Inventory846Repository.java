package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.infrastructure.dao.Inventory846Mapper;

import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.OptionalLong;

@Repository
public class Inventory846Repository implements IInventory846Repository {
    private final Inventory846Mapper mapper;

    public Inventory846Repository(Inventory846Mapper mapper) {
        this.mapper = mapper;
    }

    public Configuration configuration(String p) {
        return mapper.configuration(p);
    }

    public void attach(String p) {
        mapper.attach(p);
    }

    public boolean configure(String p, int revision, Configuration c) {
        return mapper.configure(p, revision, c);
    }

    public Job createOrGet(Job j) {
        return mapper.createOrGet(j);
    }

    public Job get(String p, String id) {
        return mapper.get(p, id);
    }

    public Job forEvent(String p, String event) {
        return mapper.forEvent(p, event);
    }

    public Page page(String p, String search, int page, int size) {
        return mapper.page(p, search, page, size);
    }

    @Override
    public Page page(String p, String search, int page, int size, java.util.Set<String> allowedPartners) {
        return mapper.page(p, search, page, size, allowedPartners);
    }

    public List<Job> pending() {
        return mapper.pending();
    }

    public boolean transition(
            String id, String from, String to, long items, String detail, String event) {
        return mapper.transition(id, from, to, items, detail, event);
    }

    @Override
    public OptionalLong claimWithLease(
            String id,
            String from,
            String to,
            String owner,
            long now,
            long leaseUntil,
            long items,
            String detail,
            String event) {
        return mapper.claimWithLease(id, from, to, owner, now, leaseUntil, items, detail, event);
    }

    @Override
    public boolean renewLease(String id, String owner, long fencingToken, long now, long newLeaseUntil) {
        return mapper.renewLease(id, owner, fencingToken, now, newLeaseUntil);
    }

    @Override
    public boolean finishOwned(
            String id,
            String owner,
            long fencingToken,
            String from,
            String to,
            long items,
            String detail,
            String event) {
        return mapper.finishOwned(id, owner, fencingToken, from, to, items, detail, event);
    }

    @Override
    public boolean completeAsyncMdn(String partner, String eventId, String toStatus, String detail) {
        return mapper.completeAsyncMdn(partner, eventId, toStatus, detail);
    }

    public void recover() {
        mapper.recover();
    }

    @Override
    public void recover(long now) {
        mapper.recover(now);
    }

    @Override
    public List<ExpiredJob> recoverAndReport(long now) {
        return mapper.recoverAndReport(now);
    }

    public void artifact(Artifact a) {
        mapper.artifact(a);
    }

    public Artifact artifact(String p, String j, String stage) {
        return mapper.artifact(p, j, stage);
    }

    public Artifact artifact(String id) {
        return mapper.artifact(id);
    }

    public void link(String l, String a) {
        mapper.link(l, a);
    }

    public Artifact forLog(String l) {
        return mapper.forLog(l);
    }
}
