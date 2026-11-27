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
    /** Async MDN waiting timeout in minutes (default 30 minutes). */
    private int asyncMdnTimeoutMinutes = 30;
    /** Default max inbound AS2 wire bytes when partner policy does not override (default 8 MiB). */
    private long maxInboundBytes = 8L * 1024 * 1024;
    /** Hard cap on decompressed inbound AS2 payload bytes to block ZLIB bombs (default 512 MiB). */
    private long maxDecompressedBytes = 512L * 1024 * 1024;
    /** Enable multi-instance cluster mode (skip single-instance config-writer file lock). */
    private boolean clusterMode = false;

    @PostConstruct public void validate() {
        if (dataDir == null || dataDir.isBlank()) throw new IllegalArgumentException("edi.as2.data-dir must not be blank");
        Path.of(dataDir);
        if (keystorePassword == null || adminToken == null) throw new IllegalArgumentException("AS2 credentials must not be null");
        if (receiveConcurrency < 1 || receiveConcurrency > 64) throw new IllegalArgumentException("AS2接收并发须为1至64");
        if (asyncMdnTimeoutMinutes < 1 || asyncMdnTimeoutMinutes > 10080) throw new IllegalArgumentException("异步MDN超时时间须为1至10080分钟");
        if (maxInboundBytes < 1024 || maxInboundBytes > 2L * 1024 * 1024 * 1024) throw new IllegalArgumentException("AS2入站上限须为1KiB至2GiB");
        if (maxDecompressedBytes < 1024 || maxDecompressedBytes > 2L * 1024 * 1024 * 1024) throw new IllegalArgumentException("AS2解压上限须为1KiB至2GiB");
    }
}
