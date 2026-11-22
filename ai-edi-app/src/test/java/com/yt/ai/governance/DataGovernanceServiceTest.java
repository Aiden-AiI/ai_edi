package com.yt.ai.governance;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.governance.model.DataGovernanceModels.AiOutboundMode;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.model.RbacModels.AuditLogQuery;
import com.yt.ai.governance.DataGovernanceService.UpdatePolicyRequest;
import com.yt.ai.infrastructure.adapter.repository.AuditLogRepository;
import com.yt.ai.infrastructure.adapter.repository.DataGovernanceRepository;
import com.yt.ai.infrastructure.dao.DataGovernanceMapper;
import com.yt.ai.infrastructure.dao.GovernanceMapper;
import com.yt.ai.types.enums.RbacRole;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class DataGovernanceServiceTest {

    @Test
    void persistsPolicyWithOptimisticLockingAuditingAndComplianceChecks() {
        var ds =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:datagov_"
                                + UUID.randomUUID()
                                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                        "sa",
                        "");
        var json = new ObjectMapper();
        var dataGovMapper = new DataGovernanceMapper(ds, json, true);
        var govMapper = new GovernanceMapper(ds, true);
        var audit = new AuditLogService(new AuditLogRepository(govMapper));
        var service =
                new DataGovernanceService(
                        new DataGovernanceRepository(dataGovMapper),
                        audit,
                        Clock.fixed(Instant.parse("2026-11-22T02:00:00Z"), ZoneOffset.UTC));

        var initial = service.view();
        assertEquals(1, initial.policy().revision());
        assertEquals(90, initial.policy().hotRetentionDays());
        assertEquals(AiOutboundMode.REDACTED_ONLY, initial.policy().aiOutboundMode());
        assertFalse(initial.policy().allowExternalWebSearch());

        var admin = new AdminPrincipal("default", "admin1", "Admin", RbacRole.ADMIN, Set.of("*"), "OAUTH");
        var updated =
                service.save(
                        admin,
                        new UpdatePolicyRequest(
                                1,
                                60,
                                180,
                                365,
                                AiOutboundMode.LOCAL_ONLY,
                                true,
                                true,
                                true,
                                true,
                                false,
                                false,
                                List.of("partnerCode", "orderId", "errorCode")));
        assertEquals(2, updated.policy().revision());
        assertEquals(AiOutboundMode.LOCAL_ONLY, updated.policy().aiOutboundMode());
        assertEquals(List.of("partnerCode", "orderId", "errorCode"), updated.policy().allowedAiFields());
        assertTrue(service.isModelEndpointAllowed("http://127.0.0.1:11434/v1"));
        assertFalse(service.isModelEndpointAllowed("https://api.openai.com/v1"));
        assertFalse(service.isWebSearchAllowed());

        // Stale revision must fail closed with 409 conflict
        assertThrows(
                IllegalStateException.class,
                () ->
                        service.save(
                                admin,
                                new UpdatePolicyRequest(
                                        1,
                                        30,
                                        120,
                                        365,
                                        AiOutboundMode.REDACTED_ONLY,
                                        true,
                                        true,
                                        true,
                                        true,
                                        false,
                                        false,
                                        List.of("orderId"))));

        // Redaction preview
        var preview =
                service.previewRedaction(
                        "Send error to ops@partner.com tel 13912345678 tax_id=91-1234567", null);
        assertEquals(3, preview.maskedFieldCount());
        assertTrue(preview.sanitizedText().contains("o***@partner.com"));
        assertTrue(preview.sanitizedText().contains("[PHONE_REDACTED]"));
        assertTrue(preview.sanitizedText().contains("[TAX_ID_REDACTED]"));

        // Audit record exists
        var auditPage = govMapper.pageAudit(new AuditLogQuery("default", "admin1", "", "DATA_GOVERNANCE_UPDATE", null, null, 1, 10));
        assertEquals(1, auditPage.total());
    }
}
