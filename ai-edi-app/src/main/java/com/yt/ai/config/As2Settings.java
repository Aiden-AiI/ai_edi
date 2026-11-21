package com.yt.ai.config;

import jakarta.annotation.PostConstruct;
import java.nio.file.Path;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Existing AS2 environment keys and defaults, shared by all storage consumers. */
@Data
@Component
@ConfigurationProperties(prefix = "edi.as2")
public class As2Settings {
    private String dataDir = "data/as2";
    private String keystorePassword = "";
    private String adminToken = "";
    private int receiveConcurrency = 8;
    /** Empty CIDR, unsigned inbound, and unencrypted inbound are fail-closed unless a profile opts in. */
    private boolean allowEmptyCidr = false;
    private boolean allowUnsignedInbound = false;
    private boolean allowUnencryptedInbound = false;
    /** Local quick-tunnel restart. Off unless the dev profile turns it on. */
    private boolean tunnelControlEnabled = false;
    private String tunnelOrigin = "http://127.0.0.1:18092";
    private String tunnelNginxConfig = "docs/as2-interop/nginx-as2-tunnel.conf";

    @PostConstruct public void validate() {
        if (dataDir == null || dataDir.isBlank()) throw new IllegalArgumentException("edi.as2.data-dir must not be blank");
        Path.of(dataDir);
        if (keystorePassword == null || adminToken == null) throw new IllegalArgumentException("AS2 credentials must not be null");
        if (receiveConcurrency < 1 || receiveConcurrency > 64) throw new IllegalArgumentException("AS2接收并发须为1至64");
    }
}
