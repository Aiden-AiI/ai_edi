package com.yt.ai.as2;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.runtime.AgentModelPolicyService;
import com.yt.ai.domain.ai.model.AiGatewayState;
import com.yt.ai.domain.ai.model.AiHealthSnapshot;
import com.yt.ai.domain.ai.service.AgentActionCardPolicy;
import com.yt.ai.domain.governance.model.DataGovernanceModels.AiOutboundMode;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.governance.AuditLogService;
import com.yt.ai.governance.DataGovernanceService;
import com.yt.ai.governance.DataGovernanceService.UpdatePolicyRequest;
import com.yt.ai.infrastructure.adapter.repository.AuditLogRepository;
import com.yt.ai.infrastructure.adapter.repository.DataGovernanceRepository;
import com.yt.ai.infrastructure.dao.DataGovernanceMapper;
import com.yt.ai.infrastructure.dao.GovernanceMapper;
import com.yt.ai.types.enums.RbacRole;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class EdiAgentGovernanceAndActionCardsTest {

    @TempDir Path tempDir;

    @Test
    void agentEmitsActionCardsWhenAiOffFallbackIsActiveAndEnforcesDataGovernanceWebSearchPolicy()
            throws Exception {
        var ds =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:agentcards_"
                                + UUID.randomUUID()
                                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                        "sa",
                        "");
        var json = new ObjectMapper();
        var db = PersistenceTestSupport.orderDatabase(ds, json);
        var evidenceRepo = PersistenceTestSupport.evidence(ds, json, db, tempDir.toString());
        var dataGovMapper = new DataGovernanceMapper(ds, json, true);
        var govMapper = new GovernanceMapper(ds, true);
        var audit = new AuditLogService(new AuditLogRepository(govMapper));
        var dataGovernance =
                new DataGovernanceService(new DataGovernanceRepository(dataGovMapper), audit);

        var model = mock(AiModelService.class);
        when(model.chatProfile(any(), any()))
                .thenReturn(new AgentModelPolicyService.Profile("gpt-4o", 8192, 1024, "cloud-p"));
        when(model.providers())
                .thenReturn(
                        new AiModelService.ProvidersView(
                                1,
                                List.of(
                                        new AiModelService.ProviderView(
                                                "cloud-p",
                                                "CloudOpenAI",
                                                "https://api.openai.com/v1",
                                                "/chat/completions",
                                                "/v1/models",
                                                "gpt-4o",
                                                true,
                                                List.of()))));

        var runtimeOrders = mock(Order850Runtime.class);
        var partners = mock(PartnerConfigurationService.class);
        var logs = mock(OpenObserveLogService.class);
        var as2 = mock(As2Runtime.class);
        var gateway = mock(AiGatewayService.class);
        when(gateway.isCapabilityAvailable(AiCapabilityRegistry.CAP_AGENT_CHAT)).thenReturn(false);
        when(gateway.health())
                .thenReturn(
                        new AiHealthSnapshot(
                                AiGatewayState.AI_OFF, "AI已禁用", 0L, 10000L, null, 0, List.of()));

        var agent =
                new EdiAgentService(
                        evidenceRepo, model, db, runtimeOrders, partners, logs, as2, json);
        var agentRuntime = new AgentRuntimeService(evidenceRepo, model, json);
        agent.attachRuntime(agentRuntime, null);
        agent.attachAiGateway(gateway);
        agent.attachDataGovernance(dataGovernance);

        try {
            // 1. Governance denies webSearch=true by default
            var c = agent.create("TARGET");
            assertThrows(
                    IllegalStateException.class,
                    () -> agent.send(c.id(), "查一下 TARGET 的问题", true));

            // 2. Governance LOCAL_ONLY blocks explicit cloud model selection
            var admin =
                    new AdminPrincipal(
                            "default", "adm", "Adm", RbacRole.ADMIN, Set.of("*"), "OAUTH");
            dataGovernance.save(
                    admin,
                    new UpdatePolicyRequest(
                            1,
                            90,
                            365,
                            730,
                            AiOutboundMode.LOCAL_ONLY,
                            true,
                            true,
                            true,
                            true,
                            false,
                            false,
                            List.of("partnerCode", "orderId")));
            assertThrows(
                    IllegalStateException.class,
                    () -> agent.send(c.id(), "查状态", false, "cloud-p", "gpt-4o"));

            // 3. When AI gateway is AI_OFF, normal chat succeeds cleanly with fallback action cards
            agent.send(c.id(), "查看异常和846情况");
            long deadline = System.currentTimeMillis() + 3000;
            EdiAgentService.Message assistant = null;
            while (System.currentTimeMillis() < deadline) {
                assistant =
                        agent.messages(c.id()).stream()
                                .filter(m -> "assistant".equals(m.role()))
                                .findFirst()
                                .orElse(null);
                if (assistant != null && "COMPLETED".equals(assistant.status())) break;
                Thread.sleep(10);
            }
            assertNotNull(assistant);
            assertEquals("COMPLETED", assistant.status());
            assertNotNull(assistant.actionCards());
            assertEquals(4, assistant.actionCards().size());
            assertTrue(
                    assistant.actionCards().stream()
                            .allMatch(
                                    card ->
                                            AgentActionCardPolicy.isSafeInternalHash(
                                                    card.targetHash())));
            assertEquals("#/exceptions?partner=TARGET", assistant.actionCards().get(0).targetHash());
        } finally {
            agent.stop();
        }
    }
}
