package com.yt.ai.workflow;

import com.yt.ai.infrastructure.storage.WorkflowPayloadFiles;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
public final class WorkflowPayloadDownloads {
    public record Ticket(String hash,String filename,long bytes,long expires) {}
    private final Map<String,Ticket> tickets=new HashMap<>();
    public synchronized String issue(String hash,String filename,long bytes) {
        long now=System.currentTimeMillis(); tickets.entrySet().removeIf(e->e.getValue().expires()<now);
        if(tickets.size()>=128) throw new IllegalArgumentException("下载链接过多，请稍后重试");
        if(hash==null||!hash.matches("[a-f0-9]{64}")||bytes<0||bytes>WorkflowPayloadFiles.MAX_BYTES)throw new IllegalArgumentException("文件引用无效");
        String id=UUID.randomUUID().toString()+UUID.randomUUID(); tickets.put(id,new Ticket(hash,filename,bytes,now+120000));
        return "/api/workflow-files/download/"+id;
    }
    public synchronized Ticket consume(String id) {
        var value=tickets.remove(id);if(value==null||value.expires()<System.currentTimeMillis())throw new NoSuchElementException("下载链接已过期，请重新打开原文");return value;
    }
}
