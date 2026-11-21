package com.yt.ai.workflow;

import com.yt.ai.api.response.Response;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowPortLogRepository;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import com.yt.ai.inventory846.InventoryFileDownloads;
import com.yt.ai.types.paging.ArchiveTier;
import java.util.*;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/workflows/partners/{partner}/{workflow}/ports/{node}")
public class WorkflowPortLogController {
    private IInventory846Repository inventory;
    private InventoryFileDownloads downloads;
    @Autowired void attachFiles(IInventory846Repository inventory,InventoryFileDownloads downloads){this.inventory=inventory;this.downloads=downloads;}
    private WorkflowPayloadDownloads payloadDownloads;
    @Autowired void attachPayloadDownloads(WorkflowPayloadDownloads value){payloadDownloads=value;}
    private final IWorkflowPortLogRepository logs;
    private final IWorkflowRepository workflows;
    private final PartnerConfigurationService partners;
    private final WorkflowPortHistory history;
    public WorkflowPortLogController(IWorkflowPortLogRepository logs,IWorkflowRepository workflows,PartnerConfigurationService partners,WorkflowPortHistory history) {
        this.logs=logs;this.workflows=workflows;this.partners=partners;this.history=history;
    }
    public record View(List<IWorkflowPortLogRepository.Entry> items,long total,int page,int size,boolean importing,String importError) {}
    private String port(String partner,String workflow,String node) {
        partners.get(partner);
        if(!workflow.matches("[A-Za-z0-9_-]{1,32}")||!node.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("工作流或节点编号无效");
        var design=workflows.get(partner,workflow);
        if(design!=null) {
            for(var graph:Arrays.asList(design.draft(),design.published())) if(graph!=null)
                for(var value:graph.nodes()) if(value.id().equals(node)) return value.port();
            throw new NoSuchElementException("工作流节点不存在");
        }
        var supported=workflow.equals("850")?Set.of("AS2","X12","MAP","REST"):Set.of("WEBHOOK","MAP","X12","AS2");
        if(!Set.of("850","855","856").contains(workflow)||!supported.contains(node)) throw new NoSuchElementException("工作流节点不存在");
        return node;
    }
    @GetMapping("/logs") public Response<View> page(@PathVariable String partner,@PathVariable String workflow,@PathVariable String node,
            @RequestParam String side,@RequestParam(defaultValue="") String search,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size) {
        String port=port(partner,workflow,node);
        if(!Set.of("INPUT","OUTPUT").contains(side)||page<1||page>100000||size<1||size>100||search.length()>128) throw new IllegalArgumentException("端口日志查询参数无效");
        var state=history.request(partner,workflow);
        var result=logs.page(partner,workflow,node,port,side,search.trim(),page,size);
        return new Response<>("0000","成功",new View(result.items(),result.total(),result.page(),result.size(),state.importing(),state.error()));
    }
    public record CursorView(List<IWorkflowPortLogRepository.Entry> items,String nextCursor,boolean hasMore,long since,long until,boolean importing,String importError) {}
    @GetMapping("/logs/cursor") public Response<CursorView> cursor(@PathVariable String partner,@PathVariable String workflow,@PathVariable String node,@RequestParam String side,@RequestParam(defaultValue="") String search,@RequestParam(required=false) String cursor,@RequestParam(required=false) Long since,@RequestParam(required=false) Long until,@RequestParam(defaultValue="20") int size,@RequestParam(defaultValue="ACTIVE") String tier) {
        String port=port(partner,workflow,node);
        if(!Set.of("INPUT","OUTPUT").contains(side)||size<1||size>100||search.length()>128)throw new IllegalArgumentException("端口日志查询参数无效");
        String term=search.trim();var selected=ArchiveTier.parse(tier);
        var page=logs.cursorPage(new IWorkflowPortLogRepository.CursorQuery(partner,workflow,node,port,side,term,cursor,since,until,size,selected));
        var state=selected==ArchiveTier.ACTIVE?history.request(partner,workflow):new WorkflowPortHistory.State(false,"");
        return new Response<>("0000","成功",new CursorView(page.items(),page.nextCursor(),page.hasMore(),page.since(),page.until(),state.importing(),state.error()));
    }
    @GetMapping("/logs/{id}") public Response<IWorkflowPortLogRepository.Snapshot> raw(@PathVariable String partner,@PathVariable String workflow,@PathVariable String node,@PathVariable String id) {
        String port=port(partner,workflow,node);
        if(!id.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("记录编号无效");
        var result=logs.get(partner,workflow,node,port,id);
        if(result==null) throw new NoSuchElementException("该节点的端口记录不存在");
        var file=inventory==null?null:inventory.forLog(id);
        if(file!=null)result=new IWorkflowPortLogRepository.Snapshot(result.entry(),result.body(),null,downloads.issue(file));
        if(result.artifactHash()!=null && payloadDownloads!=null) {
            String extension=result.entry().format().equals("MDN")?"eml":result.entry().format().toLowerCase(Locale.ROOT);
            result=new IWorkflowPortLogRepository.Snapshot(result.entry(),result.body(),null,payloadDownloads.issue(result.artifactHash(),port+"-"+id+"."+extension,result.entry().bytes()),result.artifactHash());
        }
        return new Response<>("0000","成功",result);
    }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) { return ResponseEntity.badRequest().body(new Response<>("400",e.getMessage(),null)); }
    @ExceptionHandler(NoSuchElementException.class) public ResponseEntity<Response<Void>> missing(NoSuchElementException e) { return ResponseEntity.status(404).body(new Response<>("404",e.getMessage(),null)); }
}
