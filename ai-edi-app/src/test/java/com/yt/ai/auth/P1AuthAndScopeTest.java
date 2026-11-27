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
    }
}
