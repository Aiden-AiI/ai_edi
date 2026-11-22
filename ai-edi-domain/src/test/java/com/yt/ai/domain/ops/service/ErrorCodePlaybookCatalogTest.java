package com.yt.ai.domain.ops.service;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ErrorCodePlaybookCatalogTest {

    @Test
    void coversAtLeast30DeterministicPlaybooksAndClassifiesCommonFailures() {
        assertTrue(ErrorCodePlaybookCatalog.all().size() >= 30);

        assertEquals("HTTP_TIMEOUT_UNCONFIRMED",
                ErrorCodePlaybookCatalog.classify("REST_PUSH", "UNCONFIRMED", "未收到HTTP响应：HttpTimeoutException"));
        assertFalse(ErrorCodePlaybookCatalog.get("HTTP_TIMEOUT_UNCONFIRMED").replayable());

        assertEquals("HTTP_5XX_UPSTREAM",
                ErrorCodePlaybookCatalog.classify("REST_PUSH", "ERROR", "HTTP 503 downstream unavailable"));
        assertTrue(ErrorCodePlaybookCatalog.get("HTTP_5XX_UPSTREAM").replayable());

        assertEquals("AS2_CERT_EXPIRED",
                ErrorCodePlaybookCatalog.classify("AS2_TX", "SEND_FAILED", "CertificateExpiredException: 证书已过期"));
        assertEquals("GATE846_SKU_DROP",
                ErrorCodePlaybookCatalog.classify("GATE_846", "BLOCKED", "SKU数量骤降45%"));
        assertEquals("ACK997_REJECTED_AK5_R",
                ErrorCodePlaybookCatalog.classify("X12_PARSE", "ACK_REJECTED", "AK5=R rejected"));
        assertEquals("GENERIC_EDI_FAILURE",
                ErrorCodePlaybookCatalog.get("UNKNOWN_XYZ").errorCode());
    }
}
