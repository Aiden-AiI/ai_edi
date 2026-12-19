package com.yt.ai.infrastructure.adapter.port;

import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.SslMode;
import com.yt.ai.domain.inventory846.port.ImapMailClient.AttachmentPart;
import com.yt.ai.domain.inventory846.port.ImapMailClient.ConnectionSpec;
import com.yt.ai.infrastructure.transport.as2.BoundedInputStream;
import jakarta.activation.DataHandler;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.UIDFolder;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JakartaImapMailClientStreamingTest {

    @TempDir
    Path tempDir;

    @Test
    void streamsAttachmentsToSpoolFilesWithBoundedCapAndCleansUpOnClose() throws Exception {
        Path spoolDir = tempDir.resolve("spool");
        var client = new JakartaImapMailClient(spoolDir);

        MimeMessage msg = new MimeMessage(Session.getInstance(new Properties()));
        MimeMultipart mp = new MimeMultipart();

        byte[] normalBytes = "sku,qty\nA-100,42\n".repeat(1000).getBytes(StandardCharsets.UTF_8);
        MimeBodyPart normalPart = new MimeBodyPart();
        normalPart.setFileName("normal.csv");
        normalPart.setDataHandler(new DataHandler(new ByteArrayDataSource(normalBytes, "text/csv")));
        mp.addBodyPart(normalPart);

        byte[] oversizedBytes = "X".repeat(200 * 1024).getBytes(StandardCharsets.US_ASCII);
        MimeBodyPart oversizedPart = new MimeBodyPart();
        oversizedPart.setFileName("oversized.csv");
        oversizedPart.setDataHandler(new DataHandler(new ByteArrayDataSource(oversizedBytes, "text/csv")));
        mp.addBodyPart(oversizedPart);

        msg.setContent(mp);
        msg.saveChanges();

        List<AttachmentPart> parts = new ArrayList<>();
        List<Path> spooled = new ArrayList<>();
        long maxBytes = 64 * 1024L;
        client.collectAttachments(msg, parts, spooled, maxBytes, 0);

        assertEquals(2, parts.size());
        assertEquals(2, spooled.size());
        assertEquals(normalBytes.length, parts.get(0).sizeHint());
        // 超限附件最多落盘 maxBytes + 1 字节，不整块读入堆内存
        assertEquals(maxBytes + 1, parts.get(1).sizeHint());
        assertEquals(maxBytes + 1, Files.size(spooled.get(1)));

        try (var in = parts.get(0).streamSupplier().open()) {
            assertArrayEquals(normalBytes, in.readAllBytes());
        }

        // 模拟 MailboxBatch.close() 清理暂存文件
        for (Path p : spooled) {
            Files.deleteIfExists(p);
        }
        try (var stream = Files.list(spoolDir)) {
            assertEquals(0, stream.count());
        }
    }

    @Test
    void skipsSpoolingDisallowedExtensionsEnforcesBatchCapPreventsOverflowAndSweepsOrphans() throws Exception {
        Path spoolDir = tempDir.resolve("spool-sec");
        var client = new JakartaImapMailClient(spoolDir);

        MimeMessage msg = new MimeMessage(Session.getInstance(new Properties()));
        MimeMultipart mp = new MimeMultipart();

        byte[] exeBytes = "MZ".repeat(10_000).getBytes(StandardCharsets.US_ASCII);
        MimeBodyPart exePart = new MimeBodyPart();
        exePart.setFileName("malware.exe");
        exePart.setDataHandler(new DataHandler(new ByteArrayDataSource(exeBytes, "application/octet-stream")));
        mp.addBodyPart(exePart);

        byte[] csvBytes = "sku,qty\nB-1,10\n".repeat(500).getBytes(StandardCharsets.UTF_8);
        MimeBodyPart csvPart = new MimeBodyPart();
        csvPart.setFileName("stock.csv");
        csvPart.setDataHandler(new DataHandler(new ByteArrayDataSource(csvBytes, "text/csv")));
        mp.addBodyPart(csvPart);

        msg.setContent(mp);
        msg.saveChanges();

        // SEC-04: 非允许扩展名不落盘，仅允许 .csv 落盘；CR-004: Long.MAX_VALUE 不发生整数溢出
        List<AttachmentPart> parts = new ArrayList<>();
        List<Path> spooled = new ArrayList<>();
        client.collectAttachments(msg, parts, spooled, Long.MAX_VALUE, List.of(".csv"),
                new java.util.concurrent.atomic.AtomicLong(), 1024 * 1024L, 0);
        assertEquals(2, parts.size());
        assertEquals(1, spooled.size(), "非允许扩展名不得写入磁盘暂存");
        assertEquals(0L, parts.get(0).sizeHint());
        assertEquals(csvBytes.length, parts.get(1).sizeHint());

        // SEC-04: 单轮总暂存上限拦截
        assertThrows(IllegalStateException.class, () -> client.collectAttachments(
                msg, new ArrayList<>(), new ArrayList<>(), Long.MAX_VALUE, List.of(".csv"),
                new java.util.concurrent.atomic.AtomicLong(), 100L, 0));

        // SEC-05: 清理超过 1 小时的孤儿暂存文件，保留新鲜文件
        Path orphan = Files.createTempFile(spoolDir, "imap846-spool-", ".bin");
        Files.setLastModifiedTime(orphan, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 7_200_000L));
        client.sweepOrphanSpoolFiles();
        assertFalse(Files.exists(orphan), "超期孤儿暂存文件应被清理");
        assertTrue(Files.exists(spooled.get(0)), "仍在使用的活跃暂存文件不应被误删");
    }

    @Test
    void fetchSinceUidTruncatesMultiMessageBatchOnSpoolCapAndIsolatesSingleOversizedMail() throws Exception {
        Path spoolDir = tempDir.resolve("spool-batch-cap");
        MimeMessage m10 = csvMail("erp@trusted.test", "[ACME] 10", "u10.csv", "X".repeat(60).getBytes(StandardCharsets.US_ASCII));
        MimeMessage m11 = csvMail("erp@trusted.test", "[ACME] 11", "u11.csv", "Y".repeat(60).getBytes(StandardCharsets.US_ASCII));
        MimeMessage m12 = csvMail("erp@trusted.test", "[ACME] 12", "u12.csv", "Z".repeat(60).getBytes(StandardCharsets.US_ASCII));

        MimeMessage singleHuge = new MimeMessage(Session.getInstance(new Properties()));
        singleHuge.setFrom(new InternetAddress("erp@trusted.test"));
        singleHuge.setSubject("[ACME] Huge multi-attachment");
        singleHuge.setSentDate(new Date());
        MimeMultipart hugeMp = new MimeMultipart();
        byte[] ok40 = "sku,qty\nA1,10\n".repeat(3).substring(0, 40).getBytes(StandardCharsets.US_ASCII);
        hugeMp.addBodyPart(csvPart("ok.csv", ok40));
        hugeMp.addBodyPart(csvPart("overflow1.csv", "B".repeat(80).getBytes(StandardCharsets.US_ASCII)));
        hugeMp.addBodyPart(csvPart("overflow2.csv", "C".repeat(50).getBytes(StandardCharsets.US_ASCII)));
        singleHuge.setContent(hugeMp);
        singleHuge.saveChanges();

        List<MimeMessage> mailbox = new ArrayList<>(List.of(m10, m11, m12));
        List<Long> uids = new ArrayList<>(List.of(10L, 11L, 12L));

        Folder uidFolder = mock(Folder.class, withSettings().extraInterfaces(UIDFolder.class));
        Store store = mock(Store.class);
        when(store.getFolder("INBOX")).thenReturn(uidFolder);
        when(uidFolder.exists()).thenReturn(true);
        when(((UIDFolder) uidFolder).getUIDValidity()).thenReturn(901L);
        when(((UIDFolder) uidFolder).getMessagesByUID(anyLong(), eq(UIDFolder.MAXUID)))
                .thenAnswer(inv -> {
                    long start = inv.getArgument(0);
                    List<Message> out = new ArrayList<>();
                    for (int i = 0; i < mailbox.size(); i++) {
                        if (uids.get(i) >= start) {
                            out.add(mailbox.get(i));
                        }
                    }
                    return out.toArray(Message[]::new);
                });
        when(((UIDFolder) uidFolder).getUID(any())).thenAnswer(inv -> {
            Message target = inv.getArgument(0);
            int idx = mailbox.indexOf(target);
            return idx >= 0 ? uids.get(idx) : -1L;
        });

        var client = new JakartaImapMailClient(spoolDir) {
            @Override
            Store connectStore(ConnectionSpec spec) {
                return store;
            }
        };

        ConnectionSpec spec = new ConnectionSpec(
                "imap.example.test", 993, SslMode.IMAPS, "user", "pass", "INBOX",
                5000, 5000, 1024L, List.of("erp@trusted.test"), List.of(".csv"), 100L);

        // CR-001 (A): 3 封各 60B 累计超 100B 上限时，按完整邮件边界分轮截断返回，每轮close零残留
        try (var b1 = client.fetchSinceUid(spec, 0L, 50)) {
            assertEquals(1, b1.messages().size());
            assertEquals(10L, b1.messages().get(0).uid());
            assertEquals(1, countFiles(spoolDir));
        }
        assertEquals(0, countFiles(spoolDir));

        try (var b2 = client.fetchSinceUid(spec, 10L, 50)) {
            assertEquals(1, b2.messages().size());
            assertEquals(11L, b2.messages().get(0).uid());
        }
        assertEquals(0, countFiles(spoolDir));

        try (var b3 = client.fetchSinceUid(spec, 11L, 50)) {
            assertEquals(1, b3.messages().size());
            assertEquals(12L, b3.messages().get(0).uid());
        }
        assertEquals(0, countFiles(spoolDir));

        // CR-001 (B): 首封邮件自身多附件合计超过 100B 时，已完整落盘的 ok.csv 完整保留，超限附件抛 PayloadTooLargeException（绝不截断入库），且临时分片立即删除
        mailbox.clear();
        uids.clear();
        mailbox.add(singleHuge);
        uids.add(20L);
        try (var hugeBatch = client.fetchSinceUid(spec, 12L, 50)) {
            assertEquals(1, hugeBatch.messages().size());
            var mail = hugeBatch.messages().get(0);
            assertEquals(20L, mail.uid());
            assertEquals(3, mail.attachments().size());
            try (var in = mail.attachments().get(0).streamSupplier().open()) {
                assertArrayEquals(ok40, in.readAllBytes());
            }
            assertThrows(BoundedInputStream.PayloadTooLargeException.class,
                    () -> mail.attachments().get(1).streamSupplier().open());
            assertThrows(BoundedInputStream.PayloadTooLargeException.class,
                    () -> mail.attachments().get(2).streamSupplier().open());
            assertEquals(1, countFiles(spoolDir), "仅 ok.csv 保留有效暂存，溢出分片不得残留");
        }
        assertEquals(0, countFiles(spoolDir));
    }

    private static MimeMessage csvMail(String from, String subject, String filename, byte[] bytes) throws Exception {
        MimeMessage msg = new MimeMessage(Session.getInstance(new Properties()));
        msg.setFrom(new InternetAddress(from));
        msg.setSubject(subject);
        msg.setSentDate(new Date());
        MimeMultipart mp = new MimeMultipart();
        mp.addBodyPart(csvPart(filename, bytes));
        msg.setContent(mp);
        msg.saveChanges();
        return msg;
    }

    private static MimeBodyPart csvPart(String filename, byte[] bytes) throws Exception {
        MimeBodyPart part = new MimeBodyPart();
        part.setFileName(filename);
        part.setDataHandler(new DataHandler(new ByteArrayDataSource(bytes, "text/csv")));
        return part;
    }

    private static long countFiles(Path dir) throws Exception {
        if (!Files.exists(dir)) return 0;
        try (var s = Files.list(dir)) {
            return s.count();
        }
    }
}
