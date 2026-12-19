package com.yt.ai.infrastructure.adapter.port;

import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.SslMode;
import com.yt.ai.domain.inventory846.port.ImapMailClient;
import com.yt.ai.domain.inventory846.service.Inventory846ImapRouter;
import com.yt.ai.infrastructure.transport.as2.BoundedInputStream;
import jakarta.annotation.PostConstruct;
import jakarta.mail.Address;
import jakarta.mail.BodyPart;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.UIDFolder;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeUtility;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 基于 Jakarta Mail（Eclipse Angus Mail）的 IMAP/IMAPS 客户端适配器。
 *
 * <p>严格配置连接与读取超时，只读打开文件夹，发件人/扩展名预过滤并采用 O(1) 堆内存流式落盘暂存附件（避免 187MB+ 附件 OOM 与未认证磁盘 DoS）。
 */
@Component
public class JakartaImapMailClient implements ImapMailClient {

    private static final int STREAM_BUFFER_SIZE = 8192;
    private static final long ORPHAN_SPOOL_MAX_AGE_MS = 3_600_000L;

    private final Path spoolDir;

    @Autowired
    public JakartaImapMailClient(@Value("${edi.as2.data-dir:data/as2}") String dataDir) {
        this(Path.of(dataDir, "imap846-spool"));
    }

    public JakartaImapMailClient(Path spoolDir) {
        this.spoolDir = Objects.requireNonNull(spoolDir, "spoolDir");
    }

    /** 清理上次进程异常崩溃（SIGKILL/OOM）残留超过 1 小时的孤儿暂存文件。 */
    @PostConstruct
    public void sweepOrphanSpoolFiles() {
        if (!Files.isDirectory(spoolDir) || Files.isSymbolicLink(spoolDir)) {
            return;
        }
        long cutoff = Instant.now().toEpochMilli() - ORPHAN_SPOOL_MAX_AGE_MS;
        try (var entries = Files.list(spoolDir)) {
            entries.filter(p -> {
                String name = p.getFileName().toString();
                if (!name.startsWith("imap846-spool-") || !name.endsWith(".bin") || Files.isSymbolicLink(p)) {
                    return false;
                }
                try {
                    return Files.getLastModifiedTime(p).toMillis() < cutoff;
                } catch (Exception ignored) {
                    return false;
                }
            }).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                }
            });
        } catch (Exception ignored) {
        }
    }

    @Override
    public void testConnection(ConnectionSpec spec) throws Exception {
        try (Store store = connectStore(spec)) {
            Folder folder = store.getFolder(spec.folder());
            if (folder == null || !folder.exists()) {
                throw new IllegalArgumentException("邮箱文件夹不存在: " + spec.folder());
            }
            folder.open(Folder.READ_ONLY);
            folder.close(false);
        }
    }

    private static final class BatchSpoolLimitExceededException extends IllegalStateException {
        BatchSpoolLimitExceededException(long limitBytes) {
            super("单轮 IMAP 附件暂存总大小超过上限(" + limitBytes + " bytes)");
        }
    }

    @Override
    public MailboxBatch fetchSinceUid(ConnectionSpec spec, long afterUid, int maxMessages) throws Exception {
        List<Path> batchSpooledFiles = new ArrayList<>();
        boolean returned = false;
        long uidValidity;
        List<FetchedMail> fetched = new ArrayList<>();
        try {
            long maxAttachmentCap = Math.min(256L * 1024 * 1024, Math.max(1024L, spec.maxAttachmentBytes()));
            long maxBatchSpoolCap = spec.maxBatchSpoolBytes() > 0
                    ? spec.maxBatchSpoolBytes()
                    : ConnectionSpec.DEFAULT_MAX_BATCH_SPOOL_BYTES;
            List<String> allowedSenders = spec.allowedSenders() == null ? List.of() : spec.allowedSenders();
            List<String> allowedExtensions = spec.allowedExtensions() == null ? List.of() : spec.allowedExtensions();
            AtomicLong batchSpooledBytes = new AtomicLong();

            try (Store store = connectStore(spec)) {
                Folder folder = store.getFolder(spec.folder());
                if (folder == null || !folder.exists()) {
                    throw new IllegalArgumentException("邮箱文件夹不存在: " + spec.folder());
                }
                folder.open(Folder.READ_ONLY);
                try {
                    if (!(folder instanceof UIDFolder uidFolder)) {
                        throw new IllegalStateException("目标邮件服务器不支持 IMAP UIDFolder 协议");
                    }
                    uidValidity = uidFolder.getUIDValidity();
                    Message[] rawMessages = uidFolder.getMessagesByUID(afterUid + 1, UIDFolder.MAXUID);
                    for (Message msg : rawMessages) {
                        if (msg == null) continue;
                        long uid = uidFolder.getUID(msg);
                        if (uid <= afterUid) continue;
                        String sender = extractSender(msg);
                        String subject = decodeHeader(msg.getSubject());
                        Date receivedDate = msg.getReceivedDate() != null ? msg.getReceivedDate() : msg.getSentDate();
                        long receivedAt = receivedDate == null ? System.currentTimeMillis() : receivedDate.getTime();
                        List<Path> msgSpooledFiles = new ArrayList<>();
                        AtomicBoolean msgOverflowed = new AtomicBoolean(false);
                        // 首封邮件自身即超出批暂存配额时降级为超限隔离元数据并推进游标，防止单封毒丸永久阻塞通道
                        boolean quarantineOnOverflow = fetched.isEmpty();
                        try {
                            List<AttachmentPart> attachments = new ArrayList<>();
                            // 未命中发件人白名单的邮件直接跳过附件落盘，防止外部垃圾邮件耗尽 data/as2 磁盘空间（仍返回元数据交上游隔离）
                            boolean senderTrusted = allowedSenders.isEmpty()
                                    || Inventory846ImapRouter.isSenderAllowed(sender, allowedSenders);
                            if (senderTrusted) {
                                collectAttachments(
                                        msg, attachments, msgSpooledFiles, maxAttachmentCap,
                                        allowedExtensions, batchSpooledBytes, maxBatchSpoolCap,
                                        quarantineOnOverflow, msgOverflowed, 0);
                            }
                            fetched.add(new FetchedMail(uid, sender, subject, receivedAt, List.copyOf(attachments)));
                            batchSpooledFiles.addAll(msgSpooledFiles);
                            if (msgOverflowed.get() || fetched.size() >= maxMessages) {
                                break;
                            }
                        } catch (BatchSpoolLimitExceededException batchLimit) {
                            // 已有前序完整邮件时，丢弃本封未完成暂存文件并提前截断本轮批次，留待游标推进后的下一轮继续处理
                            cleanupFiles(msgSpooledFiles);
                            break;
                        } catch (Throwable t) {
                            cleanupFiles(msgSpooledFiles);
                            throw t;
                        }
                    }
                } finally {
                    folder.close(false);
                }
            }
            fetched.sort(Comparator.comparingLong(FetchedMail::uid));
            List<Path> toCleanup = List.copyOf(batchSpooledFiles);
            MailboxBatch batch = new MailboxBatch(uidValidity, List.copyOf(fetched), () -> cleanupFiles(toCleanup));
            returned = true;
            return batch;
        } finally {
            // 覆盖 folder.close()/store.close() 抛异常或 JVM Error 等所有异常路径，确保绝不泄漏暂存文件
            if (!returned) {
                cleanupFiles(batchSpooledFiles);
            }
        }
    }

    Store connectStore(ConnectionSpec spec) throws Exception {
        if (spec.sslMode() == null) {
            throw new IllegalArgumentException("IMAP SSL 模式不能为空");
        }
        String protocol = spec.sslMode() == SslMode.IMAPS ? "imaps" : "imap";
        Properties props = new Properties();
        props.put("mail.store.protocol", protocol);
        props.put("mail." + protocol + ".host", spec.host());
        props.put("mail." + protocol + ".port", String.valueOf(spec.port()));
        props.put("mail." + protocol + ".connectiontimeout", String.valueOf(Math.max(3000, spec.connectTimeoutMs())));
        props.put("mail." + protocol + ".timeout", String.valueOf(Math.max(5000, spec.readTimeoutMs())));
        if (spec.sslMode() == SslMode.IMAPS) {
            props.put("mail.imaps.ssl.enable", "true");
            props.put("mail.imaps.ssl.checkserveridentity", "true");
        } else if (spec.sslMode() == SslMode.STARTTLS) {
            props.put("mail.imap.starttls.enable", "true");
            props.put("mail.imap.starttls.required", "true");
            props.put("mail.imap.ssl.checkserveridentity", "true");
        }
        Session session = Session.getInstance(props);
        Store store = session.getStore(protocol);
        store.connect(spec.host(), spec.port(), spec.username(), spec.password());
        return store;
    }

    void collectAttachments(Part part, List<AttachmentPart> out, List<Path> spooledFiles, long maxAttachmentBytes, int depth) throws Exception {
        collectAttachments(part, out, spooledFiles, maxAttachmentBytes, List.of(), new AtomicLong(), ConnectionSpec.DEFAULT_MAX_BATCH_SPOOL_BYTES, depth);
    }

    void collectAttachments(
            Part part,
            List<AttachmentPart> out,
            List<Path> spooledFiles,
            long maxAttachmentBytes,
            List<String> allowedExtensions,
            AtomicLong batchSpooledBytes,
            long maxBatchSpoolBytes,
            int depth) throws Exception {
        collectAttachments(
                part, out, spooledFiles, maxAttachmentBytes, allowedExtensions,
                batchSpooledBytes, maxBatchSpoolBytes, false, new AtomicBoolean(false), depth);
    }

    private void collectAttachments(
            Part part,
            List<AttachmentPart> out,
            List<Path> spooledFiles,
            long maxAttachmentBytes,
            List<String> allowedExtensions,
            AtomicLong batchSpooledBytes,
            long maxBatchSpoolBytes,
            boolean quarantineOnOverflow,
            AtomicBoolean msgOverflowed,
            int depth) throws Exception {
        if (depth > 8 || out.size() >= 20) {
            return;
        }
        if (part.isMimeType("multipart/*")) {
            Object content = part.getContent();
            if (content instanceof Multipart mp) {
                for (int i = 0; i < mp.getCount() && out.size() < 20; i++) {
                    BodyPart bp = mp.getBodyPart(i);
                    collectAttachments(
                            bp, out, spooledFiles, maxAttachmentBytes, allowedExtensions,
                            batchSpooledBytes, maxBatchSpoolBytes, quarantineOnOverflow, msgOverflowed, depth + 1);
                }
            }
            return;
        }
        String disposition = Objects.toString(part.getDisposition(), "");
        String rawFilename = part.getFileName();
        boolean inline = Part.INLINE.equalsIgnoreCase(disposition);
        String contentType = Objects.toString(part.getContentType(), "application/octet-stream");
        if (rawFilename == null || rawFilename.isBlank()) {
            return;
        }
        // Skip inline signature images without attachment disposition
        if (inline && contentType.toLowerCase().startsWith("image/")) {
            return;
        }
        String filename = decodeHeader(rawFilename);
        int idx = out.size();
        // 扩展名不在允许列表时跳过磁盘暂存（仍返回元数据交上游按 INVALID_ATTACHMENT 隔离）
        if (allowedExtensions != null && !allowedExtensions.isEmpty()
                && !Inventory846ImapRouter.isExtensionAllowed(filename, allowedExtensions)) {
            out.add(new AttachmentPart(idx, filename, contentType, inline, 0L, () -> new ByteArrayInputStream(new byte[0])));
            return;
        }
        if (quarantineOnOverflow && msgOverflowed.get()) {
            out.add(overflowAttachmentPart(idx, filename, contentType, inline, maxBatchSpoolBytes));
            return;
        }
        // 流式落盘至 0700 暂存目录（最多读 maxAttachmentBytes + 1 字节并防 Long 溢出），严禁整块读入堆内存
        ensureSecureSpoolDir();
        Path spooled = Files.createTempFile(spoolDir, "imap846-spool-", ".bin");
        spooledFiles.add(spooled);
        long written = 0L;
        boolean spoolAborted = false;
        long readLimit = maxAttachmentBytes >= Long.MAX_VALUE ? Long.MAX_VALUE : Math.max(0L, maxAttachmentBytes) + 1L;
        byte[] buffer = new byte[STREAM_BUFFER_SIZE];
        try (InputStream in = part.getInputStream();
                OutputStream os = Files.newOutputStream(spooled)) {
            int n;
            while (written < readLimit && (n = in.read(buffer, 0, (int) Math.min(buffer.length, readLimit - written))) != -1) {
                if (batchSpooledBytes.addAndGet(n) > maxBatchSpoolBytes) {
                    if (!quarantineOnOverflow) {
                        throw new BatchSpoolLimitExceededException(maxBatchSpoolBytes);
                    }
                    // 严禁把被截断的流交给下游：回退本附件字节计数并在关闭流后删除局部暂存文件
                    batchSpooledBytes.addAndGet(-(written + n));
                    spoolAborted = true;
                    break;
                }
                os.write(buffer, 0, n);
                written += n;
            }
        }
        if (spoolAborted) {
            spooledFiles.remove(spooled);
            cleanupFiles(List.of(spooled));
            msgOverflowed.set(true);
            out.add(overflowAttachmentPart(idx, filename, contentType, inline, maxBatchSpoolBytes));
            return;
        }
        out.add(new AttachmentPart(
                idx,
                filename,
                contentType,
                inline,
                written,
                () -> Files.newInputStream(spooled)));
    }

    private static AttachmentPart overflowAttachmentPart(
            int idx, String filename, String contentType, boolean inline, long maxBatchSpoolBytes) {
        long sizeHint = maxBatchSpoolBytes >= Long.MAX_VALUE ? Long.MAX_VALUE : Math.max(0L, maxBatchSpoolBytes) + 1L;
        return new AttachmentPart(
                idx,
                filename,
                contentType,
                inline,
                sizeHint,
                () -> {
                    throw new BoundedInputStream.PayloadTooLargeException(maxBatchSpoolBytes);
                });
    }

    private void ensureSecureSpoolDir() throws Exception {
        if (Files.isSymbolicLink(spoolDir)) {
            throw new SecurityException("IMAP 暂存目录不允许使用符号链接");
        }
        if (!Files.exists(spoolDir)) {
            Files.createDirectories(spoolDir);
            try {
                Files.setPosixFilePermissions(spoolDir, PosixFilePermissions.fromString("rwx------"));
            } catch (UnsupportedOperationException ignored) {
            }
        }
    }

    private static void cleanupFiles(List<Path> files) {
        for (Path p : files) {
            try {
                Files.deleteIfExists(p);
            } catch (Exception ignored) {
            }
        }
    }

    private static String extractSender(Message msg) throws Exception {
        Address[] from = msg.getFrom();
        if (from == null || from.length == 0 || from[0] == null) {
            return "";
        }
        if (from[0] instanceof InternetAddress ia && ia.getAddress() != null) {
            return ia.getAddress().trim();
        }
        return from[0].toString().trim();
    }

    private static String decodeHeader(String raw) {
        if (raw == null || raw.isBlank()) return "";
        try {
            return MimeUtility.decodeText(raw).trim();
        } catch (Exception ignored) {
            return raw.trim();
        }
    }
}
