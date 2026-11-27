package com.yt.ai.genericworkflow.v1;
import com.yt.ai.domain.genericworkflow.WorkflowRepository;
import com.yt.ai.domain.genericworkflow.CanonicalJson;
import com.fasterxml.jackson.databind.JsonNode;
import com.yt.ai.domain.genericworkflow.WorkflowModel.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.*;

/** Protected by existing AdminAccessFilter. Explicit single-instance recovery, no lease resends. */
@RestController
@RequestMapping("/api/admin/generic-workflows/v1")
@ConditionalOnProperty(name="edi.generic-workflow.v1.enabled",havingValue="true")
public class V1WorkflowController {
    public record Draft(int expectedVersion,Definition definition) {}
    public record Publish(int expectedVersion) {}
    public record Trigger(int revision,String idempotencyKey,JsonNode payload) {}
    public record Reconciliation(Result result,String evidenceNote) {}
    private final V1Runtime runtime;
    public V1WorkflowController(V1Runtime runtime){this.runtime=runtime;}
    @PutMapping("/partners/{partner}/{workflow}") public int save(@PathVariable String partner,@PathVariable String workflow,@RequestBody Draft draft){com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);
        if(!partner.equals(draft.definition().partnerId())||!workflow.equals(draft.definition().code()))throw new IllegalArgumentException("Workflow identity mismatch");return runtime.runner().save(draft.expectedVersion(),draft.definition());}
    @PostMapping("/partners/{partner}/{workflow}/publish") public Revision publish(@PathVariable String partner,@PathVariable String workflow,@RequestBody Publish publish){com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);return runtime.runner().publish(partner,workflow,publish.expectedVersion());}
    @PostMapping("/partners/{partner}/{workflow}/disable") public void disable(@PathVariable String partner,@PathVariable String workflow){com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);runtime.repository().disable(WorkflowRepository.workflowKey(partner,workflow));}
    @PostMapping("/partners/{partner}/{workflow}/run") public WorkflowRepository.Execution run(@PathVariable String partner,@PathVariable String workflow,@RequestBody Trigger trigger){com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);return runtime.runner().run(partner,workflow,trigger.revision(),trigger.idempotencyKey(),trigger.payload());}
    @GetMapping("/partners/{partner}/{workflow}/executions") public List<WorkflowRepository.Execution> history(@PathVariable String partner,@PathVariable String workflow){com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);return runtime.repository().history(WorkflowRepository.workflowKey(partner,workflow));}
    @GetMapping("/partners/{partner}/{workflow}/executions/{id}") public WorkflowRepository.Execution execution(@PathVariable String partner,@PathVariable String workflow,@PathVariable String id){com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);var e=runtime.repository().find(id);if(e==null||!e.workflow().equals(WorkflowRepository.workflowKey(partner,workflow)))throw new ResponseStatusException(HttpStatus.NOT_FOUND);return e;}
    @GetMapping("/partners/{partner}/{workflow}/executions/{id}/attempts") public List<WorkflowRepository.Attempt> attempts(@PathVariable String partner,@PathVariable String workflow,@PathVariable String id){com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);execution(partner,workflow,id);return runtime.repository().attempts(id);}
    @PostMapping("/partners/{partner}/{workflow}/executions/{id}/resume") public WorkflowRepository.Execution resume(@PathVariable String partner,@PathVariable String workflow,@PathVariable String id){com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);execution(partner,workflow,id);return runtime.runner().resume(id);}
    @PostMapping("/partners/{partner}/{workflow}/executions/{id}/nodes/{node}/reconcile") public WorkflowRepository.Execution reconcile(@PathVariable String partner,@PathVariable String workflow,@PathVariable String id,@PathVariable String node,@RequestBody Reconciliation request){com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);execution(partner,workflow,id);return runtime.runner().reconcile(id,node,request.result(),request.evidenceNote());}
    @GetMapping("/partners/{partner}/{workflow}/executions/{id}/audit") public List<JsonNode> audit(@PathVariable String partner,@PathVariable String workflow,@PathVariable String id){com.yt.ai.governance.PartnerScopeFilter.requirePartner(partner);execution(partner,workflow,id);return runtime.repository().audit(id);}
    @PostMapping("/recover") public List<WorkflowRepository.Execution> recover(){return runtime.runner().recover();}
    @ExceptionHandler(IllegalArgumentException.class) @ResponseStatus(HttpStatus.BAD_REQUEST) public Map<String,String> invalid(){return Map.of("error","Invalid V1 request");}
    @ExceptionHandler(IllegalStateException.class) @ResponseStatus(HttpStatus.CONFLICT) public Map<String,String> conflict(){return Map.of("error","V1 state conflict; inspect persisted attempts");}
}
