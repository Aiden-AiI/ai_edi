package com.yt.ai.inventory846;

import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository.Artifact;

import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Short-lived single-use download capability; never puts the admin/Webhook credential into a URL.
 */
@Service
public class InventoryFileDownloads {
    private record Ticket(Artifact artifact, long expires) {}

    private final Map<String, Ticket> tickets = new HashMap<>();

    public synchronized String issue(Artifact artifact) {
        long now = System.currentTimeMillis();
        tickets.entrySet().removeIf(e -> e.getValue().expires() < now);
        if (tickets.size() >= 128) throw new IllegalArgumentException("下载链接过多，请稍后重试");
        String id = UUID.randomUUID().toString() + UUID.randomUUID().toString();
        tickets.put(id, new Ticket(artifact, now + 120000));
        return "/api/inventory-files/download/" + id;
    }

    public synchronized Artifact consume(String id) {
        var ticket = tickets.remove(id);
        if (ticket == null || ticket.expires() < System.currentTimeMillis())
            throw new NoSuchElementException("下载链接已过期，请重新打开原文");
        return ticket.artifact();
    }
}
