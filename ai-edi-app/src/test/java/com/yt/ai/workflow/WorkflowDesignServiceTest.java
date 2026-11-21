package com.yt.ai.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.workflow.model.WorkflowGraph;
import com.yt.ai.domain.workflow.service.WorkflowGraphPolicy;
import com.yt.ai.infrastructure.adapter.repository.WorkflowRepository;
import com.yt.ai.infrastructure.dao.WorkflowMapper;
import com.yt.ai.order855.Order855Service;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkflowDesignServiceTest {
    private WorkflowGraph graph(String type, String name) {
        return new WorkflowGraph(name, type, List.of(new WorkflowGraph.Node("a", "WEBHOOK", "接收", 1, 2), new WorkflowGraph.Node("m", "MAP", "映射", 2, 3), new WorkflowGraph.Node("b", "X12", "生成", 3, 4), new WorkflowGraph.Node("c", "AS2", "发送", 5, 6)), List.of(new WorkflowGraph.Edge("a", "m"), new WorkflowGraph.Edge("m", "b"), new WorkflowGraph.Edge("b", "c")));
    }
    @Test void draftVersioningPartnerIsolationAndPublishedSnapshotAreDurable() {
        var repository = new WorkflowRepository(new WorkflowMapper(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", ""), new ObjectMapper(), true));
        var adapter = new WorkflowAdapters().order855WorkflowAdapter(mock(Order855Service.class));
        var service = new WorkflowDesignService(repository, mock(PartnerConfigurationService.class), List.of(adapter));
        var first = service.save("P", "855", 0, graph("855", "原始"));
        assertEquals(1, first.revision()); assertNull(first.published()); assertNull(service.get("Q", "855"));
        assertThrows(ResponseStatusException.class, () -> service.save("P", "855", 0, graph("855", "冲突")));
        var published = service.publish("P", "855", 1);
        assertEquals(2, published.revision()); assertEquals("原始", published.published().name());
        var draft = service.save("P", "855", 2, graph("855", "新草稿"));
        assertEquals("原始", draft.published().name()); assertEquals("新草稿", draft.draft().name());
        assertThrows(ResponseStatusException.class, () -> service.publish("P", "855", 2));
        assertFalse(service.validate("810", graph("810", "发票")).executable());
        service.save("P", "810", 0, graph("810", "发票"));
        assertThrows(IllegalArgumentException.class, () -> service.publish("P", "810", 1));
        assertNull(service.get("P", "810").published());
    }
    @Test void legacyDesignUpgradePreservesSnapshotsAndDoesNotActivateBusinessSending() {
        var repository = new WorkflowRepository(new WorkflowMapper(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", ""), new ObjectMapper(), true));
        var confirmations = mock(Order855Service.class);
        var service = new WorkflowDesignService(repository, mock(PartnerConfigurationService.class), List.of(new WorkflowAdapters().order855WorkflowAdapter(confirmations)));
        var old = new WorkflowGraph("原确认流程", "855", List.of(new WorkflowGraph.Node("entry", "WEBHOOK", "接收", 0, 10), new WorkflowGraph.Node("convert", "X12", "生成855 X12", 245, 10), new WorkflowGraph.Node("send", "AS2", "发送", 490, 10)), List.of(new WorkflowGraph.Edge("entry", "convert"), new WorkflowGraph.Edge("convert", "send")), null);
        repository.save("P", "855", 0, old);
        repository.publish("P", "855", 1, () -> null);
        var result = service.get("P", "855");
        assertEquals(3, result.revision());
        var expected = List.of("WEBHOOK", "MAP", "X12", "AS2");
        assertEquals(expected, WorkflowGraphPolicy.executionOrder(result.draft()));
        assertEquals(expected, WorkflowGraphPolicy.executionOrder(result.published()));
        assertEquals("原确认流程", result.draft().name());
        assertEquals(3, service.get("P", "855").revision());
        verifyNoInteractions(confirmations);
        // A newly edited incomplete three-node graph must remain incomplete, not be silently repaired.
        var newDraft = new WorkflowGraph(old.name(), old.documentType(), old.nodes(), old.edges());
        service.save("P", "855", 3, newDraft);
        assertEquals(3, service.get("P", "855").draft().nodes().size());
        assertFalse(service.validate("855", newDraft).executable());
    }
    @Test void failedActivationRollsBackPublishedSnapshotAndVersion() {
        var repository = new WorkflowRepository(new WorkflowMapper(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", ""), new ObjectMapper(), true));
        var adapter = new WorkflowExecutionAdapter() {
            public String documentType() { return "855"; }
            public void validate(WorkflowGraph graph) {}
            public void activate(String partner) { throw new IllegalStateException("activation failed"); }
        };
        var service = new WorkflowDesignService(repository, mock(PartnerConfigurationService.class), List.of(adapter));
        service.save("P", "855", 0, graph("855", "确认"));
        assertThrows(IllegalStateException.class, () -> service.publish("P", "855", 1));
        assertEquals(1, service.get("P", "855").revision());
        assertNull(service.get("P", "855").published());
    }
}
