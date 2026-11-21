package com.yt.ai.genericworkflow;

import com.fasterxml.jackson.databind.*;
import com.yt.ai.api.response.Response;
import com.yt.ai.domain.genericworkflow.WorkflowModel.Definition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.web.server.ResponseStatusException;
import java.io.*;
import java.util.*;

@RestController
@RequestMapping("/api/admin/generic-workflows")
@ConditionalOnProperty(name="edi.generic-workflow.enabled",havingValue="true")
public class GenericWorkflowController {
    public record Save(int revision,Definition definition){}
    public record Version(int revision){}
    public record TestRun(int revision,String idempotencyKey,JsonNode payload){}
    private final GenericWorkflowService service;private final GenericFileStore store;private final ObjectMapper json;
    public GenericWorkflowController(GenericWorkflowService service,GenericFileStore store,ObjectMapper json){this.service=service;this.store=store;this.json=json;}
    @GetMapping("/capabilities") public Response<Map<String,Object>> capabilities(){return ok(Map.of("mode","TEST_ONLY","connectors",BuiltinConnectorIds.IDS,"maxPayloadBytes",262144));}
    @GetMapping("/templates/invoice") public Response<JsonNode> template()throws IOException {try(var input=getClass().getResourceAsStream("/generic-workflow/invoice-workflow.json")){return ok(json.readTree(input));}}
    @GetMapping("/samples/invoice") public Response<JsonNode> sample()throws IOException {try(var input=getClass().getResourceAsStream("/generic-workflow/invoice-sample.json")){return ok(json.readTree(input));}}
    @PutMapping("/schemas/{id}/{revision}") public Response<JsonNode> schema(@PathVariable String id,@PathVariable int revision,@RequestBody JsonNode document){store.register(id,revision,document);return ok(store.get(id,revision));}
    @GetMapping("/schemas/{id}/{revision}") public Response<JsonNode> schema(@PathVariable String id,@PathVariable int revision){return ok(store.get(id,revision));}
    @GetMapping("/partners/{partner}/{code}") public Response<JsonNode> get(@PathVariable String partner,@PathVariable String code){return ok(service.get(partner,code));}
    @PutMapping("/partners/{partner}/{code}") public Response<JsonNode> save(@PathVariable String partner,@PathVariable String code,@RequestBody Save request){return ok(service.save(partner,code,request.revision(),request.definition()));}
    @PostMapping("/partners/{partner}/{code}/validate") public Response<JsonNode> validate(@PathVariable String partner,@PathVariable String code,@RequestBody Version request){return ok(service.validate(partner,code,request.revision()));}
    @PostMapping("/partners/{partner}/{code}/publish") public Response<JsonNode> publish(@PathVariable String partner,@PathVariable String code,@RequestBody Version request){return ok(service.publish(partner,code,request.revision()));}
    @PostMapping("/partners/{partner}/{code}/disable") public Response<JsonNode> disable(@PathVariable String partner,@PathVariable String code,@RequestBody Version request){return ok(service.disable(partner,code,request.revision()));}
    @PostMapping({"/partners/{partner}/{code}/test","/partners/{partner}/{code}/webhook-test"}) public Response<JsonNode> run(@PathVariable String partner,@PathVariable String code,@RequestBody TestRun request){return ok(service.run(partner,code,request.revision(),request.idempotencyKey(),request.payload()));}
    @GetMapping("/partners/{partner}/{code}/executions") public Response<List<JsonNode>> history(@PathVariable String partner,@PathVariable String code){return ok(service.history(partner,code));}
    @GetMapping("/partners/{partner}/{code}/executions/{id}") public Response<JsonNode> execution(@PathVariable String partner,@PathVariable String code,@PathVariable String id){return ok(service.execution(partner,code,id));}
    @GetMapping("/partners/{partner}/{code}/executions/{id}/artifacts/{artifact}") public Response<JsonNode> artifact(@PathVariable String partner,@PathVariable String code,@PathVariable String id,@PathVariable String artifact){return ok(service.artifact(partner,code,id,artifact));}
    private static <T> Response<T> ok(T data){return new Response<>("0000","成功",data);}
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Response<Void>> invalid(IllegalArgumentException error){return ResponseEntity.badRequest().body(new Response<>("400",error.getMessage(),null));}
    @ExceptionHandler(ResponseStatusException.class) public ResponseEntity<Response<Void>> status(ResponseStatusException error){return ResponseEntity.status(error.getStatusCode()).body(new Response<>(String.valueOf(error.getStatusCode().value()),error.getReason(),null));}
    private static class BuiltinConnectorIds {static final List<String> IDS=List.of("mock-as2-success","mock-as2-failed","mock-as2-unconfirmed");}
}
