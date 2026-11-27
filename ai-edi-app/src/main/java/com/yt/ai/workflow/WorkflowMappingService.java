package com.yt.ai.workflow;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository;
import com.yt.ai.domain.invoice810.service.Invoice810Validator;
import com.yt.ai.domain.mapping.adapter.repository.IWorkflowMappingRepository;
import com.yt.ai.domain.mapping.service.*;
import com.yt.ai.domain.mapping.service.GenericXmlMappingEngine;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.domain.order855.service.Order855MappedValidator;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.domain.order856.service.Order856MappedTranslator;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.model.valobj.*;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Application orchestration; mapping and format conversion live in the domain. */
@Service
public class WorkflowMappingService {
    private final IWorkflowMappingRepository repository;
    private final IOrder855Repository workflows;
    private final IOrder856Repository shipments;
    private final PartnerConfigurationService partners;
    private IWorkflowRepository designs;
    private IInvoice810Repository invoices;
    @Autowired
    public void attachDraftDesigns(IWorkflowRepository designs) {
        this.designs = designs;
    }
    @Autowired(required = false)
    public void attachInvoices(IInvoice810Repository invoices) {
        this.invoices = invoices;
    }
    @Autowired
    public WorkflowMappingService(IWorkflowMappingRepository repository, IOrder855Repository workflows, PartnerConfigurationService partners, IOrder856Repository shipments) {
        this.shipments = shipments; this.repository = repository; this.workflows = workflows; this.partners = partners;
    }
    public WorkflowMappingService(IWorkflowMappingRepository repository, IOrder855Repository workflows, PartnerConfigurationService partners) {
        this(repository, workflows, partners, null);
    }
    private boolean invoiceWorkflowActive(String partner) {
        return invoices != null && invoices.workflow(partner) != null;
    }
    private void require(String partner, String workflow) {
        partners.get(partner);
        if (workflow.equals("810")) {
            if (invoiceWorkflowActive(partner)) {
                return;
            }
            var design = designs == null ? null : designs.get(partner, workflow);
            var graph = design == null ? null : (design.published() != null ? design.published() : design.draft());
            if (graph == null || !"810".equals(graph.documentType())
                    || graph.nodes().stream().filter(n -> "MAP".equals(n.port())).count() != 1)
                throw new IllegalArgumentException("请先添加810工作流或保存包含一个MAP端口的810设计");
            return;
        }
        if (!(workflow.equals("855") && workflows.workflow(partner) != null) && !(workflow.equals("856") && shipments != null && shipments.workflow(partner) != null)) throw new IllegalArgumentException("请先添加对应工作流及MAP端口");
    }
    public OrderMappingEngine.Config get(String partner, String workflow) {
        require(partner, workflow);
        var c = repository.get(partner, workflow);
        if (c != null) return c;
        if (workflow.equals("810")) {
            if (invoiceWorkflowActive(partner)) return Invoice810MappingPreset.defaults();
            return new OrderMappingEngine.Config(0, List.of(),
                    JsonNodeFactory.instance.objectNode(), "", "", "", "", "", "JSON", null);
        }
        return workflow.equals("856") ? Order856MappingPreset.defaults() : Order855MappingPreset.defaults();
    }
    public OrderMappingEngine.Config save(String partner, String workflow, OrderMappingEngine.Config draft) throws Exception {
        require(partner, workflow);
        OrderMappingEngine.validate(draft);
        if (workflow.equals("855") && !"X12".equals(draft.outputFormat())) throw new IllegalArgumentException("855工作流的下一节点为X12，MAP必须输出X12业务段");
        if (draft.sourceTemplate() == null || draft.sourceTemplate().isBlank()) throw new IllegalArgumentException("请上传来源模板并测试转换");
        preview(partner, workflow, draft.sourceTemplate(), draft); // Same engine and business validation as live webhook.
        if (!repository.save(partner, workflow, draft)) throw new IllegalArgumentException("映射已被修改，请刷新后重试");
        return get(partner, workflow);
    }
    public GenericXmlMappingEngine.Result preview(String partner, String workflow, String input, OrderMappingEngine.Config draft) throws Exception {
        require(partner, workflow);
        var result = GenericXmlMappingEngine.apply(input, draft);
        if ("856".equals(workflow)) {
            var d = delimiters(partner);
            var shipment = Order856MappedTranslator.translate(result.json(), d);
            String output = shipment.segments().stream().map(segment -> segment.tag()+d.element()+String.join(String.valueOf(d.element()),segment.elements())+d.segment()).collect(Collectors.joining("\n"));
            return new GenericXmlMappingEngine.Result(result.sourceXml(), result.targetXml(), result.json(), "X12", output);
        }
        if ("855".equals(workflow)) {
            if (!"X12".equals(draft.outputFormat())) throw new IllegalArgumentException("855 MAP需要输出X12业务段");
            var d = delimiters(partner);
            Order855MappedValidator.validate(MappingFormats.segments(result.json(), d), d);
            return new GenericXmlMappingEngine.Result(result.sourceXml(), result.targetXml(), result.json(), "X12", MappingFormats.x12(result.json(), d));
        }
        if ("810".equals(workflow) && invoiceWorkflowActive(partner) && "JSON".equals(draft.outputFormat()) && result.json().has("ItemLoop")) {
            var d = delimiters(partner);
            var inv = Invoice810Validator.translateAndValidate(result.json(), "", d);
            String output = inv.segments().stream()
                    .map(segment -> segment.tag() + d.element() + String.join(String.valueOf(d.element()), segment.elements()) + d.segment())
                    .collect(Collectors.joining("\n"));
            return new GenericXmlMappingEngine.Result(result.sourceXml(), result.targetXml(), result.json(), "X12", output);
        }
        return result;
    }
    public GenericXmlMappingEngine.Result apply(String partner, String workflow, String input) throws Exception {
        return preview(partner, workflow, input, get(partner, workflow));
    }
    public X12Delimiters delimiters(String partner) {
        var p = partners.get(partner);
        return new X12Delimiters(p.getElementSeparator() == 0 ? '*' : p.getElementSeparator(), p.getSegmentTerminator() == 0 ? '~' : p.getSegmentTerminator(), p.getComponentSeparator() == 0 ? '>' : p.getComponentSeparator(), null);
    }
}
