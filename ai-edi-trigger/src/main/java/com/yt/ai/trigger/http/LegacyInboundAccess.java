package com.yt.ai.trigger.http;

import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import com.yt.ai.types.enums.EdiEnum;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Autowired;

/** Plaintext legacy intake is an explicitly authorized, direct-local test compatibility surface. */
@Component
public final class LegacyInboundAccess {
    private final boolean enabled;
    private final byte[] authorization;
    private final int maxBytes;
    private final Semaphore admission;

    public LegacyInboundAccess(boolean enabled, String token) {
        this(enabled, token, 8 * 1024 * 1024, 2);
    }

    @Autowired
    public LegacyInboundAccess(@Value("${edi.legacy-inbound.enabled:false}") boolean enabled,
                               @Value("${edi.legacy-inbound.token:}") String token,
                               @Value("${edi.legacy-inbound.max-bytes:8388608}") int maxBytes,
                               @Value("${edi.legacy-inbound.concurrency:2}") int concurrency) {
        if (maxBytes < 1 || maxBytes > 8 * 1024 * 1024 || concurrency < 1 || concurrency > 8)
            throw new IllegalArgumentException("Legacy inbound requires max-bytes in 1..8388608 and concurrency in 1..8");
        this.maxBytes = maxBytes;
        this.admission = new Semaphore(concurrency);
        if (token == null || (enabled && (token.length() < 24 || token.length() > 4096
                || token.chars().anyMatch(c -> c < 33 || c > 126))))
            throw new IllegalArgumentException("Enabled legacy inbound requires an independent 24–4096 character ASCII token");
        this.enabled = enabled;
        this.authorization = ("Bearer " + token).getBytes(StandardCharsets.US_ASCII);
    }

    public void authorize(HttpServletRequest request) {
        if (!enabled || !List.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1").contains(request.getRemoteAddr())
                || List.of("Forwarded", "X-Forwarded-For", "X-Real-IP", "X-Forwarded-Host")
                .stream().anyMatch(h -> request.getHeader(h) != null))
            throw denied();
        String supplied = request.getHeader("Authorization");
        if (supplied == null || !MessageDigest.isEqual(authorization, supplied.getBytes(StandardCharsets.UTF_8)))
            throw denied();
    }

    public void requirePartner(PartnerEntity partner) {
        if (partner == null || !partner.isEnabled() || partner.getMode() != EdiEnum.PartnerMode.SHADOW
                || !"T".equals(partner.getUsageIndicator()))
            throw denied();
    }

    /** Both legacy controllers share this singleton budget; never queue request bodies. */
    public Admission acquire(HttpServletRequest request) {
        authorize(request);
        checkDeclaredLength(request);
        if (!admission.tryAcquire())
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Legacy inbound capacity exhausted");
        return new Admission();
    }

    public void checkDeclaredLength(HttpServletRequest request) {
        if (request.getContentLengthLong() > maxBytes) throw tooLarge();
    }

    public final class Admission implements AutoCloseable {
        private boolean released;
        private Admission() { }
        @Override public synchronized void close() {
            if (!released) { released = true; admission.release(); }
        }
    }

    /** One extra byte distinguishes an exact-limit body from an oversized/chunked body. */
    public InputStream limited(InputStream input) {
        return new FilterInputStream(input) {
            private int consumed;
            @Override public int read() throws IOException {
                if (consumed > maxBytes) throw tooLarge();
                int value = in.read();
                if (value >= 0 && ++consumed > maxBytes) throw tooLarge();
                return value;
            }
            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                Objects.checkFromIndexSize(offset, length, bytes.length);
                if (length == 0) return 0;
                if (consumed > maxBytes) throw tooLarge();
                int count = in.read(bytes, offset, Math.min(length, maxBytes - consumed + 1));
                if (count > 0 && (consumed += count) > maxBytes) throw tooLarge();
                return count;
            }
            @Override public long skip(long count) throws IOException {
                byte[] buffer = new byte[1024];
                long skipped = 0;
                while (skipped < count) {
                    int read = read(buffer, 0, (int) Math.min(buffer.length, count - skipped));
                    if (read < 0) break;
                    skipped += read;
                }
                return skipped;
            }
            @Override public boolean markSupported() { return false; }
            @Override public void mark(int limit) { }
            @Override public void reset() throws IOException { throw new IOException("Legacy inbound does not support reset"); }
        };
    }

    private static ResponseStatusException tooLarge() {
        return new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Legacy inbound body exceeds configured limit");
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Legacy inbound is restricted to explicitly authorized direct-local SHADOW/T intake; use /api/as2/receive for AS2");
    }
}
