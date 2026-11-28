package com.yt.ai.infrastructure.adapter.repository;

import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.infrastructure.dao.Inventory846Mapper;

import org.springframework.stereotype.Repository;

import java.util.List;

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

    public void recover() {
        mapper.recover();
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
