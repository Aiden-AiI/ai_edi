package com.yt.ai.order855;

import com.yt.ai.as2.Order850Runtime;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.inventory846.Inventory846Service;
import com.yt.ai.order856.Order856Service;
import com.yt.ai.workflow.WorkflowCatalogController;
import com.yt.ai.workflow.WorkflowDesignService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkflowCatalogControllerTest {
    @Test void listsReal850AndUnattached855WithoutExposingWebhookAsUsed() throws Exception {
        var orders = mock(Order850Runtime.class);
        var confirmations = mock(Order855Service.class);
        when(orders.workflow("P")).thenReturn(new Order850Runtime.Workflow("P", true, 2, List.of("AS2", "X12", "MAP", "REST")));
        var designs = mock(WorkflowDesignService.class);
        when(designs.list("P")).thenReturn(List.of());
        var controller = new WorkflowCatalogController(orders, confirmations, designs, Mockito.mock(Order856Service.class));
        var inventory=mock(Inventory846Service.class);
        when(inventory.configuration("P")).thenReturn(IInventory846Repository.Configuration.empty());
        ReflectionTestUtils.invokeMethod(controller,"attachInventory",inventory);
        var list = controller.list("P").getData();
        assertTrue(list.get(0).installed()); assertFalse(list.get(1).installed());
        assertEquals(List.of("WEBHOOK", "MAP", "X12", "AS2"), list.get(1).nodes());
        when(confirmations.workflow("P")).thenReturn(new IOrder855Repository.Workflow(false, 3));
        var installed = controller.list("P").getData().get(1);
        assertTrue(installed.installed()); assertFalse(installed.enabled()); assertEquals(3, installed.revision());
    }
}
