package com.yt.ai.workflow;

import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository.Design;
import com.yt.ai.domain.workflow.model.WorkflowGraph;
import com.yt.ai.domain.workflow.service.WorkflowGraphPolicy;
import com.yt.ai.domain.workflow.service.Order855GraphUpgrade;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class WorkflowDesignService {
    public record Validation(boolean executable, String detail) {}
    private final IWorkflowRepository repository;
    private final PartnerConfigurationService partners;
    private final Map<String, WorkflowExecutionAdapter> adapters;
    public WorkflowDesignService(IWorkflowRepository repository, PartnerConfigurationService partners, List<WorkflowExecutionAdapter> adapters) {
        this.repository = repository; this.partners = partners;
        this.adapters = adapters.stream().collect(Collectors.toUnmodifiableMap(WorkflowExecutionAdapter::documentType, Function.identity()));
    }
    public List<Design> list(String partner) { partners.get(partner); return repository.list(partner).stream().map(design -> upgrade(partner, design)).toList(); }
    public Design get(String partner, String code) { partners.get(partner); return upgraded(partner, code); }
    public Design save(String partner, String code, int revision, WorkflowGraph graph) {
        partners.get(partner); WorkflowGraphPolicy.validateDraft(code, graph);
        if (revision < 0) throw new IllegalArgumentException("版本无效");
        if (!repository.save(partner, code, revision, new WorkflowGraph(graph.name(), graph.documentType(), graph.nodes(), graph.edges()))) throw conflict();
        return repository.get(partner, code);
    }
    public Validation validate(String code, WorkflowGraph graph) {
        WorkflowGraphPolicy.validateDraft(code, graph);
        var adapter = adapters.get(graph.documentType());
        if (adapter == null) return new Validation(false, "该单据尚无执行适配器，可保存草稿；实现解析、映射和发送后再发布");
        // Current dispatch routing has one live workflow per partner/document type.
        if (!code.equals(graph.documentType())) return new Validation(false, "当前单据执行器使用与单据类型相同的工作流编号（" + graph.documentType() + "）");
        try { adapter.validate(graph); return new Validation(true, "链路校验通过，可发布至现有单据执行器"); }
        catch (IllegalArgumentException e) { return new Validation(false, e.getMessage()); }
    }
    public Design publish(String partner, String code, int revision) {
        partners.get(partner);
        var design = upgraded(partner, code);
        if (design == null || design.revision() != revision) throw conflict();
        var result = validate(code, design.draft());
        if (!result.executable()) throw new IllegalArgumentException(result.detail());
        var adapter = adapters.get(design.draft().documentType());
        if (!repository.publish(partner, code, revision, () -> { adapter.activate(partner); return null; })) throw conflict();
        return repository.get(partner, code);
    }
    private Design upgraded(String partner, String code) {
        return upgrade(partner, repository.get(partner, code));
    }
    private Design upgrade(String partner, Design initial) {
        var design = initial;
        for (int attempt = 0; attempt < 3; attempt++) {
            if (design == null) return null;
            var draft = Order855GraphUpgrade.upgrade(design.draft());
            var published = Order855GraphUpgrade.upgrade(design.published());
            if (draft == design.draft() && published == design.published()) return design;
            if (repository.upgrade(partner, design.code(), design.revision(), draft, published)) return repository.get(partner, design.code());
            design = repository.get(partner, design.code());
        }
        throw conflict();
    }
    private ResponseStatusException conflict() { return new ResponseStatusException(HttpStatus.CONFLICT, "工作流已被修改，请重新加载后保存；本地修改仍保留"); }
}
