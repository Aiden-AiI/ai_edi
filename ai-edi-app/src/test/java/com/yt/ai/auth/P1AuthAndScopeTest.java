package com.yt.ai.auth;

import static org.junit.jupiter.api.Assertions.*;

import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.types.enums.RbacRole;
import com.yt.ai.domain.governance.service.AdminPrincipalContext;
import com.yt.ai.domain.governance.service.RbacPolicy;
import com.yt.ai.governance.PartnerScopeFilter;
import com.yt.ai.governance.RbacService;
import com.yt.ai.infrastructure.adapter.repository.P1PlatformRepository;
import com.yt.ai.infrastructure.dao.GovernanceMapper;
import com.yt.ai.infrastructure.dao.P1PlatformMapper;
import com.yt.ai.ops.OpsForbiddenException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

class P1AuthAndScopeTest {

    @Test
    void rbacPolicyEmptyScopesAreFailClosed() {
        assertEquals(Set.of(), RbacPolicy.normalizeScopes(List.of()));
        assertEquals(Set.of(), RbacPolicy.parseScopeColumn(""));
        assertEquals(Set.of("*"), RbacPolicy.normalizeScopes(List.of("*")));
        assertEquals(Set.of("PARTNER_A"), RbacPolicy.normalizeScopes(List.of("PARTNER_A")));
    }

    @Test
    void partnerScopeFilterBlocksUnauthorizedAndFiltersList() {
        try {
            AdminPrincipalContext.set(new AdminPrincipal(
                    "default", "op1", "Op1", RbacRole.OPERATOR, Set.of("PARTNER_A"), "LOCAL"));
            assertDoesNotThrow(() -> PartnerScopeFilter.requirePartner("PARTNER_A"));
            assertThrows(OpsForbiddenException.class, () -> PartnerScopeFilter.requirePartner("PARTNER_B"));
            assertEquals(List.of("PARTNER_A"),
                    PartnerScopeFilter.filter(List.of("PARTNER_A", "PARTNER_B"), s -> s));

            AdminPrincipalContext.set(new AdminPrincipal(
                    "default", "empty", "Empty", RbacRole.VIEWER, Set.of(), "LOCAL"));
            assertTrue(PartnerScopeFilter.isEmptyDenied());
            assertEquals(List.of(), PartnerScopeFilter.filter(List.of("PARTNER_A"), s -> s));
        } finally {
            AdminPrincipalContext.clear();
        }
    }

    @Test
    void localAuthLifecycleLockoutInviteAndKick() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:p1_auth_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        var p1Repo = new P1PlatformRepository(new P1PlatformMapper(ds, true));
        var govMapper = new GovernanceMapper(ds, true);
        var rbac = new RbacService(new com.yt.ai.infrastructure.adapter.repository.RbacRepository(govMapper), new com.yt.ai.config.RbacSettings());
        var settings = new AdminAuthSettings();
        var sessions = new AdminSessionStore(settings);
        sessions.attachPlatformRepository(p1Repo);
        var service = new LocalAuthService(p1Repo, sessions, rbac);

        // Register pending user
        var pending = service.register("alice.local", "Passw0rd123", "Alice", "a@example.com");
        assertEquals("PENDING", pending.status());
        assertThrows(IllegalArgumentException.class, () -> service.login("alice.local", "Passw0rd123"));

        // Approve and login
        service.approveUser(pending.id(), "admin", RbacRole.OPERATOR, List.of("PARTNER_A"));
        var active = service.login("alice.local", "Passw0rd123");
        assertEquals("ACTIVE", active.status());
        String token = sessions.create("alice.local", "Alice", "LOCAL");
        assertTrue(sessions.find(token).isPresent());

        // 5 failed attempts lock account
        for (int i = 0; i < 5; i++) {
            assertThrows(IllegalArgumentException.class, () -> service.login("alice.local", "WrongPass1"));
        }
        var lockEx = assertThrows(IllegalArgumentException.class, () -> service.login("alice.local", "Passw0rd123"));
        assertTrue(lockEx.getMessage().contains("锁定"));

        // Disable kicks sessions
        service.updateUserStatus(pending.id(), "DISABLED", "admin");
        assertTrue(sessions.find(token).isEmpty());

        // Invite code registration
        var createdInvite = service.createInvite(RbacRole.VIEWER, List.of("PARTNER_B"), 1, 24, "admin");
        var invitedUser = service.registerWithInvite("bob.local", "Secret999", "Bob", "", createdInvite.rawCode());
        assertEquals("ACTIVE", invitedUser.status());
        assertEquals(Set.of("PARTNER_B"), rbac.resolveOaPrincipal("bob.local", "Bob").partnerScopes());
        // Single-use invite exhausted
        assertThrows(IllegalArgumentException.class,
                () -> service.registerWithInvite("carol.local", "Secret999", "Carol", "", createdInvite.rawCode()));

        // Reset password sets mustChangePassword and changePassword clears it
        service.resetPassword(invitedUser.id(), "TempPass999");
        assertTrue(service.mustChangePassword("bob.local"));
        service.changePassword("bob.local", "TempPass999", "NewPassw0rd1");
        assertFalse(service.mustChangePassword("bob.local"));
    }

    @Test
    void sqlPushdownPaginationReturnsPartnerBRowsBehind25PartnerARows() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:p1_scope_page_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        var mapper855 = new com.yt.ai.infrastructure.dao.Order855Mapper(ds, true);
        long now = System.currentTimeMillis();
        for (int i = 0; i < 25; i++) {
            mapper855.createOrGet(new com.yt.ai.domain.order855.adapter.repository.IOrder855Repository.Job(
                    "a-" + i, "PARTNER_A", "ORD-A-" + i, "PO-A-" + i, "hash-a-" + i, "{}", "ISA*", "SENT", "ev-a-" + i, "ok", now + 1000 + i, now + 1000 + i));
        }
        for (int i = 0; i < 3; i++) {
            mapper855.createOrGet(new com.yt.ai.domain.order855.adapter.repository.IOrder855Repository.Job(
                    "b-" + i, "PARTNER_B", "ORD-B-" + i, "PO-B-" + i, "hash-b-" + i, "{}", "ISA*", "SENT", "ev-b-" + i, "ok", now + i, now + i));
        }
        var page = mapper855.browse(null, 1, 20, null, null, null, Set.of("PARTNER_B"));
        assertEquals(3L, page.total());
        assertEquals(3, page.items().size());
        assertTrue(page.items().stream().allMatch(j -> "PARTNER_B".equals(j.partnerCode())));
        assertEquals(0L, mapper855.browse(null, 1, 20, null, null, null, Set.of()).total());
    }

    @Test
    void adminMessageControllerEnforcesPartnerScopes() throws Exception {
        var msgRepo = org.mockito.Mockito.mock(com.yt.ai.domain.monitor.adapter.repository.IMessageRepository.class);
        var msgB = new com.yt.ai.domain.monitor.model.entity.MessageEntity();
        msgB.setId(2L);
        msgB.setMessageNo("MSG-B-1");
        msgB.setPartnerCode("PARTNER_B");
        org.mockito.Mockito.when(msgRepo.findByMessageNo("MSG-B-1")).thenReturn(java.util.Optional.of(msgB));
        var controller = new com.yt.ai.trigger.http.AdminMessageController(
                new com.yt.ai.cases.admin.AdminQueryService(
                        org.mockito.Mockito.mock(com.yt.ai.domain.partner.adapter.repository.IPartnerRepository.class),
                        msgRepo));
        try {
            AdminPrincipalContext.set(new AdminPrincipal(
                    "default", "op1", "Op1", RbacRole.OPERATOR, Set.of("PARTNER_A"), "LOCAL"));
            assertEquals(403, controller.list("PARTNER_B", 20).getStatusCode().value());
            assertEquals(403, controller.get("MSG-B-1").getStatusCode().value());
        } finally {
            AdminPrincipalContext.clear();
        }
    }
}
