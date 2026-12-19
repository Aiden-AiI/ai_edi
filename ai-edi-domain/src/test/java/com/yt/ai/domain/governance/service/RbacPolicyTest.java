package com.yt.ai.domain.governance.service;

import static org.junit.jupiter.api.Assertions.*;

import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.model.RbacModels.UserRoleBinding;
import com.yt.ai.types.enums.PermissionCode;
import com.yt.ai.types.enums.RbacRole;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RbacPolicyTest {

    @Test
    void enforcesRoleMatrixAndPartnerScope() {
        var viewer = new AdminPrincipal("default", "u1", "访客", RbacRole.VIEWER, Set.of("*"), "OA_SESSION");
        assertTrue(RbacPolicy.canAccess(viewer, PermissionCode.VIEW, "ACME"));
        assertFalse(RbacPolicy.canAccess(viewer, PermissionCode.EXCEPTION_HANDLE, "ACME"));
        assertFalse(RbacPolicy.canAccess(viewer, PermissionCode.PARTNER_CONFIG, "ACME"));
        assertFalse(RbacPolicy.canAccess(viewer, PermissionCode.SYSTEM_ADMIN, null));

        var op = new AdminPrincipal("default", "u2", "运营", RbacRole.OPERATOR, Set.of("P1", "P2"), "OA_SESSION");
        assertTrue(RbacPolicy.canAccess(op, PermissionCode.VIEW, "P1"));
        assertTrue(RbacPolicy.canAccess(op, PermissionCode.EXCEPTION_HANDLE, "P2"));
        assertFalse(RbacPolicy.canAccess(op, PermissionCode.EXCEPTION_HANDLE, "P3"));
        assertFalse(RbacPolicy.canAccess(op, PermissionCode.PARTNER_CONFIG, "P1"));

        var impl = new AdminPrincipal("default", "u3", "实施", RbacRole.IMPLEMENTER, Set.of("*"), "OA_SESSION");
        assertTrue(RbacPolicy.canAccess(impl, PermissionCode.PARTNER_CONFIG, "ANY"));
        assertFalse(RbacPolicy.canAccess(impl, PermissionCode.SYSTEM_ADMIN, null));

        var admin = new AdminPrincipal("default", "u4", "管理员", RbacRole.ADMIN, Set.of("*"), "OA_SESSION");
        assertTrue(RbacPolicy.canAccess(admin, PermissionCode.SYSTEM_ADMIN, null));
    }

    @Test
    void resolvesBindingBeforeBootstrapAndDefaultsUnboundToEmptyScopes() {
        var bootstrap = Set.of("E_BOOT");
        var unbound = RbacPolicy.resolveRole("E_NEW", null, bootstrap, RbacRole.VIEWER);
        assertEquals(RbacRole.VIEWER, unbound.role());
        assertEquals(Set.of(), unbound.partnerScopes());
        assertEquals(RbacRole.ADMIN, RbacPolicy.resolveRole("E_BOOT", null, bootstrap, RbacRole.VIEWER).role());

        var migrated = RbacPolicy.resolveRole("E_NEW", null, bootstrap, RbacRole.VIEWER, Set.of("*"));
        assertEquals(Set.of("*"), migrated.partnerScopes());

        var binding = new UserRoleBinding("default", "E_BOOT", RbacRole.OPERATOR, List.of("P1"), "sys", 1L);
        var resolved = RbacPolicy.resolveRole("E_BOOT", binding, bootstrap, RbacRole.VIEWER);
        assertEquals(RbacRole.OPERATOR, resolved.role());
        assertEquals(Set.of("P1"), resolved.partnerScopes());
    }
}
