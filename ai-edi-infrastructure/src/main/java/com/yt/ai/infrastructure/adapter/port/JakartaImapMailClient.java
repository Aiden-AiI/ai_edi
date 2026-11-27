package com.yt.ai.infrastructure.adapter.port;

import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.SslMode;
import com.yt.ai.domain.inventory846.port.ImapMailClient;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import org.springframework.stereotype.Component;

/**
 * 基于 Jakarta Mail（Eclipse Angus Mail）的 IMAP/IMAPS 客户端适配器。
 *
 * <p>严格配置连接与读取超时，只读打开文件夹，过滤内嵌签名图并支持按 UID 增量拉取附件。
 */
@Component
public class JakartaImapMailClient implements ImapMailClient {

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

    @Override
    public MailboxBatch fetchSinceUid(ConnectionSpec spec, long afterUid, int maxMessages) throws Exception {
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
                long uidValidity = uidFolder.getUIDValidity();
                Message[] rawMessages = uidFolder.getMessagesByUID(afterUid + 1, UIDFolder.MAXUID);
                List<FetchedMail> fetched = new ArrayList<>();
                for (Message msg : rawMessages) {
                    if (msg == null) continue;
                    long uid = uidFolder.getUID(msg);
                    if (uid <= afterUid) continue;
                    String sender = extractSender(msg);
                    String subject = decodeHeader(msg.getSubject());
                    Date receivedDate = msg.getReceivedDate() != null ? msg.getReceivedDate() : msg.getSentDate();
                    long receivedAt = receivedDate == null ? System.currentTimeMillis() : receivedDate.getTime();
                    List<AttachmentPart> attachments = new ArrayList<>();
                    int maxBuf = (int) Math.min(256L * 1024 * 1024, Math.max(1024L, spec.maxAttachmentBytes()));
                    collectAttachments(msg, attachments, maxBuf, 0);
                    fetched.add(new FetchedMail(uid, sender, subject, receivedAt, List.copyOf(attachments)));
                    if (fetched.size() >= maxMessages) {
                        break;
                    }
                }
                fetched.sort(Comparator.comparingLong(FetchedMail::uid));
                return new MailboxBatch(uidValidity, List.copyOf(fetched));
            } finally {
                folder.close(false);
            }
        }
    }

    private Store connectStore(ConnectionSpec spec) throws Exception {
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

    private void collectAttachments(Part part, List<AttachmentPart> out, int maxBufferBytes, int depth) throws Exception {
        if (depth > 8 || out.size() >= 20) {
            return;
        }
        if (part.isMimeType("multipart/*")) {
            Object content = part.getContent();
            if (content instanceof Multipart mp) {
                for (int i = 0; i < mp.getCount() && out.size() < 20; i++) {
                    BodyPart bp = mp.getBodyPart(i);
                    collectAttachments(bp, out, maxBufferBytes, depth + 1);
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
        byte[] contentBytes = part.getInputStream().readNBytes(maxBufferBytes + 1);
        int idx = out.size();
        out.add(new AttachmentPart(
                idx,
                filename,
                contentType,
                inline,
                contentBytes.length,
                () -> new ByteArrayInputStream(contentBytes)));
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
