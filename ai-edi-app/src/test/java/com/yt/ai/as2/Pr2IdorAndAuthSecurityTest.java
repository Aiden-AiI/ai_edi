package com.yt.ai.as2;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.api.dto.PartnerConfigurationRequest;
import com.yt.ai.as2.runtime.AgentDispatchService;
import com.yt.ai.as2.runtime.AgentMemoryService;
import com.yt.ai.auth.AdminAuthController;
import com.yt.ai.auth.AdminAuthSettings;
import com.yt.ai.auth.AdminSessionStore;
import com.yt.ai.auth.AuthRateLimiter;
import com.yt.ai.auth.LocalAuthController;
import com.yt.ai.auth.LocalAuthService;
import com.yt.ai.auth.OaAuthClient;
import com.yt.ai.auth.OaIdentityProvider;
import com.yt.ai.config.As2Settings;
import com.yt.ai.config.RbacSettings;
import com.yt.ai.domain.governance.adapter.repository.IAuditLogRepository;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.model.RbacModels.AuditLogEntry;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels;
import com.yt.ai.domain.order.adapter.repository.IOrder850Repository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.x12.adapter.repository.IX12ProtocolRepository;
import com.yt.ai.governance.AuditLogService;
import com.yt.ai.governance.PartnerScopeFilter;
import com.yt.ai.governance.RbacService;
import com.yt.ai.infrastructure.adapter.repository.RbacRepository;
import com.yt.ai.infrastructure.dao.GovernanceMapper;
import com.yt.ai.inventory846.Inventory846ImapController;
import com.yt.ai.inventory846.Inventory846ImapService;
import com.yt.ai.ops.OpsForbiddenException;
import com.yt.ai.trigger.http.PartnerConfigurationController;
import com.yt.ai.types.enums.RbacRole;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class Pr2IdorAndAuthSecurityTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper json = new ObjectMapper();

    @AfterEach
    void clearPrincipal() {
        AdminPrincipalContext.clear();
    }

    private static AdminPrincipal partnerAOperator() {
        return new AdminPrincipal("default", "opA", "Operator A", RbacRole.OPERATOR, Set.of("PARTNER_A"), "OA_SESSION");
    }

    @Test
    void closesSevenCrossPartnerIdorsAndAgentMemoryScope() throws Exception {
        var ds = new DriverManagerDataSource(
                "jdbc:h2:mem:pr2_idor_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        var db = PersistenceTestSupport.orderDatabase(ds, json);
        var evidence = PersistenceTestSupport.evidence(ds, json, db, tempDir.resolve("ev").toString());

        db.insertJob(new Order850Runtime.Job(
                "job-a", "src-a", "PARTNER_A", "ORD-A-1", "T", "ha", null, "SYNCED", "ok", Instant.now().toString()));
        db.insertJob(new Order850Runtime.Job(
                "job-b", "src-b", "PARTNER_B", "ORD-B-1", "T", "hb", null, "ERROR", "fail", Instant.now().toString()));

        var openObserve = mock(OpenObserveLogService.class);
        var mcpRead = mock(McpReadToolsService.class);
        var readController = new EdiReadToolController(db, openObserve, mcpRead);
        var activity = new AiActivityService(evidence, db, mock(AiModelService.class), openObserve);
        var workbench = new AiWorkbenchController(activity, openObserve);

        // Prepare PARTNER_B analysis owned outside PARTNER_A
        var bAnalysis = new AiActivityService.Analysis(
                "ana-b", "COMPLETED",
                new AiEvidenceRepository.Scope("PARTNER_B", 0, 1000, "", "", 1, 20),
                "secret-b", "", Instant.now().toString(), List.of());
        evidence.put("ANALYSIS", "ana-b", "PARTNER_B", bAnalysis);

        var ackRepo = mock(IX12ProtocolRepository.class);
        when(ackRepo.forEvents(List.of("ev-1"))).thenReturn(List.of(
                new IX12ProtocolRepository.Expected("x1", "PARTNER_A", "ev-1", "PO", "0001", "P", "ACK_RECEIVED", "ok", 10L, 20L, "[]"),
                new IX12ProtocolRepository.Expected("x2", "PARTNER_B", "ev-1", "PO", "0002", "P", "ACK_REJECTED", "secret", 10L, 20L, "[]")));
        var ackService = new FunctionalAckQueryService(ackRepo);

        var partners = mock(PartnerConfigurationService.class);
        when(partners.get("PARTNER_A")).thenReturn(PartnerEntity.builder().partnerCode("PARTNER_A").partnerName("A").build());
        when(partners.get("PARTNER_B")).thenReturn(PartnerEntity.builder().partnerCode("PARTNER_B").partnerName("B").build());
        var as2 = mock(As2Runtime.class);
        when(as2.events("PARTNER_B")).thenReturn(List.of(
                new As2Runtime.Event("as2-b", "PARTNER_B", "IN", "msg-b", "RECEIVE_FAILED", Instant.now().toString(), "cert err", "h", 100)));
        when(partners.list()).thenReturn(List.of(PartnerEntity.builder().partnerCode("PARTNER_B").partnerName("B").build()));
        var incidentService = new IncidentAiService(db, as2, partners, mock(AiModelService.class), json, tempDir.resolve("inc").toString());
        // Seed incident collection directly for PARTNER_B
        var collected = incidentService.collect();
        assertTrue(collected.stream().anyMatch(i -> "PARTNER_B".equals(i.partner())));

        var partnerController = new PartnerConfigurationController(partners);
        var imapController = new Inventory846ImapController(mock(Inventory846ImapService.class));
        var memoryService = new AgentMemoryService(evidence);

        AdminPrincipalContext.set(partnerAOperator());

        // 1. EdiReadToolController IDORs
        assertThrows(OpsForbiddenException.class, () -> readController.order(new EdiReadToolController.Query("PARTNER_B", "ORD-B-1")));
        assertTrue(readController.order(new EdiReadToolController.Query(null, "ORD-B-1")).getData().isEmpty());
        assertThrows(OpsForbiddenException.class, () -> readController.logs(new AiWorkbenchController.LogQuery("ORD-B-1", 0, 1000)));
        assertThrows(OpsForbiddenException.class, () -> readController.gatewayLogs(new AiWorkbenchController.LogQuery("ORD-B-1", 0, 1000)));
        verifyNoInteractions(openObserve, mcpRead);

        // 2. AiWorkbenchController / AiActivityService IDORs
        assertThrows(OpsForbiddenException.class, () -> workbench.activity("PARTNER_B", 0, 1000, "", "", 1, 20));
        assertThrows(OpsForbiddenException.class, () -> workbench.analysis("ana-b"));
        assertTrue(workbench.analyses(null).getData().isEmpty());
        assertThrows(OpsForbiddenException.class, () -> workbench.search(new AiWorkbenchController.LogQuery("ORD-B-1", 0, 1000)));

        // 3. Agent memory isolation (including blank partner suffix rejection)
        assertThrows(OpsForbiddenException.class, () -> memoryService.list("PARTNER:PARTNER_B"));
        assertThrows(IllegalArgumentException.class, () -> memoryService.list("PARTNER:   "));
        assertThrows(OpsForbiddenException.class, () -> memoryService.save(
                new AgentMemoryService.Save(0, "GLOBAL", "k1", List.of(), "x", "doc", 1, true)));

        // 4. FunctionalAckQueryService filters out PARTNER_B
        var ackView = ackService.events(List.of("ev-1")).get("ev-1");
        assertEquals(1, ackView.groups().size());
        assertEquals("PARTNER_A", ackView.groups().get(0).partner());

        // 5. IncidentAiService rejects explicit PARTNER_B
        assertThrows(OpsForbiddenException.class, () -> incidentService.view("PARTNER_B"));

        // 6. PartnerConfigurationController.create blocks JSON body partnerCode=PARTNER_B
        var req = new PartnerConfigurationRequest();
        req.setPartnerCode("PARTNER_B");
        assertThrows(SecurityException.class, () -> partnerController.create(req));

        // 7. Inventory846ImapController.listChannels blocks scoped operator
        assertThrows(OpsForbiddenException.class, imapController::listChannels);
    }

    @Test
    void agentConversationPlanAndBackgroundDispatchEnforcePrincipalIsolation() throws Exception {
        var ds = new DriverManagerDataSource(
                "jdbc:h2:mem:pr2_agent_idor_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        var db = PersistenceTestSupport.orderDatabase(ds, json);
        var evidence = PersistenceTestSupport.evidence(ds, json, db, tempDir.resolve("agent").toString());
        var govMapper = new GovernanceMapper(ds, true);
        var rbac = new RbacService(new RbacRepository(govMapper), new RbacSettings());
        var agent = new EdiAgentService(
                evidence,
                mock(AiModelService.class),
                db,
                mock(Order850Runtime.class),
                mock(PartnerConfigurationService.class),
                mock(OpenObserveLogService.class),
                mock(As2Runtime.class),
                json);
        agent.attachOpsAndDomainServices(null, null, null, null, null, null, null, rbac);

        try {
            // opA creates conversation for PARTNER_A
            AdminPrincipalContext.set(partnerAOperator());
            var convA = agent.create("PARTNER_A");
            assertEquals("opA", convA.ownerAccount());

            // Same-partner peer opA2 cannot hijack opA's conversation
            AdminPrincipalContext.set(new AdminPrincipal("default", "opA2", "Op A2", RbacRole.OPERATOR, Set.of("PARTNER_A"), "OA_SESSION"));
            assertThrows(OpsForbiddenException.class, () -> agent.messages(convA.id()));
            assertThrows(OpsForbiddenException.class, () -> agent.send(convA.id(), "hi"));

            // Admin can inspect
            AdminPrincipalContext.set(new AdminPrincipal("default", "admin", "Admin", RbacRole.ADMIN, Set.of("*"), "OA_SESSION"));
            assertDoesNotThrow(() -> agent.messages(convA.id()));

            // No principal context must fail closed (never elevate to localDevPrincipal)
            AdminPrincipalContext.clear();
            var dispatchSvc = new AgentDispatchService(evidence);
            var msg = new EdiAgentService.Message(
                    UUID.randomUUID().toString(), convA.id(), "assistant", "wait", "QUEUED", "", List.of(), Instant.now().toString());
            evidence.admissionTransaction(() -> {
                dispatchSvc.save(msg, UUID.randomUUID().toString(), "REQUEST", partnerAOperator());
                return null;
            });
            var saved = dispatchSvc.get(msg.id());
            assertNotNull(saved.principal());
            assertEquals("opA", saved.principal().account());
            assertEquals(List.of("PARTNER_A"), saved.principal().partnerScopes());
            assertFalse(saved.principal().toPrincipal().partnerScopes().contains("PARTNER_B"));
        } finally {
            agent.stop();
        }
    }

    @Test
    void authHardeningEnforcesLocalToggleSessionSourceRateLimitAndAudit() throws Exception {
        var ds = new DriverManagerDataSource(
                "jdbc:h2:mem:pr2_auth_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        var govMapper = new GovernanceMapper(ds, true);
        var rbacSettings = new RbacSettings();
        var rbac = new RbacService(new RbacRepository(govMapper), rbacSettings);

        // Unbound OA defaults to Set.of() fail-closed
        var unbound = rbac.resolveSessionPrincipal("new_oa_user", "New User", "OA_SESSION");
        assertEquals(RbacRole.VIEWER, unbound.role());
        assertTrue(unbound.partnerScopes().isEmpty());

        var authSettings = new AdminAuthSettings();
        authSettings.setEnabled(true);
        authSettings.setOaBaseUrl("https://oa.example");
        authSettings.setLocalEnabled(false);
        authSettings.getRateLimit().setMaxPerIp(2);
        authSettings.getRateLimit().setMaxPerAccount(2);
        var sessions = new AdminSessionStore(Clock.systemUTC(), Duration.ofMinutes(30), 100);
        var as2Settings = new As2Settings();

        // AdminAccessFilter rejects local login/register when edi.auth.local.enabled=false
        var filter = new AdminAccessFilter(as2Settings, authSettings, sessions, new MockEnvironment());
        for (String path : List.of(
                "/api/admin/auth/local/login",
                "/api/admin/auth/local/register",
                "/api/admin/auth/local/register-invite")) {
            var req = new MockHttpServletRequest("POST", path);
            req.setRequestURI(path);
            req.setRemoteAddr("127.0.0.1");
            req.addHeader("Host", "localhost:8091");
            var res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertEquals(403, res.getStatus(), "Expected 403 when local auth disabled for " + path);
        }

        // Session preserves OA_SESSION vs LOCAL
        String oaToken = sessions.create("u1", "User 1", "OA_SESSION");
        assertEquals("OA_SESSION", sessions.find(oaToken).orElseThrow().authSource());
        String localToken = sessions.create("u2", "User 2");
        assertEquals("LOCAL", sessions.find(localToken).orElseThrow().authSource());

        // AuthRateLimiter + AuditLogService on AdminAuthController & LocalAuthController
        List<AuditLogEntry> recorded = new ArrayList<>();
        var auditRepo = mock(IAuditLogRepository.class);
        doAnswer(inv -> {
            recorded.add(inv.getArgument(0));
            return null;
        }).when(auditRepo).append(any());
        var audit = new AuditLogService(auditRepo);
        var limiter = new AuthRateLimiter(authSettings);

        OaIdentityProvider provider = new OaIdentityProvider() {
            @Override public OaAuthClient.Identity signIn(String account, String password) {
                throw new OaAuthClient.OaRejectedException("bad");
            }
            @Override public String dingTalkClientId() { return "cid"; }
            @Override public OaAuthClient.Identity signInWithDingTalk(String authCode) {
                throw new OaAuthClient.OaRejectedException("bad");
            }
        };
        var oaCtrl = new AdminAuthController(provider, sessions, authSettings);
        oaCtrl.attachRbac(rbac);
        oaCtrl.attachAudit(audit);
        oaCtrl.attachRateLimiter(limiter);

        var loginBody = new AdminAuthController.Login("u1", "wrong");
        var httpReq = new MockHttpServletRequest("POST", "/api/admin/auth/login");
        httpReq.setRemoteAddr("198.51.100.10");
        assertEquals(200, oaCtrl.login(loginBody, httpReq, new MockHttpServletResponse()).getStatusCode().value());
        assertEquals(200, oaCtrl.login(loginBody, httpReq, new MockHttpServletResponse()).getStatusCode().value());
        assertEquals(429, oaCtrl.login(loginBody, httpReq, new MockHttpServletResponse()).getStatusCode().value());

        assertTrue(recorded.stream().anyMatch(e -> "AUTH_OA_LOGIN".equals(e.action()) && "DENIED".equals(e.result())));
        assertTrue(recorded.stream().anyMatch(e -> "AUTH_OA_LOGIN".equals(e.action()) && "RATE_LIMITED".equals(e.result())));

        var localCtrl = new LocalAuthController(mock(LocalAuthService.class), sessions, authSettings, rbac);
        assertThrows(OpsForbiddenException.class,
                () -> localCtrl.login(new LocalAuthController.LoginRequest("u2", "pass"), httpReq, new MockHttpServletResponse()));
        assertThrows(OpsForbiddenException.class,
                () -> localCtrl.changePassword(new LocalAuthController.ChangePasswordRequest("old", "newpass123"), httpReq));

        // Local registration cannot hijack bootstrapAdmins or existing RBAC-bound OA accounts
        var p1Repo = new com.yt.ai.infrastructure.adapter.repository.P1PlatformRepository(
                new com.yt.ai.infrastructure.dao.P1PlatformMapper(ds, true));
        rbacSettings.setBootstrapAdmins("oa_boss");
        rbac.saveBinding("oa_operator", RbacRole.OPERATOR, List.of("PARTNER_A"), "system");
        var localSvc = new LocalAuthService(p1Repo, sessions, rbac);
        localSvc.attachRbacGuard(rbacSettings, new RbacRepository(govMapper));
        assertThrows(IllegalArgumentException.class,
                () -> localSvc.register("oa_boss", "Passw0rd123", "Fake Boss", ""));
        assertThrows(IllegalArgumentException.class,
                () -> localSvc.register("oa_operator", "Passw0rd123", "Fake Op", ""));
    }

    @Test
    void memoryRetrieveSkipsInvalidPartnerRateLimiterKeepsLockoutsAndExactOrderChecksWorkPast100PrefixMatches() throws Exception {
        // 1. AgentMemoryService.retrieve ignores non-slug AI slot instead of crashing for all-partner admin
        var ds = new DriverManagerDataSource(
                "jdbc:h2:mem:pr2_extra_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        var db = PersistenceTestSupport.orderDatabase(ds, json);
        var evidence = PersistenceTestSupport.evidence(ds, json, db, tempDir.resolve("ev2").toString());
        var memoryService = new AgentMemoryService(evidence);

        AdminPrincipalContext.set(new AdminPrincipal("default", "admin1", "Admin", RbacRole.ADMIN, Set.of("*"), "OA_SESSION"));
        var badSlot = json.createObjectNode();
        badSlot.putObject("partnerScope").put("partnerCode", "ACME CORP");
        var decision = new com.yt.ai.domain.ai.model.IntentDecision(
                1, "TEST", com.yt.ai.domain.ai.model.DialogueAct.NEW_TASK,
                List.of(new com.yt.ai.domain.ai.model.IntentDecision.Goal(
                        "g1", com.yt.ai.domain.ai.model.IntentType.ORDER_QUERY,
                        List.of(), badSlot, List.of(), List.of(), List.of(), "READY")),
                com.yt.ai.domain.ai.model.IntentDecision.Route.EXECUTE,
                List.of(), "OK", "v1", 1);
        assertDoesNotThrow(() -> memoryService.retrieve(decision));
        assertTrue(memoryService.retrieve(decision).isEmpty());

        // 2. AuthRateLimiter keeps active lockouts past 10k buckets & Auth controllers use trustedProxies
        var limiterSettings = new AdminAuthSettings();
        limiterSettings.getRateLimit().setMaxPerIp(1);
        limiterSettings.getRateLimit().setMaxPerAccount(10);
        limiterSettings.setTrustedProxies("127.0.0.1");
        var limiter = new AuthRateLimiter(limiterSettings);
        assertTrue(limiter.tryAcquire("LOCAL_LOGIN", "198.51.100.99", null));
        assertFalse(limiter.tryAcquire("LOCAL_LOGIN", "198.51.100.99", null));
        for (int i = 0; i < 10_005; i++) {
            limiter.tryAcquire("LOCAL_LOGIN", "198.18." + (i / 250) + "." + (i % 250), null);
        }
        assertFalse(limiter.tryAcquire("LOCAL_LOGIN", "198.51.100.99", null),
                "Existing IP lockout must not be wiped when capacity is reached");

        var proxiedReq = new MockHttpServletRequest("POST", "/api/admin/auth/local/login");
        proxiedReq.setRemoteAddr("127.0.0.1");
        proxiedReq.addHeader("X-Forwarded-For", "198.51.100.42");
        assertEquals("198.51.100.42", AdminAuthController.clientOf(proxiedReq, limiterSettings));

        var spoofedReq = new MockHttpServletRequest("POST", "/api/admin/auth/local/login");
        spoofedReq.setRemoteAddr("203.0.113.5");
        spoofedReq.addHeader("X-Forwarded-For", "198.51.100.42");
        assertEquals("203.0.113.5", AdminAuthController.clientOf(spoofedReq, limiterSettings));

        // 3. Exact order_id check succeeds even when >100 newer LIKE-matching orders exist, and global activity SQL filters by partner
        Instant now = Instant.now();
        db.insertJob(new Order850Runtime.Job(
                "job-exact", "src-exact", "PARTNER_A", "PO-10", "T", "hx", null, "SYNCED", "ok", now.minusSeconds(3600).toString()));
        for (int i = 0; i < 105; i++) {
            db.insertJob(new Order850Runtime.Job(
                    "job-pref-" + i, "src-pref-" + i, "PARTNER_A", "PO-10" + String.format("%03d", i),
                    "T", "hp" + i, null, "SYNCED", "ok", now.minusSeconds(1800L - i).toString()));
        }
        db.insertJob(new Order850Runtime.Job(
                "job-b-only", "src-b-only", "PARTNER_B", "PO-B-HIDDEN", "T", "hb", null, "ERROR", "fail", now.toString()));

        var openObserve = mock(OpenObserveLogService.class);
        when(openObserve.search(eq("PO-10"), anyLong(), anyLong()))
                .thenReturn(new OpenObserveLogService.Result("PO-10", 0L, 1000L, "OK", "ok", List.of(), "", false));
        var readController = new EdiReadToolController(db, openObserve, mock(McpReadToolsService.class));
        var activity = new AiActivityService(evidence, db, mock(AiModelService.class), openObserve);

        AdminPrincipalContext.set(partnerAOperator());
        assertEquals(1, readController.order(new EdiReadToolController.Query(null, "PO-10")).getData().size());
        assertEquals("OK", readController.logs(new AiWorkbenchController.LogQuery("PO-10", 0L, 1000L)).getData().status());

        var scopedAct = activity.activity(new AiEvidenceRepository.Scope(
                null, now.minusSeconds(7200).toEpochMilli(), now.plusSeconds(60).toEpochMilli(), "", "", 1, 20));
        assertTrue(scopedAct.orders().stream().noneMatch(j -> "PARTNER_B".equals(j.partnerCode())));
        assertEquals(0L, scopedAct.httpErrors(), "Unauthorized PARTNER_B error job must be excluded by SQL");

        // 4. EdiAgentService legacy respond(list_partners) & supplement() partner-scope enforcement
        var partners = mock(PartnerConfigurationService.class);
        when(partners.list()).thenReturn(List.of(
                PartnerEntity.builder().partnerCode("PARTNER_A").partnerName("Alpha").status(com.yt.ai.types.enums.EdiEnum.PartnerStatus.ENABLED).build(),
                PartnerEntity.builder().partnerCode("PARTNER_B").partnerName("Beta").status(com.yt.ai.types.enums.EdiEnum.PartnerStatus.ENABLED).build()));
        when(partners.get("PARTNER_A")).thenReturn(PartnerEntity.builder().partnerCode("PARTNER_A").partnerName("Alpha").build());
        var aiModel = mock(AiModelService.class);
        when(aiModel.completeForHost(anyString(), anyString(), anyString())).thenReturn("{\"action\":\"list_partners\"}");
        var agent = new EdiAgentService(evidence, aiModel, db, mock(Order850Runtime.class), partners, openObserve, mock(As2Runtime.class), json);
        try {
            var conv = agent.create("PARTNER_A");
            var msg = agent.send(conv.id(), "列出伙伴");
            long deadline = System.currentTimeMillis() + 5000;
            EdiAgentService.Message finalMsg = msg;
            while (System.currentTimeMillis() < deadline) {
                finalMsg = agent.messages(conv.id()).stream().filter(m -> m.id().equals(msg.id())).findFirst().orElseThrow();
                if (Set.of("COMPLETED", "ERROR").contains(finalMsg.status())) break;
                Thread.sleep(10);
            }
            assertEquals("COMPLETED", finalMsg.status(), finalMsg.text());
            assertTrue(finalMsg.text().contains("PARTNER_A"));
            assertFalse(finalMsg.text().contains("PARTNER_B"));

            var bPlan = new EdiAgentService.Plan(
                    "plan-b", conv.id(), "PARTNER", "DRAFT",
                    Map.of("partnerCode", "PARTNER_B"), List.of("partnerName"),
                    "draft", Instant.now().toString(), null);
            evidence.put("PLAN", "plan-b", conv.id(), bPlan);
            assertThrows(OpsForbiddenException.class,
                    () -> agent.supplement("plan-b", Map.of("partnerName", "Hijack")));
        } finally {
            agent.stop();
        }
    }
}
