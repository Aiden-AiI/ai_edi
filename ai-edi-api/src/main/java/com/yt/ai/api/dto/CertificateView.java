package com.yt.ai.api.dto;

import java.time.LocalDateTime;

/** Stable JSON fields for the existing partner management API. */
public record CertificateView(
        Long id,
        String partnerCode,
        String usage,
        String status,
        String subjectDn,
        String issuerDn,
        String serialNumber,
        String fingerprintSha256,
        LocalDateTime notBefore,
        LocalDateTime notAfter,
        String certPem,
        String keystoreAlias) {}
