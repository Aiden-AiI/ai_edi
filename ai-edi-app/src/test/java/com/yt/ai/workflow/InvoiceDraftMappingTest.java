package com.yt.ai.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.Order850Runtime;
import com.yt.ai.domain.mapping.service.OrderMappingEngine;
import com.yt.ai.domain.order855.adapter.repository.IOrder855Repository;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.workflow.model.WorkflowGraph;
import com.yt.ai.infrastructure.adapter.repository.WorkflowMappingRepository;
import com.yt.ai.infrastructure.adapter.repository.WorkflowRepository;
import com.yt.ai.infrastructure.dao.WorkflowMapper;
import com.yt.ai.infrastructure.dao.WorkflowMappingMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InvoiceDraftMappingTest {
    private final ObjectMapper json = new ObjectMapper();
    private final DriverManagerDataSource source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    private final WorkflowRepository designs = new WorkflowRepository(new WorkflowMapper(source, json, true));
    private final WorkflowMappingRepository mappings = new WorkflowMappingRepository(new WorkflowMappingMapper(source, json, true));
    private final IOrder855Repository confirmations = mock(IOrder855Repository.class);
    private final PartnerConfigurationService partners = mock(PartnerConfigurationService.class);

    private WorkflowMappingService service() {
        var service = new WorkflowMappingService(mappings, confirmations, partners);
        service.attachDraftDesigns(designs);
        return service;
    }
    private void saveDesign(String type, List<WorkflowGraph.Node> nodes) {
        assertTrue(designs.save("P", "810", 0, new WorkflowGraph("发票草稿", type, nodes, List.of())));
    }
    private WorkflowGraph.Node map(String id) { return new WorkflowGraph.Node(id, "MAP", "映射", 0, 0); }
    private OrderMappingEngine.Config config() throws Exception {
        return new OrderMappingEngine.Config(0, List.of(new OrderMappingEngine.Rule("ORDER", "invoice/id", "BIG.BIG02", "COPY", "", true)),
                json.readTree("{\"BIG\":{\"BIG01\":\"20261010\",\"BIG02\":\"\"}}"), "",
                "{\"invoice\":{\"id\":\"INV-1\"}}", "invoice.json", "810-business.x12", "", "X12", null);
    }
    @Test void savesPreviewsAndReloadsScopedRulesWithoutPublishingOrActivating() throws Exception {
        saveDesign("810", List.of(map("map")));
        var service = service();
        assertTrue(service.get("P", "810").rules().isEmpty());
        var draft = config();
        assertEquals("BIG*20261010*INV-1~\n", service.preview("P", "810", draft.sourceTemplate(), draft).output());
        assertNull(mappings.get("P", "810"));
        assertEquals(1, service.save("P", "810", draft).revision());
        assertEquals(draft.rules(), service().get("P", "810").rules());
        assertNull(designs.get("P", "810").published());
        assertNull(mappings.get("Q", "810"));
        assertThrows(IllegalArgumentException.class, () -> service.get("Q", "810"));
        assertThrows(IllegalArgumentException.class, () -> service.save("P", "810", draft));
        verifyNoInteractions(confirmations);
        var publication = new WorkflowDesignService(designs, partners, List.of());
        assertFalse(publication.validate("810", designs.get("P", "810").draft()).executable());
        assertThrows(IllegalArgumentException.class, () -> publication.publish("P", "810", 1));
    }
    @Test void requiresSavedDraftAndDoesNotCreateRulesOnRejection() throws Exception {
        var service = service();
        assertThrows(IllegalArgumentException.class, () -> service.get("P", "810"));
        assertThrows(IllegalArgumentException.class, () -> service.save("P", "810", config()));
        assertNull(mappings.get("P", "810"));
    }
    @Test void rejectsAmbiguousMultipleMapNodes() {
        saveDesign("810", List.of(map("a"), map("b")));
        assertThrows(IllegalArgumentException.class, () -> service().get("P", "810"));
    }
    @Test void rejectsWrongDocumentAndMissingMap() {
        saveDesign("850", List.of(map("map")));
        assertThrows(IllegalArgumentException.class, () -> service().get("P", "810"));
        assertTrue(designs.save("P", "810", 1, new WorkflowGraph("发票", "810", List.of(), List.of())));
        assertThrows(IllegalArgumentException.class, () -> service().get("P", "810"));
    }
    @Test void mappingHttpEndpointsPreviewAndPersistWithoutTransport() throws Exception {
        var orders = mock(Order850Runtime.class);
        var mvc = MockMvcBuilders.standaloneSetup(
                new WorkflowMappingController(service(), orders, partners, json)).build();
        String path = "/api/admin/as2/partners/P/workflows/810/mapping";
        mvc.perform(MockMvcRequestBuilders.get(path))
                .andExpect(MockMvcResultMatchers.status().isBadRequest());
        saveDesign("810", List.of(map("map")));
        var draft = config();
        mvc.perform(MockMvcRequestBuilders.multipart(path + "/preview")
                .file(new MockMultipartFile("file", "invoice.json", "application/json", draft.sourceTemplate().getBytes(StandardCharsets.UTF_8)))
                .param("rules", json.writeValueAsString(draft)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.output").value("BIG*20261010*INV-1~\n"));
        assertNull(mappings.get("P", "810"));
        mvc.perform(MockMvcRequestBuilders.put(path)
                .contentType("application/json").content(json.writeValueAsString(draft)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.revision").value(1));
        mvc.perform(MockMvcRequestBuilders.get(path))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data.rules[0].target").value("BIG.BIG02"));
        verifyNoInteractions(orders, confirmations);
    }
}
