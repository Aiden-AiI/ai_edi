package com.yt.ai.trigger.http;

import com.yt.ai.cases.inbound.IInboundMessageService;
import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.domain.storage.adapter.port.IFileStoragePort;
import com.yt.ai.types.exception.AppException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 默认关闭的本机 SHADOW/T 明文测试兼容入口；正式解密验签链路为 /api/as2/receive。
 * 伙伴按 {@code AS2-From} / {@code AS2-To} 识别。
 */
@Slf4j
@RestController
public class As2ReceiveController {

    private static final MediaType MDN_TYPE = MediaType.parseMediaType(
            "multipart/report; report-type=disposition-notification; boundary=\"----=_AIEDI_MDN\"");

    private final IPartnerRepository partnerRepository;
    private final IInboundMessageService inboundMessageService;
    private final IFileStoragePort fileStorage;
    private final LegacyInboundAccess access;

    public As2ReceiveController(IPartnerRepository partnerRepository,
                                IInboundMessageService inboundMessageService,
                                IFileStoragePort fileStorage) {
        this(partnerRepository, inboundMessageService, fileStorage, new LegacyInboundAccess(false, ""));
    }

    @Autowired
    public As2ReceiveController(IPartnerRepository partnerRepository,
                                IInboundMessageService inboundMessageService,
                                IFileStoragePort fileStorage, LegacyInboundAccess access) {
        this.partnerRepository = partnerRepository;
        this.inboundMessageService = inboundMessageService;
        this.fileStorage = fileStorage;
        this.access = access;
    }

    @PostMapping(value = {"/as2", "/as2/receive"})
    public ResponseEntity<String> receive(HttpServletRequest request) {
        try (LegacyInboundAccess.Admission ignored = access.acquire(request)) {
            return receiveAuthorized(request);
        }
    }

    private ResponseEntity<String> receiveAuthorized(HttpServletRequest request) {
        String as2From = header(request, "AS2-From");
        String as2To = header(request, "AS2-To");
        String messageId = header(request, "Message-ID");
        if (messageId == null) {
            messageId = header(request, "Message-Id");
        }

        PartnerEntity partner = null;
        if (as2From != null && as2To != null) {
            partner = partnerRepository.findByAs2Pair(as2From, as2To).orElse(null);
        }

        if (partner == null) {
            return mdn(as2From, as2To, messageId, false, "unknown AS2-From/AS2-To pair");
        }
        access.requirePartner(partner);

        Path temp = null;
        try {
            temp = fileStorage.createTempFile("as2-in");
            try (InputStream body = access.limited(request.getInputStream())) {
                Files.copy(body, temp, StandardCopyOption.REPLACE_EXISTING);
            }

            if (!looksLikeX12(temp)) {
                return mdn(partner.getAs2Id(), partner.getSelfAs2Id(), messageId, false,
                        "encrypted or MIME AS2 is not yet supported; send unsigned X12");
            }
            try (InputStream x12 = Files.newInputStream(temp)) {
                inboundMessageService.ingestX12(partner.getPartnerCode(), x12, messageId);
            }
            return mdn(partner.getAs2Id(), partner.getSelfAs2Id(), messageId, true, "processed");
        } catch (ResponseStatusException ex) {
            throw ex;
        } catch (AppException ex) {
            log.warn("AS2 ingest rejected from={} to={} code={}", as2From, as2To, ex.getCode());
            String self = partner == null ? as2To : partner.getSelfAs2Id();
            String remote = partner == null ? as2From : partner.getAs2Id();
            return mdn(remote, self, messageId, false, ex.getInfo());
        } catch (Exception ex) {
            log.error("AS2 ingest failed from={} to={}", as2From, as2To, ex);
            String self = partner == null ? as2To : partner.getSelfAs2Id();
            String remote = partner == null ? as2From : partner.getAs2Id();
            return mdn(remote, self, messageId, false, ex.getMessage());
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // temp cleanup is best-effort
                }
            }
        }
    }

    static boolean looksLikeX12(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            int first = -1;
            int b;
            while ((b = in.read()) >= 0) {
                if (!Character.isWhitespace(b)) {
                    first = b;
                    break;
                }
            }
            if (first != 'I') {
                return false;
            }
            return in.read() == 'S' && in.read() == 'A';
        }
    }

    static String header(HttpServletRequest request, String name) {
        String value = request.getHeader(name);
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() >= 2 && trimmed.charAt(0) == '"' && trimmed.charAt(trimmed.length() - 1) == '"') {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed.isBlank() ? null : trimmed;
    }

    private static ResponseEntity<String> mdn(String as2FromPartner, String as2ToSelf,
                                              String originalMessageId, boolean processed, String text) {
        String disposition = processed
                ? "automatic-action/MDN-sent-automatically; processed"
                : "automatic-action/MDN-sent-automatically; processed/error: unexpected-processing-error";
        String original = originalMessageId == null ? "" : originalMessageId;
        String body = "------=_AIEDI_MDN\r\n"
                + "Content-Type: text/plain; charset=us-ascii\r\n\r\n"
                + (text == null ? "" : text) + "\r\n"
                + "------=_AIEDI_MDN\r\n"
                + "Content-Type: message/disposition-notification\r\n\r\n"
                + "Reporting-UA: ai-edi\r\n"
                + "Original-Recipient: rfc822; " + nullToEmpty(as2ToSelf) + "\r\n"
                + "Final-Recipient: rfc822; " + nullToEmpty(as2ToSelf) + "\r\n"
                + "Original-Message-ID: " + original + "\r\n"
                + "Disposition: " + disposition + "\r\n"
                + "------=_AIEDI_MDN--\r\n";

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MDN_TYPE);
        if (as2ToSelf != null) {
            headers.set("AS2-From", as2ToSelf);
        }
        if (as2FromPartner != null) {
            headers.set("AS2-To", as2FromPartner);
        }
        headers.set("AS2-Version", "1.1");
        headers.set("Message-ID", "<" + UUID.randomUUID() + "@ai-edi>");
        headers.set("Date", DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.US)
                .format(OffsetDateTime.now(ZoneOffset.UTC)));
        headers.set("MIME-Version", "1.0");
        return ResponseEntity.ok().headers(headers).body(body);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
