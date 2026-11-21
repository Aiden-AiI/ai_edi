package com.yt.ai.workflow;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.workflow.model.WorkflowGraph;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository.Design;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/workflows/partners/{partner}/{code}")
public class WorkflowDesignController {
    public record Save(int revision, WorkflowGraph graph) {}
    public record Publish(int revision) {}
    private final WorkflowDesignService service;
    public WorkflowDesignController(WorkflowDesignService service) { this.service = service; }
    @GetMapping("/design") public Response<Design> get(@PathVariable String partner, @PathVariable String code) { return ok(service.get(partner, code)); }
    @PutMapping("/design") public Response<Design> save(@PathVariable String partner, @PathVariable String code, @RequestBody Save request) { return ok(service.save(partner, code, request.revision(), request.graph())); }
    @PostMapping("/validate") public Response<WorkflowDesignService.Validation> validate(@PathVariable String partner, @PathVariable String code, @RequestBody WorkflowGraph graph) {
        service.list(partner); return ok(service.validate(code, graph));
    }
    @PostMapping("/publish") public Response<Design> publish(@PathVariable String partner, @PathVariable String code, @RequestBody Publish request) { return ok(service.publish(partner, code, request.revision())); }
    private static <T> Response<T> ok(T data) { return new Response<>("0000", "成功", data); }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) { return ResponseEntity.badRequest().body(new Response<>("400", e.getMessage(), null)); }
    @ExceptionHandler(ResponseStatusException.class) public ResponseEntity<Response<Void>> status(ResponseStatusException e) { return ResponseEntity.status(e.getStatusCode()).body(new Response<>(String.valueOf(e.getStatusCode().value()), e.getReason(), null)); }
}
