package com.yt.ai.domain.security;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class OutboundUrlGuardTest {

    @AfterEach
    void resetPolicy() {
        OutboundUrlGuard.configure(OutboundUrlGuard.Policy.defaults());
    }

    @Test
    void blocksCloudMetadataLinkLocalAndPrivateNetworksByDefault() {
        List<String> blocked = List.of(
                "http://169.254.169.254/latest/meta-data/",
                "https://169.254.169.254/latest/meta-data/",
                "http://100.100.100.200/latest/meta-data/",
                "http://[::ffff:169.254.169.254]/latest/meta-data/",
                "http://[::169.254.169.254]/latest/meta-data/",
                "http://[::ffff:0:169.254.169.254]/latest/meta-data/",
                "http://[fe80::1]/",
                "http://metadata.google.internal/computeMetadata/v1/",
                "http://0.0.0.0/",
                "http://10.0.0.1/internal",
                "http://172.16.0.5/internal",
                "http://192.168.1.10/internal",
                "https://u:pass@example.com/api",
                "https://example.com/api#frag");
        for (String url : blocked) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> OutboundUrlGuard.validateAtSave(url, true),
                    "Should block SSRF target: " + url);
        }
    }

    @Test
    void rejectsLoopbackWhenAllowLoopbackDisabledUnlessAllowlisted() {
        OutboundUrlGuard.configure(OutboundUrlGuard.Policy.strictProd(List.of(), List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> OutboundUrlGuard.validateAtSave("http://127.0.0.1:8080/hook", true));
        assertThrows(
                IllegalArgumentException.class,
                () -> OutboundUrlGuard.validateBeforeConnect(URI.create("http://[::1]:8080/hook"), true));
        assertThrows(
                IllegalArgumentException.class,
                () -> OutboundUrlGuard.validateBeforeConnect(URI.create("http://localhost:8080/hook"), true));
    }

    @Test
    void allowsExplicitlyAllowlistedPrivateOmsButNeverCloudMetadata() {
        OutboundUrlGuard.configure(new OutboundUrlGuard.Policy(
                false,
                false,
                List.of("oms.internal", "*.cht-group.net", "169.254.169.254", "metadata.google.internal"),
                List.of("10.20.0.0/16", "169.254.0.0/16", "100.64.0.0/10")));

        assertDoesNotThrow(() -> OutboundUrlGuard.validateBeforeConnect(URI.create("https://10.20.1.5/api/orders"), false));
        assertDoesNotThrow(() -> OutboundUrlGuard.validateAtSave("https://oms.cht-group.net/api", false));

        // Unlisted private range stays blocked
        assertThrows(
                IllegalArgumentException.class,
                () -> OutboundUrlGuard.validateBeforeConnect(URI.create("https://10.30.1.5/api"), false));

        // Metadata endpoints remain permanently blocked even when listed in allowHosts/allowCidrs
        assertThrows(
                IllegalArgumentException.class,
                () -> OutboundUrlGuard.validateAtSave("http://169.254.169.254/latest/meta-data/", true));
        assertThrows(
                IllegalArgumentException.class,
                () -> OutboundUrlGuard.validateAtSave("http://100.100.100.200/latest/meta-data/", true));
        assertThrows(
                IllegalArgumentException.class,
                () -> OutboundUrlGuard.validateAtSave("http://metadata.google.internal/computeMetadata/v1/", true));
    }
}
