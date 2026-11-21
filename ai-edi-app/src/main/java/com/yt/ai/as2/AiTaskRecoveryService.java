package com.yt.ai.as2;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository;
import com.yt.ai.domain.ai.service.AiTaskRecoveryPolicy;
import com.yt.ai.as2.runtime.AgentConversationLease;
import com.yt.ai.as2.runtime.AgentDispatchService;
import com.yt.ai.as2.runtime.AgentTaskEventJournal;
import java.time.Instant;
import java.util.Set;
import org.springframework.stereotype.Service;

/** Application orchestration: keyset batches + domain transition + optimistic repository write. */
@Service
public class AiTaskRecoveryService {
    private final IAiRecordRepository records;
    private final ObjectMapper json;
    public AiTaskRecoveryService(IAiRecordRepository records, ObjectMapper json) { this.records = records; this.json = json; }
    public void interruptAgentMessages() { recover("MESSAGE", null, true); }
    public void expireTasks(long cutoff) { recover("MESSAGE", null, false); recover(null, cutoff, false); }
    private void recover(String kind, Long cutoff, boolean restarted) {
        String afterId = "";
        while (true) {
            var batch = records.recoveryBatch(kind, cutoff, afterId, 200);
            if (batch.isEmpty()) return;
            for (var record : batch) {
                try {
                    var current = json.readValue(record.documentJson(), ObjectNode.class);
                    if (record.kind().equals("MESSAGE") && Set.of("QUEUED", "RUNNING").contains(current.path("status").asText())) {
                        String leaseJson = records.get(AgentConversationLease.KIND, AgentConversationLease.key(current.path("conversationId").asText()));
                        if ("QUEUED".equals(current.path("status").asText())) {
                            String dispatchJson = records.get(AgentDispatchService.KIND, AgentDispatchService.key(record.id()));
                            if (dispatchJson != null) {
                                var dispatch = json.readValue(dispatchJson, AgentDispatchService.Dispatch.class);
                                boolean waiting = dispatch.version() == 1 && "READY".equals(dispatch.status())
                                        && record.id().equals(dispatch.taskId())
                                        && current.path("conversationId").asText().equals(dispatch.conversationId());
                                if (waiting && (leaseJson == null || !record.id().equals(json.readValue(leaseJson, AgentConversationLease.Lease.class).taskId()))) {
                                    afterId = record.id();
                                    continue;
                                }
                            }
                        }
                        if (leaseJson == null && !restarted && cutoff == null) { afterId = record.id(); continue; }
                        if (leaseJson != null) {
                            var lease = json.readValue(leaseJson, AgentConversationLease.Lease.class);
                            if (lease.taskId().equals(record.id()) && lease.expiresAt() > System.currentTimeMillis()) {
                                afterId = record.id();
                                continue;
                            }
                        }
                    }
                    var next = AiTaskRecoveryPolicy.interrupt(record.kind(), current, restarted, Instant.now());
                    if (next != null) {
                        String nextJson=json.writeValueAsString(next);
                        records.transaction(()-> {
                            if(records.replace(record.kind(),record.id(),record.documentJson(),nextJson) && record.kind().equals("MESSAGE"))
                                new AgentTaskEventJournal(records,json).record(current,next,true);
                            return null;
                        });
                    }
                } catch (JsonProcessingException ex) {
                    throw new IllegalStateException("AI记录格式无效，无法恢复任务：" + record.id(), ex);
                }
                afterId = record.id();
            }
        }
    }
}
