package com.yt.ai.workflow;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.api.response.Response;
import com.yt.ai.as2.Order850Runtime;
import com.yt.ai.domain.mapping.service.*;
import com.yt.ai.domain.mapping.service.GenericXmlMappingEngine;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import com.yt.ai.domain.order856.service.Order856MappedTranslator;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/admin/as2/partners/{code}/workflows/{workflow}/mapping")
public class WorkflowMappingController {
    private final WorkflowMappingService mapping;
    private final Order850Runtime orders;
    private final PartnerConfigurationService partners;
    private final ObjectMapper json;
    public WorkflowMappingController(WorkflowMappingService mapping, Order850Runtime orders, PartnerConfigurationService partners, ObjectMapper json) {
        this.mapping = mapping; this.orders = orders; this.partners = partners; this.json = json;
    }
    @GetMapping public Response<OrderMappingEngine.Config> get(@PathVariable String code, @PathVariable String workflow) throws Exception {
        return ok(workflow.equals("850") ? Order850MappingPreset.forEditor(orders.mapConfiguration(code)) : mapping.get(code, workflow));
    }
    @PutMapping public Response<OrderMappingEngine.Config> save(@PathVariable String code, @PathVariable String workflow, @RequestBody OrderMappingEngine.Config draft) throws Exception {
        return ok(workflow.equals("850") ? orders.configureMap(code, draft) : mapping.save(code, workflow, draft));
    }
    @PostMapping("/source-template") public Response<Order850Runtime.MappingPreview> source(@PathVariable String code, @PathVariable String workflow, @RequestParam MultipartFile file) throws Exception {
        String input = text(file, 262144);
        if (workflow.equals("850") && !input.stripLeading().startsWith("{")) return ok(orders.sourceTemplate(code, file.getBytes()));
        get(code, workflow);
        return ok(new Order850Runtime.MappingPreview(MappingFormats.source(input), "", List.of(), "JSON", ""));
    }
    @PostMapping("/target-template") public Response<MappingFormats.Target> target(@PathVariable String code, @PathVariable String workflow, @RequestParam MultipartFile file) throws Exception {
        get(code, workflow);
        if(workflow.equals("856")) return ok(new MappingFormats.Target(Order856MappedTranslator.templateFromX12(text(file,65536)),"JSON",null));
        return ok(MappingFormats.x12Template(text(file, 65536)));
    }
    @PostMapping("/preview") public Response<Order850Runtime.MappingPreview> preview(@PathVariable String code, @PathVariable String workflow, @RequestParam MultipartFile file, @RequestParam String rules) throws Exception {
        var draft = json.readValue(rules, OrderMappingEngine.Config.class);
        var input = text(file, workflow.equals("850") ? 8 * 1024 * 1024 : 262144);
        if (workflow.equals("850") && !"X12".equals(draft.outputFormat()) && !input.stripLeading().startsWith("{")) return ok(orders.previewMap(code, file.getBytes(), draft));
        GenericXmlMappingEngine.Result result;
        if (workflow.equals("850")) { partners.get(code); result = GenericXmlMappingEngine.apply(input, draft); }
        else result = mapping.preview(code, workflow, input, draft);
        return ok(new Order850Runtime.MappingPreview(result.sourceXml(), result.targetXml(), List.of(), result.outputFormat(), result.output()));
    }
    private String text(MultipartFile file, int max) throws Exception {
        if (file.getSize() < 1 || file.getSize() > max) throw new IllegalArgumentException("模板/样本为空或超出大小限制");
        return new String(file.getBytes(), StandardCharsets.UTF_8);
    }
    private <T> Response<T> ok(T data) { return new Response<>("0000", "成功", data); }
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Response<Void>> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(new Response<>("400", error.getMessage(), null));
    }
}
