package com.yt.ai.as2;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.api.response.Response;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import com.yt.ai.domain.translation.service.Order850Translator;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/admin/as2/partners/{code}/order850")
public class Order850Controller {

    private final Order850Runtime orders;

    public Order850Controller(Order850Runtime orders) {
        this.orders = orders;
    }

    private <T> Response<T> ok(T data) {
        return new Response<>("0000", "成功", data);
    }

    public record WorkflowRequest(boolean enabled, int revision) {
    }

    @GetMapping("/workflow")
    public Response<Order850Runtime.Workflow> workflow(@PathVariable String code) throws Exception {
        return ok(orders.workflow(code));
    }

    @PutMapping("/workflow")
    public Response<Order850Runtime.Workflow> workflow(@PathVariable String code, @RequestBody WorkflowRequest request) throws Exception {
        return ok(orders.configureWorkflow(code, request.enabled(), request.revision()));
    }

    @GetMapping("/runs")
    public Response<List<Order850Runtime.Run>> runs(@PathVariable String code) throws Exception {
        return ok(orders.runs(code));
    }

    @GetMapping("/config")
    public Response<Order850Runtime.ConfigurationView> config(@PathVariable String code) throws Exception {
        return ok(orders.configuration(code));
    }

    @PutMapping("/config")
    public Response<Order850Runtime.ConfigurationView> config(@PathVariable String code, @RequestBody Order850Runtime.Configuration c) throws Exception {
        return ok(orders.configure(code, c));
    }

    @GetMapping("/workflow/http")
    public Response<Order850Runtime.HttpNodeView> http(@PathVariable String code) throws Exception {
        return ok(orders.httpConfiguration(code));
    }

    @PutMapping("/workflow/http")
    public Response<Order850Runtime.HttpNodeView> http(@PathVariable String code, @RequestBody Order850Runtime.HttpNode n) throws Exception {
        return ok(orders.configureHttp(code, n));
    }

    @GetMapping("/workflow/mapping")
    public Response<OrderMappingEngine.Config> mapping(@PathVariable String code) throws Exception {
        return ok(orders.mapConfiguration(code));
    }

    @PutMapping("/workflow/mapping")
    public Response<OrderMappingEngine.Config> mapping(@PathVariable String code, @RequestBody OrderMappingEngine.Config c) throws Exception {
        return ok(orders.configureMap(code, c));
    }

    @PostMapping(value = "/workflow/mapping/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Response<Order850Runtime.MappingPreview> mapPreview(@PathVariable String code, @RequestParam MultipartFile file, @RequestParam String rules) throws Exception {
        if (file.getSize() > 8 * 1024 * 1024)
            throw new IllegalArgumentException("文件最大8MiB");
        return ok(orders.previewMap(code, file.getBytes(), new ObjectMapper().readValue(rules, OrderMappingEngine.Config.class)));
    }

    @PostMapping(value = "/workflow/mapping/source-template", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Response<Order850Runtime.MappingPreview> mapSource(@PathVariable String code, @RequestParam MultipartFile file) throws Exception {
        if (file.getSize() < 1 || file.getSize() > 256 * 1024)
            throw new IllegalArgumentException("源模板最大256KiB");
        return ok(orders.sourceTemplate(code, file.getBytes()));
    }

    @PostMapping(value = "/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Response<Order850Translator.Translation> preview(@PathVariable String code, @RequestParam MultipartFile file) throws Exception {
        if (file.getSize() > 8 * 1024 * 1024)
            throw new IllegalArgumentException("850文件不能超过8MiB");
        return ok(orders.preview(code, file.getBytes()));
    }

    @GetMapping("/jobs")
    public Response<List<Order850Runtime.Job>> jobs(@PathVariable String code) throws Exception {
        return ok(orders.jobs(code));
    }

    @GetMapping("/sources")
    public Response<List<Order850Runtime.Source>> sources(@PathVariable String code) throws Exception {
        return ok(orders.sources(code));
    }

    public record BatchRequest(List<String> ids, boolean confirmed) {
    }

    @PostMapping("/jobs/push-batch")
    public Response<List<Order850Runtime.Job>> pushBatch(@PathVariable String code, @RequestBody BatchRequest request) throws Exception {
        return ok(orders.pushBatch(code, request.ids(), request.confirmed()));
    }

    public record Confirmation(boolean confirmed) {
    }

    @PostMapping("/jobs/{id}/push")
    public Response<Order850Runtime.Job> push(@PathVariable String code, @PathVariable String id, @RequestBody Confirmation confirm) throws Exception {
        return ok(orders.push(code, id, confirm.confirmed()));
    }
}
