package com.yt.ai.inventory846;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.As2Runtime;
import com.yt.ai.domain.alert.model.AlertModels.AlertCategory;
import com.yt.ai.domain.alert.model.AlertModels.AlertMessage;
import com.yt.ai.domain.alert.model.AlertModels.AlertSeverity;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.governance.model.RbacModels.AuditLogQuery;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository.Job;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateMode;
import com.yt.ai.domain.inventory846.model.Inventory846GateModels.GateStatus;
import com.yt.ai.domain.inventory846.service.Inventory846Converter.ConversionMetrics;
import com.yt.ai.domain.inventory846.service.Inventory846Profile;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionQuery;
import com.yt.ai.domain.ops.model.OpsModels.ExceptionStatus;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.model.valobj.X12Interchange;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import com.yt.ai.governance.AuditLogService;
import com.yt.ai.infrastructure.adapter.repository.AuditLogRepository;
import com.yt.ai.infrastructure.adapter.repository.ExceptionHubRepository;
import com.yt.ai.infrastructure.adapter.repository.Inventory846GateRepository;
import com.yt.ai.infrastructure.adapter.repository.Inventory846Repository;
import com.yt.ai.infrastructure.dao.ExceptionHubMapper;
import com.yt.ai.infrastructure.dao.GovernanceMapper;
import com.yt.ai.infrastructure.dao.Inventory846GateMapper;
import com.yt.ai.infrastructure.dao.Inventory846Mapper;
import com.yt.ai.infrastructure.storage.Inventory846Files;
import com.yt.ai.ops.AlertDispatchService;
import com.yt.ai.ops.ExceptionHubService;
import com.yt.ai.ops.OpsForbiddenException;
import com.yt.ai.types.enums.RbacRole;
import com.yt.ai.workflow.WorkflowPortArchive;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class Inventory846GateServiceIntegrationTest {

    @Test
    void blockedBatchStopsAtBlockedAndApproveRejectEnforceRbacAndAudit() throws Exception {
        var ds =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:gate846_"
                                + UUID.randomUUID()
                                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                        "sa",
                        "");
        var json = new ObjectMapper();
        var invMapper = new Inventory846Mapper(ds, json, true);
        var gateMapper = new Inventory846GateMapper(ds, json, true);
        var excMapper = new ExceptionHubMapper(ds, true);
        var govMapper = new GovernanceMapper(ds, true);

        var invRepo = new Inventory846Repository(invMapper);
        var gateRepo = new Inventory846GateRepository(gateMapper);
        var excRepo = new ExceptionHubRepository(excMapper);
        var auditService = new AuditLogService(new AuditLogRepository(govMapper));

        var partners = mock(PartnerConfigurationService.class);
        var partnerEntity = new PartnerEntity();
        partnerEntity.setPartnerCode("TARGET");
        partnerEntity.setPartnerName("Target Corp");
        when(partners.get("TARGET")).thenReturn(partnerEntity);

        var alerts = mock(AlertDispatchService.class);
        var exceptionHub = new ExceptionHubService(excRepo, alerts, Clock.fixed(Instant.parse("2026-11-22T01:00:00Z"), ZoneOffset.UTC));

        Inventory846Service inventory846 = mock(Inventory846Service.class);
        var gateService =
                new Inventory846GateService(
                        gateRepo,
                        inventory846,
                        partners,
                        Clock.fixed(Instant.parse("2026-11-22T01:00:00Z"), ZoneOffset.UTC));
        gateService.attachOpsHooks(alerts, exceptionHub, excRepo, auditService);

        String snapJson = "{}";

        // 1. Seed a baseline SENT batch with 100 SKUs and 1000 total qty
        Job baselineJob =
                invRepo.createOrGet(
                        new Job(
                                "batch-baseline",
                                "TARGET",
                                "baseline.csv",
                                "req-base",
                                "a".repeat(64),
                                1024L,
                                "SENT",
                                100L,
                                "sent",
                                "ev-base",
                                1000L,
                                1100L,
                                snapJson));
        var baseEval = gateService.evaluateBatch(baselineJob, new ConversionMetrics(100, 1000L, 2, 0.02));
        assertEquals(GateStatus.PASSED, baseEval.status());

        // 2. Evaluate a truncated batch (40 SKUs, totalQty=300) under default BLOCK mode
        Job truncatedJob =
                invRepo.createOrGet(
                        new Job(
                                "batch-trunc",
                                "TARGET",
                                "truncated.csv",
                                "req-trunc",
                                "b".repeat(64),
                                512L,
                                "BLOCKED",
                                40L,
                                "blocked",
                                null,
                                2000L,
                                2000L,
                                snapJson));
        var blockedEval = gateService.evaluateBatch(truncatedJob, new ConversionMetrics(40, 300L, 0, 0.0));
        assertEquals(GateStatus.BLOCKED, blockedEval.status());
        assertEquals(GateMode.BLOCK, blockedEval.mode());
        assertEquals(2, blockedEval.violations().size());

        // Verify AlertDispatchService received CRITICAL GATE846 alert
        ArgumentCaptor<AlertMessage> alertCaptor = ArgumentCaptor.forClass(AlertMessage.class);
        verify(alerts, atLeastOnce()).dispatch(alertCaptor.capture());
        assertTrue(
                alertCaptor.getAllValues().stream()
                        .anyMatch(
                                m ->
                                        m.category() == AlertCategory.GATE846
                                                && m.severity() == AlertSeverity.CRITICAL
                                                && "TARGET".equals(m.partnerCode())));

        // Verify ExceptionHub recorded GATE_846 case
        var openCases =
                excRepo.page(new ExceptionQuery("default", "TARGET", "846", ExceptionStatus.OPEN, "", List.of("*"), 1, 20));
        assertEquals(1, openCases.total());
        assertEquals("GATE_846", openCases.items().get(0).sourceStage());

        // 3. Enforce RBAC & partner scope on approve/reject
        var viewer = new AdminPrincipal("default", "viewer1", "Viewer", RbacRole.VIEWER, Set.of("*"), "OAUTH");
        var wrongPartnerOp = new AdminPrincipal("default", "op2", "Op2", RbacRole.OPERATOR, Set.of("WALMART"), "OAUTH");
        var validOp = new AdminPrincipal("default", "op1", "Op1", RbacRole.OPERATOR, Set.of("TARGET"), "OAUTH");

        assertThrows(OpsForbiddenException.class, () -> gateService.approve(viewer, "batch-trunc", "ok"));
        assertThrows(OpsForbiddenException.class, () -> gateService.approve(wrongPartnerOp, "batch-trunc", "ok"));
        assertThrows(IllegalArgumentException.class, () -> gateService.approve(validOp, "batch-trunc", "  "));

        // 4. Approve blocked batch by authorized partner OPERATOR
        when(inventory846.get("TARGET", "batch-trunc")).thenReturn(truncatedJob);
        Job queuedJob =
                new Job(
                        "batch-trunc",
                        "TARGET",
                        "truncated.csv",
                        "req-trunc",
                        "b".repeat(64),
                        512L,
                        "QUEUED",
                        40L,
                        "人工审批放行",
                        null,
                        2000L,
                        3000L,
                        snapJson);
        when(inventory846.releaseBlockedJob("TARGET", "batch-trunc", "op1", "已核实季节性下架")).thenReturn(queuedJob);

        var decision = gateService.approve(validOp, "batch-trunc", "已核实季节性下架");
        assertEquals("QUEUED", decision.job().status());
        assertEquals(GateStatus.APPROVED, decision.gate().status());
        assertEquals("op1", decision.gate().decidedBy());

        // Double approval must fail with 409 IllegalStateException
        assertThrows(IllegalStateException.class, () -> gateService.approve(validOp, "batch-trunc", "retry"));

        // Exception case is resolved cleanly
        var resolvedCases =
                excRepo.page(new ExceptionQuery("default", "TARGET", "846", ExceptionStatus.RESOLVED, "", List.of("*"), 1, 20));
        assertEquals(1, resolvedCases.total());

        // 5. Reject workflow + policy WARN_ONLY workflow
        Job secondTruncated =
                invRepo.createOrGet(
                        new Job(
                                "batch-trunc-2",
                                "TARGET",
                                "trunc2.csv",
                                "req-trunc-2",
                                "c".repeat(64),
                                512L,
                                "BLOCKED",
                                20L,
                                "blocked",
                                null,
                                4000L,
                                4000L,
                                snapJson));
        assertEquals(GateStatus.BLOCKED, gateService.evaluateBatch(secondTruncated, new ConversionMetrics(20, 100L, 0, 0.0)).status());
        Job rejectedJob =
                new Job(
                        "batch-trunc-2",
                        "TARGET",
                        "trunc2.csv",
                        "req-trunc-2",
                        "c".repeat(64),
                        512L,
                        "REJECTED",
                        20L,
                        "rejected",
                        null,
                        4000L,
                        4500L,
                        snapJson);
        when(inventory846.rejectBlockedJob("TARGET", "batch-trunc-2", "op1", "上游导出漏数")).thenReturn(rejectedJob);
        var rejectedRes = gateService.reject(validOp, "batch-trunc-2", "上游导出漏数");
        assertEquals("REJECTED", rejectedRes.job().status());
        assertEquals(GateStatus.REJECTED, rejectedRes.gate().status());

        // 6. Audit logs contain GATE846_APPROVE & GATE846_REJECT
        var auditPage = auditService.page("", "TARGET", "", null, null, 1, 20);
        assertTrue(auditPage.items().stream().anyMatch(a -> "GATE846_APPROVE".equals(a.action())));
        assertTrue(auditPage.items().stream().anyMatch(a -> "GATE846_REJECT".equals(a.action())));

        // 7. Partner policy switch to WARN_ONLY allows delivery with WARNED status
        var impl = new AdminPrincipal("default", "impl1", "Impl", RbacRole.IMPLEMENTER, Set.of("TARGET"), "OAUTH");
        gateService.savePolicy(impl, "TARGET", GateMode.WARN_ONLY, 30.0, 50.0, 80.0);
        Job warnBatch =
                invRepo.createOrGet(
                        new Job(
                                "batch-warn",
                                "TARGET",
                                "warn.csv",
                                "req-warn",
                                "d".repeat(64),
                                512L,
                                "PROCESSING",
                                50L,
                                "proc",
                                null,
                                5000L,
                                5000L,
                                snapJson));
        var warnedEval = gateService.evaluateBatch(warnBatch, new ConversionMetrics(50, 300L, 0, 0.0));
        assertEquals(GateStatus.WARNED, warnedEval.status());

        // Suppress unused warnings
        assertNotNull(mock(Inventory846Files.class));
        assertNotNull(mock(ITranslationService.class));
        assertNotNull(mock(IWorkflowRepository.class));
        assertNotNull(mock(As2Runtime.class));
        assertNotNull(AuditLogQuery.class);
    }
}
