package com.yt.ai.domain.governance;

import static org.junit.jupiter.api.Assertions.*;

import com.yt.ai.domain.governance.model.DataGovernanceModels.AiOutboundMode;
import com.yt.ai.domain.governance.model.DataGovernanceModels.DataGovernancePolicy;
import com.yt.ai.domain.governance.service.DataGovernanceRedactor;
import java.util.List;
import org.junit.jupiter.api.Test;

class DataGovernanceRedactorTest {

    @Test
    void redactsConfiguredPiiAndStripsRawEdiSegments() {
        var policy = DataGovernancePolicy.defaults("default");
        String raw =
                "Contact alice@example.com or 13800138000, tax_id=12-3456789, bank_account=6222021234567890 ISA*00*...~";
        var res = DataGovernanceRedactor.redact(raw, policy);

        assertEquals(AiOutboundMode.REDACTED_ONLY, res.aiOutboundMode());
        assertEquals(5, res.maskedFieldCount());
        assertTrue(res.sanitizedText().contains("a***@example.com"));
        assertTrue(res.sanitizedText().contains("[PHONE_REDACTED]"));
        assertTrue(res.sanitizedText().contains("[TAX_ID_REDACTED]"));
        assertTrue(res.sanitizedText().contains("[BANK_ACCOUNT_REDACTED]"));
        assertTrue(res.sanitizedText().contains("[RAW_EDI_STRIPPED]"));
        assertTrue(res.appliedRules().contains("STRIP_RAW_EDI"));
        assertTrue(res.appliedRules().contains("STRIP_RAW_EDI_HINT"));
        assertFalse(res.sanitizedText().contains("alice@example.com"));
        assertFalse(res.sanitizedText().contains("13800138000"));
        assertFalse(res.sanitizedText().contains("6222021234567890"));
        assertFalse(res.sanitizedText().contains("ISA*00*"));
    }

    @Test
    void stripsAlternateDelimiterAndTildeConcatenatedSegmentsAndRejectsLinkLocalEndpoint() {
        var policy = DataGovernancePolicy.defaults("default");

        String pipeX12 = "ISA|00|0000000000|00|          |ZZ|SENDER|ZZ|RECEIVER|260101|0000|U|00401|000000001|0|T|>~"
                + "BEG|00|NE|PO999~N1|BT|Secret Customer~PO1|1|5|EA|99.99~IEA|1|000000001~";
        var pipeRes = DataGovernanceRedactor.redact(pipeX12, policy);
        assertFalse(pipeRes.sanitizedText().contains("Secret Customer"), pipeRes.sanitizedText());
        assertFalse(pipeRes.sanitizedText().contains("PO999"), pipeRes.sanitizedText());
        assertTrue(pipeRes.sanitizedText().contains("[RAW_EDI_STRIPPED]"));

        String truncatedTilde = "REF*DP*1~N1*ST*Secret Buyer~N3*123 Secret Rd~IT1*1*2*EA*88.50~TDS*17700~";
        var tildeRes = DataGovernanceRedactor.redact(truncatedTilde, policy);
        assertFalse(tildeRes.sanitizedText().contains("Secret Buyer"), tildeRes.sanitizedText());
        assertFalse(tildeRes.sanitizedText().contains("123 Secret Rd"), tildeRes.sanitizedText());
        assertFalse(tildeRes.sanitizedText().contains("88.50"), tildeRes.sanitizedText());
        assertFalse(tildeRes.sanitizedText().contains("17700"), tildeRes.sanitizedText());

        var localOnly = new DataGovernancePolicy(
                "default", 2, 90, 365, 730, AiOutboundMode.LOCAL_ONLY,
                true, true, true, true, false, false, DataGovernancePolicy.defaultAllowedAiFields(), "admin", 100L);
        assertFalse(DataGovernanceRedactor.isOutboundModelAllowed("http://169.254.169.254/latest/meta-data/", localOnly));
        assertFalse(DataGovernanceRedactor.isOutboundModelAllowed("http://[fe80::1]:11434/v1", localOnly));
    }

    @Test
    void localOnlyModeRejectsCloudEndpointsAndAllowsLoopback() {
        var localOnly =
                new DataGovernancePolicy(
                        "default",
                        2,
                        90,
                        365,
                        730,
                        AiOutboundMode.LOCAL_ONLY,
                        true,
                        true,
                        true,
                        true,
                        false,
                        false,
                        DataGovernancePolicy.defaultAllowedAiFields(),
                        "admin",
                        100L);
        assertTrue(
                DataGovernanceRedactor.isOutboundModelAllowed(
                        "http://127.0.0.1:11434/v1", localOnly));
        assertTrue(
                DataGovernanceRedactor.isOutboundModelAllowed(
                        "http://localhost:11434/v1", localOnly));
        assertFalse(
                DataGovernanceRedactor.isOutboundModelAllowed(
                        "https://api.openai.com/v1", localOnly));
    }

    @Test
    void validatePolicyRejectsInvalidRetentionAndFields() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        DataGovernanceRedactor.validatePolicy(
                                new DataGovernancePolicy(
                                        "default",
                                        1,
                                        100,
                                        90,
                                        365,
                                        AiOutboundMode.REDACTED_ONLY,
                                        true,
                                        true,
                                        true,
                                        true,
                                        false,
                                        false,
                                        List.of("orderId"),
                                        "admin",
                                        1L)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        DataGovernanceRedactor.validatePolicy(
                                new DataGovernancePolicy(
                                        "default",
                                        1,
                                        30,
                                        90,
                                        365,
                                        AiOutboundMode.REDACTED_ONLY,
                                        true,
                                        true,
                                        true,
                                        true,
                                        false,
                                        false,
                                        List.of("bad field!"),
                                        "admin",
                                        1L)));
    }
}
