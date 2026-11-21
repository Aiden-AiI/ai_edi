package com.yt.ai.as2;
import com.yt.ai.api.response.Response;
import com.yt.ai.as2.intent.IntentRecognitionService;
import com.yt.ai.as2.runtime.AgentMemoryService;
import com.yt.ai.as2.runtime.AgentModelPolicyService;
import com.yt.ai.as2.runtime.AgentResumeService;
import com.yt.ai.as2.runtime.AgentTaskEventJournal;
import com.yt.ai.as2.runtime.AgentRetentionService;
import com.yt.ai.as2.runtime.AgentArchiveService;
import com.yt.ai.domain.ai.model.AgentTelemetry;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository.ArchiveUsage;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository.ArchiveRun;
import com.yt.ai.domain.ai.adapter.repository.IAiRecordRepository.ArchiveCheckPage;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api/admin/ai")
public class AgentRuntimeController {
    private final AgentRuntimeService runtime;
    private final ExternalMcpService external;
    private final EdiAgentService agent;
    private AgentModelPolicyService modelPolicy;
    private AgentMemoryService memories;
    private AgentRetentionService retention;
    private AgentArchiveService archive;
    @Autowired void attachRetention(AgentRetentionService service) { retention=service; }
    @Autowired void attachArchive(AgentArchiveService service) { archive=service; }
    @GetMapping("/agent/archive/config") public Response<AgentArchiveService.Policy> archiveConfig() { return ok(archive.policy()); }
    @GetMapping("/agent/archive/stats") public Response<List<ArchiveUsage>> archiveStats() { return ok(archive.usage()); }
    @GetMapping("/agent/archive/runs") public Response<List<ArchiveRun>> archiveRuns(@RequestParam(defaultValue="20") int limit) { return ok(archive.runs(limit)); }
    @GetMapping("/agent/archive/verify") public Response<ArchiveCheckPage> archiveVerify(@RequestParam String batchId,@RequestParam(defaultValue="") String cursor,@RequestParam(defaultValue="50") int limit) { return ok(archive.verify(batchId,cursor,limit)); }
    @GetMapping("/agent/execution-capacity") public Response<EdiAgentService.ExecutionCapacity> executionCapacity() { return ok(agent.executionCapacity()); }
    @GetMapping("/agent/archive") public Response<AgentArchiveService.Batch> archivePreview(@RequestParam String kind,@RequestParam(defaultValue="") String cursor,@RequestParam(defaultValue="50") int limit) { return ok(archive.batch(kind,cursor,limit,true)); }
    @PostMapping("/agent/archive") public Response<AgentArchiveService.Batch> archiveRun(@RequestParam String kind,@RequestParam(defaultValue="") String cursor,@RequestParam(defaultValue="50") int limit) { return ok(archive.batch(kind,cursor,limit,false)); }
    @GetMapping("/agent/retention") public Response<AgentRetentionService.Batch> retention(@RequestParam String kind,@RequestParam(defaultValue="") String cursor,@RequestParam(defaultValue="50") int limit) { return ok(retention.batch(kind,cursor,limit,true)); }
    @PostMapping("/agent/retention") public Response<AgentRetentionService.Batch> retain(@RequestParam String kind,@RequestParam(defaultValue="") String cursor,@RequestParam(defaultValue="50") int limit) { return ok(retention.batch(kind,cursor,limit,false)); }
    @Autowired
    void attachMemory(AgentMemoryService memory) { memories=memory; }
    @GetMapping("/agent/memory") public Response<List<AgentMemoryService.Entry>> memory(@RequestParam(defaultValue="GLOBAL") String scope) { return ok(memories.list(scope)); }
    @PutMapping("/agent/memory") public Response<AgentMemoryService.Entry> memory(@RequestBody AgentMemoryService.Save input) { return ok(memories.save(input)); }
    @DeleteMapping("/agent/memory/{key}") public Response<Boolean> deleteMemory(@PathVariable String key,@RequestParam String scope,@RequestParam int revision) { return ok(memories.delete(scope,key,revision)); }
    @Autowired
    void attachModelPolicy(AgentModelPolicyService policy) { modelPolicy=policy; }
    @GetMapping("/agent/model-policy") public Response<AgentModelPolicyService.Settings> modelPolicy() { return ok(modelPolicy.settings()); }
    @PutMapping("/agent/model-policy") public Response<AgentModelPolicyService.Settings> modelPolicy(@RequestBody AgentModelPolicyService.Settings settings) { return ok(modelPolicy.save(settings)); }
    public AgentRuntimeController(AgentRuntimeService runtime,ExternalMcpService external,EdiAgentService agent) { this.runtime=runtime;this.external=external;this.agent=agent; }
    private <T> Response<T> ok(T data) { return new Response<>("0000","成功",data); }
    @GetMapping("/conversations/{id}/messages/{messageId}/evidence/{evidenceId}") public Response<AgentTelemetry.Evidence> evidence(@PathVariable String id,@PathVariable String messageId,@PathVariable String evidenceId,@RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="3500") int limit) { return ok(agent.evidence(id,messageId,evidenceId,offset,limit)); }
    @GetMapping("/conversations/{id}/messages/{messageId}/events") public Response<AgentTaskEventJournal.Page> events(@PathVariable String id,@PathVariable String messageId,@RequestParam(defaultValue="0") long afterSequence,@RequestParam(defaultValue="50") int limit) { return ok(agent.taskEvents(id,messageId,afterSequence,limit)); }
    @GetMapping("/conversations/{id}/messages/{messageId}/states") public Response<AgentTaskEventJournal.StatePage> states(@PathVariable String id,@PathVariable String messageId,@RequestParam String kind,@RequestParam(defaultValue="0") int afterSequence,@RequestParam(defaultValue="50") int limit) { return ok(agent.taskStates(id,messageId,kind,afterSequence,limit)); }
    @GetMapping("/conversations/{id}/messages/{messageId}/model-usage") public Response<List<AgentTelemetry.ModelCall>> modelUsage(@PathVariable String id,@PathVariable String messageId) { return ok(agent.modelUsage(id,messageId)); }
    @GetMapping("/agent/settings") public Response<AgentRuntimeService.Config> settings() { return ok(runtime.config()); }
    @PutMapping("/agent/settings") public Response<AgentRuntimeService.Config> save(@RequestBody AgentRuntimeService.Config c) { return ok(runtime.save(c)); }
    @GetMapping("/agent/intent/settings") public Response<IntentRecognitionService.Settings> intentSettings() { return ok(agent.intentSettings()); }
    @PutMapping("/agent/intent/settings") public Response<IntentRecognitionService.Settings> saveIntentSettings(@RequestBody IntentRecognitionService.Settings settings) { return ok(agent.saveIntentSettings(settings)); }
    @GetMapping("/agent/tools") public Response<List<AgentRuntimeService.Tool>> tools() { var result=new ArrayList<>(agent.builtInTools());result.addAll(external.agentTools());return ok(result); }
    @GetMapping("/mcp/servers") public Response<List<ExternalMcpService.View>> servers() { return ok(external.list()); }
    @PutMapping("/mcp/servers") public Response<ExternalMcpService.View> server(@RequestBody ExternalMcpService.Config c) { return ok(external.save(c)); }
    @GetMapping("/mcp/servers/{id}/tools") public Response<ExternalMcpService.Catalog> catalog(@PathVariable String id) { return ok(external.catalog(id)); }
    @PostMapping("/mcp/servers/{id}/discover") public Response<ExternalMcpService.Catalog> discover(@PathVariable String id) throws Exception { return ok(external.discover(id)); }
    @PostMapping("/conversations/{id}/messages/{messageId}/cancel") public Response<EdiAgentService.Message> cancel(@PathVariable String id,@PathVariable String messageId) { return ok(agent.cancel(id,messageId)); }
    @GetMapping("/conversations/{id}/messages/{messageId}/resume") public Response<AgentResumeService.Availability> resumeStatus(@PathVariable String id,@PathVariable String messageId) { return ok(agent.resumeStatus(id,messageId)); }
    @PostMapping("/conversations/{id}/messages/{messageId}/resume") public Response<EdiAgentService.Message> resume(@PathVariable String id,@PathVariable String messageId) { return ok(agent.resume(id,messageId)); }
}
