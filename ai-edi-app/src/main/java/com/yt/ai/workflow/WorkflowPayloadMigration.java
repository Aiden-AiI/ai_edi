package com.yt.ai.workflow;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowPortLogRepository;
import com.yt.ai.infrastructure.storage.WorkflowPayloadFiles;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Service;

/** Explicit bounded migration; never delete a legacy original before its file and SQL pointer are durable. */
@Service
public final class WorkflowPayloadMigration {
    public record Result(String after,int migrated,int skipped,boolean hasMore) {}
    private final IWorkflowPortLogRepository logs; private final WorkflowPayloadFiles files;
    private final Semaphore permit=new Semaphore(1);
    public WorkflowPayloadMigration(IWorkflowPortLogRepository logs,WorkflowPayloadFiles files){this.logs=logs;this.files=files;}
    public Result batch(String after,int limit) throws IOException {
        if(after==null||!after.matches("(?:[a-f0-9]{64})?")||limit<1||limit>20)throw new IllegalArgumentException("迁移批次参数无效；每次1至20条");
        if(!permit.tryAcquire())throw new IllegalArgumentException("原文迁移正在执行，请稍后重试");
        try {
            var ids=logs.legacyPayloadIds(after,limit+1); int migrated=0,skipped=0;String last=after;
            for(String id:ids.subList(0,Math.min(ids.size(),limit))){
                // Read and release one body at a time. The ID query never loads payloads.
                var snapshot=logs.legacyPayload(id);last=id;
                if(snapshot==null){skipped++;continue;}
                byte[] bytes;
                try{bytes=Base64.getDecoder().decode(snapshot.base64());}catch(IllegalArgumentException bad){skipped++;continue;}
                if(bytes.length>WorkflowPayloadFiles.MAX_BYTES||bytes.length!=snapshot.entry().bytes()||!As2FileStore.hash(bytes).equals(snapshot.entry().sha256())){skipped++;continue;}
                String hash=files.put(bytes);
                String preview=new String(Arrays.copyOf(bytes,Math.min(bytes.length,WorkflowPayloadFiles.PREVIEW_BYTES)),snapshot.entry().format().equals("MDN")?StandardCharsets.ISO_8859_1:StandardCharsets.UTF_8);
                if(logs.replaceLegacyPayload(id,snapshot.base64(),preview,hash))migrated++;else skipped++;
            }
            return new Result(last,migrated,skipped,ids.size()>limit);
        } finally{permit.release();}
    }
}
