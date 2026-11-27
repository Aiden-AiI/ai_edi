package com.yt.ai.domain.inventory846.port;

import com.yt.ai.domain.inventory846.model.Inventory846ImapModels.SslMode;
import java.io.InputStream;
import java.util.List;

/** IMAP 邮件客户端传输端口（生产走 Jakarta Mail / Angus Mail，测试可注入确定性桩）。 */
public interface ImapMailClient {

    @FunctionalInterface
    interface StreamSupplier {
        InputStream open() throws Exception;
    }

    record ConnectionSpec(
            String host,
            int port,
            SslMode sslMode,
            String username,
            String password,
            String folder,
            int connectTimeoutMs,
            int readTimeoutMs,
            long maxAttachmentBytes) {
        public ConnectionSpec(
                String host,
                int port,
                SslMode sslMode,
                String username,
                String password,
                String folder,
                int connectTimeoutMs,
                int readTimeoutMs) {
            this(host, port, sslMode, username, password, folder, connectTimeoutMs, readTimeoutMs, 64L * 1024 * 1024);
        }
    }

    record AttachmentPart(
            int index,
            String filename,
            String contentType,
            boolean inline,
            long sizeHint,
            StreamSupplier streamSupplier) {}

    record FetchedMail(
            long uid,
            String senderEmail,
            String subject,
            long receivedAt,
            List<AttachmentPart> attachments) {}

    record MailboxBatch(
            long uidValidity,
            List<FetchedMail> messages) {}

    void testConnection(ConnectionSpec spec) throws Exception;

    MailboxBatch fetchSinceUid(ConnectionSpec spec, long afterUid, int maxMessages) throws Exception;
}
