package com.yt.ai.inventory846;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.as2.AiSecretVault;
import com.yt.ai.as2.Order850Database;
import com.yt.ai.config.As2Settings;
import com.yt.ai.config.OpsSettings;
import com.yt.ai.domain.governance.model.RbacModels.AdminPrincipal;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.*;
import com.yt.ai.domain.inventory846.port.ImapMailClient;
import com.yt.ai.domain.inventory846.port.ImapMailClient.*;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.infrastructure.adapter.repository.AlertRepository;
import com.yt.ai.infrastructure.adapter.repository.ExceptionHubRepository;
import com.yt.ai.infrastructure.adapter.repository.Inventory846ImapRepository;
import com.yt.ai.infrastructure.dao.AlertMapper;
import com.yt.ai.infrastructure.dao.ExceptionHubMapper;
import com.yt.ai.infrastructure.dao.Inventory846ImapMapper;
import com.yt.ai.ops.AlertDispatchService;
import com.yt.ai.ops.ExceptionHubService;
import com.yt.ai.types.enums.RbacRole;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class Inventory846ImapServiceTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper json = new ObjectMapper();
    private Inventory846ImapRepository repository;
    private ImapMailClient mailClient;
    private Inventory846Service inventory846;
    private PartnerConfigurationService partners;
    private Order850Database slots;
    private ExceptionHubService exceptionHub;
    private Inventory846ImapService service;

    @BeforeEach
    void setUp() {
        var ds = new DriverManagerDataSource(
                "jdbc:h2:mem:imap846_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        repository = new Inventory846ImapRepository(new Inventory846ImapMapper(ds, json, true));
        var excRepo = new ExceptionHubRepository(new ExceptionHubMapper(ds, true));
        var alertRepo = new AlertRepository(new AlertMapper(ds, true));
        var alertService = new AlertDispatchService(
                alertRepo, List.of(), new AiSecretVault("0123456789abcdef0123456789abcdef"), json, new OpsSettings());
        exceptionHub = new ExceptionHubService(excRepo, alertService);

        mailClient = mock(ImapMailClient.class);
        inventory846 = mock(Inventory846Service.class);
        partners = mock(PartnerConfigurationService.class);
        slots = mock(Order850Database.class);
        when(slots.acquireReceive(anyString(), anyString(), anyLong())).thenReturn(true);
        when(partners.get("ACME")).thenReturn(PartnerEntity.builder().partnerCode("ACME").build());
        when(partners.get("BETA")).thenReturn(PartnerEntity.builder().partnerCode("BETA").build());

        var settings = new As2Settings();
        settings.setDataDir(tempDir.resolve("as2").toString());
        settings.setKeystorePassword("0123456789abcdef0123456789abcdef");

        service = new Inventory846ImapService(
                repository, mailClient, inventory846, partners, slots, settings,
                Clock.fixed(Instant.parse("2026-11-27T08:00:00Z"), ZoneOffset.UTC));
        service.attachOpsHooks(exceptionHub, alertService);
    }

    @Test
    void encryptsPasswordRoutesUniqueMatchAndQuarantinesAmbiguousOrUntrustedMails() throws Exception {
        var ch = service.upsertChannel(new Inventory846ImapService.ChannelRequest(
                null, "ERP Inventory Mailbox", "imap.example.test", 993, SslMode.IMAPS,
                "edi@example.test", "super-secret-imap-pass", "INBOX", 60,
                List.of("@trusted.test"), List.of(".csv"), 10L * 1024 * 1024,
                List.of(
                        new SubjectRouteRule("ACME", "\\bACME\\b", "ACME inventory"),
                        new SubjectRouteRule("BETA", "\\bBETA\\b", "BETA inventory")),
                true), "admin");
        assertTrue(ch.passwordConfigured());
        // Raw password must be encrypted in DB
        String storedCipher = repository.findChannel("default", ch.id()).orElseThrow().encryptedPassword();
        assertFalse(storedCipher.contains("super-secret-imap-pass"));

        // Update without password keeps existing encrypted secret
        var updated = service.upsertChannel(new Inventory846ImapService.ChannelRequest(
                ch.id(), "ERP Inventory Mailbox v2", "imap.example.test", 993, SslMode.IMAPS,
                "edi@example.test", "", "INBOX", 60,
                List.of("@trusted.test"), List.of(".csv"), 10L * 1024 * 1024,
                List.of(
                        new SubjectRouteRule("ACME", "\\bACME\\b", "ACME inventory"),
                        new SubjectRouteRule("BETA", "\\bBETA\\b", "BETA inventory")),
                true), "admin");
        assertEquals("ERP Inventory Mailbox v2", updated.name());
        assertEquals(storedCipher, repository.findChannel("default", ch.id()).orElseThrow().encryptedPassword());

        byte[] csvBytes = "sku,qty\nSKU-1,10\n".getBytes(StandardCharsets.UTF_8);
        when(inventory846.receive(eq("ACME"), anyString(), anyString(), isNull(), eq((long) csvBytes.length), any()))
                .thenReturn(new IInventory846Repository.Job(
                        "job-1", "ACME", "stock.csv", "k", "sha", csvBytes.length, "RECEIVED", 0, "ok", null, 1L, 1L, "{}"));

        List<FetchedMail> mails = List.of(
                // 1) Unique match -> ACME
                new FetchedMail(101L, "erp@trusted.test", "[ACME] Daily 846 Stock", 1L, List.of(
                        new AttachmentPart(0, "stock.csv", "text/csv", false, csvBytes.length, () -> new ByteArrayInputStream(csvBytes)))),
                // 2) Zero match -> Quarantine ZERO_MATCH
                new FetchedMail(102L, "erp@trusted.test", "Daily Stock Without Partner Tag", 2L, List.of(
                        new AttachmentPart(0, "unknown.csv", "text/csv", false, csvBytes.length, () -> new ByteArrayInputStream(csvBytes)))),
                // 3) Multi match -> Quarantine MULTI_MATCH (never guess!)
                new FetchedMail(103L, "erp@trusted.test", "Combined ACME and BETA Stock", 3L, List.of(
                        new AttachmentPart(0, "both.csv", "text/csv", false, csvBytes.length, () -> new ByteArrayInputStream(csvBytes)))),
                // 4) Untrusted sender -> Quarantine UNTRUSTED_SENDER
                new FetchedMail(104L, "stranger@evil.test", "[ACME] Fake Stock", 4L, List.of(
                        new AttachmentPart(0, "fake.csv", "text/csv", false, csvBytes.length, () -> new ByteArrayInputStream(csvBytes)))));

        when(mailClient.fetchSinceUid(any(), eq(0L), eq(50))).thenReturn(new MailboxBatch(777L, mails));

        var summary = service.pollChannel(ch.id());
        assertEquals(4, summary.processedMails());
        assertEquals(1, summary.ingestedFiles());
        assertEquals(3, summary.quarantinedFiles());

        // Cursor advanced to 104
        var cursor = repository.findCursor(ch.id(), "INBOX").orElseThrow();
        assertEquals(777L, cursor.uidValidity());
        assertEquals(104L, cursor.lastUid());

        // Verify 3 open quarantine items with exact reasons
        var qPage = service.pageQuarantine(QuarantineStatus.OPEN, 1, 20);
        assertEquals(3, qPage.total());
        var reasons = qPage.items().stream().map(ImapQuarantineRecord::reasonCode).toList();
        assertTrue(reasons.containsAll(List.of(
                QuarantineReason.ZERO_MATCH, QuarantineReason.MULTI_MATCH, QuarantineReason.UNTRUSTED_SENDER)));

        // Manual assign ZERO_MATCH item to BETA
        var zeroItem = qPage.items().stream()
                .filter(i -> i.reasonCode() == QuarantineReason.ZERO_MATCH).findFirst().orElseThrow();
        when(inventory846.receive(eq("BETA"), anyString(), anyString(), isNull(), eq((long) csvBytes.length), any()))
                .thenReturn(new IInventory846Repository.Job(
                        "job-beta-1", "BETA", "unknown.csv", "k2", "sha", csvBytes.length, "RECEIVED", 0, "ok", null, 1L, 1L, "{}"));
        var principal = new AdminPrincipal("default", "op1", "Op", RbacRole.OPERATOR, Set.of("*"), "LOCAL");
        var assigned = service.assignQuarantine(principal, zeroItem.id(), "BETA", "确认归属BETA");
        assertEquals(QuarantineStatus.ASSIGNED, assigned.status());
        assertEquals("BETA", assigned.assignedPartner());
        assertEquals("job-beta-1", assigned.inventoryJobId());

        // Manual discard MULTI_MATCH item
        var multiItem = qPage.items().stream()
                .filter(i -> i.reasonCode() == QuarantineReason.MULTI_MATCH).findFirst().orElseThrow();
        var discarded = service.discardQuarantine(principal, multiItem.id(), "重复合并附件，作废");
        assertEquals(QuarantineStatus.DISCARDED, discarded.status());
    }

    @Test
    void doesNotAdvanceCursorOnTransientReceiveErrorAndRetriesWithSameIdempotencyKey() throws Exception {
        var ch = service.upsertChannel(new Inventory846ImapService.ChannelRequest(
                null, "Retry Channel", "imap.example.test", 993, SslMode.IMAPS,
                "edi@example.test", "secret-pass", "INBOX", 60,
                List.of("erp@trusted.test"), List.of(".csv"), 1024 * 1024L,
                List.of(new SubjectRouteRule("ACME", "ACME", "ACME")), true), "admin");

        byte[] csvBytes = "sku,qty\nSKU-9,5\n".getBytes(StandardCharsets.UTF_8);
        var mail = new FetchedMail(201L, "erp@trusted.test", "ACME Stock", 1L, List.of(
                new AttachmentPart(0, "retry.csv", "text/csv", false, csvBytes.length, () -> new ByteArrayInputStream(csvBytes))));
        when(mailClient.fetchSinceUid(any(), eq(0L), eq(50))).thenReturn(new MailboxBatch(888L, List.of(mail)));

        AtomicInteger attempt = new AtomicInteger();
        ArgumentCaptor<String> idemCaptor = ArgumentCaptor.forClass(String.class);
        when(inventory846.receive(eq("ACME"), anyString(), idemCaptor.capture(), isNull(), anyLong(), any()))
                .thenAnswer(inv -> {
                    if (attempt.incrementAndGet() == 1) {
                        throw new RuntimeException("Transient disk pressure");
                    }
                    return new IInventory846Repository.Job(
                            "job-retry-ok", "ACME", "retry.csv", "k", "sha", csvBytes.length, "RECEIVED", 0, "ok", null, 1L, 1L, "{}");
                });

        // First poll fails transiently -> cursor must NOT advance!
        var first = service.pollChannel(ch.id());
        assertEquals(0, first.ingestedFiles());
        assertTrue(repository.findCursor(ch.id(), "INBOX").isEmpty());

        // Second poll succeeds with exact same idempotency key and advances cursor!
        var second = service.pollChannel(ch.id());
        assertEquals(1, second.ingestedFiles());
        assertEquals(201L, repository.findCursor(ch.id(), "INBOX").orElseThrow().lastUid());
        assertEquals(2, idemCaptor.getAllValues().size());
        assertEquals(idemCaptor.getAllValues().get(0), idemCaptor.getAllValues().get(1));
        assertTrue(idemCaptor.getAllValues().get(0).startsWith("IMAP846_"));
    }

    @Test
    void rejectsPlainImapByDefaultFailsClosedWithoutMasterKeyAndCleansUpMailboxBatch() throws Exception {
        // 1. 默认禁止明文 IMAP (PLAIN)
        var plainReq = new Inventory846ImapService.ChannelRequest(
                null, "Plain Channel", "imap.example.test", 143, SslMode.PLAIN,
                "edi@example.test", "secret-pass", "INBOX", 60,
                List.of("erp@trusted.test"), List.of(".csv"), 1024 * 1024L,
                List.of(new SubjectRouteRule("ACME", "ACME", "ACME")), true);
        assertThrows(IllegalArgumentException.class, () -> service.upsertChannel(plainReq, "admin"));

        // 2. 未配置>=16位主密钥时 Fail-Closed（不再静默回退硬编码 dev 密钥）
        var blankKeySettings = new As2Settings();
        blankKeySettings.setDataDir(tempDir.resolve("as2-blank").toString());
        blankKeySettings.setKeystorePassword("");
        var blankService = new Inventory846ImapService(
                repository, mailClient, inventory846, partners, slots, blankKeySettings,
                Clock.fixed(Instant.parse("2026-11-27T08:00:00Z"), ZoneOffset.UTC));
        var secureReq = new Inventory846ImapService.ChannelRequest(
                null, "NoKey Channel", "imap.example.test", 993, SslMode.IMAPS,
                "edi@example.test", "secret-pass", "INBOX", 60,
                List.of("erp@trusted.test"), List.of(".csv"), 1024 * 1024L,
                List.of(new SubjectRouteRule("ACME", "ACME", "ACME")), true);
        var err = assertThrows(IllegalStateException.class, () -> blankService.upsertChannel(secureReq, "admin"));
        assertTrue(err.getMessage().contains("EDI_AS2_KEYSTORE_PASSWORD"));

        // 3. 验证 MailboxBatch.close() 无论轮询成功或异常均被调用以清理流式暂存文件
        var ch = service.upsertChannel(secureReq, "admin");
        AtomicInteger cleaned = new AtomicInteger();
        when(mailClient.fetchSinceUid(any(), eq(0L), eq(50)))
                .thenReturn(new MailboxBatch(999L, List.of(), cleaned::incrementAndGet));
        service.pollChannel(ch.id());
        assertEquals(1, cleaned.get());

        // SEC-06: 解密阶段空密钥 Fail-Closed + 数据库历史遗留 PLAIN 通道轮询阶段 Fail-Closed
        var decryptErr = assertThrows(IllegalStateException.class, () -> blankService.pollChannel(ch.id()));
        assertTrue(decryptErr.getMessage().contains("EDI_AS2_KEYSTORE_PASSWORD")
                || (decryptErr.getCause() != null && decryptErr.getCause().getMessage().contains("EDI_AS2_KEYSTORE_PASSWORD")));

        var legacyPlain = repository.upsertChannel(new ImapChannel(
                "legacy-plain-1", "default", "Legacy Plain", "imap.example.test", 143, SslMode.PLAIN,
                "edi@example.test", repository.findChannel("default", ch.id()).orElseThrow().encryptedPassword(),
                "INBOX", 60, List.of("erp@trusted.test"), List.of(".csv"), 1024 * 1024L,
                List.of(new SubjectRouteRule("ACME", "ACME", "ACME")), true, "admin", 1L));
        var plainErr = assertThrows(IllegalStateException.class, () -> service.pollChannel(legacyPlain.id()));
        assertTrue(plainErr.getMessage().contains("PLAIN"));
    }

    @Test
    void drainsTruncatedBatchesAndQuarantinesBatchSpoolOverflowWithoutStallingCursor() throws Exception {
        var ch = service.upsertChannel(new Inventory846ImapService.ChannelRequest(
                null, "Overflow Resilient Channel", "imap.example.test", 993, SslMode.IMAPS,
                "edi@example.test", "secret-pass", "INBOX", 60,
                List.of("erp@trusted.test"), List.of(".csv"), 1024 * 1024L,
                List.of(new SubjectRouteRule("ACME", "ACME", "ACME")), true), "admin");

        byte[] okCsv = "sku,qty\nOK-1,10\n".getBytes(StandardCharsets.UTF_8);
        when(inventory846.receive(eq("ACME"), anyString(), anyString(), isNull(), eq((long) okCsv.length), any()))
                .thenReturn(new IInventory846Repository.Job(
                        "job-ok", "ACME", "ok.csv", "k", "sha", okCsv.length, "RECEIVED", 0, "ok", null, 1L, 1L, "{}"));

        // Poll 1: 正常第 1 封成功推进游标至 301
        when(mailClient.fetchSinceUid(any(), eq(0L), eq(50))).thenReturn(new MailboxBatch(901L, List.of(
                new FetchedMail(301L, "erp@trusted.test", "[ACME] Stock 1", 1L, List.of(
                        new AttachmentPart(0, "p1.csv", "text/csv", false, okCsv.length, () -> new ByteArrayInputStream(okCsv)))))));
        var s1 = service.pollChannel(ch.id());
        assertEquals(1, s1.ingestedFiles());
        assertEquals(301L, repository.findCursor(ch.id(), "INBOX").orElseThrow().lastUid());

        // Poll 2: 单封邮件第2个附件因单轮暂存上限(非单附件上限)抛出 PayloadTooLargeException -> 进入 INVALID_ATTACHMENT 隔离并推进游标至 302
        when(mailClient.fetchSinceUid(any(), eq(301L), eq(50))).thenReturn(new MailboxBatch(901L, List.of(
                new FetchedMail(302L, "erp@trusted.test", "[ACME] Huge Multi", 2L, List.of(
                        new AttachmentPart(0, "ok.csv", "text/csv", false, okCsv.length, () -> new ByteArrayInputStream(okCsv)),
                        new AttachmentPart(1, "overflow.csv", "text/csv", false, 536_870_913L, () -> {
                            throw new com.yt.ai.infrastructure.transport.as2.BoundedInputStream.PayloadTooLargeException(536_870_912L);
                        }))))));
        var s2 = service.pollChannel(ch.id());
        assertEquals(1, s2.ingestedFiles());
        assertEquals(1, s2.quarantinedFiles());
        assertEquals(302L, repository.findCursor(ch.id(), "INBOX").orElseThrow().lastUid());

        var qItems = service.pageQuarantine(QuarantineStatus.OPEN, 1, 20).items();
        assertEquals(1, qItems.size());
        assertEquals(QuarantineReason.INVALID_ATTACHMENT, qItems.get(0).reasonCode());
        assertTrue(qItems.get(0).detail().contains("单轮上限"));

        // Poll 3: 游标已推进，后续正常邮件不受阻塞继续入库
        when(mailClient.fetchSinceUid(any(), eq(302L), eq(50))).thenReturn(new MailboxBatch(901L, List.of(
                new FetchedMail(303L, "erp@trusted.test", "[ACME] Stock 3", 3L, List.of(
                        new AttachmentPart(0, "p3.csv", "text/csv", false, okCsv.length, () -> new ByteArrayInputStream(okCsv)))))));
        var s3 = service.pollChannel(ch.id());
        assertEquals(1, s3.ingestedFiles());
        assertEquals(303L, repository.findCursor(ch.id(), "INBOX").orElseThrow().lastUid());
    }
}
