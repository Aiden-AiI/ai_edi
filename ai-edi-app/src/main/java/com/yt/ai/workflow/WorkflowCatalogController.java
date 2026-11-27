package com.yt.ai.workflow;

import com.yt.ai.api.response.Response;
import com.yt.ai.as2.Order850Runtime;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.domain.invoice810.adapter.repository.IInvoice810Repository;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.domain.order856.adapter.repository.IOrder856Repository;
import com.yt.ai.domain.workflow.service.WorkflowGraphPolicy;
import com.yt.ai.inventory846.Inventory846Service;
import com.yt.ai.invoice810.Invoice810Service;
import com.yt.ai.order855.Order855Service;
import com.yt.ai.order856.Order856Service;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Published ports drive partner configuration; draft nodes never expose runnable ports. */
@RestController
@RequestMapping("/api/admin/workflows/partners/{code}")
public class WorkflowCatalogController {
    public record View(String code, String name, boolean installed, boolean enabled, int revision, List<String> nodes) {}
    public record Update(boolean enabled, int revision) {}
    private Inventory846Service inventory;
    @Autowired void attachInventory(Inventory846Service inventory){this.inventory=inventory;}
    private Invoice810Service invoices;
    @Autowired(required = false) public void attachInvoices(Invoice810Service invoices){this.invoices=invoices;}
    private final Order850Runtime orders;
    private final Order855Service confirmations;
    private final WorkflowDesignService designs;
    private final Order856Service shipments;
    public WorkflowCatalogController(Order850Runtime orders, Order855Service confirmations, WorkflowDesignService designs, Order856Service shipments) {
        this.shipments = shipments; this.orders = orders;
        this.confirmations = confirmations;
        this.designs = designs;
    }
    @GetMapping public Response<List<View>> list(@PathVariable String code) throws Exception {
        var order = orders.workflow(code);
        var confirmation = confirmations.workflow(code);
        var result = new ArrayList<View>(List.of(
                new View("850", "850 订单接收", true, order.enabled(), order.revision(), order.nodes()),
                new View("855", "855 订单确认", confirmation != null, confirmation != null && confirmation.enabled(), confirmation == null ? 0 : confirmation.revision(), List.of("WEBHOOK", "MAP", "X12", "AS2"))));
        var shipment = shipments.workflow(code);
        result.add(new View("856","856 发货通知",shipment!=null,shipment!=null&&shipment.enabled(),shipment==null?0:shipment.revision(),List.of("WEBHOOK","MAP","X12","AS2")));
        var stock=inventory.configuration(code);
        result.add(new View("846","846 库存同步",stock.installed(),stock.enabled(),stock.revision(),List.of("WEBHOOK","CSV","MAP","X12","AS2")));
        if (invoices != null) {
            var inv = invoices.workflow(code);
            result.add(new View("810", "810 发票开具", inv != null, inv != null && inv.enabled(), inv == null ? 0 : inv.revision(), List.of("WEBHOOK", "MAP", "X12", "AS2")));
        }
        for (var design : designs.list(code)) {
            var index = IntStream.range(0, result.size()).filter(i -> result.get(i).code().equals(design.code())).findFirst();
            if (index.isPresent()) {
                var old = result.get(index.getAsInt());
                var graph = design.published();
                result.set(index.getAsInt(), new View(old.code(), graph == null ? old.name() : graph.name(), old.installed(), old.enabled(), old.revision(), graph == null ? old.nodes() : WorkflowGraphPolicy.executionOrder(graph)));
            } else {
                result.add(new View(design.code(), design.draft().name(), false, false, 0, List.of()));
            }
        }
        return new Response<>("0000", "成功", result);
    }
    @PutMapping("/846") public Response<IInventory846Repository.Configuration> updateInventory(@PathVariable String code,@RequestBody Update input){var c=inventory.configuration(code);return new Response<>("0000","成功",inventory.configure(code,input.revision(),input.enabled(),c.webhookEnabled(),c.autoSend(),c.profile()));}
    @PostMapping("/855") public Response<Order855Service.ConfigurationView> attach(@PathVariable String code) {
        confirmations.attachWorkflow(code);
        return new Response<>("0000", "855工作流已添加；Webhook接收及自动发送仍按端口配置控制", confirmations.configuration(code));
    }
    @PutMapping("/855") public Response<IOrder855Repository.Workflow> update(@PathVariable String code, @RequestBody Update input) {
        return new Response<>("0000", "成功", confirmations.updateWorkflow(code, input.enabled(), input.revision()));
    }
    @PostMapping("/856") public Response<Order856Service.ConfigurationView> attachShipment(@PathVariable String code) {
        shipments.attachWorkflow(code);
        return new Response<>("0000","856工作流已添加；接收和自动发送默认关闭",shipments.configuration(code));
    }
    @PutMapping("/856") public Response<IOrder856Repository.Workflow> updateShipment(@PathVariable String code,@RequestBody Update input) {
        return new Response<>("0000","成功",shipments.updateWorkflow(code,input.enabled(),input.revision()));
    }
    @PostMapping("/810") public Response<Invoice810Service.ConfigurationView> attachInvoice(@PathVariable String code) {
        if (invoices == null) throw new IllegalStateException("810服务未启用");
        invoices.attachWorkflow(code);
        return new Response<>("0000", "810发票工作流已添加；接收和自动发送默认关闭", invoices.configuration(code));
    }
    @PutMapping("/810") public Response<IInvoice810Repository.Workflow> updateInvoice(@PathVariable String code, @RequestBody Update input) {
        if (invoices == null) throw new IllegalStateException("810服务未启用");
        return new Response<>("0000", "成功", invoices.updateWorkflow(code, input.enabled(), input.revision()));
    }
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Response<Void>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new Response<>("400", e.getMessage(), null));
    }
}
